package com.jarvis.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * 100% offline Sherpa-ONNX voice pipeline (no Google Services, no network required):
 * - Offline KeywordSpotter (wake word detection on raw 16 kHz PCM)
 * - Offline OnlineRecognizer (streaming Zipformer STT on raw 16 kHz PCM)
 * - Offline OfflineTts (Piper VITS neural synthesis with AudioTrack PCM playback & instant barge-in)
 */
class SherpaVoiceEngine(private val context: Context) {

    private var recognizer: OnlineRecognizer? = null
    private var keywordSpotter: KeywordSpotter? = null
    private var offlineTts: OfflineTts? = null
    private var activeTrack: AudioTrack? = null
    private var captureThread: Thread? = null
    private val capturing = AtomicBoolean(false)
    private val stopTts = AtomicBoolean(false)

    fun voiceModelsRoot(): File =
        context.getExternalFilesDir("voice")?.takeIf { it.exists() }
            ?: File(context.filesDir, "voice").apply { mkdirs() }

    fun statusSummary(): String {
        val sttOk = findSttDir() != null
        val kwsOk = findKwsDir() != null
        val ttsOk = findTtsDir() != null
        return "Sherpa-ONNX 2.0.4: STT=${if (sttOk) "READY" else "NO_MODEL"} | KWS=${if (kwsOk) "READY" else "NO_MODEL"} | TTS=${if (ttsOk) "READY" else "NO_MODEL"}"
    }

    private fun findSubdir(prefix: String): File? {
        val candidates = listOfNotNull(context.getExternalFilesDir("voice"), File(context.filesDir, "voice"))
        for (root in candidates) {
            if (!root.exists()) continue
            root.listFiles()?.firstOrNull { it.isDirectory && it.name.startsWith(prefix) }?.let { return it }
        }
        return null
    }

    fun findSttDir(): File? = findSubdir("sherpa-onnx-streaming-zipformer")
    fun findKwsDir(): File? = findSubdir("sherpa-onnx-kws-zipformer")
    fun findTtsDir(): File? = findSubdir("vits-ljs") ?: findSubdir("vits-")

    @Volatile
    var lastError: String? = null
        private set

    fun ensureRecognizerLoaded(): Boolean {
        if (recognizer != null) return true
        val dir = findSttDir() ?: run { lastError = "STT dir missing"; return false }
        val enc = dir.listFiles()?.firstOrNull { it.name.startsWith("encoder") && it.name.endsWith(".int8.onnx") }
            ?: dir.listFiles()?.firstOrNull { it.name.startsWith("encoder") && it.name.endsWith(".onnx") }
            ?: run { lastError = "STT encoder missing"; return false }
        val dec = dir.listFiles()?.firstOrNull { it.name.startsWith("decoder") && it.name.endsWith(".int8.onnx") }
            ?: dir.listFiles()?.firstOrNull { it.name.startsWith("decoder") && it.name.endsWith(".onnx") }
            ?: run { lastError = "STT decoder missing"; return false }
        val join = dir.listFiles()?.firstOrNull { it.name.startsWith("joiner") && it.name.endsWith(".int8.onnx") }
            ?: dir.listFiles()?.firstOrNull { it.name.startsWith("joiner") && it.name.endsWith(".onnx") }
            ?: run { lastError = "STT joiner missing"; return false }
        val tokens = File(dir, "tokens.txt")
        if (!tokens.exists()) { lastError = "STT tokens.txt missing"; return false }

        return runCatching {
            val config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = enc.absolutePath,
                        decoder = dec.absolutePath,
                        joiner = join.absolutePath
                    ),
                    tokens = tokens.absolutePath,
                    numThreads = 2,
                    debug = false,
                    modelType = "zipformer"
                ),
                enableEndpoint = true,
                decodingMethod = "greedy_search"
            )
            recognizer = OnlineRecognizer(assetManager = null, config = config)
            true
        }.getOrElse { ex ->
            lastError = "STT load error: ${ex::class.java.simpleName}: ${ex.message}"
            false
        }
    }

    fun ensureKwsLoaded(): Boolean {
        if (keywordSpotter != null) return true
        val dir = findKwsDir() ?: run { lastError = "KWS dir missing"; return false }
        val enc = dir.listFiles()?.firstOrNull { it.name.startsWith("encoder") && it.name.endsWith(".int8.onnx") }
            ?: dir.listFiles()?.firstOrNull { it.name.startsWith("encoder") && it.name.endsWith(".onnx") }
            ?: run { lastError = "KWS encoder missing"; return false }
        val dec = dir.listFiles()?.firstOrNull { it.name.startsWith("decoder") && it.name.endsWith(".int8.onnx") }
            ?: dir.listFiles()?.firstOrNull { it.name.startsWith("decoder") && it.name.endsWith(".onnx") }
            ?: run { lastError = "KWS decoder missing"; return false }
        val join = dir.listFiles()?.firstOrNull { it.name.startsWith("joiner") && it.name.endsWith(".int8.onnx") }
            ?: dir.listFiles()?.firstOrNull { it.name.startsWith("joiner") && it.name.endsWith(".onnx") }
            ?: run { lastError = "KWS joiner missing"; return false }
        val tokens = File(dir, "tokens.txt")
        val kwFile = File(dir, "keywords.txt")
        if (!tokens.exists() || !kwFile.exists()) { lastError = "KWS tokens/keywords missing"; return false }

        return runCatching {
            val config = KeywordSpotterConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = enc.absolutePath,
                        decoder = dec.absolutePath,
                        joiner = join.absolutePath
                    ),
                    tokens = tokens.absolutePath,
                    numThreads = 1,
                    debug = false,
                    modelType = "zipformer2"
                ),
                keywordsFile = kwFile.absolutePath
            )
            keywordSpotter = KeywordSpotter(assetManager = null, config = config)
            true
        }.getOrElse { ex ->
            lastError = "KWS load error: ${ex::class.java.simpleName}: ${ex.message}"
            false
        }
    }

    fun ensureTtsLoaded(): Boolean {
        if (offlineTts != null) return true
        val dir = findTtsDir() ?: run { lastError = "TTS dir missing"; return false }
        val model = dir.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }
            ?: run { lastError = "TTS onnx missing in ${dir.absolutePath}"; return false }
        val tokens = File(dir, "tokens.txt")
        val lexicon = File(dir, "lexicon.txt")
        if (!tokens.exists()) { lastError = "TTS tokens.txt missing"; return false }

        return runCatching {
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = model.absolutePath,
                        lexicon = if (lexicon.exists()) lexicon.absolutePath else "",
                        tokens = tokens.absolutePath
                    ),
                    numThreads = 2,
                    debug = false
                )
            )
            offlineTts = OfflineTts(assetManager = null, config = config)
            true
        }.getOrElse { ex ->
            lastError = "TTS load error: ${ex::class.java.simpleName}: ${ex.message}"
            false
        }
    }

    /** Runs offline streaming STT on raw PCM float samples (for deterministic file/test verification & live mic). */
    suspend fun transcribePcmSamples(samples: FloatArray): Pair<String, Long> = withContext(Dispatchers.IO) {
        if (!ensureRecognizerLoaded()) return@withContext "" to 0L
        val rec = recognizer ?: return@withContext "" to 0L
        val t0 = System.nanoTime()
        val stream = rec.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            val text = rec.getResult(stream).text.trim()
            val ms = (System.nanoTime() - t0) / 1_000_000L
            text to ms
        } finally {
            stream.release()
        }
    }

    /** Synthesizes speech 100% offline with Piper VITS and returns (sampleCount, sampleRate, synthMs, ttfaMs). */
    suspend fun synthesizeOffline(
        text: String,
        playAudio: Boolean = true
    ): Triple<Boolean, String, Long> = withContext(Dispatchers.IO) {
        stopTts.set(false)
        if (!ensureTtsLoaded()) {
            return@withContext Triple(false, "Offline Piper TTS model not present", 0L)
        }
        val tts = offlineTts ?: return@withContext Triple(false, "TTS init failed", 0L)
        val t0 = System.nanoTime()
        val audio = runCatching { tts.generate(text, sid = 0, speed = 1.0f) }.getOrNull()
            ?: return@withContext Triple(false, "Offline TTS synthesis failed", 0L)
        val synthMs = (System.nanoTime() - t0) / 1_000_000L
        val samples = audio.samples
        val sr = audio.sampleRate
        if (samples.isEmpty() || sr <= 0) {
            return@withContext Triple(false, "Offline TTS produced empty audio (0 samples)", synthMs)
        }
        if (playAudio && !stopTts.get()) {
            playFloatPcm(samples, sr)
        }
        Triple(true, "Offline VITS TTS OK (${samples.size} samples @ ${sr}Hz, synth=${synthMs}ms)", synthMs)
    }

    private fun playFloatPcm(samples: FloatArray, sampleRate: Int) {
        val pcm16 = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        activeTrack = track
        runCatching {
            track.play()
            var offset = 0
            while (offset < pcm16.size && !stopTts.get()) {
                val chunk = (pcm16.size - offset).coerceAtMost(2048)
                track.write(pcm16, offset, chunk)
                offset += chunk
            }
            track.stop()
        }
        track.release()
        if (activeTrack === track) activeTrack = null
    }

    @SuppressLint("MissingPermission")
    fun startLiveStreamingCapture(
        useWakeWord: Boolean,
        onRms: (Float) -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onWake: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        stopAll()
        if (!ensureRecognizerLoaded()) {
            onError("Offline STT model not installed in voice/ dir")
            return
        }
        if (useWakeWord && !ensureKwsLoaded()) {
            onError("Offline KWS wake-word model not installed in voice/ dir")
            return
        }
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrElse {
            onError("AudioRecord failed: ${it.message}")
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            onError("AudioRecord not initialized (check RECORD_AUDIO permission)")
            return
        }

        capturing.set(true)
        captureThread = Thread {
            val shortBuf = ShortArray(1600) // 100ms chunks
            val floatBuf = FloatArray(1600)
            val rec = recognizer!!
            val stream = rec.createStream()
            val kws = if (useWakeWord) keywordSpotter else null
            val kwsStream = kws?.createStream()
            var lastPartial = ""
            try {
                recorder.startRecording()
                while (capturing.get()) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue
                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val f = shortBuf[i] / 32768.0f
                        floatBuf[i] = f
                        sumSq += f * f
                    }
                    val rms = sqrt(sumSq / read).toFloat().coerceIn(0f, 1f)
                    onRms((rms * 5f).coerceIn(0f, 1f))
                    val slice = if (read == floatBuf.size) floatBuf else floatBuf.copyOf(read)

                    if (kws != null && kwsStream != null) {
                        kwsStream.acceptWaveform(slice, SAMPLE_RATE)
                        while (kws.isReady(kwsStream)) kws.decode(kwsStream)
                        val kw = kws.getResult(kwsStream).keyword
                        if (kw.isNotBlank()) {
                            onWake(kw)
                            kws.reset(kwsStream)
                        }
                    }

                    stream.acceptWaveform(slice, SAMPLE_RATE)
                    while (rec.isReady(stream)) rec.decode(stream)
                    val txt = rec.getResult(stream).text.trim()
                    if (txt != lastPartial && txt.isNotBlank()) {
                        lastPartial = txt
                        onPartial(txt)
                    }
                    if (rec.isEndpoint(stream) && txt.isNotBlank()) {
                        onFinal(txt)
                        lastPartial = ""
                        rec.reset(stream)
                    }
                }
            } catch (e: Exception) {
                onError("Streaming capture error: ${e.message}")
            } finally {
                runCatching { recorder.stop(); recorder.release() }
                stream.release()
                kwsStream?.release()
            }
        }.apply { isDaemon = true; start() }
    }

    fun stopAll() {
        capturing.set(false)
        stopTts.set(true)
        runCatching { activeTrack?.pause(); activeTrack?.flush(); activeTrack?.stop() }
        captureThread = null
    }

    fun release() {
        stopAll()
        recognizer?.release(); recognizer = null
        keywordSpotter?.release(); keywordSpotter = null
        offlineTts?.release(); offlineTts = null
    }

    companion object {
        const val SAMPLE_RATE = 16_000
    }
}
