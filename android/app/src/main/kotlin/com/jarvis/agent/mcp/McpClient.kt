package com.jarvis.agent.mcp

import com.jarvis.agent.core.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val endpoint: String,
    val bearerToken: String = "",
    val enabled: Boolean = true
)

@Serializable
data class McpToolInfo(
    val serverId: String,
    val name: String,
    val description: String
)

data class McpCallResult(
    val ok: Boolean,
    val serverId: String,
    val toolName: String,
    val content: String,
    val elapsedMs: Long,
    val error: String? = null
)

/**
 * Authenticated JSON-RPC 2.0 MCP Client.
 * Security invariants:
 * - Public endpoints MUST use HTTPS (plain HTTP allowed strictly for loopback 127.0.0.1/localhost).
 * - All responses are treated as UNTRUSTED data (redacted & prompt-injection fenced via Rust).
 * - Never grants escalated device privileges or modifies external accounts without owner approval.
 */
class McpClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val servers = mutableMapOf<String, McpServerConfig>()
    private val discoveredTools = mutableListOf<McpToolInfo>()

    @Synchronized
    fun registerServer(cfg: McpServerConfig): Pair<Boolean, String> {
        val allowedUrl = cfg.endpoint.startsWith("https://") ||
            cfg.endpoint.startsWith("http://127.0.0.1") ||
            cfg.endpoint.startsWith("http://localhost")
        if (!allowedUrl) {
            return false to "Blocked MCP endpoint: requires HTTPS (or loopback 127.0.0.1/localhost)"
        }
        servers[cfg.id] = cfg
        return true to "Registered MCP server '${cfg.name}'"
    }

    @Synchronized
    fun listServers(): List<McpServerConfig> = servers.values.toList()

    @Synchronized
    fun listDiscoveredTools(): List<McpToolInfo> = discoveredTools.toList()

    suspend fun discoverTools(serverId: String): Pair<Boolean, List<McpToolInfo>> = withContext(Dispatchers.IO) {
        val cfg = synchronized(this@McpClient) { servers[serverId] }
            ?: return@withContext false to emptyList()
        if (!cfg.enabled) return@withContext false to emptyList()
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}"""
        val raw = postJsonRpc(cfg, body) ?: return@withContext false to emptyList()
        val tools = runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val arr = obj["result"]?.jsonObject?.get("tools")?.jsonArray.orEmpty()
            arr.mapNotNull { el ->
                val o = el.jsonObject
                val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val desc = RustBridge.redact(o["description"]?.jsonPrimitive?.contentOrNull.orEmpty().take(120))
                McpToolInfo(cfg.id, name, desc)
            }
        }.getOrDefault(emptyList())
        synchronized(this@McpClient) {
            discoveredTools.removeAll { it.serverId == serverId }
            discoveredTools.addAll(tools)
        }
        true to tools
    }

    suspend fun callTool(
        serverId: String,
        toolName: String,
        args: Map<String, String> = emptyMap()
    ): McpCallResult = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val cfg = synchronized(this@McpClient) { servers[serverId] }
            ?: return@withContext McpCallResult(false, serverId, toolName, "", 0L, "Unknown MCP server '$serverId'")
        val argsJson = args.entries.joinToString(",") { (k, v) ->
            "\"${esc(k)}\":\"${esc(v)}\""
        }
        val body = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"${esc(toolName)}","arguments":{$argsJson}}}"""
        val raw = postJsonRpc(cfg, body)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        if (raw == null) {
            return@withContext McpCallResult(false, serverId, toolName, "", ms, "MCP HTTP/RPC request failed")
        }
        val safe = RustBridge.redact(raw.take(1600))
        val injCheck = RustBridge.routeAndEvaluate(safe, trustLevel = "untrusted_mcp_peer")
        if (injCheck.toolId == "policy.prompt_injection_fence") {
            return@withContext McpCallResult(false, serverId, toolName, "", ms, "Blocked prompt-injection inside MCP response")
        }
        McpCallResult(true, serverId, toolName, safe, ms)
    }

    private fun postJsonRpc(cfg: McpServerConfig, body: String, timeoutMs: Int = 6_000): String? {
        return runCatching {
            val conn = (URL(cfg.endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (cfg.bearerToken.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${cfg.bearerToken}")
                }
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return@runCatching null
            conn.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    private fun esc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
}
