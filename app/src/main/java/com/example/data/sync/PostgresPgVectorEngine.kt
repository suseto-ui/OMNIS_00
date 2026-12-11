package com.example.data.sync

import com.example.engine.VectorRagEngine
import kotlin.math.sqrt

data class PgVectorEntity(
    val id: String,
    val entityName: String,
    val vector64: FloatArray,
    val impactMatrixJson: String = "{}",
    val phaseState: String = "PHASE_I_COLLECTION",
    val timestamp: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as PgVectorEntity
        return id == other.id
    }

    override fun hashCode(): Int {
        return id.hashCode()
    }
}

data class PgVectorSearchResult(
    val entity: PgVectorEntity,
    val cosineSimilarity: Float,
    val hnswDistance: Float
)

object PostgresPgVectorEngine {

    const val DDL_CREATE_EXTENSION = "CREATE EXTENSION IF NOT EXISTS vector;"

    const val DDL_CREATE_TABLE = """
        CREATE TABLE IF NOT EXISTS public.rag_memory_64d (
            id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
            user_id VARCHAR(128) NOT NULL DEFAULT 'operator',
            thread_id VARCHAR(128) NOT NULL DEFAULT 'thread_main',
            domain VARCHAR(64) NOT NULL DEFAULT 'SYSTEMS_INTELLIGENCE',
            content TEXT NOT NULL,
            embedding vector(64) NOT NULL,
            importance_score DOUBLE PRECISION NOT NULL DEFAULT 1.0,
            metadata_json JSONB NOT NULL DEFAULT '{}'::jsonb,
            idempotency_key VARCHAR(128) UNIQUE,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
        );
    """

    const val DDL_CREATE_HNSW_INDEX = """
        CREATE INDEX IF NOT EXISTS ix_rag_memory_64d_hnsw_cosine
        ON public.rag_memory_64d
        USING hnsw (embedding vector_cosine_ops)
        WITH (m = 16, ef_construction = 64);
    """

    private val SAFE_ID_REGEX = Regex("^[A-Za-z0-9_.\\-:]{1,64}$")
    private val SAFE_PHASE_REGEX = Regex("^[A-Za-z0-9_\\-]{1,32}$")

    private fun formatSafeVectorLiteral(vector: FloatArray): String {
        require(vector.isNotEmpty()) { "Vector must not be empty" }
        return "[" + vector.joinToString(",") { v ->
            require(v.isFinite()) { "Vector component must be finite" }
            String.format(java.util.Locale.US, "%.5f", v)
        } + "]"
    }

    private fun escapeSqlStringLiteral(value: String): String {
        return value
            .replace("\u0000", "")
            .replace("'", "''")
    }

    private fun escapeJsonString(value: String): String {
        return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
    }

    /**
     * Generuje SQL INSERT dotaz s formátovaným pgvector(64) polem do kanonické tabulky public.rag_memory_64d.
     */
    fun generatePgVectorInsertQuery(entity: PgVectorEntity): String {
        require(SAFE_ID_REGEX.matches(entity.id)) { "Invalid PgVectorEntity id format" }
        require(SAFE_PHASE_REGEX.matches(entity.phaseState)) { "Invalid PgVectorEntity phaseState format" }
        val vectorStr = formatSafeVectorLiteral(entity.vector64)
        val escapedContent = escapeSqlStringLiteral(entity.entityName)
        val escapedId = escapeSqlStringLiteral(entity.id)
        val trimmedMatrix = entity.impactMatrixJson.trim().ifEmpty { "{}" }
        val matrixJsonValue = if (trimmedMatrix.startsWith("{") && trimmedMatrix.endsWith("}")) {
            trimmedMatrix
        } else {
            "\"${escapeJsonString(trimmedMatrix)}\""
        }
        val metadataJson = escapeSqlStringLiteral(
            "{\"entity_name\":\"${escapeJsonString(entity.entityName)}\",\"phase_state\":\"${escapeJsonString(entity.phaseState)}\",\"legacy_id\":\"${escapeJsonString(entity.id)}\",\"impact_matrix\":$matrixJsonValue}"
        )
        return "INSERT INTO public.rag_memory_64d (user_id, thread_id, domain, content, embedding, importance_score, metadata_json, idempotency_key) VALUES ('operator', 'thread_main', '${entity.phaseState}', '$escapedContent', '$vectorStr'::vector(64), 1.0, '$metadataJson'::jsonb, '$escapedId') ON CONFLICT (idempotency_key) DO UPDATE SET embedding = EXCLUDED.embedding, metadata_json = EXCLUDED.metadata_json, updated_at = NOW();"
    }

    /**
     * Generuje pgvector HNSW kosinový vyhledávací SQL dotaz nad public.rag_memory_64d.
     */
    fun generateHnswSearchQuery(queryVector: FloatArray, topK: Int = 3): String {
        val safeTopK = topK.coerceIn(1, 500)
        val vectorStr = formatSafeVectorLiteral(queryVector)
        return "SELECT id::text, content, domain, metadata_json::text, (1 - (embedding <=> '$vectorStr'::vector(64))) AS cosine_similarity FROM public.rag_memory_64d ORDER BY embedding <=> '$vectorStr'::vector(64) LIMIT $safeTopK;"
    }

    /**
     * Provede HNSW kosinové vyhledávání v lokální pgvector paměťové struktuře.
     */
    fun searchInMemoryPgVector(
        queryVector: FloatArray,
        entities: List<PgVectorEntity>,
        topK: Int = 3
    ): List<PgVectorSearchResult> {
        return entities.map { entity ->
            val sim = VectorRagEngine.calculateCosineSimilarity(queryVector, entity.vector64)
            val hnswDist = (1.0f - sim).coerceIn(0.0f, 2.0f)
            PgVectorSearchResult(
                entity = entity,
                cosineSimilarity = sim,
                hnswDistance = hnswDist
            )
        }
        .sortedByDescending { it.cosineSimilarity }
        .take(topK)
    }
}
