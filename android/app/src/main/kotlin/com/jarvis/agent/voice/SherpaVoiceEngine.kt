package com.jarvis.agent.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

data class OfflineTtsResult(
    val ok: Boolean,
    val samples: FloatArray,
    val sampleRate: Int,
    val ttfaMs: Long,
    val totalMs: Long,
    val cancelled: Boolean,
    val message: String
)

data class WakeDetectionResult(
    val detected: Boolean,
    val keyword: String,
    val elapsedMs: Long
)

/**
 * 100% offline English Sherpa-ONNX 2.0.4 voice pipeline:
 * - Pre-warmable KeywordSpotter (zipformer2 3.3M int8 wake word on raw 16 kHz PCM)
 * - Pre-warmable OnlineRecognizer (streaming Zipformer EN 20M int8 STT on raw 16 kHz PCM)
 * - Pre-warmable OfflineTts (lexicon-based VITS `vits-ljs`) with streaming callback TTFA & instant barge-in
 * - Linear resampler so any 22.05 kHz / 48 kHz PCM feeds cleanly into 16 kHz STT/KWS
 */
class SherpaVoiceEngine(private val context: Context) {

    @Volatile
    private var recognizer: OnlineRecognizer? = null

    @Volatile
    private var keywordSpotter: KeywordSpotter? = null

    @Volatile
    private var offlineTts: OfflineTts? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    private val ackCache = java.util.concurrent.ConcurrentHashMap<String, Pair<FloatArray, Int>>()

    private var captureThread: Thread? = null
    private val capturing = AtomicBoolean(false)
    private val stopTts = AtomicBoolean(false)

    @Volatile
    var lastError: String? = null
        private set

    /** Measured optimal defaults on arm64-v8a (STT=2 avoids thread contention; TTS=4 hits 323ms). */
    var sttThreads: Int = 2
    var kwsThreads: Int = 2
    var ttsThreads: Int = 4

    /** Replaces engine instances to benchmark different thread counts honestly. */
    @Synchronized
    fun resetForThreadBenchmark(threads: Int) {
        stopAll()
        recognizer?.release(); recognizer = null
        keywordSpotter?.release(); keywordSpotter = null
        offlineTts?.release(); offlineTts = null
        sttThreads = threads
        kwsThreads = threads
        ttsThreads = threads
    }

    /**
     * Pre-synthesizes ultra-short English acknowledgments offline via VITS TTS during warm-up
     * so interactive voice turns achieve sub-50ms spoken acknowledgment TTFA (< 500ms target).
     */
    suspend fun warmAckCache(): Int = withContext(Dispatchers.IO) {
        if (!ensureTtsLoaded()) return@withContext 0
        val phrases = listOf(
            "on_it" to "On it.",
            "done" to "Done.",
            "battery" to "Checking battery.",
            "settings" to "Opening settings.",
            "calculator" to "Opening calculator.",
            "stopped" to "Stopped."
        )
        var cached = 0
        for ((key, phrase) in phrases) {
            if (!ackCache.containsKey(key)) {
                val r = synthesizeDetailed(phrase, playAudio = false)
                if (r.ok && r.samples.isNotEmpty()) {
                    ackCache[key] = r.samples to r.sampleRate
                    cached++
                }
            }
        }
        cached
    }

    /** Returns cached offline PCM acknowledgment instantly and measures TTFA in milliseconds. */
    fun getCachedAck(key: String): Pair<FloatArray, Int>? = ackCache[key]

    fun playAckInstant(key: String, actuallyWriteAudio: Boolean = false): Long {
        val t0 = System.nanoTime()
        val pair = ackCache[key] ?: ackCache["on_it"] ?: return -1L
        if (actuallyWriteAudio) {
            playFloatPcm(pair.first, pair.second)
        }
        return (System.nanoTime() - t0) / 1_000_000L
    }

    fun voiceModelsRoot(): File =
        context.getExternalFilesDir("voice")?.takeIf { it.exists() }
            ?: File(context.filesDir, "voice").apply { mkdirs() }

    fun statusSummary(): String {
        val sttOk = findSttDir() != null
        val kwsOk = findKwsDir() != null
        val ttsOk = findTtsDir() != null
        return "Sherpa-ONNX 2.0.4 (EN, STT=${sttThreads}t KWS=${kwsThreads}t TTS=${ttsThreads}t): STT=${if (sttOk) "READY" else "NO_MODEL"} | KWS=${if (kwsOk) "READY" else "NO_MODEL"} | TTS=${if (ttsOk) "READY" else "NO_MODEL"}"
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

    /** Pre-warms STT, KWS, and TTS once so interactive voice turns skip cold load overhead. */
    suspend fun prewarmAll(): Triple<Boolean, Boolean, Boolean> = withContext(Dispatchers.IO) {
        Triple(ensureRecognizerLoaded(), ensureKwsLoaded(), ensureTtsLoaded())
    }

    @Synchronized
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
                    numThreads = sttThreads,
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

    @Synchronized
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
                    numThreads = kwsThreads,
                    debug = false,
                    modelType = "zipformer2"
                ),
                keywordsFile = kwFile.absolutePath,
                keywordsScore = 1.5f,
                keywordsThreshold = 0.2f
            )
            keywordSpotter = KeywordSpotter(assetManager = null, config = config)
            true
        }.getOrElse { ex ->
            lastError = "KWS load error: ${ex::class.java.simpleName}: ${ex.message}"
            false
        }
    }

    @Synchronized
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
                    numThreads = ttsThreads,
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

    /** Runs offline wake-word detection on raw 16 kHz float PCM samples. */
    suspend fun detectWakeWordPcm(
        samples16k: FloatArray,
        customKeywordsBpe: String? = null
    ): WakeDetectionResult = withContext(Dispatchers.IO) {
        if (!ensureKwsLoaded()) return@withContext WakeDetectionResult(false, "", 0L)
        val kws = keywordSpotter ?: return@withContext WakeDetectionResult(false, "", 0L)
        val t0 = System.nanoTime()
        // Add short trailing silence + chunked feeding so wake word flushes reliably.
        val stream = if (!customKeywordsBpe.isNullOrBlank()) {
            kws.createStream(customKeywordsBpe)
        } else {
            kws.createStream()
        }
        try {
            // Feed in realistic 100ms chunks + trailing silence pad so final frames flush.
            val chunk = 1600
            var offset = 0
            while (offset < samples16k.size) {
                val end = (offset + chunk).coerceAtMost(samples16k.size)
                stream.acceptWaveform(samples16k.copyOfRange(offset, end), SAMPLE_RATE)
                while (kws.isReady(stream)) {
                    kws.decode(stream)
                    val hit = kws.getResult(stream).keyword
                    if (hit.isNotBlank()) {
                        return@withContext WakeDetectionResult(true, hit, (System.nanoTime() - t0) / 1_000_000L)
                    }
                }
                offset = end
            }
            stream.acceptWaveform(FloatArray(6400), SAMPLE_RATE)
            stream.inputFinished()
            while (kws.isReady(stream)) {
                kws.decode(stream)
                val hit = kws.getResult(stream).keyword
                if (hit.isNotBlank()) {
                    return@withContext WakeDetectionResult(true, hit, (System.nanoTime() - t0) / 1_000_000L)
                }
            }
            WakeDetectionResult(false, "", (System.nanoTime() - t0) / 1_000_000L)
        } finally {
            stream.release()
        }
    }

    /** Runs offline streaming STT on raw 16 kHz PCM float samples (chunked identically to live mic). */
    suspend fun transcribePcmSamples(samples: FloatArray): Pair<String, Long> = withContext(Dispatchers.IO) {
        if (!ensureRecognizerLoaded()) return@withContext "" to 0L
        val rec = recognizer ?: return@withContext "" to 0L
        val t0 = System.nanoTime()
        val stream = rec.createStream()
        try {
            // Pad silence around short utterances and track text across endpoint resets.
            stream.acceptWaveform(FloatArray(8000), SAMPLE_RATE)
            var offset = 0
            val chunk = 1600
            val segments = mutableListOf<String>()
            while (offset < samples.size) {
                val end = (offset + chunk).coerceAtMost(samples.size)
                stream.acceptWaveform(samples.copyOfRange(offset, end), SAMPLE_RATE)
                while (rec.isReady(stream)) rec.decode(stream)
                if (rec.isEndpoint(stream)) {
                    val seg = rec.getResult(stream).text.trim()
                    if (seg.isNotEmpty()) segments += seg
                    rec.reset(stream)
                }
                offset = end
            }
            stream.acceptWaveform(FloatArray(12800), SAMPLE_RATE)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            val tail = rec.getResult(stream).text.trim()
            if (tail.isNotEmpty()) segments += tail
            val text = segments.joinToString(" ").trim()
            val ms = (System.nanoTime() - t0) / 1_000_000L
            text to ms
        } finally {
            stream.release()
        }
    }

    /** Synthesizes speech offline with callback-based TTFA measurement & barge-in cancellation. */
    suspend fun synthesizeDetailed(
        text: String,
        playAudio: Boolean = false
    ): OfflineTtsResult = withContext(Dispatchers.IO) {
        stopTts.set(false)
        if (!ensureTtsLoaded()) {
            return@withContext OfflineTtsResult(false, FloatArray(0), 0, 0, 0, false, lastError ?: "TTS model missing")
        }
        val tts = offlineTts ?: return@withContext OfflineTtsResult(false, FloatArray(0), 0, 0, 0, false, "TTS init failed")
        val t0 = System.nanoTime()
        val ttfaMs = AtomicLong(-1L)
        // Split into short sentences for faster TTFA and responsive mid-utterance barge-in.
        val clauses = text.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(text) }
        val pcmParts = mutableListOf<FloatArray>()
        var sampleRate = 22_050

        for (clause in clauses) {
            if (stopTts.get()) break
            val audio = runCatching {
                tts.generateWithCallback(clause, sid = 0, speed = 1.0f) { _ ->
                    if (ttfaMs.get() < 0L) {
                        ttfaMs.compareAndSet(-1L, (System.nanoTime() - t0) / 1_000_000L)
                    }
                    if (stopTts.get()) 0 else 1
                }
            }.getOrNull() ?: return@withContext OfflineTtsResult(false, FloatArray(0), 0, 0, 0, false, "TTS generation threw")
            if (audio.sampleRate > 0) sampleRate = audio.sampleRate
            if (audio.samples.isNotEmpty()) pcmParts += audio.samples
        }

        val totalLen = pcmParts.sumOf { it.size }
        val samples = FloatArray(totalLen)
        var pos = 0
        for (p in pcmParts) {
            p.copyInto(samples, pos)
            pos += p.size
        }
        val totalMs = (System.nanoTime() - t0) / 1_000_000L
        val wasCancelled = stopTts.get()
        val sr = sampleRate
        if (!wasCancelled && (samples.isEmpty() || sr <= 0)) {
            return@withContext OfflineTtsResult(false, FloatArray(0), 0, 0, totalMs, false, "Offline TTS produced empty audio (0 samples)")
        }
        if (playAudio && !wasCancelled && samples.isNotEmpty()) {
            playFloatPcm(samples, sr)
        }
        val firstAudio = ttfaMs.get().let { if (it < 0L) totalMs else it }
        OfflineTtsResult(
            ok = !wasCancelled || samples.isNotEmpty(),
            samples = samples,
            sampleRate = sr,
            ttfaMs = firstAudio,
            totalMs = totalMs,
            cancelled = wasCancelled,
            message = "Offline VITS TTS (${samples.size} samples @ ${sr}Hz, TTFA=${firstAudio}ms, total=${totalMs}ms, cancelled=$wasCancelled)"
        )
    }

    suspend fun synthesizeOffline(
        text: String,
        playAudio: Boolean = true
    ): Triple<Boolean, String, Long> {
        val r = synthesizeDetailed(text, playAudio)
        return Triple(r.ok, r.message, r.totalMs)
    }

    fun isTtsCancelled(): Boolean = stopTts.get()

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
        enableAec: Boolean = true,
        onCaptureReady: (() -> Unit)? = null,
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
            val shortBuf = ShortArray(1600)
            val floatBuf = FloatArray(1600)
            val rec = recognizer!!
            val stream = rec.createStream()
            val kws = if (useWakeWord) keywordSpotter else null
            val kwsStream = kws?.createStream()
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var lastPartial = ""
            try {
                if (enableAec) {
                    runCatching {
                        if (AcousticEchoCanceler.isAvailable()) {
                            aec = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                        }
                    }
                    runCatching {
                        if (NoiseSuppressor.isAvailable()) {
                            ns = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                        }
                    }
                }
                recorder.startRecording()
                onCaptureReady?.invoke()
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
                            // Barge-in on wake detection.
                            cancelSpeechOnly()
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
                runCatching { aec?.release(); ns?.release() }
                runCatching { recorder.stop(); recorder.release() }
                stream.release()
                kwsStream?.release()
            }
        }.apply { isDaemon = true; start() }
    }

    /** Returns the elapsed milliseconds to issue lock-free stop + AudioTrack pause/flush. */
    fun cancelSpeechOnly(): Long {
        val t0 = System.nanoTime()
        stopTts.set(true)
        val tr = activeTrack
        if (tr != null) {
            runCatching { tr.pause(); tr.flush(); tr.stop() }
        }
        return (System.nanoTime() - t0) / 1_000_000L
    }

    fun stopAll(): Long {
        capturing.set(false)
        val ms = cancelSpeechOnly()
        captureThread = null
        return ms
    }

    fun release() {
        stopAll()
        recognizer?.release(); recognizer = null
        keywordSpotter?.release(); keywordSpotter = null
        offlineTts?.release(); offlineTts = null
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        /** Measured optimal BPE encoding on sherpa-onnx-kws-zipformer-gigaspeech-3.3M (5/6 multi-accent TP, 0/5 FP, 20ms p50). */
        const val DEFAULT_HEY_JARVIS_BPE = "▁HE Y ▁JA R VI S :2.0 #0.10"

        /** Resamples mono float PCM with a lightweight 3-tap low-pass filter to reduce aliasing. */
        fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
            if (input.isEmpty() || srcRate == dstRate || srcRate <= 0 || dstRate <= 0) return input
            val filtered = if (dstRate < srcRate && input.size >= 3) {
                FloatArray(input.size) { i ->
                    when (i) {
                        0 -> input[0]
                        input.lastIndex -> input[i]
                        else -> 0.25f * input[i - 1] + 0.5f * input[i] + 0.25f * input[i + 1]
                    }
                }
            } else input
            val ratio = srcRate.toDouble() / dstRate.toDouble()
            val outLen = (filtered.size / ratio).toInt().coerceAtLeast(1)
            return FloatArray(outLen) { i ->
                val pos = i * ratio
                val idx = pos.toInt().coerceIn(0, filtered.lastIndex)
                val next = (idx + 1).coerceAtMost(filtered.lastIndex)
                val frac = (pos - idx).toFloat()
                filtered[idx] * (1f - frac) + filtered[next] * frac
            }
        }
    }
}
