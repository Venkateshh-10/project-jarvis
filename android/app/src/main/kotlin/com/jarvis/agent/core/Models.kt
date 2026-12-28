package com.jarvis.agent.core

import kotlinx.serialization.Serializable

@Serializable
enum class CapabilityProfile {
    STANDARD_UNROOTED,
    SHIZUKU_AUTHORIZED,
    ADB_DEVELOPMENT,
    MANAGED_TEST_DEVICE;

    fun wireName(): String = name.lowercase()
}

@Serializable
enum class ExecutionStrategy {
    NATIVE_SDK,
    INTENT_OR_DEEP_LINK,
    APP_FUNCTION_OR_MCP,
    ACCESSIBILITY_TREE,
    OCR_OR_VISION_FALLBACK,
    SHIZUKU_ELEVATED,
    AUTHENTICATED_ADB
}

@Serializable
enum class RiskTier {
    READ_ONLY,
    LOCAL_REVERSIBLE,
    EXTERNAL_CONSEQUENTIAL,
    IRREVERSIBLE_OR_FINANCIAL
}

@Serializable
enum class PowerMode {
    PERFORMANCE,
    BALANCED,
    BATTERY;

    fun maxParallelTasks(): Int = when (this) {
        PERFORMANCE -> 4
        BALANCED -> 2
        BATTERY -> 1
    }

    fun allowLocalLlm(): Boolean = this != BATTERY
}

@Serializable
enum class IntelligenceMode {
    ONLINE,
    OFFLINE,
    HYBRID;

    fun allowLiveWeb(): Boolean = this != OFFLINE
    fun allowCloudLlm(): Boolean = this != OFFLINE
}

@Serializable
enum class CancellationState {
    NONE,
    CANCELLATION_REQUESTED,
    CANCELLATION_CONFIRMED,
    CANCELLATION_UNCONFIRMED
}

@Serializable
enum class FeatureReadiness(val label: String) {
    NOT_IMPLEMENTED("Not implemented"),
    IMPLEMENTED("Implemented"),
    EMULATOR_VERIFIED("Emulator verified"),
    REAL_DEVICE_VERIFIED("Real-device verified"),
    BLOCKED("Blocked")
}

@Serializable
data class DeviceSnapshot(
    val manufacturer: String,
    val model: String,
    val device: String,
    val socModel: String,
    val abis: List<String>,
    val androidRelease: String,
    val sdkInt: Int,
    val hyperOsVersion: String?,
    val totalRamMb: Long,
    val availableRamMb: Long,
    val availableStorageGb: Long,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val thermalStatus: Int,
    val cpuCores: Int,
    val isDeviceLocked: Boolean,
    val activeProfile: CapabilityProfile
)

@Serializable
data class ActionReceipt(
    val actionId: String,
    val toolId: String,
    val inputCommand: String,
    val strategyUsed: ExecutionStrategy?,
    val engineSource: String,
    val status: String,
    val committed: Boolean,
    val verified: Boolean,
    val cancellationState: CancellationState,
    val message: String,
    val routeUs: Long,
    val policyUs: Long,
    val execMs: Long,
    val totalMs: Long,
    val idempotencyKey: String,
    val timestampMs: Long
)

@Serializable
data class CapabilityStatus(
    val toolId: String,
    val category: String,
    val description: String,
    val riskTier: RiskTier,
    val preferredStrategy: ExecutionStrategy,
    val available: Boolean,
    val statusReason: String,
    val offlineCapable: Boolean
)

@Serializable
data class DiagnosticEvent(
    val timestampMs: Long,
    val level: String,
    val tag: String,
    val message: String
)

@Serializable
data class RouteEvaluation(
    val kind: String,
    val engineSource: String,
    val toolId: String? = null,
    val intent: String? = null,
    val matchedRule: String? = null,
    val targetPackage: String? = null,
    val args: Map<String, String> = emptyMap(),
    val riskTier: RiskTier = RiskTier.READ_ONLY,
    val requiresUnlocked: Boolean = false,
    val decision: String = "escalate",
    val reason: String = "",
    val idempotencyKey: String = "",
    val routeUs: Long = 0,
    val policyUs: Long = 0,
    val rawJson: String = ""
)

@Serializable
data class BenchmarkComparison(
    val iterations: Int,
    val rustP50Us: Long?,
    val rustP95Us: Long?,
    val rustP99Us: Long?,
    val kotlinP50Us: Long,
    val kotlinP95Us: Long,
    val kotlinP99Us: Long,
    val rustLoaded: Boolean
)

@Serializable
data class PendingConfirmation(
    val actionId: String,
    val command: String,
    val toolId: String,
    val riskTier: RiskTier,
    val reason: String,
    val args: Map<String, String>,
    val targetPackage: String?
)
