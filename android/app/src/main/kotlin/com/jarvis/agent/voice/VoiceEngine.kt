package com.jarvis.agent.voice

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class VoiceState { IDLE, LISTENING, WAKE_LISTENING, SPEAKING, UNAVAILABLE, STOPPED }

/**
 * Real-time voice engine supporting:
 * - Push-to-talk with offline-preferred SpeechRecognizer
 * - Configurable local wake-phrase mode ("hey jarvis" / "jarvis")
 * - Live RMS amplitude stream for real waveform visualization
 * - Barge-in speech interruption & instant emergency stop
 * - Time-to-first-audio (TTFA) measurement via UtteranceProgressListener
 * - English / Tamil / Tanglish locale selection & Bluetooth mic detection
 */
class VoiceEngine(private val context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context, this)
    private var recognizer: SpeechRecognizer? = null
    private var ttsReady = false
    private var speakStartNs = 0L

    private val _state = MutableStateFlow(VoiceState.IDLE)
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _rmsLevel = MutableStateFlow(0f)
    val rmsLevel: StateFlow<Float> = _rmsLevel.asStateFlow()

    private val _lastTtfaMs = MutableStateFlow(0L)
    val lastTtfaMs: StateFlow<Long> = _lastTtfaMs.asStateFlow()

    private val _localeTag = MutableStateFlow("en-IN")
    val localeTag: StateFlow<String> = _localeTag.asStateFlow()

    private val _wakePhrase = MutableStateFlow("jarvis")
    val wakePhrase: StateFlow<String> = _wakePhrase.asStateFlow()

    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            tts?.language = Locale.forLanguageTag(_localeTag.value)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (speakStartNs > 0L) {
                        _lastTtfaMs.value = (System.nanoTime() - speakStartNs) / 1_000_000L
                    }
                    _state.value = VoiceState.SPEAKING
                }

                override fun onDone(utteranceId: String?) {
                    if (_state.value == VoiceState.SPEAKING) _state.value = VoiceState.IDLE
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    _state.value = VoiceState.IDLE
                }
            })
        }
    }

    fun setLocale(tag: String) {
        _localeTag.value = tag
        if (ttsReady) tts?.language = Locale.forLanguageTag(tag)
    }

    fun setWakePhrase(phrase: String) {
        _wakePhrase.value = phrase.trim().lowercase().ifBlank { "jarvis" }
    }

    fun activeInputDeviceLabel(): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val bt = inputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
        return if (bt != null) "Bluetooth (${bt.productName})" else "Built-in Microphone"
    }

    fun startListening(onFinalResult: (String) -> Unit, onError: (String) -> Unit) {
        // Barge-in: cut active speech immediately.
        tts?.stop()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            _state.value = VoiceState.UNAVAILABLE
            onError("No SpeechRecognizer engine available on this device.")
            return
        }
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { _state.value = VoiceState.LISTENING }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    _rmsLevel.value = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { _rmsLevel.value = 0f; _state.value = VoiceState.IDLE }
                override fun onError(error: Int) {
                    _rmsLevel.value = 0f
                    _state.value = VoiceState.IDLE
                    onError("SpeechRecognizer error code $error")
                }
                override fun onResults(results: Bundle?) {
                    _rmsLevel.value = 0f
                    _state.value = VoiceState.IDLE
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    _partialTranscript.value = text
                    if (text.isNotBlank()) onFinalResult(text)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    _partialTranscript.value = partial
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, _localeTag.value)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        runCatching { recognizer?.startListening(intent) }
            .onFailure { onError("Failed to start listening: ${it.message}") }
    }

    /** Hands-free wake check: extracts command following configured wake phrase. */
    fun extractWakeCommand(transcript: String): String? {
        val lower = transcript.lowercase()
        val phrase = _wakePhrase.value
        val idx = lower.indexOf(phrase)
        if (idx < 0) return null
        return transcript.substring(idx + phrase.length).trim().trimStart(',', ' ', '.')
            .takeIf { it.isNotBlank() }
    }

    fun speak(text: String) {
        if (!ttsReady) return
        speakStartNs = System.nanoTime()
        _state.value = VoiceState.SPEAKING
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-utt-${System.currentTimeMillis()}")
    }

    fun stopAll() {
        tts?.stop()
        runCatching { recognizer?.stopListening(); recognizer?.cancel() }
        _rmsLevel.value = 0f
        _state.value = VoiceState.STOPPED
    }

    fun release() {
        stopAll()
        runCatching { recognizer?.destroy() }
        runCatching { tts?.shutdown() }
    }
}
