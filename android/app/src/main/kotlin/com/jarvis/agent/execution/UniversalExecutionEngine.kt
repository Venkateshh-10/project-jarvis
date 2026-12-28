package com.jarvis.agent.execution

import android.content.Context
import com.jarvis.agent.core.ActionReceipt
import com.jarvis.agent.core.CancellationState
import com.jarvis.agent.core.DiagnosticEvent
import com.jarvis.agent.core.PendingConfirmation
import com.jarvis.agent.core.PowerMode
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.data.JarvisDatabase
import com.jarvis.agent.intelligence.IntelligenceRouter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Central Universal Execution Engine coordinating Rust L0 routing, policy enforcement,
 * emergency stop, idempotency suppression, native adapters, audit receipts, and telemetry.
 */
class UniversalExecutionEngine(
    private val context: Context,
    private val db: JarvisDatabase
) {
    @Volatile
    private var emergencyStopped: Boolean = false

    private val _isStopped = MutableStateFlow(false)
    val isStopped: StateFlow<Boolean> = _isStopped.asStateFlow()

    private val _powerMode = MutableStateFlow(PowerMode.BALANCED)
    val powerMode: StateFlow<PowerMode> = _powerMode.asStateFlow()

    private val _recentReceipts = MutableStateFlow<List<ActionReceipt>>(emptyList())
    val recentReceipts: StateFlow<List<ActionReceipt>> = _recentReceipts.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

    init {
        _recentReceipts.value = db.listReceipts(40)
        logEvent("INFO", "ENGINE", "Initialized (Rust native loaded=${RustBridge.isNativeLoaded}, version=${RustBridge.coreVersion()})")
    }

    fun setPowerMode(mode: PowerMode) {
        _powerMode.value = mode
        logEvent("INFO", "POWER", "Adaptive power mode switched to $mode")
    }

    fun triggerEmergencyStop(source: String = "manual"): CancellationState {
        emergencyStopped = true
        _isStopped.value = true
        _pendingConfirmation.value = null
        val (epoch, state) = RustBridge.triggerEmergencyStop()
        logEvent("WARN", "STOP", "EMERGENCY STOP from $source (epoch=$epoch, state=$state)")
        return state
    }

    fun resetEmergencyStop() {
        val epoch = RustBridge.resetEmergencyStop()
        emergencyStopped = false
        _isStopped.value = false
        logEvent("INFO", "STOP", "Emergency stop reset by owner (epoch=$epoch)")
    }

    fun dismissConfirmation() {
        _pendingConfirmation.value = null
    }

    fun confirmPending(): ActionReceipt? {
        val pending = _pendingConfirmation.value ?: return null
        _pendingConfirmation.value = null
        return executeCommand(pending.command, ownerConfirmed = true)
    }

    fun executeCommand(
        rawCommand: String,
        trustLevel: String = "owner_direct",
        ownerConfirmed: Boolean = false
    ): ActionReceipt {
        val startNs = System.nanoTime()
        val actionId = UUID.randomUUID().toString().take(8)
        val snapshot = DeviceProbe.snapshot(context)

        // Adaptive thermal protection: throttle into Battery mode on SEVERE+.
        if (snapshot.thermalStatus >= 3 && _powerMode.value != PowerMode.BATTERY) {
            _powerMode.value = PowerMode.BATTERY
            logEvent("WARN", "THERMAL", "Thermal status ${DeviceProbe.thermalLabel(snapshot.thermalStatus)} — throttled to BATTERY mode")
        }

        if (emergencyStopped) {
            val receipt = buildReceipt(
                actionId = actionId,
                toolId = "policy.emergency_stop",
                command = rawCommand,
                strategy = null,
                source = "out-of-band-stop",
                status = "STOPPED",
                committed = false,
                verified = true,
                cancelState = CancellationState.CANCELLATION_CONFIRMED,
                message = "Blocked: Emergency stop is active. Reset stop to resume.",
                routeUs = 0,
                policyUs = 0,
                execMs = 0,
                totalMs = (System.nanoTime() - startNs) / 1_000_000L,
                idemKey = ""
            )
            persistReceipt(receipt)
            return receipt
        }

        // Level 0 Rust routing + independent authorization kernel (single JNI crossing).
        val eval = RustBridge.routeAndEvaluate(
            command = rawCommand,
            trustLevel = trustLevel,
            profile = snapshot.activeProfile,
            deviceLocked = snapshot.isDeviceLocked,
            ownerConfirmed = ownerConfirmed
        )

        if (eval.kind == "emergency_stop") {
            val state = triggerEmergencyStop("voice/text stop phrase")
            val receipt = buildReceipt(
                actionId, "policy.emergency_stop", rawCommand, null, eval.engineSource,
                "STOPPED", false, true, state, eval.reason, eval.routeUs, eval.policyUs, 0,
                (System.nanoTime() - startNs) / 1_000_000L, ""
            )
            persistReceipt(receipt)
            return receipt
        }

        if (eval.kind == "escalate") {
            val escalationMsg = IntelligenceRouter.explainEscalation(rawCommand, _powerMode.value)
            logEvent("INFO", "ROUTER", "L0 miss -> escalated (${eval.reason})")
            val receipt = buildReceipt(
                actionId, "router.escalate", rawCommand, null, eval.engineSource,
                "ESCALATED", false, false, CancellationState.NONE, escalationMsg,
                eval.routeUs, eval.policyUs, 0, (System.nanoTime() - startNs) / 1_000_000L, ""
            )
            persistReceipt(receipt)
            return receipt
        }

        when (eval.decision) {
            "deny" -> {
                logEvent("WARN", "POLICY", "Denied ${eval.toolId}: ${eval.reason}")
                val receipt = buildReceipt(
                    actionId, eval.toolId ?: "unknown", rawCommand, null, eval.engineSource,
                    "DENIED", false, true, CancellationState.NONE, "Policy denied: ${eval.reason}",
                    eval.routeUs, eval.policyUs, 0, (System.nanoTime() - startNs) / 1_000_000L, eval.idempotencyKey
                )
                persistReceipt(receipt)
                return receipt
            }
            "require_confirmation" -> {
                val toolId = eval.toolId ?: "unknown"
                _pendingConfirmation.value = PendingConfirmation(
                    actionId = actionId,
                    command = rawCommand,
                    toolId = toolId,
                    riskTier = eval.riskTier,
                    reason = eval.reason,
                    args = eval.args,
                    targetPackage = eval.targetPackage
                )
                logEvent("INFO", "POLICY", "Awaiting owner confirmation for $toolId")
                val receipt = buildReceipt(
                    actionId, toolId, rawCommand, null, eval.engineSource,
                    "AWAITING_CONFIRMATION", false, false, CancellationState.NONE,
                    "Confirmation required: ${eval.reason}",
                    eval.routeUs, eval.policyUs, 0, (System.nanoTime() - startNs) / 1_000_000L, eval.idempotencyKey
                )
                persistReceipt(receipt)
                return receipt
            }
        }

        // Duplicate-action suppression for mutating external/high-risk actions.
        if (eval.idempotencyKey.isNotBlank() &&
            eval.riskTier.ordinal >= 2 &&
            db.hasIdempotencyKey(eval.idempotencyKey)
        ) {
            val receipt = buildReceipt(
                actionId, eval.toolId ?: "unknown", rawCommand, null, eval.engineSource,
                "DUPLICATE_SUPPRESSED", false, true, CancellationState.NONE,
                "Duplicate action prevented (idempotency key already committed).",
                eval.routeUs, eval.policyUs, 0, (System.nanoTime() - startNs) / 1_000_000L, eval.idempotencyKey
            )
            persistReceipt(receipt)
            return receipt
        }

        // Final stop gate immediately before dispatch.
        if (emergencyStopped) {
            val receipt = buildReceipt(
                actionId, eval.toolId ?: "unknown", rawCommand, null, eval.engineSource,
                "STOPPED", false, true, CancellationState.CANCELLATION_CONFIRMED,
                "Cancelled before dispatch.", eval.routeUs, eval.policyUs, 0,
                (System.nanoTime() - startNs) / 1_000_000L, eval.idempotencyKey
            )
            persistReceipt(receipt)
            return receipt
        }

        val execStartNs = System.nanoTime()
        val adapterResult = CapabilityAdapters.execute(
            context = context,
            toolId = eval.toolId ?: "unknown",
            args = eval.args,
            targetPackage = eval.targetPackage
        )
        val execMs = (System.nanoTime() - execStartNs) / 1_000_000L
        val totalMs = (System.nanoTime() - startNs) / 1_000_000L

        if (adapterResult.committed && eval.idempotencyKey.isNotBlank() && eval.riskTier.ordinal >= 2) {
            db.recordIdempotencyKey(eval.idempotencyKey, eval.toolId ?: "unknown", actionId)
        }

        val receipt = buildReceipt(
            actionId = actionId,
            toolId = eval.toolId ?: "unknown",
            command = rawCommand,
            strategy = adapterResult.strategy,
            source = eval.engineSource,
            status = if (adapterResult.ok) "OK" else "FAILED",
            committed = adapterResult.committed,
            verified = adapterResult.verified,
            cancelState = CancellationState.NONE,
            message = RustBridge.redact(adapterResult.message),
            routeUs = eval.routeUs,
            policyUs = eval.policyUs,
            execMs = execMs,
            totalMs = totalMs,
            idemKey = eval.idempotencyKey
        )
        persistReceipt(receipt)
        logEvent(
            if (adapterResult.ok) "INFO" else "ERROR",
            "EXEC",
            "${receipt.toolId} [${receipt.status}] route=${receipt.routeUs}us exec=${receipt.execMs}ms (${receipt.engineSource})"
        )
        return receipt
    }

    fun logEvent(level: String, tag: String, message: String) {
        val redacted = RustBridge.redact(message)
        val evt = DiagnosticEvent(System.currentTimeMillis(), level, tag, redacted)
        _events.value = (listOf(evt) + _events.value).take(200)
    }

    private fun persistReceipt(receipt: ActionReceipt) {
        db.recordReceipt(receipt)
        _recentReceipts.value = listOf(receipt) + _recentReceipts.value.take(49)
    }

    private fun buildReceipt(
        actionId: String,
        toolId: String,
        command: String,
        strategy: com.jarvis.agent.core.ExecutionStrategy?,
        source: String,
        status: String,
        committed: Boolean,
        verified: Boolean,
        cancelState: CancellationState,
        message: String,
        routeUs: Long,
        policyUs: Long,
        execMs: Long,
        totalMs: Long,
        idemKey: String
    ) = ActionReceipt(
        actionId = actionId,
        toolId = toolId,
        inputCommand = RustBridge.redact(command),
        strategyUsed = strategy,
        engineSource = source,
        status = status,
        committed = committed,
        verified = verified,
        cancellationState = cancelState,
        message = message,
        routeUs = routeUs,
        policyUs = policyUs,
        execMs = execMs,
        totalMs = totalMs,
        idempotencyKey = idemKey,
        timestampMs = System.currentTimeMillis()
    )
}
