package com.jarvis.agent.intelligence

import com.jarvis.agent.core.PowerMode
import com.jarvis.agent.core.RustBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class ModelBackendProfile(
    val id: String,
    val tier: String,
    val runtime: String,
    val status: String,
    val details: String
)

data class LlmResponse(
    val ok: Boolean,
    val content: String,
    val backend: String,
    val latencyMs: Long,
    val error: String? = null
)

/**
 * Cascading Intelligence Router (Levels 0 -> 1 -> 2 -> 3).
 * Strict safety rules:
 *  - Level 2 Local LLM accepts loopback OpenAI-compatible runtimes (llama.cpp server, Ollama)
 *    or validates local GGUF/LiteRT-LM model paths.
 *  - Level 3 Cloud Gateway is DISABLED by default, requires explicit opt-in, redacts all context
 *    via Rust redact_sensitive(), enforces daily call caps and strict timeouts.
 */
object IntelligenceRouter {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    var cloudGatewayEnabled: Boolean = false

    @Volatile
    var cloudEndpoint: String = ""

    @Volatile
    var cloudModel: String = "gpt-4o-mini"

    @Volatile
    var cloudApiKey: String = ""

    @Volatile
    var dailyCloudBudget: Int = 25

    @Volatile
    var cloudCallsToday: Int = 0

    @Volatile
    var localLlmEndpoint: String = "http://127.0.0.1:8080/v1/chat/completions"

    @Volatile
    var localModelPath: String = ""

    fun listBackends(powerMode: PowerMode): List<ModelBackendProfile> {
        val localFileValid = localModelPath.isNotBlank() && runCatching { File(localModelPath).exists() }.getOrDefault(false)
        return listOf(
            ModelBackendProfile(
                id = "l0-rust",
                tier = "Level 0",
                runtime = "Rust Deterministic Grammar",
                status = "ACTIVE",
                details = "Zero-LLM EN/Tamil/Tanglish grammar, fuzzy aliases & cached workflows"
            ),
            ModelBackendProfile(
                id = "l1-ml",
                tier = "Level 1",
                runtime = "Rust Similarity + ML Kit OCR + Speech",
                status = "ACTIVE",
                details = "Local token-overlap classifier, bundled offline ML Kit OCR, on-device SpeechRecognizer"
            ),
            ModelBackendProfile(
                id = "l2-llm",
                tier = "Level 2",
                runtime = "Local LLM (llama.cpp / LiteRT-LM / ONNX)",
                status = when {
                    !powerMode.allowLocalLlm() -> "PAUSED (Battery Mode)"
                    localFileValid -> "MODEL FILE VERIFIED"
                    else -> "ENDPOINT READY (No weights bundled)"
                },
                details = "Loopback endpoint: $localLlmEndpoint | Lazy-load only, Battery Mode pauses inference"
            ),
            ModelBackendProfile(
                id = "l3-cloud",
                tier = "Level 3",
                runtime = "OpenAI-Compatible Cloud Gateway",
                status = if (cloudGatewayEnabled && cloudEndpoint.isNotBlank()) {
                    "OPT-IN ($cloudCallsToday/$dailyCloudBudget today)"
                } else {
                    "DISABLED (Offline-first)"
                },
                details = "Context scrubbed by Rust redactor before send; daily budget & timeout enforced"
            )
        )
    }

    fun explainEscalation(command: String, powerMode: PowerMode): String {
        val next = when {
            !powerMode.allowLocalLlm() -> "Battery mode pauses Level 2 local LLM."
            !cloudGatewayEnabled -> "No local LLM server responding and opt-in Cloud Gateway is disabled."
            else -> "Cloud Gateway is opt-in enabled (budget $cloudCallsToday/$dailyCloudBudget)."
        }
        return "No L0/L1 deterministic match for '${command.take(48)}'. $next Add a grammar rule, record a workflow, or configure a model backend."
    }

    suspend fun queryLocalLlm(prompt: String, timeoutMs: Int = 6_000): LlmResponse =
        withContext(Dispatchers.IO) {
            if (!localLlmEndpoint.startsWith("http://127.0.0.1") && !localLlmEndpoint.startsWith("http://localhost")) {
                return@withContext LlmResponse(false, "", "l2-local", 0, "Local LLM endpoint must bind to loopback (127.0.0.1/localhost)")
            }
            callOpenAiCompatible(localLlmEndpoint, "local", "", prompt, timeoutMs, "l2-local")
        }

    suspend fun queryCloudGateway(prompt: String, timeoutMs: Int = 10_000): LlmResponse =
        withContext(Dispatchers.IO) {
            if (!cloudGatewayEnabled) {
                return@withContext LlmResponse(false, "", "l3-cloud", 0, "Cloud Gateway disabled by owner policy")
            }
            if (!cloudEndpoint.startsWith("https://")) {
                return@withContext LlmResponse(false, "", "l3-cloud", 0, "Cloud Gateway requires HTTPS")
            }
            if (cloudCallsToday >= dailyCloudBudget) {
                return@withContext LlmResponse(false, "", "l3-cloud", 0, "Daily cloud call budget reached ($dailyCloudBudget)")
            }
            val redactedPrompt = RustBridge.redact(prompt)
            cloudCallsToday++
            callOpenAiCompatible(cloudEndpoint, cloudModel, cloudApiKey, redactedPrompt, timeoutMs, "l3-cloud")
        }

    private fun callOpenAiCompatible(
        endpoint: String,
        model: String,
        apiKey: String,
        prompt: String,
        timeoutMs: Int,
        backendLabel: String
    ): LlmResponse {
        val t0 = System.nanoTime()
        return runCatching {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
            }
            val safePrompt = prompt.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
            val body = """{"model":"$model","messages":[{"role":"user","content":"$safePrompt"}],"temperature":0.1,"max_tokens":256}"""
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val ms = (System.nanoTime() - t0) / 1_000_000L
            if (code !in 200..299) {
                return@runCatching LlmResponse(false, "", backendLabel, ms, "HTTP $code: ${RustBridge.redact(respText.take(180))}")
            }
            val content = json.parseToJsonElement(respText).jsonObject["choices"]
                ?.jsonArray?.firstOrNull()?.jsonObject?.get("message")
                ?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
            LlmResponse(true, content, backendLabel, ms)
        }.getOrElse {
            val ms = (System.nanoTime() - t0) / 1_000_000L
            LlmResponse(false, "", backendLabel, ms, it.message ?: "connection failed")
        }
    }
}
