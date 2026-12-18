package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.api.ExecutionPlanStep
import com.example.api.HybridOmnisResponse
import com.example.api.OmnisApiService
import com.example.api.OmnisGeminiClient
import com.example.api.ToolCallSpec
import com.example.data.OmnisDao
import com.example.data.OmnisRecord
import com.example.data.OmnisRepository
import com.example.data.MemoryFragment
import com.example.data.OmnisArtifact
import com.example.data.OmnisGoal
import com.example.data.OmnisTelemetry
import com.example.data.ThreadSummary
import com.example.ui.OmnisViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

class FakeOmnisDao : OmnisDao {
    private val recordsFlow = MutableStateFlow<List<OmnisRecord>>(emptyList())
    private val fragmentsFlow = MutableStateFlow<List<MemoryFragment>>(emptyList())
    private val goalsFlow = MutableStateFlow<List<OmnisGoal>>(emptyList())

    override fun getMessagesForThread(threadId: String): Flow<List<OmnisRecord>> =
        recordsFlow.map { list -> list.filter { it.threadId == threadId } }

    override fun getAllRecords(): Flow<List<OmnisRecord>> = recordsFlow

    override fun getAllThreads(): Flow<List<String>> =
        recordsFlow.map { list -> list.map { it.threadId }.distinct() }

    override fun getAllFragments(): Flow<List<MemoryFragment>> = fragmentsFlow

    override suspend fun insert(record: OmnisRecord): Long {
        recordsFlow.value = recordsFlow.value + record
        return recordsFlow.value.size.toLong()
    }

    override suspend fun insertRecord(record: OmnisRecord): Long = insert(record)

    override suspend fun insertRecords(records: List<OmnisRecord>) {
        recordsFlow.value = recordsFlow.value + records
    }

    override suspend fun insertRecordsReturningIds(records: List<OmnisRecord>): List<Long> {
        val baseId = recordsFlow.value.size.toLong()
        val withIds = records.mapIndexed { idx, rec ->
            if (rec.id > 0L) rec else rec.copy(id = baseId + idx + 1L)
        }
        recordsFlow.value = recordsFlow.value + withIds
        return withIds.map { it.id }
    }

    override suspend fun deleteThread(threadId: String) {
        recordsFlow.value = recordsFlow.value.filter { it.threadId != threadId }
    }

    override suspend fun insertFragment(fragment: MemoryFragment): Long {
        fragmentsFlow.value = listOf(fragment) + fragmentsFlow.value
        return fragmentsFlow.value.size.toLong()
    }

    override suspend fun deleteFragment(id: Long) {
        fragmentsFlow.value = fragmentsFlow.value.filter { it.id != id }
    }

    override suspend fun getRecordCount(): Int = recordsFlow.value.size

    override suspend fun getThreadMessageCount(threadId: String): Int =
        recordsFlow.value.count { it.threadId == threadId }

    override suspend fun getBenchmarkRecordCount(): Int =
        recordsFlow.value.count { it.threadId == "thread_benchmark" || it.content.startsWith("[BENCHMARK]") || it.threadId.startsWith("benchmark_") }

    override suspend fun deleteBenchmarkRecords(): Int {
        val initial = recordsFlow.value.size
        recordsFlow.value = recordsFlow.value.filter { it.threadId != "thread_benchmark" && !it.content.startsWith("[BENCHMARK]") && !it.threadId.startsWith("benchmark_") }
        return initial - recordsFlow.value.size
    }

    override suspend fun getRecentRecordsSync(limit: Int): List<OmnisRecord> =
        recordsFlow.value.reversed().take(limit)

    override suspend fun getPagedRecordsByThread(threadId: String, limit: Int, offset: Int): List<OmnisRecord> =
        recordsFlow.value.filter { it.threadId == threadId }.drop(offset).take(limit)

    override suspend fun getUnsyncedRecords(limit: Int): List<OmnisRecord> =
        recordsFlow.value.filter { !it.isSyncedToPostgres }.take(limit)

    override suspend fun getUnsyncedCount(): Int =
        recordsFlow.value.count { !it.isSyncedToPostgres }

    override suspend fun markRecordsAsSynced(ids: List<Long>) {
        val idSet = ids.toSet()
        recordsFlow.value = recordsFlow.value.map {
            if (idSet.contains(it.id)) it.copy(isSyncedToPostgres = true) else it
        }
    }

    override suspend fun markAllAsSynced() {
        recordsFlow.value = recordsFlow.value.map { it.copy(isSyncedToPostgres = true) }
    }

    override suspend fun pruneOldSyncedRecords(cutoffTimestamp: Long): Int {
        val before = recordsFlow.value.size
        recordsFlow.value = recordsFlow.value.filterNot { it.isSyncedToPostgres && it.timestamp < cutoffTimestamp }
        return before - recordsFlow.value.size
    }

    override suspend fun insertGoal(goal: OmnisGoal): Long {
        goalsFlow.value = listOf(goal) + goalsFlow.value
        return goalsFlow.value.size.toLong()
    }

    override suspend fun findSimilarRecords(keyword: String, limit: Int): List<OmnisRecord> =
        recordsFlow.value.filter { it.content.contains(keyword, ignoreCase = true) }.take(limit)

    override suspend fun deleteAllRecords() {
        recordsFlow.value = emptyList()
    }

    override suspend fun updateThreadTitle(threadId: String, newTitle: String) {
        recordsFlow.value = recordsFlow.value.map {
            if (it.threadId == threadId) it.copy(threadTitle = newTitle) else it
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OmnisQueryOutputVerificationTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var application: Application
    private lateinit var fakeDao: FakeOmnisDao
    private lateinit var repository: OmnisRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        OmnisGeminiClient.ioDispatcher = testDispatcher
        application = ApplicationProvider.getApplicationContext()
        fakeDao = FakeOmnisDao()
        repository = OmnisRepository(fakeDao)
    }

    @After
    fun tearDown() {
        com.example.auth.OmnisAuthService.cleanup()
        Dispatchers.resetMain()
        OmnisGeminiClient.ioDispatcher = Dispatchers.IO
        OmnisGeminiClient.customApiService = null
    }

    @Test
    fun `verify successful query submission produces structured 8D output and updates state`() = runTest(testDispatcher) {
        // Arrange mock API returning a deterministic HybridOmnisResponse
        val fakeResponse = HybridOmnisResponse(
            intent = "systems_architecture",
            confidenceScore = 0.94f,
            executionPlan = listOf(
                ExecutionPlanStep(
                    stepNumber = 1,
                    actionDescription = "Provést sémantickou dekonstrukci dotazu a mapování entit",
                    toolCall = ToolCallSpec(
                        toolId = "semantic_analyzer",
                        parameters = mapOf("depth" to "exhaustive")
                    )
                ),
                ExecutionPlanStep(
                    stepNumber = 2,
                    actionDescription = "Vypočítat 8D tenzory a izolovat pákový bod systému",
                    toolCall = ToolCallSpec(
                        toolId = "impact_matrix_engine",
                        parameters = mapOf("dimensions" to 8)
                    )
                )
            ),
            immediateResponse = "Strukturovaný návrh distribuované architektury byl úspěšně vygenerován.",
            requiredOutputFormat = "markdown"
        )

        OmnisGeminiClient.customApiService = object : OmnisApiService {
            override suspend fun processHybridIntent(userInput: String): HybridOmnisResponse {
                return fakeResponse
            }
        }

        val viewModel = OmnisViewModel(application, repository)
        viewModel.setUserExperienceMode(com.example.ui.UserExperienceMode.EXPERT)
        advanceUntilIdle()

        // Act: Enter query and submit
        val testQuery = "Jak optimalizovat distribuovaný výpočetní uzel pro nulovou chybovost?"
        viewModel.onQueryChange(testQuery)
        assertEquals(testQuery, viewModel.inputQuery.value)

        viewModel.sendQuery()
        // Input query should immediately be cleared
        assertEquals("", viewModel.inputQuery.value)

        if (viewModel.pendingGatewayReview.value != null) {
            viewModel.bypassGatewayReview()
        }

        advanceUntilIdle()

        // Assert: Verify state and output functionality
        assertFalse(viewModel.isLoading.value)
        assertEquals(0.94f, viewModel.simSec.value, 0.02f)
        assertEquals(0.90f, viewModel.simSys.value, 0.02f)

        val records = viewModel.records.first { it.size >= 2 }
        val userRecord = records.find { it.role == "user" }
        val asstRecord = records.find { it.role == "assistant" && it.content.contains("Strukturovaný návrh") }

        assertNotNull("User record must be persisted", userRecord)
        assertEquals(testQuery, userRecord?.content)

        assertNotNull("Assistant record must be persisted", asstRecord)
        assertTrue("Output answer must match synthesized content", asstRecord!!.content.contains("Strukturovaný návrh"))
        assertTrue("Cognitive thoughts must detail intent and plan", asstRecord.cognitiveProcess.contains("systems_architecture"))
        assertTrue("Follow-up questions must be populated", asstRecord.followUpQuestions.isNotBlank())
        assertEquals(0.94f, asstRecord.compositeScore, 0.01f)
        assertEquals(0.9f, asstRecord.valSys, 0.01f)
        assertEquals(0.8f, asstRecord.valEcon, 0.01f)
        assertEquals(1.0f, asstRecord.valLaw, 0.01f)
    }

    @Test
    fun `verify zero-simulation policy when gateway is unreachable`() = runTest(testDispatcher) {
        // Arrange: API throws network failure exception
        OmnisGeminiClient.customApiService = object : OmnisApiService {
            override suspend fun processHybridIntent(userInput: String): HybridOmnisResponse {
                throw IOException("Unable to resolve host: gateway.omnis.cloud")
            }
        }

        val viewModel = OmnisViewModel(application, repository)
        advanceUntilIdle()

        // Act: Submit query
        viewModel.sendQuery("Test výpadku konektivity")
        if (viewModel.pendingGatewayReview.value != null) {
            viewModel.bypassGatewayReview()
        }
        advanceUntilIdle()

        // Assert: Zero-simulation policy & clean chat history (no polluted assistant fallback record)
        assertFalse(viewModel.isLoading.value)
        assertEquals(0.0f, viewModel.simSys.value, 0.001f)
        assertEquals(0.0f, viewModel.simEcon.value, 0.001f)
        assertEquals(0.0f, viewModel.simLaw.value, 0.001f)
        assertEquals(0.0f, viewModel.simSec.value, 0.001f)

        val failureState = viewModel.chatFailureState.value
        assertNotNull("Calm failure banner state must be exposed for retry", failureState)
        assertFalse("Transient network failure should offer retry rather than reauth", failureState!!.requiresReauth)
        assertTrue("Failed query must be preserved for retry", failureState.failedQuery.isNotBlank())
        assertFalse(
            "User-facing failure message must stay calm without raw exception names",
            failureState.userMessage.contains("Kritické selhání") || failureState.userMessage.contains("IOException")
        )

        val records = fakeDao.getAllRecords().first { it.isNotEmpty() }
        assertEquals("Only user message should be persisted on transient outage", 1, records.size)
        assertEquals("user", records.first().role)
    }

    @Test
    fun `verify default runtime enters calm failure banner without fake local synthesis when offline`() = runTest(testDispatcher) {
        // Ensure customApiService is null (default production Zero-Secret online-only runtime)
        OmnisGeminiClient.customApiService = null

        val viewModel = OmnisViewModel(application, repository)
        advanceUntilIdle()

        // Act: User submits query while offline / unauthenticated
        val query = "znovu"
        viewModel.onQueryChange(query)
        viewModel.sendQuery()
        if (viewModel.pendingGatewayReview.value != null) {
            viewModel.bypassGatewayReview()
        }
        advanceUntilIdle()

        // Assert: No fake local synthesis and no [POHOTOVOSTNÍ REŽIM] spam in Room chat history
        assertFalse(viewModel.isLoading.value)
        assertEquals(0.0f, viewModel.simSys.value, 0.001f)
        assertEquals(0.0f, viewModel.simSec.value, 0.001f)

        val failure = viewModel.chatFailureState.value
        assertNotNull("Calm failure state must be set when offline/unauthenticated", failure)
        assertFalse(failure!!.userMessage.contains("[POHOTOVOSTNÍ REŽIM]"))

        val records = fakeDao.getAllRecords().first { it.isNotEmpty() }
        val asstRecord = records.find { it.role == "assistant" }
        assertTrue("Standby spam must NOT be persisted as an assistant bubble", asstRecord == null)
    }
}

