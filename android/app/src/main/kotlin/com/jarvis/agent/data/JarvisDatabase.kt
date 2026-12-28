package com.jarvis.agent.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.jarvis.agent.core.ActionReceipt
import com.jarvis.agent.core.CancellationState
import com.jarvis.agent.core.ExecutionStrategy

data class MemoryRecord(
    val id: String,
    val scope: String,
    val key: String,
    val value: String,
    val tags: String,
    val ownerApproved: Boolean,
    val updatedAtMs: Long
)

/**
 * Transactional local SQLite database with FTS5 full-text search, backwards-compatible
 * schema migrations, workflow checkpoints, idempotency ledger, and redacted audit log.
 */
class JarvisDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS memory_entries (
                id TEXT PRIMARY KEY,
                scope TEXT NOT NULL,
                key TEXT NOT NULL,
                value TEXT NOT NULL,
                tags TEXT NOT NULL DEFAULT '',
                owner_approved INTEGER NOT NULL DEFAULT 1,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        runCatching {
            db.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts USING fts5(id UNINDEXED, key, value, tags)"
            )
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS idempotency_ledger (
                idempotency_key TEXT PRIMARY KEY,
                tool_id TEXT NOT NULL,
                action_id TEXT NOT NULL,
                committed_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS audit_log (
                action_id TEXT PRIMARY KEY,
                tool_id TEXT NOT NULL,
                input_command TEXT NOT NULL,
                strategy_used TEXT,
                engine_source TEXT NOT NULL,
                status TEXT NOT NULL,
                committed INTEGER NOT NULL,
                verified INTEGER NOT NULL,
                cancellation_state TEXT NOT NULL,
                message TEXT NOT NULL,
                route_us INTEGER NOT NULL,
                policy_us INTEGER NOT NULL,
                exec_ms INTEGER NOT NULL,
                total_ms INTEGER NOT NULL,
                idempotency_key TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS workflow_checkpoints (
                run_id TEXT PRIMARY KEY,
                workflow_id TEXT NOT NULL,
                workflow_version INTEGER NOT NULL,
                completed_steps_json TEXT NOT NULL,
                last_verified_step TEXT,
                checkpoint_hash TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS workflows (
                workflow_id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                version INTEGER NOT NULL,
                approved INTEGER NOT NULL,
                definition_json TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS policy_prefs (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS web_cache (
                query_key TEXT PRIMARY KEY,
                response_json TEXT NOT NULL,
                cached_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Explicit backwards-compatible migrations: preserve all existing tables/rows and add new tables.
        if (oldVersion < 2) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS web_cache (
                    query_key TEXT PRIMARY KEY,
                    response_json TEXT NOT NULL,
                    cached_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
        onCreate(db)
    }

    fun hasIdempotencyKey(key: String): Boolean {
        if (key.isBlank()) return false
        readableDatabase.rawQuery(
            "SELECT 1 FROM idempotency_ledger WHERE idempotency_key = ? LIMIT 1",
            arrayOf(key)
        ).use { return it.moveToFirst() }
    }

    fun recordIdempotencyKey(key: String, toolId: String, actionId: String) {
        if (key.isBlank()) return
        val cv = ContentValues().apply {
            put("idempotency_key", key)
            put("tool_id", toolId)
            put("action_id", actionId)
            put("committed_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("idempotency_ledger", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun recordReceipt(receipt: ActionReceipt) {
        val cv = ContentValues().apply {
            put("action_id", receipt.actionId)
            put("tool_id", receipt.toolId)
            put("input_command", receipt.inputCommand)
            put("strategy_used", receipt.strategyUsed?.name)
            put("engine_source", receipt.engineSource)
            put("status", receipt.status)
            put("committed", if (receipt.committed) 1 else 0)
            put("verified", if (receipt.verified) 1 else 0)
            put("cancellation_state", receipt.cancellationState.name)
            put("message", receipt.message)
            put("route_us", receipt.routeUs)
            put("policy_us", receipt.policyUs)
            put("exec_ms", receipt.execMs)
            put("total_ms", receipt.totalMs)
            put("idempotency_key", receipt.idempotencyKey)
            put("timestamp_ms", receipt.timestampMs)
        }
        writableDatabase.insertWithOnConflict("audit_log", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun listReceipts(limit: Int = 50): List<ActionReceipt> {
        val out = mutableListOf<ActionReceipt>()
        readableDatabase.rawQuery(
            "SELECT * FROM audit_log ORDER BY timestamp_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val strat = c.getString(c.getColumnIndexOrThrow("strategy_used"))
                val cancel = c.getString(c.getColumnIndexOrThrow("cancellation_state"))
                out += ActionReceipt(
                    actionId = c.getString(c.getColumnIndexOrThrow("action_id")),
                    toolId = c.getString(c.getColumnIndexOrThrow("tool_id")),
                    inputCommand = c.getString(c.getColumnIndexOrThrow("input_command")),
                    strategyUsed = strat?.let { runCatching { ExecutionStrategy.valueOf(it) }.getOrNull() },
                    engineSource = c.getString(c.getColumnIndexOrThrow("engine_source")),
                    status = c.getString(c.getColumnIndexOrThrow("status")),
                    committed = c.getInt(c.getColumnIndexOrThrow("committed")) == 1,
                    verified = c.getInt(c.getColumnIndexOrThrow("verified")) == 1,
                    cancellationState = runCatching { CancellationState.valueOf(cancel) }.getOrDefault(CancellationState.NONE),
                    message = c.getString(c.getColumnIndexOrThrow("message")),
                    routeUs = c.getLong(c.getColumnIndexOrThrow("route_us")),
                    policyUs = c.getLong(c.getColumnIndexOrThrow("policy_us")),
                    execMs = c.getLong(c.getColumnIndexOrThrow("exec_ms")),
                    totalMs = c.getLong(c.getColumnIndexOrThrow("total_ms")),
                    idempotencyKey = c.getString(c.getColumnIndexOrThrow("idempotency_key")),
                    timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms"))
                )
            }
        }
        return out
    }

    fun upsertMemory(record: MemoryRecord) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("id", record.id)
                put("scope", record.scope)
                put("key", record.key)
                put("value", record.value)
                put("tags", record.tags)
                put("owner_approved", if (record.ownerApproved) 1 else 0)
                put("updated_at_ms", record.updatedAtMs)
            }
            db.insertWithOnConflict("memory_entries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            runCatching {
                db.delete("memory_fts", "id = ?", arrayOf(record.id))
                val fts = ContentValues().apply {
                    put("id", record.id)
                    put("key", record.key)
                    put("value", record.value)
                    put("tags", record.tags)
                }
                db.insert("memory_fts", null, fts)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteMemory(id: String) {
        val db = writableDatabase
        db.delete("memory_entries", "id = ?", arrayOf(id))
        runCatching { db.delete("memory_fts", "id = ?", arrayOf(id)) }
    }

    fun searchMemory(query: String, limit: Int = 50): List<MemoryRecord> {
        val trimmed = query.trim()
        val sql = if (trimmed.isEmpty()) {
            "SELECT * FROM memory_entries ORDER BY updated_at_ms DESC LIMIT ?"
        } else {
            "SELECT * FROM memory_entries WHERE key LIKE ? OR value LIKE ? OR tags LIKE ? ORDER BY updated_at_ms DESC LIMIT ?"
        }
        val args = if (trimmed.isEmpty()) {
            arrayOf(limit.toString())
        } else {
            val like = "%$trimmed%"
            arrayOf(like, like, like, limit.toString())
        }
        val out = mutableListOf<MemoryRecord>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out += MemoryRecord(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    scope = c.getString(c.getColumnIndexOrThrow("scope")),
                    key = c.getString(c.getColumnIndexOrThrow("key")),
                    value = c.getString(c.getColumnIndexOrThrow("value")),
                    tags = c.getString(c.getColumnIndexOrThrow("tags")),
                    ownerApproved = c.getInt(c.getColumnIndexOrThrow("owner_approved")) == 1,
                    updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms"))
                )
            }
        }
        return out
    }

    fun saveCheckpoint(
        runId: String,
        workflowId: String,
        version: Int,
        completedSteps: List<String>,
        lastVerifiedStep: String?
    ) {
        val stepsJson = completedSteps.joinToString(",", "[", "]") { "\"$it\"" }
        val hash = com.jarvis.agent.security.KeystoreVault.sha256Hex("$runId|$workflowId|$version|$stepsJson|$lastVerifiedStep")
        val cv = ContentValues().apply {
            put("run_id", runId)
            put("workflow_id", workflowId)
            put("workflow_version", version)
            put("completed_steps_json", stepsJson)
            put("last_verified_step", lastVerifiedStep)
            put("checkpoint_hash", hash)
            put("updated_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("workflow_checkpoints", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun loadCheckpointCompletedSteps(runId: String): List<String> {
        readableDatabase.rawQuery(
            "SELECT completed_steps_json FROM workflow_checkpoints WHERE run_id = ? LIMIT 1",
            arrayOf(runId)
        ).use { c ->
            if (!c.moveToFirst()) return emptyList()
            val raw = c.getString(0).trim().removePrefix("[").removeSuffix("]")
            if (raw.isBlank()) return emptyList()
            return raw.split(",").map { it.trim().trim('"') }.filter { it.isNotBlank() }
        }
    }

    fun saveWorkflow(workflowId: String, name: String, version: Int, approved: Boolean, definitionJson: String) {
        val cv = ContentValues().apply {
            put("workflow_id", workflowId)
            put("name", name)
            put("version", version)
            put("approved", if (approved) 1 else 0)
            put("definition_json", definitionJson)
            put("updated_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("workflows", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun listSavedWorkflows(): List<Triple<String, String, String>> {
        val out = mutableListOf<Triple<String, String, String>>()
        readableDatabase.rawQuery(
            "SELECT workflow_id, name, definition_json FROM workflows ORDER BY updated_at_ms DESC LIMIT 30",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out += Triple(c.getString(0), c.getString(1), c.getString(2))
            }
        }
        return out
    }

    fun latencySummary(): String {
        val receipts = listReceipts(100)
        if (receipts.isEmpty()) return "No recorded runs yet."
        val routeUs = receipts.map { it.routeUs }.sorted()
        val totalMs = receipts.map { it.totalMs }.sorted()
        fun p(arr: List<Long>, q: Double): Long = arr[((arr.size - 1) * q).toInt().coerceIn(0, arr.lastIndex)]
        return "n=${receipts.size} | route p50=${p(routeUs, 0.5)}µs p95=${p(routeUs, 0.95)}µs | total p50=${p(totalMs, 0.5)}ms p95=${p(totalMs, 0.95)}ms p99=${p(totalMs, 0.99)}ms"
    }

    fun putWebCache(queryKey: String, responseJson: String) {
        val cv = ContentValues().apply {
            put("query_key", queryKey)
            put("response_json", responseJson)
            put("cached_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("web_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getWebCache(queryKey: String): Pair<String, Long>? {
        readableDatabase.rawQuery(
            "SELECT response_json, cached_at_ms FROM web_cache WHERE query_key = ? LIMIT 1",
            arrayOf(queryKey)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return c.getString(0) to c.getLong(1)
        }
    }

    fun exportAllAsJson(): String {
        val memories = searchMemory("", 500)
        val receipts = listReceipts(100)
        return """{"schema_version":$DB_VERSION,"memory_count":${memories.size},"receipt_count":${receipts.size},"exported_at_ms":${System.currentTimeMillis()}}"""
    }

    companion object {
        const val DB_NAME = "jarvis_state.db"
        const val DB_VERSION = 2
    }
}
