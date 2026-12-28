package com.jarvis.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.system.measureNanoTime

/**
 * JNI bridge to the Rust core (`libjarvis_core.so`).
 * Includes a measured Kotlin fallback router so the Developer Command Centre can
 * compare Rust-backed vs Kotlin-only latency directly on device.
 */
object RustBridge {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    var isNativeLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String? = null
        private set

    init {
        try {
            System.loadLibrary("jarvis_core")
            isNativeLoaded = true
        } catch (t: Throwable) {
            isNativeLoaded = false
            loadError = t.message ?: t::class.java.simpleName
        }
    }

    private external fun nativeVersion(): String
    private external fun nativeRouteAndEvaluate(
        command: String,
        trustLevel: String,
        profile: String,
        deviceLocked: Boolean,
        ownerConfirmed: Boolean,
        nowMs: Long
    ): String

    private external fun nativeTriggerEmergencyStop(): String
    private external fun nativeResetEmergencyStop(): Long
    private external fun nativeSimulateWorkflow(workflowJson: String): String
    private external fun nativeMcpHandle(requestJson: String): String
    private external fun nativeRedact(text: String): String
    private external fun nativeEvalArithmetic(expr: String): Double
    private external fun nativeVerifyBackupEnvelope(envelopeJson: String): Boolean
    private external fun nativeCanAutoRetry(riskTier: String, attempt: Int, maxRetries: Int): Boolean
    private external fun nativeBenchmarkRouter(iterations: Int): String

    fun verifyBackupEnvelope(envelopeJson: String): Boolean = if (isNativeLoaded) {
        runCatching { nativeVerifyBackupEnvelope(envelopeJson) }.getOrDefault(false)
    } else {
        envelopeJson.contains("\"magic\":\"JVBK\"") && envelopeJson.contains("\"payload_sha256\"")
    }

    fun canAutoRetry(riskTier: String, attempt: Int, maxRetries: Int): Boolean = if (isNativeLoaded) {
        runCatching { nativeCanAutoRetry(riskTier, attempt, maxRetries) }.getOrDefault(false)
    } else {
        riskTier in listOf("read_only", "local_reversible") && attempt < maxRetries
    }

    fun coreVersion(): String = if (isNativeLoaded) {
        runCatching { nativeVersion() }.getOrElse { "native-error" }
    } else {
        "kotlin-fallback"
    }

    fun routeAndEvaluate(
        command: String,
        trustLevel: String = "owner_direct",
        profile: CapabilityProfile = CapabilityProfile.STANDARD_UNROOTED,
        deviceLocked: Boolean = false,
        ownerConfirmed: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): RouteEvaluation {
        if (isNativeLoaded) {
            val raw = runCatching {
                nativeRouteAndEvaluate(command, trustLevel, profile.wireName(), deviceLocked, ownerConfirmed, nowMs)
            }.getOrNull()
            if (raw != null) {
                return parseRustRouteJson(raw)
            }
        }
        return kotlinFallbackRoute(command, deviceLocked, ownerConfirmed)
    }

    fun triggerEmergencyStop(): Pair<Long, CancellationState> {
        if (isNativeLoaded) {
            val raw = runCatching { nativeTriggerEmergencyStop() }.getOrNull()
            if (raw != null) {
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val epoch = obj?.get("epoch")?.jsonPrimitive?.longOrNull ?: -1L
                val stateStr = obj?.get("cancellation_state")?.jsonPrimitive?.contentOrNull
                val state = when (stateStr) {
                    "cancellation_confirmed" -> CancellationState.CANCELLATION_CONFIRMED
                    "cancellation_unconfirmed" -> CancellationState.CANCELLATION_UNCONFIRMED
                    "cancellation_requested" -> CancellationState.CANCELLATION_REQUESTED
                    else -> CancellationState.CANCELLATION_CONFIRMED
                }
                return epoch to state
            }
        }
        return System.currentTimeMillis() to CancellationState.CANCELLATION_CONFIRMED
    }

    fun resetEmergencyStop(): Long = if (isNativeLoaded) {
        runCatching { nativeResetEmergencyStop() }.getOrDefault(-1L)
    } else 0L

    fun simulateWorkflow(workflowJson: String): String = if (isNativeLoaded) {
        runCatching { nativeSimulateWorkflow(workflowJson) }
            .getOrElse { """{"valid":false,"error":"${it.message}"}""" }
    } else {
        """{"valid":false,"error":"Rust core not loaded; cannot run DAG simulator"}"""
    }

    fun mcpHandle(requestJson: String): String = if (isNativeLoaded) {
        runCatching { nativeMcpHandle(requestJson) }
            .getOrElse { """{"jsonrpc":"2.0","error":{"code":-32603,"message":"JNI error"}}""" }
    } else {
        """{"jsonrpc":"2.0","error":{"code":-32603,"message":"Rust core not loaded"}}"""
    }

    fun redact(text: String): String {
        if (isNativeLoaded) {
            runCatching { return nativeRedact(text) }
        }
        return text
            .replace(Regex("(?i)(bearer\\s+)[A-Za-z0-9._-]+"), "$1[REDACTED]")
            .replace(Regex("(?i)(api[_-]?key|token|password|secret|otp)\\s*[:=]\\s*\\S+"), "$1=[REDACTED]")
            .replace(Regex("\\b\\d{13,19}\\b"), "[REDACTED_NUMBER]")
    }

    fun evalArithmetic(expr: String): Double {
        if (isNativeLoaded) {
            runCatching { return nativeEvalArithmetic(expr) }
        }
        return simpleKotlinArithmetic(expr) ?: Double.NaN
    }

    fun runBenchmark(iterations: Int = 500): BenchmarkComparison {
        val sampleCommands = listOf(
            "Open Calculator and compute 250 × 48",
            "set a 5 minute timer",
            "check battery status",
            "calculator open pannu",
            "set alarm for 7:30 pm"
        )
        val ktSamples = LongArray(iterations) { i ->
            measureNanoTime {
                kotlinFallbackRoute(sampleCommands[i % sampleCommands.size], false, false)
            } / 1000L
        }.sorted()

        var r50: Long? = null
        var r95: Long? = null
        var r99: Long? = null
        if (isNativeLoaded) {
            val raw = runCatching { nativeBenchmarkRouter(iterations) }.getOrNull()
            if (raw != null) {
                val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                r50 = obj?.get("p50_us")?.jsonPrimitive?.longOrNull
                r95 = obj?.get("p95_us")?.jsonPrimitive?.longOrNull
                r99 = obj?.get("p99_us")?.jsonPrimitive?.longOrNull
            }
        }
        return BenchmarkComparison(
            iterations = iterations,
            rustP50Us = r50,
            rustP95Us = r95,
            rustP99Us = r99,
            kotlinP50Us = pct(ktSamples, 0.50),
            kotlinP95Us = pct(ktSamples, 0.95),
            kotlinP99Us = pct(ktSamples, 0.99),
            rustLoaded = isNativeLoaded
        )
    }

    private fun pct(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun parseRustRouteJson(raw: String): RouteEvaluation {
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val kind = obj["kind"]?.jsonPrimitive?.contentOrNull ?: "error"
            when (kind) {
                "emergency_stop" -> RouteEvaluation(
                    kind = "emergency_stop",
                    engineSource = "rust-native-l0",
                    decision = "deny",
                    reason = "Emergency stop triggered (${obj["matched_phrase"]?.jsonPrimitive?.contentOrNull})",
                    rawJson = raw
                )
                "matched" -> {
                    val prop = obj["proposal"]?.jsonObject
                    val argsObj = prop?.get("args") as? JsonObject
                    val argsMap = argsObj?.mapValues { (_, v) ->
                        if (v is JsonPrimitive) v.content else v.toString()
                    } ?: emptyMap()
                    val decObj = obj["decision"]?.jsonObject
                    val decision = decObj?.get("decision")?.jsonPrimitive?.contentOrNull ?: "deny"
                    val risk = parseRisk(prop?.get("risk_tier")?.jsonPrimitive?.contentOrNull)
                    RouteEvaluation(
                        kind = "matched",
                        engineSource = "rust-native-l0",
                        toolId = prop?.get("tool_id")?.jsonPrimitive?.contentOrNull,
                        intent = obj["intent"]?.jsonPrimitive?.contentOrNull,
                        matchedRule = obj["matched_rule"]?.jsonPrimitive?.contentOrNull,
                        targetPackage = prop?.get("target_package")?.jsonPrimitive?.contentOrNull,
                        args = argsMap,
                        riskTier = risk,
                        requiresUnlocked = prop?.get("requires_unlocked_device")?.jsonPrimitive?.contentOrNull == "true",
                        decision = decision,
                        reason = decObj?.get("reason")?.jsonPrimitive?.contentOrNull ?: "",
                        idempotencyKey = obj["idempotency_key"]?.jsonPrimitive?.contentOrNull ?: "",
                        routeUs = obj["route_us"]?.jsonPrimitive?.longOrNull ?: 0L,
                        policyUs = obj["policy_us"]?.jsonPrimitive?.longOrNull ?: 0L,
                        rawJson = raw
                    )
                }
                else -> RouteEvaluation(
                    kind = "escalate",
                    engineSource = "rust-native-l0",
                    decision = "escalate",
                    reason = obj["reason"]?.jsonPrimitive?.contentOrNull ?: "no deterministic match",
                    routeUs = obj["route_us"]?.jsonPrimitive?.longOrNull ?: 0L,
                    rawJson = raw
                )
            }
        }.getOrElse {
            RouteEvaluation(kind = "error", engineSource = "rust-native-l0", reason = it.message ?: "parse error", rawJson = raw)
        }
    }

    private fun parseRisk(s: String?): RiskTier = when (s) {
        "local_reversible" -> RiskTier.LOCAL_REVERSIBLE
        "external_consequential" -> RiskTier.EXTERNAL_CONSEQUENTIAL
        "irreversible_or_financial" -> RiskTier.IRREVERSIBLE_OR_FINANCIAL
        else -> RiskTier.READ_ONLY
    }

    /** Minimal Kotlin fallback router used when .so isn't present and for A/B benchmarking. */
    fun kotlinFallbackRoute(command: String, locked: Boolean, confirmed: Boolean): RouteEvaluation {
        val t0 = System.nanoTime()
        val lower = command.trim().lowercase().replace("×", "*").replace("÷", "/")
        fun elapsedUs() = (System.nanoTime() - t0) / 1000L

        if (lower in listOf("jarvis stop", "emergency stop", "niruthu", "நிறுத்து")) {
            return RouteEvaluation(kind = "emergency_stop", engineSource = "kotlin-fallback", decision = "deny", reason = "stop phrase", routeUs = elapsedUs())
        }
        if (lower.contains("compute ") || lower.contains("calculate ")) {
            val expr = lower.substringAfter("compute ", lower.substringAfter("calculate ")).filter { it.isDigit() || it in "+-*/. " }
            val result = simpleKotlinArithmetic(expr)
            val args = buildMap {
                put("expression", expr.trim())
                if (result != null) put("computed_result", result.toString())
            }
            return RouteEvaluation(
                kind = "matched",
                engineSource = "kotlin-fallback",
                toolId = "calculator.compute",
                intent = "calculator.compute",
                targetPackage = "com.google.android.calculator",
                args = args,
                riskTier = RiskTier.LOCAL_REVERSIBLE,
                decision = "allow",
                routeUs = elapsedUs()
            )
        }
        if (lower.contains("battery")) {
            return RouteEvaluation(kind = "matched", engineSource = "kotlin-fallback", toolId = "device.battery_status", intent = "device.battery_status", riskTier = RiskTier.READ_ONLY, decision = "allow", routeUs = elapsedUs())
        }
        if (lower.contains("timer")) {
            val mins = Regex("(\\d+)").find(lower)?.groupValues?.get(1)?.toIntOrNull() ?: 5
            return RouteEvaluation(kind = "matched", engineSource = "kotlin-fallback", toolId = "clock.set_timer", intent = "clock.set_timer", targetPackage = "com.google.android.deskclock", args = mapOf("seconds" to (mins * 60).toString()), riskTier = RiskTier.LOCAL_REVERSIBLE, decision = "allow", routeUs = elapsedUs())
        }
        if (lower.contains("alarm")) {
            val m = Regex("(\\d{1,2}):(\\d{2})").find(lower)
            val h = m?.groupValues?.get(1)?.toIntOrNull() ?: 7
            val min = m?.groupValues?.get(2)?.toIntOrNull() ?: 30
            return RouteEvaluation(kind = "matched", engineSource = "kotlin-fallback", toolId = "clock.set_alarm", intent = "clock.set_alarm", targetPackage = "com.google.android.deskclock", args = mapOf("hour" to h.toString(), "minute" to min.toString()), riskTier = RiskTier.LOCAL_REVERSIBLE, decision = "allow", routeUs = elapsedUs())
        }
        if (lower.contains("open ") || lower.contains("open pannu")) {
            val pkg = when {
                lower.contains("calc") -> "com.google.android.calculator"
                lower.contains("cal") -> "com.google.android.calendar"
                lower.contains("setting") -> "com.android.settings"
                else -> "com.android.settings"
            }
            if (locked) {
                return RouteEvaluation(kind = "matched", engineSource = "kotlin-fallback", toolId = "app.launch", decision = "deny", reason = "device locked", routeUs = elapsedUs())
            }
            return RouteEvaluation(kind = "matched", engineSource = "kotlin-fallback", toolId = "app.launch", targetPackage = pkg, args = mapOf("package" to pkg), riskTier = RiskTier.LOCAL_REVERSIBLE, decision = "allow", routeUs = elapsedUs())
        }
        if (lower.startsWith("send sms ") || lower.startsWith("text ")) {
            val dec = if (confirmed) "allow" else "require_confirmation"
            return RouteEvaluation(kind = "matched", engineSource = "kotlin-fallback", toolId = "comm.send_message", riskTier = RiskTier.EXTERNAL_CONSEQUENTIAL, decision = dec, reason = "external send requires review", routeUs = elapsedUs())
        }
        return RouteEvaluation(kind = "escalate", engineSource = "kotlin-fallback", decision = "escalate", reason = "no L0 match", routeUs = elapsedUs())
    }

    private fun simpleKotlinArithmetic(expr: String): Double? {
        val cleaned = expr.trim()
        val m = Regex("^(\\d+(?:\\.\\d+)?)\\s*([+\\-*/])\\s*(\\d+(?:\\.\\d+)?)$").find(cleaned) ?: return null
        val a = m.groupValues[1].toDoubleOrNull() ?: return null
        val op = m.groupValues[2]
        val b = m.groupValues[3].toDoubleOrNull() ?: return null
        return when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> if (b != 0.0) a / b else null
            else -> null
        }
    }
}
