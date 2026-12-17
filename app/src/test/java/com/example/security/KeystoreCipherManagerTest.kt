package com.example.security

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.DatabaseConfig
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeystoreCipherManagerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        DatabaseConfig.forceTesting = true
        KeystoreCipherManager.clearCacheForTesting()
    }

    @After
    fun tearDown() {
        KeystoreCipherManager.clearCacheForTesting()
    }

    @Test
    fun getOrCreateSqlCipherKey_wrapsAndPersistsDeterministic256BitKey() {
        val keyFirst = KeystoreCipherManager.getOrCreateSqlCipherKey(context)
        assertEquals(32, keyFirst.size)

        // Simulace studeného startu vymazáním cache v paměti - klíč se musí rozbalit ze SharedPreferences
        KeystoreCipherManager.clearCacheForTesting()
        val keyReloaded = KeystoreCipherManager.getOrCreateSqlCipherKey(context)
        assertArrayEquals(keyFirst, keyReloaded)
    }

    @Test
    fun isPlaintextSqliteDatabase_detectsSqliteHeaderAndRejectsEncryptedBytes() {
        val tempPlain = File(context.cacheDir, "test_plain.db")
        val tempEncrypted = File(context.cacheDir, "test_cipher.db")
        try {
            tempPlain.writeBytes("SQLite format 3\u0000dummy_pages".toByteArray(Charsets.US_ASCII))
            tempEncrypted.writeBytes(ByteArray(64) { idx -> (idx * 7 + 13).toByte() })

            assertTrue(KeystoreCipherManager.isPlaintextSqliteDatabase(tempPlain))
            assertFalse(KeystoreCipherManager.isPlaintextSqliteDatabase(tempEncrypted))
            assertFalse(KeystoreCipherManager.isPlaintextSqliteDatabase(File(context.cacheDir, "missing.db")))
        } finally {
            tempPlain.delete()
            tempEncrypted.delete()
        }
    }
}
