package com.jarvis.agent.overlay

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.intelligence.NativeLlamaEngine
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

/**
 * Single real-time session controller powering the Skydive-style One-Tap floating pill.
 * Connects directly to existing SherpaVoiceEngine + UniversalExecutionEngine + AgentLoop +
 * NativeLlamaEngine + WebIntelligence (zero parallel or mocked subsystems).
 *
 * Interaction contract:
 *  - Tap #1 on orb -> instant expand + live streaming English STT (no menus, no keyboard, no submit).
 *  - Interactive while working -> speaking a new instruction or "stop" interrupts mid-task.
 *  - Tap #2 on pill OR spoken "stop" -> immediate halt (<100ms silence + dispatch stop) -> collapse.
 *  - Natural completion -> speaks reply -> brief follow-up window -> closes mic & collapses.
 */
class SkydiveSessionController(
    private val context: Context,
    private val engine: UniversalExecutionEngine,
    private val sherpaVoice: SherpaVoiceEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(OverlaySnapshot())
    val state: StateFlow<OverlaySnapshot> = _state.asStateFlow()

    @Volatile
    private var activeTaskJob: Job? = null

    @Volatile
    private var autoCollapseJob: Job? = null

    @Volatile
    private var stepObserverJob: Job? = null

    @Volatile
    private var lastFinalTranscriptAtNs: Long = 0L

    @Volatile
    private var recordedFirstActionForTurn: Boolean = false

    @Volatile
    private var prewarmed: Boolean = false

    /** Pre-warms offline STT/TTS + instant ack cache WITHOUT opening the microphone. */
    fun prewarmModelsIdle() {
        if (prewarmed) return
        prewarmed = true
        scope.launch {
            // Touch NativeLlamaEngine off the stop hot path so emergency stop never pays cold dlopen cost.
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

    /** Primary orb/pill tap entrypoint: ONE TAP to start, SECOND TAP to stop & collapse. */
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
        autoCollapseJob?.cancel()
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
            scheduleCollapse(1600L)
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

        // Ensure offline STT is ready; fast no-op when already pre-warmed.
        scope.launch {
            if (sherpaVoice.findSttDir() == null) {
                _state.value = _state.value.copy(
                    phase = OverlayPhase.NEEDS_PERMISSION,
                    statusText = "Install offline STT",
                    micOpen = false,
                    sessionActive = false
                )
                scheduleCollapse(1800L)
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
                    engine.logEvent("INFO", "SKYDIVE", "One-tap listening ready in ${tapToListenMs}ms")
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
                    // User began speaking mid-TTS or mid-task -> immediately silence TTS for natural barge-in!
                    if (_state.value.phase == OverlayPhase.SPEAKING) {
                        sherpaVoice.cancelSpeechOnly()
                        _state.value = _state.value.copy(phase = OverlayPhase.LISTENING)
                    }
                    if (_state.value.phase == OverlayPhase.LISTENING) {
                        autoCollapseJob?.cancel()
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
                    scheduleCollapse(1600L)
                }
            )
        }
        return OverlayPhase.LISTENING
    }

    /**
     * Handles a recognized English transcript (also invoked directly by instrumentation tests
     * to measure real end-to-end execution, barge-in replacement, and interruption).
     */
    fun handleTranscript(rawTranscript: String) {
        val text = rawTranscript.trim()
        if (text.isEmpty()) return

        if (SkydiveTextUtils.isSpokenStop(text, isPartial = false)) {
            stopSession("spoken_stop")
            return
        }

        // Barge-in / new instruction mid-task: cancel prior speech + LLM + coroutine cleanly.
        autoCollapseJob?.cancel()
        if (activeTaskJob?.isActive == true || _state.value.phase == OverlayPhase.SPEAKING) {
            sherpaVoice.cancelSpeechOnly()
            NativeLlamaEngine.cancelGeneration()
            activeTaskJob?.cancel()
            engine.logEvent("INFO", "SKYDIVE", "Interrupted prior turn for new instruction")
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
                // Fast cached audible ack only when running live voice (never delays L0 dispatch).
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
                    statusText = spoken.take(48).ifBlank { "Done" },
                    rmsLevel = 0.6f
                )

                val playOk = sherpaVoice.findTtsDir() != null
                if (playOk && spoken.isNotBlank()) {
                    sherpaVoice.synthesizeDetailed(spoken, playAudio = true)
                }

                if (_state.value.phase == OverlayPhase.STOPPED) return@launch

                // Natural brief follow-up window before closing mic & collapsing orb to save battery.
                if (_state.value.micOpen && !engine.isStopped.value) {
                    _state.value = _state.value.copy(
                        phase = OverlayPhase.LISTENING,
                        statusText = "Anything else?",
                        rmsLevel = 0f
                    )
                    scheduleCollapse(2_600L)
                } else {
                    collapseNow()
                }
            } catch (_: CancellationException) {
                // Replaced by a new instruction or stopped cleanly.
            } catch (ex: Exception) {
                engine.logEvent("ERROR", "SKYDIVE", "Turn failed: ${ex.message}")
                _state.value = _state.value.copy(
                    phase = OverlayPhase.STOPPED,
                    statusText = "Couldn't complete that",
                    rmsLevel = 0f
                )
                scheduleCollapse(1_100L)
            }
        }
    }

    /** Immediately stops mic, TTS, LLM inference, active task, and agent dispatch. */
    fun stopSession(source: String = "manual"): Long {
        val t0 = System.nanoTime()
        autoCollapseJob?.cancel()
        activeTaskJob?.cancel()
        activeTaskJob = null

        val silenceMs = sherpaVoice.stopAll()
        val tLlama = System.nanoTime()
        if (NativeLlamaEngine.isModelLoaded()) {
            NativeLlamaEngine.cancelGeneration()
        }
        val llamaMs = (System.nanoTime() - tLlama) / 1_000_000L
        val tEng = System.nanoTime()
        val cancelState = engine.triggerEmergencyStop(source)
        val engMs = (System.nanoTime() - tEng) / 1_000_000L
        val interruptMs = (System.nanoTime() - t0) / 1_000_000L

        _state.value = _state.value.copy(
            phase = OverlayPhase.STOPPED,
            statusText = "Stopped",
            micOpen = false,
            rmsLevel = 0f,
            lastInterruptMs = interruptMs,
            sessionActive = false
        )
        engine.logEvent("WARN", "SKYDIVE", "Stopped ($source) in ${interruptMs}ms (silence=${silenceMs}ms, llama=${llamaMs}ms, engine=${engMs}ms, state=$cancelState)")
        scheduleCollapse(480L)
        return interruptMs
    }

    fun collapseNow() {
        autoCollapseJob?.cancel()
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

    private fun scheduleCollapse(delayMs: Long) {
        autoCollapseJob?.cancel()
        autoCollapseJob = scope.launch {
            delay(delayMs)
            collapseNow()
        }
    }
}
