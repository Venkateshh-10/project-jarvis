package com.jarvis.agent.mcp

import com.jarvis.agent.BuildConfig
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.execution.UniversalExecutionEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors

/**
 * Owner-controlled, loopback-ONLY (127.0.0.1) authenticated MCP HTTP JSON-RPC 2.0 server.
 * Security invariants:
 *  - Binds strictly to 127.0.0.1 (never exposed to public/LAN interfaces).
 *  - Requires a 256-bit bearer token verified with constant-time comparison.
 *  - Every tools/call executes with TrustLevel=untrusted_mcp_peer through jarvis-policy!
 */
class LocalMcpServer(
    private val engine: UniversalExecutionEngine,
    private val port: Int = DEFAULT_PORT
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val pool = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var bearerToken: String = generateToken()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _requestCount = MutableStateFlow(0L)
    val requestCount: StateFlow<Long> = _requestCount.asStateFlow()

    fun currentEndpoint(): String = "http://127.0.0.1:$port/mcp"

    /** Returns the live bearer token ONLY for in-process debug/owner wiring. */
    fun debugTokenFilePath(): String? = if (BuildConfig.DEBUG) tokenFilePath else null

    @Volatile
    private var tokenFilePath: String? = null

    fun setDebugTokenFile(file: java.io.File) {
        if (!BuildConfig.DEBUG) return
        tokenFilePath = file.absolutePath
        runCatching {
            file.writeText(bearerToken)
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }

    fun maskedToken(): String = if (bearerToken.length > 8) {
        "${bearerToken.take(4)}…${bearerToken.takeLast(4)}"
    } else "****"

    fun rotateToken(): String {
        bearerToken = generateToken()
        tokenFilePath?.let { p -> setDebugTokenFile(java.io.File(p)) }
        engine.logEvent("INFO", "MCP", "Rotated local MCP bearer token")
        return maskedToken()
    }

    fun start(): Boolean {
        if (_running.value) return true
        return runCatching {
            val socket = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            _running.value = true
            engine.logEvent("INFO", "MCP", "Local loopback MCP server started on ${currentEndpoint()}")
            pool.execute { acceptLoop(socket) }
            true
        }.getOrElse {
            engine.logEvent("ERROR", "MCP", "Failed to start MCP server: ${it.message}")
            false
        }
    }

    fun stop() {
        _running.value = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        engine.logEvent("INFO", "MCP", "Local MCP server stopped")
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (_running.value && !socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            pool.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: ""
            val path = parts.getOrNull(1) ?: ""

            val headers = mutableMapOf<String, String>()
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                val idx = line!!.indexOf(':')
                if (idx > 0) {
                    headers[line!!.substring(0, idx).trim().lowercase()] = line!!.substring(idx + 1).trim()
                }
            }

            // Health check requires no secret (returns only liveness flag).
            if (method == "GET" && path == "/health") {
                writeResponse(s, 200, "OK", """{"status":"ok","server":"project-jarvis-mcp"}""")
                return
            }

            // Strict constant-time bearer auth for ALL MCP RPC calls.
            val authHeader = headers["authorization"].orEmpty()
            val providedToken = authHeader.removePrefix("Bearer ").removePrefix("bearer ").trim()
            if (!constantTimeEquals(providedToken, bearerToken)) {
                writeResponse(s, 401, "Unauthorized", """{"jsonrpc":"2.0","error":{"code":-32001,"message":"invalid or missing bearer token"}}""")
                return
            }

            val contentLen = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 65_536) ?: 0
            val buf = CharArray(contentLen)
            var read = 0
            while (read < contentLen) {
                val n = reader.read(buf, read, contentLen - read)
                if (n <= 0) break
                read += n
            }
            val body = String(buf, 0, read)
            _requestCount.value++

            val rpcResp = dispatchRpc(body)
            writeResponse(s, 200, "OK", rpcResp)
        }
    }

    private fun dispatchRpc(body: String): String {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return """{"jsonrpc":"2.0","id":null,"error":{"code":-32700,"message":"invalid json"}}"""
        val rpcMethod = obj["method"]?.jsonPrimitive?.contentOrNull ?: ""
        val id = obj["id"]?.toString() ?: "null"

        // Owner-authenticated natural-language execution entrypoint for local companion / honest benchmarks.
        // Protected by the same constant-time 256-bit bearer token on loopback-only 127.0.0.1.
        if (rpcMethod == "agent/execute") {
            val params = obj["params"]?.jsonObject
            val goal = params?.get("goal")?.jsonPrimitive?.contentOrNull.orEmpty()
            val receipt = runBlocking { engine.executeSmart(goal, trustLevel = "owner_direct", ownerConfirmed = false) }
            val stepCount = engine.agentSteps.value.size
            val stepsJson = engine.agentSteps.value.joinToString(",") {
                """{"i":${it.stepIndex},"phase":${jsonQuote(it.phase)},"detail":${jsonQuote(it.detail.take(140))}}"""
            }
            return """{"jsonrpc":"2.0","id":$id,"result":{"status":${jsonQuote(receipt.status)},"tool":${jsonQuote(receipt.toolId)},"source":${jsonQuote(receipt.engineSource)},"verified":${receipt.verified},"total_ms":${receipt.totalMs},"route_us":${receipt.routeUs},"exec_ms":${receipt.execMs},"step_count":$stepCount,"steps":[$stepsJson],"message":${jsonQuote(receipt.message)}}}"""
        }

        if (rpcMethod == "tools/call") {
            val params = obj["params"]?.jsonObject
            val cmd = params?.get("arguments")?.jsonObject?.get("command")?.jsonPrimitive?.contentOrNull
                ?: params?.get("name")?.jsonPrimitive?.contentOrNull
                ?: ""
            // Untrusted MCP peer MUST pass through independent jarvis-policy kernel!
            val receipt = engine.executeCommand(cmd, trustLevel = "untrusted_mcp_peer", ownerConfirmed = false)
            return """{"jsonrpc":"2.0","id":$id,"result":{"status":"${receipt.status}","tool":"${receipt.toolId}","verified":${receipt.verified},"message":${jsonQuote(receipt.message)}}}"""
        }

        // Delegate initialize, tools/list, tools/validate to Rust jarvis-mcp.
        return RustBridge.mcpHandle(body)
    }

    private fun writeResponse(socket: Socket, code: Int, reason: String, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(header.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun generateToken(): String {
        val raw = ByteArray(32)
        SecureRandom().nextBytes(raw)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    private fun jsonQuote(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    companion object {
        const val DEFAULT_PORT = 47890
    }
}
