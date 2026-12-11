package com.example.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.Statement
import kotlin.random.Random

object CloudSqlSyncManager {
    private const val TAG = "CloudSqlSyncManager"
    private const val MAX_RETRY_ATTEMPTS = 3

    sealed interface SyncStatus {
        object Idle : SyncStatus
        object Connecting : SyncStatus
        data class Syncing(val pendingCount: Int) : SyncStatus
        data class Success(val syncedCount: Int, val lastSyncTime: Long) : SyncStatus
        data class Offline(val reason: String, val pendingCount: Int) : SyncStatus
    }

    private val _syncStatus = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    private val syncScope = CoroutineScope(com.example.api.OmnisGeminiClient.ioDispatcher)

    init {
        if (!DatabaseConfig.isTesting) {
            // Run database initialization on startup asynchronously
            syncScope.launch {
                initDatabase()
            }
        }
    }

    private fun getConnection(): Connection? {
        return DatabaseConfig.getPostgresConnection()
    }

    /**
     * Ověří síťové a databázové spojení s PostgreSQL 17 instancí.
     */
    suspend fun testConnection(): Pair<Boolean, String> = withContext(com.example.api.OmnisGeminiClient.ioDispatcher) {
        if (DatabaseConfig.isTesting) {
            _syncStatus.value = SyncStatus.Success(0, System.currentTimeMillis())
            return@withContext Pair(true, "Testovací sandbox: Emulace PostgreSQL 17 aktivní.")
        }
        _syncStatus.value = SyncStatus.Connecting
        val conn = getConnection()
        if (conn == null) {
            val reason = "Přímé JDBC spojení na PostgreSQL 17 (${DatabaseConfig.host}:${DatabaseConfig.port}) není nakonfigurováno; primární přenos běží přes REST Outbox Gateway."
            _syncStatus.value = SyncStatus.Offline(reason, 0)
            return@withContext Pair(false, reason)
        }
        try {
            val stmt = conn.createStatement()
            val rs = stmt.executeQuery("SELECT 1")
            var ok = false
            if (rs.next()) {
                ok = rs.getInt(1) == 1
            }
            rs.close()
            stmt.close()
            _syncStatus.value = SyncStatus.Success(0, System.currentTimeMillis())
            Pair(ok, "Spojení s PostgreSQL 17 (${DatabaseConfig.host}) úspěšně navázáno a ověřeno.")
        } catch (e: Exception) {
            val msg = "Chyba ověření dotazu: ${e.message}"
            _syncStatus.value = SyncStatus.Offline(msg, 0)
            Pair(false, msg)
        } finally {
            try {
                conn.close()
            } catch (ignored: Exception) {}
        }
    }

    private val UPSERT_OMNIS_MESSAGE_SQL = """
        INSERT INTO omnis_messages (
            id, idempotency_key, role, content, cognitive_process, follow_up_questions,
            val_sys, val_econ, val_psych, val_eco, val_law, val_sec, val_phys, val_soc,
            composite_score, domain, attached_image_path, timestamp, defense_tier, defense_notes,
            q_omnis_index, quality_tier, confidence_score, reliability_status, is_glitch_triggered,
            topological_diagnostic, audit_commitment_hash, proof_of_necessity, suggested_clarifications,
            is_synced_to_postgres, thread_id, thread_title, user_name
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        ON CONFLICT (id) DO UPDATE SET
            idempotency_key = COALESCE(omnis_messages.idempotency_key, EXCLUDED.idempotency_key),
            role = EXCLUDED.role,
            content = EXCLUDED.content,
            cognitive_process = EXCLUDED.cognitive_process,
            follow_up_questions = EXCLUDED.follow_up_questions,
            val_sys = EXCLUDED.val_sys,
            val_econ = EXCLUDED.val_econ,
            val_psych = EXCLUDED.val_psych,
            val_eco = EXCLUDED.val_eco,
            val_law = EXCLUDED.val_law,
            val_sec = EXCLUDED.val_sec,
            val_phys = EXCLUDED.val_phys,
            val_soc = EXCLUDED.val_soc,
            composite_score = EXCLUDED.composite_score,
            domain = EXCLUDED.domain,
            attached_image_path = EXCLUDED.attached_image_path,
            timestamp = EXCLUDED.timestamp,
            defense_tier = EXCLUDED.defense_tier,
            defense_notes = EXCLUDED.defense_notes,
            q_omnis_index = EXCLUDED.q_omnis_index,
            quality_tier = EXCLUDED.quality_tier,
            confidence_score = EXCLUDED.confidence_score,
            reliability_status = EXCLUDED.reliability_status,
            is_glitch_triggered = EXCLUDED.is_glitch_triggered,
            topological_diagnostic = EXCLUDED.topological_diagnostic,
            audit_commitment_hash = EXCLUDED.audit_commitment_hash,
            proof_of_necessity = EXCLUDED.proof_of_necessity,
            suggested_clarifications = EXCLUDED.suggested_clarifications,
            is_synced_to_postgres = EXCLUDED.is_synced_to_postgres,
            thread_id = EXCLUDED.thread_id,
            thread_title = EXCLUDED.thread_title,
            user_name = EXCLUDED.user_name,
            synced_at = NOW()
    """.trimIndent()

    private fun bindMessageStatement(pstmt: PreparedStatement, record: OmnisRecord) {
        val idempotencyKey = OmnisSyncOutboxEntity.deterministicKey(
            entityType = "OMNIS_MESSAGE",
            sessionId = record.threadId,
            timestamp = record.timestamp,
            content = record.content
        )
        pstmt.setLong(1, record.id)
        pstmt.setString(2, idempotencyKey)
        pstmt.setString(3, record.role)
        pstmt.setString(4, record.content)
        pstmt.setString(5, record.cognitiveProcess)
        pstmt.setString(6, record.followUpQuestions)
        pstmt.setFloat(7, record.valSys)
        pstmt.setFloat(8, record.valEcon)
        pstmt.setFloat(9, record.valPsych)
        pstmt.setFloat(10, record.valEco)
        pstmt.setFloat(11, record.valLaw)
        pstmt.setFloat(12, record.valSec)
        pstmt.setFloat(13, record.valPhys)
        pstmt.setFloat(14, record.valSoc)
        pstmt.setFloat(15, record.compositeScore)
        pstmt.setString(16, record.domain)
        pstmt.setString(17, record.attachedImagePath)
        pstmt.setLong(18, record.timestamp)
        pstmt.setString(19, record.defenseTier)
        pstmt.setString(20, record.defenseNotes)
        pstmt.setFloat(21, record.qOmnisIndex)
        pstmt.setString(22, record.qualityTier)
        pstmt.setFloat(23, record.confidenceScore)
        pstmt.setString(24, record.reliabilityStatus)
        pstmt.setBoolean(25, record.isGlitchTriggered)
        pstmt.setString(26, record.topologicalDiagnostic ?: "")
        pstmt.setString(27, record.effectiveCommitmentHash)
        pstmt.setString(28, record.proofOfNecessity ?: "")
        pstmt.setString(29, record.suggestedClarifications)
        pstmt.setBoolean(30, true)
        pstmt.setString(31, record.threadId)
        pstmt.setString(32, record.threadTitle)
        pstmt.setString(33, record.userName)
    }

    suspend fun initDatabase() = withContext(com.example.api.OmnisGeminiClient.ioDispatcher) {
        val conn = getConnection() ?: return@withContext
        try {
            val stmt: Statement = conn.createStatement()
            val createTableSql = """
                CREATE TABLE IF NOT EXISTS omnis_messages (
                    id BIGINT PRIMARY KEY,
                    idempotency_key VARCHAR(128) UNIQUE,
                    role VARCHAR(50) NOT NULL,
                    content TEXT NOT NULL,
                    cognitive_process TEXT DEFAULT '',
                    follow_up_questions TEXT DEFAULT '',
                    val_sys DOUBLE PRECISION DEFAULT 0.5,
                    val_econ DOUBLE PRECISION DEFAULT 0.5,
                    val_psych DOUBLE PRECISION DEFAULT 0.5,
                    val_eco DOUBLE PRECISION DEFAULT 0.5,
                    val_law DOUBLE PRECISION DEFAULT 0.5,
                    val_sec DOUBLE PRECISION DEFAULT 0.5,
                    val_phys DOUBLE PRECISION DEFAULT 0.5,
                    val_soc DOUBLE PRECISION DEFAULT 0.5,
                    composite_score DOUBLE PRECISION DEFAULT 0.5,
                    domain VARCHAR(100) DEFAULT 'SYSTEMS_INTELLIGENCE',
                    attached_image_path VARCHAR(255),
                    timestamp BIGINT NOT NULL DEFAULT 0,
                    defense_tier VARCHAR(50) DEFAULT 'APPROVED',
                    defense_notes TEXT DEFAULT '',
                    q_omnis_index DOUBLE PRECISION DEFAULT 0.5,
                    quality_tier VARCHAR(32) DEFAULT 'VERIFIED',
                    confidence_score DOUBLE PRECISION DEFAULT 0.5,
                    reliability_status VARCHAR(64) DEFAULT 'HIGH',
                    is_glitch_triggered BOOLEAN DEFAULT FALSE,
                    topological_diagnostic TEXT DEFAULT '',
                    audit_commitment_hash VARCHAR(128),
                    proof_of_necessity TEXT DEFAULT '',
                    suggested_clarifications TEXT DEFAULT '',
                    is_synced_to_postgres BOOLEAN DEFAULT TRUE,
                    thread_id VARCHAR(100) DEFAULT 'thread_main',
                    thread_title VARCHAR(255) DEFAULT 'Hlavní vlákno',
                    user_name VARCHAR(100) DEFAULT 'operator',
                    synced_at TIMESTAMPTZ DEFAULT NOW()
                )
            """.trimIndent()
            stmt.execute(createTableSql)

            try {
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS idempotency_key VARCHAR(128)")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS q_omnis_index DOUBLE PRECISION DEFAULT 0.5")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS quality_tier VARCHAR(32) DEFAULT 'VERIFIED'")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS confidence_score DOUBLE PRECISION DEFAULT 0.5")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS reliability_status VARCHAR(64) DEFAULT 'HIGH'")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS is_glitch_triggered BOOLEAN DEFAULT FALSE")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS topological_diagnostic TEXT DEFAULT ''")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS audit_commitment_hash VARCHAR(128)")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS proof_of_necessity TEXT DEFAULT ''")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS suggested_clarifications TEXT DEFAULT ''")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS is_synced_to_postgres BOOLEAN DEFAULT TRUE")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS thread_id VARCHAR(100) DEFAULT 'thread_main'")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS thread_title VARCHAR(255) DEFAULT 'Hlavní vlákno'")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS user_name VARCHAR(100) DEFAULT 'operator'")
                stmt.execute("ALTER TABLE omnis_messages ADD COLUMN IF NOT EXISTS synced_at TIMESTAMPTZ DEFAULT NOW()")
                stmt.execute("CREATE INDEX IF NOT EXISTS idx_omnis_messages_thread_ts ON omnis_messages (thread_id, timestamp)")
            } catch (ignored: Exception) {
                // Table already has columns or engine is in strict mode
            }

            Log.i(TAG, "PostgreSQL 17 database tables initialized successfully.")
            stmt.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error initializing PostgreSQL 17 tables (Offline local Room storage is active): ${e.message}")
        } finally {
            try {
                conn.close()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    /**
     * Dávková synchronizace všech neodbavených zpráv z Room do PostgreSQL 17.
     */
    suspend fun syncPendingRecords(dao: OmnisDao): Result<Int> = withContext(com.example.api.OmnisGeminiClient.ioDispatcher) {
        if (DatabaseConfig.isTesting) {
            val unsynced = dao.getUnsyncedRecords(100)
            if (unsynced.isNotEmpty()) {
                dao.markRecordsAsSynced(unsynced.map { it.id })
            }
            _syncStatus.value = SyncStatus.Success(unsynced.size, System.currentTimeMillis())
            return@withContext Result.success(unsynced.size)
        }

        val unsynced = try {
            dao.getUnsyncedRecords(100)
        } catch (e: Exception) {
            Log.e(TAG, "Chyba při čtení neodbavených záznamů z Room DB", e)
            emptyList()
        }

        if (unsynced.isEmpty()) {
            _syncStatus.value = SyncStatus.Success(0, System.currentTimeMillis())
            return@withContext Result.success(0)
        }

        _syncStatus.value = SyncStatus.Syncing(unsynced.size)
        val conn = getConnection()
        if (conn == null) {
            val reason = "Přímé PostgreSQL JDBC spojení nedostupné; data bezpečně uložena v Room Outboxu."
            _syncStatus.value = SyncStatus.Offline(reason, unsynced.size)
            SyncLogManager.logSync(
                taskType = "PostgreSQL 17 Direct JDBC",
                success = false,
                syncedCount = 0,
                payloadSizeBytes = 0L,
                message = reason
            )
            return@withContext Result.failure(IllegalStateException(reason))
        }
        val batchStartMs = System.currentTimeMillis()
        val payloadBytes = unsynced.sumOf { rec ->
            (rec.content + rec.cognitiveProcess + rec.followUpQuestions + rec.defenseNotes)
                .toByteArray(Charsets.UTF_8).size.toLong()
        }

        try {
            val pstmt: PreparedStatement = conn.prepareStatement(UPSERT_OMNIS_MESSAGE_SQL)
            for (record in unsynced) {
                bindMessageStatement(pstmt, record)
                pstmt.addBatch()
            }

            pstmt.executeBatch()
            pstmt.close()

            val syncedIds = unsynced.map { it.id }
            dao.markRecordsAsSynced(syncedIds)

            val durationMs = System.currentTimeMillis() - batchStartMs
            _syncStatus.value = SyncStatus.Success(syncedIds.size, System.currentTimeMillis())
            Log.i(TAG, "Úspěšně dávkově synchronizováno ${syncedIds.size} záznamů do PostgreSQL 17.")
            SyncLogManager.logSync(
                taskType = "PostgreSQL 17 Direct JDBC",
                success = true,
                syncedCount = syncedIds.size,
                payloadSizeBytes = payloadBytes,
                durationMs = durationMs,
                message = "Dávkově synchronizováno ${syncedIds.size} záznamů přes JDBC."
            )
            Result.success(syncedIds.size)
        } catch (e: Exception) {
            val durationMs = System.currentTimeMillis() - batchStartMs
            val errorMsg = "Chyba dávkové synchronizace do PostgreSQL 17: ${e.message}"
            Log.w(TAG, errorMsg, e)
            _syncStatus.value = SyncStatus.Offline(errorMsg, unsynced.size)
            SyncLogManager.logSync(
                taskType = "PostgreSQL 17 Direct JDBC",
                success = false,
                syncedCount = 0,
                payloadSizeBytes = payloadBytes,
                durationMs = durationMs,
                message = errorMsg
            )
            Result.failure(e)
        } finally {
            try {
                conn.close()
            } catch (ignored: Exception) {}
        }
    }

    /**
     * Asynchronní zápis nového záznamu s automatickou Room aktualizací při úspěchu.
     */
    fun syncRecordAsync(record: OmnisRecord, dao: OmnisDao? = null) {
        syncScope.launch {
            var attempt = 0
            var success = false

            while (attempt < MAX_RETRY_ATTEMPTS && !success) {
                attempt++
                val conn = getConnection()
                if (conn == null) {
                    Log.w(TAG, "PostgreSQL 17 JDBC connection offline on attempt $attempt. Retrying with backoff...")
                    if (attempt < MAX_RETRY_ATTEMPTS) {
                        val backoffMs = (200L * (1L shl (attempt - 1))) + Random.nextLong(50, 150)
                        delay(backoffMs)
                    }
                    continue
                }

                try {
                    val pstmt: PreparedStatement = conn.prepareStatement(UPSERT_OMNIS_MESSAGE_SQL)
                    bindMessageStatement(pstmt, record)

                    pstmt.executeUpdate()
                    pstmt.close()
                    Log.i(TAG, "Successfully synced record #${record.id} to PostgreSQL 17 (attempt $attempt).")
                    success = true
                    
                    // Označit jako synchronizováno v lokální Room DB
                    dao?.markRecordsAsSynced(listOf(record.id))
                    _syncStatus.value = SyncStatus.Success(1, System.currentTimeMillis())
                } catch (e: java.sql.SQLException) {
                    Log.w(TAG, "SQLException during record sync to PostgreSQL 17 (attempt $attempt): ${e.message}")
                    if (attempt < MAX_RETRY_ATTEMPTS) {
                        val backoffMs = (250L * (1L shl (attempt - 1))) + Random.nextLong(50, 150)
                        delay(backoffMs)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to sync record #${record.id} to PostgreSQL 17 (attempt $attempt): ${e.message}")
                    if (attempt < MAX_RETRY_ATTEMPTS) {
                        val backoffMs = (250L * (1L shl (attempt - 1))) + Random.nextLong(50, 150)
                        delay(backoffMs)
                    }
                } finally {
                    try {
                        conn.close()
                    } catch (e: Exception) {
                        // ignore
                    }
                }
            }

            if (!success) {
                Log.w(TAG, "Record #${record.id} reached max retry attempts. Safely persisted in local Room database.")
            }
        }
    }
}
