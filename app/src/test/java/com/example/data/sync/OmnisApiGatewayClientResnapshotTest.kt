package com.example.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.OmnisDatabase
import com.example.data.OmnisSyncOutboxEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class OmnisApiGatewayClientResnapshotTest {

    @Test
    fun `HTTP 409 resets only read-only shape cursor and preserves pending omnis_sync_outbox`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, OmnisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val pendingItem = OmnisSyncOutboxEntity(
                idempotencyKey = "idem-409-preserve-1",
                entityType = "MESSAGE",
                entityId = 4091L,
                sessionId = "sess-409-1",
                sequenceNumber = 1L,
                payloadJson = """{"text":"neodeslana zprava"}""",
                createdAt = System.currentTimeMillis()
            )
            db.outboxDao().insertIgnore(pendingItem)

            val action = OmnisApiGatewayClient.evaluateElectricShapeResponse(
                httpCode = 409,
                rawBody = """[{"headers":{"control":"must-refetch"}}]""",
                handleHeader = "stale-handle-123",
                offsetHeader = "42_0"
            )
            assertTrue(action is OmnisApiGatewayClient.ShapeResponseAction.MustRefetch)

            val beforeCount = OmnisApiGatewayClient.shapeResnapshotCount
            OmnisApiGatewayClient.resetShapeCursorForResnapshot((action as OmnisApiGatewayClient.ShapeResponseAction.MustRefetch).reason)

            assertNull(OmnisApiGatewayClient.lastShapeHandle)
            assertEquals("-1", OmnisApiGatewayClient.lastShapeOffset)
            assertEquals(beforeCount + 1, OmnisApiGatewayClient.shapeResnapshotCount)

            val remaining = db.outboxDao().getPendingEntries(10)
            assertEquals(1, remaining.size)
            assertEquals("idem-409-preserve-1", remaining.first().idempotencyKey)
        } finally {
            db.close()
        }
    }

    @Test
    fun `control must-refetch inside HTTP 200 shape stream triggers MustRefetch action`() {
        val action = OmnisApiGatewayClient.evaluateElectricShapeResponse(
            httpCode = 200,
            rawBody = """[{"headers":{"control":"must-refetch"}}]""",
            handleHeader = "h-1",
            offsetHeader = "10_0"
        )
        assertTrue(action is OmnisApiGatewayClient.ShapeResponseAction.MustRefetch)
    }

    @Test
    fun `repeated HTTP 409 409 409 stops after bounded retries with backoff and no infinite loop`() = runBlocking {
        var calls = 0
        val recordedDelays = mutableListOf<Long>()
        val beforeResets = OmnisApiGatewayClient.shapeResnapshotCount

        val (action, _) = OmnisApiGatewayClient.executeShapePullLoop(
            fetcher = { _, _ ->
                calls++
                OmnisApiGatewayClient.ShapeRawResponse(
                    httpCode = 409,
                    rawBody = """[{"headers":{"control":"must-refetch"}}]""",
                    handleHeader = "stale-$calls",
                    offsetHeader = "99_0"
                )
            },
            delayFn = { ms -> recordedDelays.add(ms) }
        )

        assertTrue(action is OmnisApiGatewayClient.ShapeResponseAction.MustRefetch)
        assertEquals(OmnisApiGatewayClient.MAX_SHAPE_RESNAPSHOT_RETRIES + 1, calls)
        assertEquals(listOf(250L, 500L), recordedDelays)
        assertEquals("-1", OmnisApiGatewayClient.lastShapeOffset)
        assertNull(OmnisApiGatewayClient.lastShapeHandle)
        assertEquals(beforeResets + calls, OmnisApiGatewayClient.shapeResnapshotCount)
    }
}
