package com.jarvis.agent.overlay

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.intelligence.ModelManager
import com.jarvis.agent.intelligence.NativeLlamaEngine
import com.jarvis.agent.services.JarvisAccessibilityService
import com.jarvis.agent.voice.SherpaVoiceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class OverlayPhase {
    COLLAPSED,
    LISTENING,
    THINKING,
    ACTING,
    SPEAKING,
    STOPPED,
    NEEDS_PERMISSION
}

data class OverlaySnapshot(
    val phase: OverlayPhase = OverlayPhase.COLLAPSED,
    val statusText: String = "",
    val micOpen: Boolean = false,
    val rmsLevel: Float = 0f,
    val lastTapToListenMs: Long = -1L,
    val lastFirstActionMs: Long = -1L,
    val lastInterruptMs: Long = -1L,
    val sessionActive: Boolean = false
)

data class AssistantReadiness(
    val micGranted: Boolean,
    val overlayGranted: Boolean,
    val accessibilityGranted: Boolean,
    val voiceReady: Boolean,
    val llmInstalled: Boolean,
    val label: String,
    val isReady: Boolean
)

/**
 * Persistent Skydive-style session controller for JARVIS LIVE.
 *
 * Key behavior (mandatory UX contract):
 *  - Tap #1 on orb -> instant expand + live streaming English STT.
 *  - Continuous listening ACROSS APPS and AFTER tasks finish ("Done • Listening...")
 *    with NO auto-timeout!
 *  - Only a second tap OR spoken "stop" / "cancel" / "abort" stops the session & collapses.
 *  - Truthful readiness reporting (never claims "Ready" when permissions or voice assets are missing).
 *  - Automatically lazy-loads installed Qwen2.5 weights so users never tap "Load".
 */
class SkydiveSessionController(
    private val context: Context,
    private val engine: UniversalExecutionEngine,
    private val sherpaVoice: SherpaVoiceEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val modelManager = ModelManager(context)

    private val _state = MutableStateFlow(OverlaySnapshot())
    val state: StateFlow<OverlaySnapshot> = _state.asStateFlow()

    @Volatile
    private var activeTaskJob: Job? = null

    @Volatile
    private var transientCollapseJob: Job? = null

    @Volatile
    private var stepObserverJob: Job? = null

    @Volatile
    private var lastFinalTranscriptAtNs: Long = 0L

    @Volatile
    private var recordedFirstActionForTurn: Boolean = false

    @Volatile
    private var prewarmed: Boolean = false

    fun checkReadiness(): AssistantReadiness {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlay = Settings.canDrawOverlays(context)
        val a11y = JarvisAccessibilityService.instance != null
        val voice = sherpaVoice.findSttDir() != null
        val llmSpec = modelManager.catalog().firstOrNull()
        val llm = llmSpec != null && modelManager.isInstalled(llmSpec)
        val label = when {
            !mic -> "Mic permission needed"
            !overlay -> "Overlay permission needed"
            !voice -> "Offline voice missing"
            !a11y -> "App control off"
            !llm -> "Ready • Basic offline"
            else -> "Ready"
        }
        return AssistantReadiness(
            micGranted = mic,
            overlayGranted = overlay,
            accessibilityGranted = a11y,
            voiceReady = voice,
            llmInstalled = llm,
            label = label,
            isReady = mic && overlay && voice
        )
    }

    /** Pre-warms offline STT/TTS/ack cache and llama.so WITHOUT opening the microphone. */
    fun prewarmModelsIdle() {
        if (prewarmed) return
        prewarmed = true
        scope.launch {
            runCatching { NativeLlamaEngine.isNativeLibLoaded }
            if (sherpaVoice.findSttDir() != null) {
                sherpaVoice.ensureRecognizerLoaded()
            }
            if (sherpaVoice.findTtsDir() != null) {
                sherpaVoice.ensureTtsLoaded()
                sherpaVoice.warmAckCache()
            }
        }
    }

    /** Primary orb/pill tap entrypoint: ONE TAP to start persistent listening, SECOND TAP to stop. */
    fun onOverlayTap(): OverlayPhase {
        val current = _state.value.phase
        return if (current == OverlayPhase.COLLAPSED || current == OverlayPhase.NEEDS_PERMISSION) {
            startSession()
        } else {
            stopSession("overlay_second_tap")
            OverlayPhase.STOPPED
        }
    }

    fun startSession(): OverlayPhase {
        transientCollapseJob?.cancel()
        activeTaskJob?.cancel()

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            _state.value = _state.value.copy(
                phase = OverlayPhase.NEEDS_PERMISSION,
                statusText = "Mic permission needed",
                micOpen = false,
                rmsLevel = 0f,
                sessionActive = false
            )
            scheduleTransientCollapse(1600L)
            return OverlayPhase.NEEDS_PERMISSION
        }

        val tapStartNs = System.nanoTime()
        if (engine.isStopped.value) engine.resetEmergencyStop()

        _state.value = _state.value.copy(
            phase = OverlayPhase.LISTENING,
            statusText = "Listening...",
            micOpen = true,
            rmsLevel = 0f,
            sessionActive = true
        )

        startStepObserver()

        scope.launch {
            if (sherpaVoice.findSttDir() == null) {
                _state.value = _state.value.copy(
                    phase = OverlayPhase.NEEDS_PERMISSION,
                    statusText = "Download voice in Setup",
                    micOpen = false,
                    sessionActive = false
                )
                scheduleTransientCollapse(1800L)
                return@launch
            }
            sherpaVoice.ensureRecognizerLoaded()
            if (_state.value.phase != OverlayPhase.LISTENING) return@launch

            sherpaVoice.startLiveStreamingCapture(
                useWakeWord = false,
                enableAec = true,
                onCaptureReady = {
                    val tapToListenMs = (System.nanoTime() - tapStartNs) / 1_000_000L
                    _state.value = _state.value.copy(
                        lastTapToListenMs = tapToListenMs,
                        micOpen = true
                    )
                    engine.logEvent("INFO", "JARVIS_LIVE", "Tap-to-listening ready in ${tapToListenMs}ms")
                },
                onRms = { rms ->
                    val p = _state.value.phase
                    if (p == OverlayPhase.LISTENING || p == OverlayPhase.SPEAKING) {
                        _state.value = _state.value.copy(rmsLevel = rms)
                    }
                },
                onPartial = { partial ->
                    if (SkydiveTextUtils.isSpokenStop(partial, isPartial = true)) {
                        stopSession("spoken_stop_partial")
                        return@startLiveStreamingCapture
                    }
                    if (_state.value.phase == OverlayPhase.SPEAKING) {
                        sherpaVoice.cancelSpeechOnly()
                        _state.value = _state.value.copy(phase = OverlayPhase.LISTENING)
                    }
                    if (_state.value.phase == OverlayPhase.LISTENING) {
                        _state.value = _state.value.copy(statusText = partial.take(64))
                    }
                },
                onWake = {},
                onFinal = { heard ->
                    handleTranscript(heard)
                },
                onError = { err ->
                    _state.value = _state.value.copy(
                        phase = OverlayPhase.STOPPED,
                        statusText = err.take(40),
                        micOpen = false,
                        rmsLevel = 0f,
                        sessionActive = false
                    )
                    scheduleTransientCollapse(1600L)
                }
            )
        }
        return OverlayPhase.LISTENING
    }

    /**
     * Handles a recognized English transcript continuously across apps.
     * NEVER auto-collapses on completion: returns to LISTENING ("Done • Listening...")
     * until the owner explicitly taps again or says "stop".
     */
    fun handleTranscript(rawTranscript: String) {
        val text = rawTranscript.trim()
        if (text.isEmpty()) return

        if (SkydiveTextUtils.isSpokenStop(text, isPartial = false)) {
            stopSession("spoken_stop")
            return
        }

        transientCollapseJob?.cancel()
        if (activeTaskJob?.isActive == true || _state.value.phase == OverlayPhase.SPEAKING) {
            sherpaVoice.cancelSpeechOnly()
            if (NativeLlamaEngine.isModelLoaded()) {
                NativeLlamaEngine.cancelGeneration()
            }
            activeTaskJob?.cancel()
            engine.logEvent("INFO", "JARVIS_LIVE", "Interrupted prior turn for new instruction")
        }

        if (engine.isStopped.value) engine.resetEmergencyStop()

        lastFinalTranscriptAtNs = System.nanoTime()
        recordedFirstActionForTurn = false

        _state.value = _state.value.copy(
            phase = OverlayPhase.THINKING,
            statusText = text.take(42),
            sessionActive = true
        )

        activeTaskJob = scope.launch {
            try {
                // Execute immediately via L0/L1 fast path (<20ms); lazy-load LLM only if escalated in UniversalExecutionEngine.
                val receipt = engine.executeSmart(text)
                if (!recordedFirstActionForTurn) {
                    val actionMs = (System.nanoTime() - lastFinalTranscriptAtNs) / 1_000_000L
                    _state.value = _state.value.copy(lastFirstActionMs = actionMs)
                    recordedFirstActionForTurn = true
                }

                if (receipt.status == "STOPPED") {
                    stopSession("engine_stopped")
                    return@launch
                }

                val spoken = when (receipt.status) {
                    "AWAITING_CONFIRMATION" -> "Approval needed before executing ${receipt.toolId.replace('.', ' ')}."
                    else -> SkydiveTextUtils.toNaturalSpeech(receipt.message, maxChars = 190)
                }

                _state.value = _state.value.copy(
                    phase = OverlayPhase.SPEAKING,
                    statusText = spoken.take(46).ifBlank { "Done" },
                    rmsLevel = 0.6f
                )

                val playOk = sherpaVoice.findTtsDir() != null
                if (playOk && spoken.isNotBlank()) {
                    sherpaVoice.synthesizeDetailed(spoken, playAudio = true)
                }

                if (_state.value.phase == OverlayPhase.STOPPED) return@launch

                // PERSISTENT LISTENING (NO AUTO-TIMEOUT): stays active across apps until explicit STOP!
                if (_state.value.sessionActive && !engine.isStopped.value) {
                    _state.value = _state.value.copy(
                        phase = OverlayPhase.LISTENING,
                        statusText = if (receipt.status == "AWAITING_CONFIRMATION") "Approval needed • Listening..." else "Done • Listening...",
                        rmsLevel = 0f
                    )
                }
            } catch (_: CancellationException) {
                // Replaced by a new spoken instruction or explicit stop.
            } catch (ex: Exception) {
                engine.logEvent("ERROR", "JARVIS_LIVE", "Turn failed: ${ex.message}")
                if (_state.value.sessionActive && !engine.isStopped.value) {
                    _state.value = _state.value.copy(
                        phase = OverlayPhase.LISTENING,
                        statusText = "Couldn't do that • Listening...",
                        rmsLevel = 0f
                    )
                }
            }
        }
    }

    /** Immediately stops mic, TTS, LLM inference, active task, and agent dispatch, then collapses. */
    fun stopSession(source: String = "manual"): Long {
        val t0 = System.nanoTime()
        transientCollapseJob?.cancel()
        activeTaskJob?.cancel()
        activeTaskJob = null

        val silenceMs = sherpaVoice.stopAll()
        if (NativeLlamaEngine.isModelLoaded()) {
            NativeLlamaEngine.cancelGeneration()
        }
        val cancelState = engine.triggerEmergencyStop(source)
        val interruptMs = (System.nanoTime() - t0) / 1_000_000L

        _state.value = _state.value.copy(
            phase = OverlayPhase.STOPPED,
            statusText = "Stopped",
            micOpen = false,
            rmsLevel = 0f,
            lastInterruptMs = interruptMs,
            sessionActive = false
        )
        engine.logEvent("WARN", "JARVIS_LIVE", "Stopped ($source) in ${interruptMs}ms (silence=${silenceMs}ms, state=$cancelState)")
        scheduleTransientCollapse(460L)
        return interruptMs
    }

    fun collapseNow() {
        transientCollapseJob?.cancel()
        stepObserverJob?.cancel()
        sherpaVoice.stopAll()
        _state.value = _state.value.copy(
            phase = OverlayPhase.COLLAPSED,
            statusText = "",
            micOpen = false,
            rmsLevel = 0f,
            sessionActive = false
        )
    }

    private fun startStepObserver() {
        stepObserverJob?.cancel()
        stepObserverJob = scope.launch {
            var lastCount = 0
            engine.agentSteps.collect { steps ->
                if (steps.isEmpty()) {
                    lastCount = 0
                    return@collect
                }
                if (steps.size <= lastCount) return@collect
                lastCount = steps.size
                val latest = steps.last()
                val cur = _state.value.phase
                if (cur == OverlayPhase.COLLAPSED || cur == OverlayPhase.STOPPED) return@collect

                val friendly = SkydiveTextUtils.friendlyStepLabel(latest.phase, latest.detail)
                val nextPhase = when (latest.phase) {
                    "ACT", "VERIFY" -> {
                        if (!recordedFirstActionForTurn && lastFinalTranscriptAtNs > 0L) {
                            val actionMs = (System.nanoTime() - lastFinalTranscriptAtNs) / 1_000_000L
                            recordedFirstActionForTurn = true
                            _state.value = _state.value.copy(lastFirstActionMs = actionMs)
                        }
                        OverlayPhase.ACTING
                    }
                    "OBSERVE", "PLAN", "AUTHORIZE", "RECOVER" -> OverlayPhase.THINKING
                    else -> cur
                }
                _state.value = _state.value.copy(
                    phase = nextPhase,
                    statusText = friendly
                )
            }
        }
    }

    private fun scheduleTransientCollapse(delayMs: Long) {
        transientCollapseJob?.cancel()
        transientCollapseJob = scope.launch {
            delay(delayMs)
            collapseNow()
        }
    }
}
