package com.jarvis.agent.intelligence

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class LlamaGenerationResult(
    val ok: Boolean,
    val text: String,
    val tokens: Int,
    val ttftMs: Long,
    val totalMs: Long,
    val tokensPerSec: Double,
    val cancelled: Boolean,
    val error: String? = null
)

/**
 * Real in-process on-device LLM inference engine powered by llama.cpp (libjarvis_llama.so, arm64-v8a).
 * Zero network calls, zero loopback servers required, supports instant cancellation.
 */
object NativeLlamaEngine {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    var isNativeLibLoaded: Boolean = false
        private set

    @Volatile
    var nativeLoadError: String? = null
        private set

    @Volatile
    var loadedModelPath: String? = null
        private set

    init {
        try {
            System.loadLibrary("jarvis_llama")
            isNativeLibLoaded = true
        } catch (t: Throwable) {
            isNativeLibLoaded = false
            nativeLoadError = t.message ?: t::class.java.simpleName
        }
    }

    private external fun nativeLoadModel(path: String, nCtx: Int, nThreads: Int): Boolean
    private external fun nativeUnloadModel()
    private external fun nativeIsLoaded(): Boolean
    private external fun nativeCancel()
    private external fun nativeGenerate(prompt: String, maxTokens: Int, temperature: Float): String
    private external fun nativeSystemInfo(): String

    fun isModelLoaded(): Boolean = isNativeLibLoaded && runCatching { nativeIsLoaded() }.getOrDefault(false)

    fun systemInfo(): String = if (isNativeLibLoaded) {
        runCatching { nativeSystemInfo() }.getOrElse { "unavailable: ${it.message}" }
    } else {
        "libjarvis_llama.so not loaded: ${nativeLoadError ?: "unknown"}"
    }

    suspend fun loadModel(path: String, nCtx: Int = 1024, nThreads: Int = 4): Boolean =
        withContext(Dispatchers.IO) {
            if (!isNativeLibLoaded) return@withContext false
            val ok = runCatching { nativeLoadModel(path, nCtx, nThreads) }.getOrDefault(false)
            loadedModelPath = if (ok) path else null
            ok
        }

    fun unloadModel() {
        if (isNativeLibLoaded) runCatching { nativeUnloadModel() }
        loadedModelPath = null
    }

    fun cancelGeneration() {
        if (isNativeLibLoaded) runCatching { nativeCancel() }
    }

    suspend fun generate(
        prompt: String,
        maxTokens: Int = 64,
        temperature: Float = 0.1f
    ): LlamaGenerationResult = withContext(Dispatchers.IO) {
        if (!isNativeLibLoaded) {
            return@withContext LlamaGenerationResult(false, "", 0, 0, 0, 0.0, false, "libjarvis_llama.so not loaded")
        }
        if (!isModelLoaded()) {
            return@withContext LlamaGenerationResult(false, "", 0, 0, 0, 0.0, false, "No GGUF model loaded")
        }
        val raw = runCatching { nativeGenerate(prompt, maxTokens, temperature) }
            .getOrElse {
                return@withContext LlamaGenerationResult(false, "", 0, 0, 0, 0.0, false, it.message)
            }
        runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            if (!ok) {
                LlamaGenerationResult(
                    false, "", 0, 0, 0, 0.0, false,
                    obj["error"]?.jsonPrimitive?.contentOrNull ?: "generation error"
                )
            } else {
                LlamaGenerationResult(
                    ok = true,
                    text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    tokens = obj["tokens"]?.jsonPrimitive?.intOrNull ?: 0,
                    ttftMs = obj["ttft_ms"]?.jsonPrimitive?.longOrNull ?: 0L,
                    totalMs = obj["total_ms"]?.jsonPrimitive?.longOrNull ?: 0L,
                    tokensPerSec = obj["tps"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                    cancelled = obj["cancelled"]?.jsonPrimitive?.booleanOrNull ?: false
                )
            }
        }.getOrElse {
            LlamaGenerationResult(false, "", 0, 0, 0, 0.0, false, "JSON parse error: ${it.message}")
        }
    }
}
