package com.example.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.example.data.DatabaseConfig
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Správce šifrování lokální Room DB pomocí AndroidKeyStore (AES-256-GCM) a SQLCipher.
 *
 * PROČ: Odstraňuje jakoukoli nešifrovanou SQLite databázi na disku; pokud byla existující DB v19
 * nešifrovaná, provede jednorázovou atomickou migraci přes `sqlcipher_export()` bez ztráty dat.
 */
object KeystoreCipherManager {
    private const val TAG = "KeystoreCipherManager"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "omnis_sqlcipher_wrap_key_v2"
    private const val PREFS_NAME = "omnis_keystore_cipher_prefs"
    private const val PREF_WRAPPED_KEY = "wrapped_sqlcipher_key_b64"
    private const val PREF_WRAPPED_IV = "wrapped_sqlcipher_iv_b64"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val SQLITE_HEADER_MAGIC = "SQLite format 3\u0000"

    enum class PlaintextMigrationOutcome {
        NO_DATABASE_FILE,
        ALREADY_ENCRYPTED,
        MIGRATED_TO_SQLCIPHER,
        SKIPPED_TEST_MODE,
        FAILED_FALLBACK
    }

    @Volatile
    private var cachedKeyBytes: ByteArray? = null

    private val jvmFallbackWrapKey: SecretKey by lazy {
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        SecretKeySpec(seed, "AES")
    }

    @Synchronized
    fun getOrCreateSqlCipherKey(context: Context): ByteArray {
        cachedKeyBytes?.let { return it.copyOf() }

        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val wrappedB64 = prefs.getString(PREF_WRAPPED_KEY, null)
        val ivB64 = prefs.getString(PREF_WRAPPED_IV, null)

        if (!wrappedB64.isNullOrBlank() && !ivB64.isNullOrBlank()) {
            try {
                val cipher = Cipher.getInstance(AES_GCM)
                val iv = Base64.decode(ivB64, Base64.NO_WRAP)
                val wrapped = Base64.decode(wrappedB64, Base64.NO_WRAP)
                cipher.init(Cipher.DECRYPT_MODE, getOrCreateWrappingKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
                val unwrapped = cipher.doFinal(wrapped)
                if (unwrapped.size == 32) {
                    cachedKeyBytes = unwrapped
                    return unwrapped.copyOf()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Nelze rozbalit existující SQLCipher klíč z KeyStore: ${e.message}", e)
                if (!DatabaseConfig.isTesting) {
                    throw IllegalStateException("AndroidKeyStore failed to unwrap existing SQLCipher key.", e)
                }
            }
        }

        // Generování nového 256bitového SQLCipher klíče a jeho zabalení pomocí AndroidKeyStore AES-256-GCM
        val newKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        try {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateWrappingKey())
            val wrapped = cipher.doFinal(newKey)
            val iv = cipher.iv
            val committed = prefs.edit()
                .putString(PREF_WRAPPED_KEY, Base64.encodeToString(wrapped, Base64.NO_WRAP))
                .putString(PREF_WRAPPED_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .commit()
            if (!committed && !DatabaseConfig.isTesting) {
                throw IllegalStateException("Failed to commit wrapped SQLCipher key to SharedPreferences.")
            }
        } catch (e: Exception) {
            if (!DatabaseConfig.isTesting) {
                Log.e(TAG, "Uložení zabaleného SQLCipher klíče selhalo (fail-closed): ${e.message}", e)
                throw IllegalStateException("AndroidKeyStore failed to persist SQLCipher key.", e)
            }
            Log.w(TAG, "Test mode: klíč držen pouze v paměti (${e.message}).")
        }
        cachedKeyBytes = newKey
        return newKey.copyOf()
    }

    private fun getOrCreateWrappingKey(): SecretKey {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (!ks.containsAlias(KEY_ALIAS)) {
                val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                keyGen.init(spec)
                keyGen.generateKey()
            }
            ks.getKey(KEY_ALIAS, null) as SecretKey
        } catch (e: Exception) {
            if (DatabaseConfig.isTesting) {
                jvmFallbackWrapKey
            } else {
                throw e
            }
        }
    }

    /**
     * Ověří hlavičku souboru na disku: nešifrovaná SQLite databáze začíná magickým řetězcem "SQLite format 3\0".
     */
    fun isPlaintextSqliteDatabase(dbFile: File): Boolean {
        if (!dbFile.exists() || !dbFile.isFile || dbFile.length() < 16L) {
            return false
        }
        return runCatching {
            FileInputStream(dbFile).use { fis ->
                val header = ByteArray(16)
                val read = fis.read(header)
                read == 16 && String(header, Charsets.US_ASCII) == SQLITE_HEADER_MAGIC
            }
        }.getOrDefault(false)
    }

    /**
     * Jednorázová atomická migrace existující nešifrované DB (např. v19) na SQLCipher přes `sqlcipher_export()`.
     */
    @Synchronized
    fun migratePlaintextToSqlCipherIfNeeded(
        context: Context,
        dbName: String,
        passphrase: ByteArray
    ): PlaintextMigrationOutcome {
        if (DatabaseConfig.isTesting) {
            return PlaintextMigrationOutcome.SKIPPED_TEST_MODE
        }
        val appCtx = context.applicationContext
        val dbFile = appCtx.getDatabasePath(dbName)
        if (!dbFile.exists()) {
            return PlaintextMigrationOutcome.NO_DATABASE_FILE
        }
        if (!isPlaintextSqliteDatabase(dbFile)) {
            return PlaintextMigrationOutcome.ALREADY_ENCRYPTED
        }

        val tmpEncrypted = File(dbFile.parentFile, "$dbName.sqlcipher.tmp")
        if (tmpEncrypted.exists()) {
            tmpEncrypted.delete()
        }

        return try {
            System.loadLibrary("sqlcipher")
            val hexKey = passphrase.joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) }
            val plainDb = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                ByteArray(0),
                null,
                net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                null
            )
            try {
                val escapedTmp = tmpEncrypted.absolutePath.replace("'", "''")
                plainDb.rawExecSQL("ATTACH DATABASE '$escapedTmp' AS encrypted KEY \"x'$hexKey'\";")
                plainDb.rawExecSQL("SELECT sqlcipher_export('encrypted');")
                plainDb.rawExecSQL("DETACH DATABASE encrypted;")
            } finally {
                plainDb.close()
            }

            // Ověření otevření nově zašifrované kopie před atomickou záměnou
            val verifyDb = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                tmpEncrypted.absolutePath,
                passphrase,
                null,
                net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY,
                null
            )
            verifyDb.close()

            File(dbFile.absolutePath + "-wal").delete()
            File(dbFile.absolutePath + "-shm").delete()
            File(dbFile.absolutePath + "-journal").delete()

            if (!tmpEncrypted.renameTo(dbFile)) {
                tmpEncrypted.copyTo(dbFile, overwrite = true)
                tmpEncrypted.delete()
            }
            Log.i(TAG, "Úspěšná atomická migrace nešifrované DB '$dbName' na SQLCipher.")
            PlaintextMigrationOutcome.MIGRATED_TO_SQLCIPHER
        } catch (t: Throwable) {
            Log.e(TAG, "Atomická migrace sqlcipher_export() selhala: ${t.message}", t)
            tmpEncrypted.delete()
            PlaintextMigrationOutcome.FAILED_FALLBACK
        }
    }

    /**
     * Jednorázová bezztrátová migrace ze staršího názvu DB (`omnis_local_db`) na kanonický
     * název (`omnis_encrypted_db`) včetně zachování `omnis_sync_outbox`.
     * Starý soubor se smaže až po ověřeném otevření nové šifrované databáze.
     */
    @Synchronized
    fun migrateLegacyDatabaseIfNeeded(
        context: Context,
        legacyDbName: String,
        targetDbName: String,
        passphrase: ByteArray
    ): PlaintextMigrationOutcome {
        if (DatabaseConfig.isTesting) {
            return PlaintextMigrationOutcome.SKIPPED_TEST_MODE
        }
        val appCtx = context.applicationContext
        val targetFile = appCtx.getDatabasePath(targetDbName)
        if (targetFile.exists()) {
            return migratePlaintextToSqlCipherIfNeeded(appCtx, targetDbName, passphrase)
        }
        val legacyFile = appCtx.getDatabasePath(legacyDbName)
        if (!legacyFile.exists()) {
            return PlaintextMigrationOutcome.NO_DATABASE_FILE
        }

        targetFile.parentFile?.mkdirs()
        val tmpTarget = File(targetFile.parentFile, "$targetDbName.legacy_migrate.tmp")
        if (tmpTarget.exists()) {
            tmpTarget.delete()
        }

        return try {
            System.loadLibrary("sqlcipher")
            if (isPlaintextSqliteDatabase(legacyFile)) {
                val hexKey = passphrase.joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) }
                val plainDb = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    legacyFile.absolutePath,
                    ByteArray(0),
                    null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                    null
                )
                try {
                    val escapedTmp = tmpTarget.absolutePath.replace("'", "''")
                    plainDb.rawExecSQL("ATTACH DATABASE '$escapedTmp' AS encrypted KEY \"x'$hexKey'\";")
                    plainDb.rawExecSQL("SELECT sqlcipher_export('encrypted');")
                    plainDb.rawExecSQL("DETACH DATABASE encrypted;")
                } finally {
                    plainDb.close()
                }
            } else {
                // Starší DB je již zašifrovaná — ověříme čitelnost aktuálním klíčem a atomicky ji zkopírujeme.
                val verifyLegacy = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    legacyFile.absolutePath,
                    passphrase,
                    null,
                    net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE,
                    null
                )
                verifyLegacy.close()
                legacyFile.copyTo(tmpTarget, overwrite = true)
            }

            // Ověření otevření a integrity nové šifrované cílové DB před nahrazením / smazáním původní
            val verifyTarget = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                tmpTarget.absolutePath,
                passphrase,
                null,
                net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY,
                null
            )
            try {
                val integrityResult = verifyTarget.rawQuery("PRAGMA integrity_check;", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.trim().orEmpty() else ""
                }
                if (!integrityResult.equals("ok", ignoreCase = true)) {
                    throw IllegalStateException(
                        "PRAGMA integrity_check selhal pro migrovanou DB '$targetDbName': '$integrityResult'"
                    )
                }
            } finally {
                verifyTarget.close()
            }

            if (!tmpTarget.renameTo(targetFile)) {
                tmpTarget.copyTo(targetFile, overwrite = true)
                tmpTarget.delete()
            }

            // Úklid původních nešifrovaných/starých souborů až po úspěšném ověření cílové DB
            File(legacyFile.absolutePath + "-wal").delete()
            File(legacyFile.absolutePath + "-shm").delete()
            File(legacyFile.absolutePath + "-journal").delete()
            legacyFile.delete()

            Log.i(TAG, "Úspěšná bezztrátová migrace DB '$legacyDbName' -> '$targetDbName'.")
            PlaintextMigrationOutcome.MIGRATED_TO_SQLCIPHER
        } catch (t: Throwable) {
            Log.e(TAG, "Migrace DB '$legacyDbName' -> '$targetDbName' selhala: ${t.message}", t)
            tmpTarget.delete()
            PlaintextMigrationOutcome.FAILED_FALLBACK
        }
    }

    fun clearCacheForTesting() {
        cachedKeyBytes = null
    }
}
