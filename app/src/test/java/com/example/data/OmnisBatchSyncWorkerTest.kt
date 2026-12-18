package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.gateway.CircuitState
import com.example.gateway.OmnisCircuitBreaker
import com.omnis.apex.data.sync.OmnisSyncRepository
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OmnisBatchSyncWorkerTest {

    private lateinit var context: Context
    private lateinit var db: OmnisDatabase
    private lateinit var dao: OmnisDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().build()
        )
        db = Room.inMemoryDatabaseBuilder(context, OmnisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.omnisDao()
        OmnisBatchSyncWorker.daoOverride = dao
        OmnisBatchSyncWorker.outboxDaoOverride = db.outboxDao()
        OmnisBatchSyncWorker.outboxSyncRepositoryOverride = null
        OmnisBatchSyncWorker.batchUploaderOverride = null
        OmnisCircuitBreaker.reset()
        SyncLogManager.resetForTesting()
    }

    @After
    fun tearDown() {
        OmnisBatchSyncWorker.daoOverride = null
        OmnisBatchSyncWorker.outboxDaoOverride = null
        OmnisBatchSyncWorker.outboxSyncRepositoryOverride = null
        OmnisBatchSyncWorker.batchUploaderOverride = null
        OmnisCircuitBreaker.reset()
        SyncLogManager.resetForTesting()
        db.close()
    }

    @Test
    fun schedulerTriggersAt250UnsyncedAndNetworkConstraintIsArmed() = runBlocking {
        // 1. Pod prahem (50 záznamů): okamžitý práh 250 ještě není splněn, ale recovery sync je připraven
        val smallBatch = (1..50).map { idx ->
            OmnisRecord(
                role = "user",
                content = "Test record $idx",
                isSyncedToPostgres = false
            )
        }
        dao.insertRecords(smallBatch)
        val belowThresholdTriggered = OmnisBatchSyncScheduler.evaluateThresholdAndSchedule(context, dao)
        assertFalse(belowThresholdTriggered)

        // 2. Dosažení prahu >= 250 záznamů (+200 = celkem 250)
        val remainingBatch = (51..250).map { idx ->
            OmnisRecord(
                role = "assistant",
                content = "Test response $idx",
                isSyncedToPostgres = false
            )
        }
        dao.insertRecords(remainingBatch)
        assertEquals(250, dao.getUnsyncedCount())

        val thresholdTriggered = OmnisBatchSyncScheduler.evaluateThresholdAndSchedule(context, dao)
        assertTrue("Při 250 záznamech se musí spustit WorkManager threshold sync", thresholdTriggered)

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(OmnisBatchSyncScheduler.IMMEDIATE_WORK_NAME)
            .get()
        assertFalse(workInfos.isEmpty())
        assertTrue(
            workInfos.any {
                it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.SUCCEEDED
            }
        )
    }

    @Test
    fun batchSyncWorkerUploads250RecordsAndMarksThemSynced() = runBlocking {
        val batch = (1..250).map { idx ->
            OmnisRecord(
                role = "user",
                content = "NIS2 batch record #$idx",
                domain = "ECONOMICS",
                isSyncedToPostgres = false
            )
        }
        dao.insertRecords(batch)
        assertEquals(250, dao.getUnsyncedCount())

        var uploadedBatches = 0
        var uploadedTotal = 0
        OmnisBatchSyncWorker.batchUploaderOverride = { records ->
            uploadedBatches++
            uploadedTotal += records.size
            OmnisBatchSyncWorker.ResultPair(true, records.size, "Synced ${records.size}")
        }

        val worker = TestListenableWorkerBuilder<OmnisBatchSyncWorker>(context).build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        val successResult = result as ListenableWorker.Result.Success
        val outputPayloadBytes = successResult.outputData.getLong(OmnisBatchSyncWorker.KEY_PAYLOAD_BYTES, 0L)
        val outputSyncTime = successResult.outputData.getLong(OmnisBatchSyncWorker.KEY_LAST_SYNC_TIME, 0L)
        assertTrue(outputPayloadBytes > 0L)
        assertTrue(outputSyncTime > 0L)
        assertEquals(250, successResult.outputData.getInt(OmnisBatchSyncWorker.KEY_SYNCED_COUNT, 0))
        assertEquals(1, uploadedBatches)
        assertEquals(250, uploadedTotal)
        assertEquals(0, dao.getUnsyncedCount())

        val logs = SyncLogManager.logs.value
        assertEquals(1, logs.size)
        assertTrue(logs.first().success)
        assertEquals(250, logs.first().syncedCount)
        assertEquals(outputPayloadBytes, logs.first().payloadSizeBytes)
        assertEquals("Synced 250", logs.first().message)
    }

    @Test
    fun batchSyncWorkerLogsFailureAndReturnsRetryWhenUploaderFails() = runBlocking {
        val failingBatch = listOf(
            OmnisRecord(
                role = "user",
                content = "Záznam pro test selhání sítě žluťoučký kůň",
                domain = "SECURITY",
                isSyncedToPostgres = false
            )
        )
        dao.insertRecords(failingBatch)

        OmnisBatchSyncWorker.batchUploaderOverride = {
            OmnisBatchSyncWorker.ResultPair(false, 0, "HTTP 503 ElectricSQL nedostupný")
        }

        val worker = TestListenableWorkerBuilder<OmnisBatchSyncWorker>(context).build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Retry)
        assertEquals(1, dao.getUnsyncedCount())

        val logs = SyncLogManager.logs.value
        assertEquals(1, logs.size)
        assertFalse(logs.first().success)
        assertEquals(0, logs.first().syncedCount)
        assertEquals("HTTP 503 ElectricSQL nedostupný", logs.first().message)
        assertTrue(logs.first().payloadSizeBytes > 0L)
    }

    @Test
    fun repositoryInsert_writesTransactionalOutboxEntryAtomically() = runBlocking {
        val outboxDao = db.outboxDao()
        val repo = OmnisRepository(dao, outboxDao, db)
        val insertedId = repo.insert(
            OmnisRecord(
                role = "user",
                content = "Transactional outbox durability test",
                threadId = "thread_outbox",
                isSyncedToPostgres = false
            )
        )
        assertTrue(insertedId > 0L)
        assertEquals(1, outboxDao.getPendingCount())

        val pending = outboxDao.getPendingEntries()
        assertEquals("PENDING", pending.first().syncStatus)
        assertEquals("thread_outbox", pending.first().sessionId)

        outboxDao.markSynced(listOf(pending.first().id))
        assertEquals(0, outboxDao.getPendingCount())
    }

    @Test
    fun repositoryInsertBatched_assignsEntityIdsAndPrunesOnlyOldSyncedRecords() = runBlocking {
        val outboxDao = db.outboxDao()
        val repo = OmnisRepository(dao, outboxDao, db)
        val now = System.currentTimeMillis()
        val oldTimestamp = now - java.util.concurrent.TimeUnit.DAYS.toMillis(20)

        repo.insertRecordsBatched(
            listOf(
                OmnisRecord(
                    role = "user",
                    content = "Unsynced batch item",
                    threadId = "thread_batch",
                    timestamp = oldTimestamp,
                    isSyncedToPostgres = false
                ),
                OmnisRecord(
                    role = "assistant",
                    content = "Old synced batch item",
                    threadId = "thread_batch",
                    timestamp = oldTimestamp,
                    isSyncedToPostgres = true
                ),
                OmnisRecord(
                    role = "assistant",
                    content = "Recent synced batch item",
                    threadId = "thread_batch",
                    timestamp = now,
                    isSyncedToPostgres = true
                )
            )
        )

        val pending = outboxDao.getPendingEntries()
        assertEquals(1, pending.size)
        assertTrue("Outbox entityId musí mít skutečné ID z Room DB", pending.first().entityId > 0L)

        val pruned = repo.pruneOldSyncedRecords(daysOld = 14)
        assertEquals(1, pruned)
        assertEquals(2, dao.getRecordCount())
    }

    @Test
    fun syncLogManager_persistsLogsAndLastSyncTimeIntoPreferences() {
        SyncLogManager.init(context)
        SyncLogManager.logSync(
            taskType = "ElectricSQL Shape Check",
            success = true,
            syncedCount = 12,
            payloadSizeBytes = 2048L,
            durationMs = 37L,
            message = "Synchronizace dokončena"
        )

        val sp = context.getSharedPreferences("omnis_sync_logs_prefs", Context.MODE_PRIVATE)
        val savedJson = sp.getString("sync_logs_json", null)
        val savedTime = sp.getLong("last_successful_sync_time", 0L)
        assertTrue(!savedJson.isNullOrBlank())
        assertTrue(savedJson!!.contains("ElectricSQL Shape Check"))
        assertTrue(savedTime > 0L)
    }

    @Test
    fun outboxSync_http429RetryAfter_returnsRetryWithoutBurningRetriesOrOpeningChatBreaker() = runBlocking {
        val outboxDao = db.outboxDao()
        outboxDao.insertIgnore(
            OmnisSyncOutboxEntity(
                idempotencyKey = "key_429_1",
                entityType = "OMNIS_MESSAGE",
                entityId = 101L,
                sessionId = "thread_429",
                sequenceNumber = 1,
                payloadJson = "{\"content\":\"test 429\"}"
            )
        )

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .header("Retry-After", "42")
                    .body("{\"detail\":\"Quota cooldown\"}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        OmnisBatchSyncWorker.outboxSyncRepositoryOverride = OmnisSyncRepository(
            context = context,
            customOkHttpClient = client,
            backendUrlProvider = { "https://omnis.test" },
            tokenProvider = { "test-jwt-token" }
        )

        val worker = TestListenableWorkerBuilder<OmnisBatchSyncWorker>(context).build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Retry)
        val remaining = outboxDao.getPendingEntries()
        assertEquals(1, remaining.size)
        assertEquals("PENDING", remaining.first().syncStatus)
        assertEquals(0, remaining.first().retryCount)
        assertEquals(CircuitState.CLOSED, OmnisCircuitBreaker.telemetry.value.state)
        assertTrue(SyncLogManager.logs.value.any { it.message.contains("429") && it.message.contains("42s") })
    }

    @Test
    fun outboxSync_http503_returnsRetryAndPreservesPendingQueue() = runBlocking {
        val outboxDao = db.outboxDao()
        outboxDao.insertIgnore(
            OmnisSyncOutboxEntity(
                idempotencyKey = "key_503_1",
                entityType = "OMNIS_MESSAGE",
                entityId = 102L,
                sessionId = "thread_503",
                sequenceNumber = 1,
                payloadJson = "{\"content\":\"test 503\"}"
            )
        )

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("{\"detail\":\"Postgres starting\"}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        OmnisBatchSyncWorker.outboxSyncRepositoryOverride = OmnisSyncRepository(
            context = context,
            customOkHttpClient = client,
            backendUrlProvider = { "https://omnis.test" },
            tokenProvider = { "test-jwt-token" }
        )

        val worker = TestListenableWorkerBuilder<OmnisBatchSyncWorker>(context).build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Retry)
        val remaining = outboxDao.getPendingEntries()
        assertEquals(1, remaining.size)
        assertEquals("PENDING", remaining.first().syncStatus)
        assertEquals(0, remaining.first().retryCount)
    }

    @Test
    fun outboxSync_partialChunkFailure_commitsFirst50AndHandlesRemainderWithoutDataLoss() = runBlocking {
        val outboxDao = db.outboxDao()
        val entries = (1..60).map { idx ->
            OmnisSyncOutboxEntity(
                idempotencyKey = "key_partial_429_$idx",
                entityType = "OMNIS_MESSAGE",
                entityId = idx.toLong(),
                sessionId = "thread_partial",
                sequenceNumber = idx.toLong(),
                payloadJson = "{\"idx\":$idx}",
                createdAt = idx.toLong()
            )
        }
        outboxDao.insertAllIgnore(entries)

        val callCount = AtomicInteger(0)
        val partial429Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val attempt = callCount.incrementAndGet()
                val code = if (attempt == 1) 200 else 429
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Too Many Requests")
                    .apply { if (code == 429) header("Retry-After", "20") }
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        OmnisBatchSyncWorker.outboxSyncRepositoryOverride = OmnisSyncRepository(
            context = context,
            customOkHttpClient = partial429Client,
            backendUrlProvider = { "https://omnis.test" },
            tokenProvider = { "test-jwt-token" }
        )

        val worker1 = TestListenableWorkerBuilder<OmnisBatchSyncWorker>(context).build()
        val result1 = worker1.doWork()
        assertTrue(result1 is ListenableWorker.Result.Retry)
        val after429Pending = outboxDao.getPendingEntries(limit = 100)
        assertEquals("Prvních 50 muselo být označeno SYNCED, zbývajících 10 zůstává PENDING", 10, after429Pending.size)
        assertTrue(after429Pending.all { it.syncStatus == "PENDING" && it.retryCount == 0 })

        // Druhý scénář: zbylých 10 položek narazí na permanentní HTTP 400 (markFailed zvýší retryCount na 1)
        val permanent400Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("{\"detail\":\"Invalid schema\"}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        // Přidáme 50 nových pro ověření KEY_PARTIAL = true při úspěchu 50 + selhání 10
        val extra50 = (61..110).map { idx ->
            OmnisSyncOutboxEntity(
                idempotencyKey = "key_partial_400_$idx",
                entityType = "OMNIS_MESSAGE",
                entityId = idx.toLong(),
                sessionId = "thread_partial",
                sequenceNumber = idx.toLong(),
                payloadJson = "{\"idx\":$idx}",
                createdAt = idx.toLong()
            )
        }
        outboxDao.insertAllIgnore(extra50)
        val secondPassCount = AtomicInteger(0)
        val mixed200Then400Client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val attempt = secondPassCount.incrementAndGet()
                val code = if (attempt == 1) 200 else 400
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Bad Request")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        // Ensure permanent400Client stays referenced cleanly or use mixed200Then400Client
        permanent400Client.connectionPool.evictAll()

        OmnisBatchSyncWorker.outboxSyncRepositoryOverride = OmnisSyncRepository(
            context = context,
            customOkHttpClient = mixed200Then400Client,
            backendUrlProvider = { "https://omnis.test" },
            tokenProvider = { "test-jwt-token" }
        )

        val worker2 = TestListenableWorkerBuilder<OmnisBatchSyncWorker>(context).build()
        val result2 = worker2.doWork()
        assertTrue(result2 is ListenableWorker.Result.Success)
        val success2 = result2 as ListenableWorker.Result.Success
        assertEquals(50, success2.outputData.getInt(OmnisBatchSyncWorker.KEY_SYNCED_COUNT, 0))
        assertTrue(success2.outputData.getBoolean(OmnisBatchSyncWorker.KEY_PARTIAL, false))

        val finalPending = outboxDao.getPendingEntries(limit = 100)
        assertEquals(10, finalPending.size)
        assertTrue(finalPending.all { it.syncStatus == "FAILED" && it.retryCount == 1 })
    }
}


