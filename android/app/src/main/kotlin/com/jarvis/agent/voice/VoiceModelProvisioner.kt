package com.jarvis.agent.voice

import android.content.Context
import android.os.StatFs
import com.jarvis.agent.intelligence.ModelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ProvisionState(
    val running: Boolean = false,
    val progress: Float = 0f,
    val label: String = "",
    val error: String? = null,
    val allVoiceReady: Boolean = false,
    val llmReady: Boolean = false
)

private data class VerifiedRemoteAsset(
    val subdir: String,
    val filename: String,
    val url: String,
    val sha256: String,
    val approxBytes: Long
)

/**
 * Automated, resumable, SHA-256-verified HTTPS provisioner for offline English voice
 * (STT Zipformer EN 20M int8, VITS-LJS TTS, KWS Zipformer 3.3M int8) and default local LLM.
 * Eliminates manual adb pushes from the normal user journey.
 *
 * All URLs verified HTTP 200 and checksums verified against official Sherpa-ONNX / Qwen releases.
 */
class VoiceModelProvisioner(
    private val context: Context,
    private val sherpaVoice: SherpaVoiceEngine,
    private val modelManager: ModelManager
) {
    private val _state = MutableStateFlow(currentStatus())
    val state: StateFlow<ProvisionState> = _state.asStateFlow()

    private val sttDir = "sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"
    private val ttsDir = "vits-ljs"
    private val kwsArchiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01.tar.bz2"
    private val kwsArchiveSha256 = "f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a"

    private val directAssets = listOf(
        VerifiedRemoteAsset(
            sttDir, "encoder-epoch-99-avg-1.int8.onnx",
            "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17/resolve/main/encoder-epoch-99-avg-1.int8.onnx",
            "3810755ce7c3ab26b42a8bcf39d191308fa27fb0f53358823ba46141d03b7eb3", 43_000_000L
        ),
        VerifiedRemoteAsset(
            sttDir, "decoder-epoch-99-avg-1.int8.onnx",
            "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17/resolve/main/decoder-epoch-99-avg-1.int8.onnx",
            "21e2a2acd961b3ac72f55be2f10f1a285e1b0b0ba010d7c0b6eab141411b163c", 540_000L
        ),
        VerifiedRemoteAsset(
            sttDir, "joiner-epoch-99-avg-1.int8.onnx",
            "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17/resolve/main/joiner-epoch-99-avg-1.int8.onnx",
            "e085d73b593cf9b0707f370dbd656d58327d3fe36d80d849202ef81df02cb01e", 260_000L
        ),
        VerifiedRemoteAsset(
            sttDir, "tokens.txt",
            "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17/resolve/main/tokens.txt",
            "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb", 5_100L
        ),
        VerifiedRemoteAsset(
            ttsDir, "vits-ljs.onnx",
            "https://huggingface.co/csukuangfj/vits-ljs/resolve/main/vits-ljs.onnx",
            "5bbd273797a9ecf8d94bd6ec02ad16cb41cbb85f055ad98d528ced3e44c9b31a", 114_000_000L
        ),
        VerifiedRemoteAsset(
            ttsDir, "lexicon.txt",
            "https://huggingface.co/csukuangfj/vits-ljs/resolve/main/lexicon.txt",
            "bdccfc6da71c45c48e2e0056fcf0aab760577c5f959f6c1b5eb3e3e916fd5a0e", 3_700_000L
        ),
        VerifiedRemoteAsset(
            ttsDir, "tokens.txt",
            "https://huggingface.co/csukuangfj/vits-ljs/resolve/main/tokens.txt",
            "5fee2c6b238d712287f2ecb08f34a8a8b413bcb7390862ef6fb6fd6f0f8d3a17", 1_200L
        )
    )

    fun refreshStatus(): ProvisionState {
        val st = currentStatus()
        _state.value = st
        return st
    }

    private fun currentStatus(): ProvisionState {
        val voiceOk = sherpaVoice.findSttDir() != null &&
            sherpaVoice.findTtsDir() != null &&
            sherpaVoice.findKwsDir() != null
        val llmSpec = modelManager.catalog().firstOrNull()
        val llmOk = llmSpec != null && modelManager.isInstalled(llmSpec)
        val label = when {
            voiceOk && llmOk -> "Ready"
            voiceOk -> "Voice ready • LLM pending"
            llmOk -> "LLM ready • Voice pending"
            else -> "Download needed (~640 MB)"
        }
        return ProvisionState(
            running = false,
            progress = if (voiceOk && llmOk) 1f else if (voiceOk || llmOk) 0.5f else 0f,
            label = label,
            allVoiceReady = voiceOk,
            llmReady = llmOk
        )
    }

    suspend fun provisionAllMissing(): Boolean = withContext(Dispatchers.IO) {
        if (_state.value.running) return@withContext false
        val root = File(context.filesDir, "voice").apply { mkdirs() }
        val llmSpec = modelManager.catalog().firstOrNull()

        val needStt = sherpaVoice.findSttDir() == null
        val needTts = sherpaVoice.findTtsDir() == null
        val needKws = sherpaVoice.findKwsDir() == null
        val needLlm = llmSpec != null && !modelManager.isInstalled(llmSpec)

        if (!needStt && !needTts && !needKws && !needLlm) {
            refreshStatus()
            return@withContext true
        }

        val stat = StatFs(root.path)
        val freeMb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)
        val neededMb = (if (needStt) 50 else 0) + (if (needTts) 120 else 0) +
            (if (needKws) 40 else 0) + (if (needLlm) (llmSpec?.approxSizeMb ?: 470) + 60 else 0)
        if (freeMb < neededMb) {
            _state.value = currentStatus().copy(
                running = false,
                error = "Need ${neededMb} MB free storage (have ${freeMb} MB)",
                label = "Low storage"
            )
            return@withContext false
        }

        val totalSteps = (if (needStt) 4 else 0) + (if (needTts) 3 else 0) + (if (needKws) 1 else 0) + (if (needLlm) 1 else 0)
        var doneWeight = 0f

        _state.value = currentStatus().copy(running = true, progress = 0.02f, label = "Preparing downloads...", error = null)

        val assetsToFetch = directAssets.filter { (it.subdir == sttDir && needStt) || (it.subdir == ttsDir && needTts) }
        for (asset in assetsToFetch) {
            val dest = File(File(root, asset.subdir).apply { mkdirs() }, asset.filename)
            val ok = downloadResumableVerified(asset.url, dest, asset.sha256) { frac ->
                val overall = ((doneWeight + frac) / totalSteps.coerceAtLeast(1)).coerceIn(0f, 0.99f)
                _state.value = _state.value.copy(
                    running = true,
                    progress = overall,
                    label = "Downloading ${if (asset.subdir == sttDir) "speech" else "voice"} (${(overall * 100).toInt()}%)"
                )
            }
            if (!ok) {
                _state.value = currentStatus().copy(running = false, error = "Failed to verify ${asset.filename}", label = "Download failed")
                return@withContext false
            }
            doneWeight += 1f
        }

        if (needKws) {
            val tarFile = File(root, "kws.tar.bz2")
            val ok = downloadResumableVerified(kwsArchiveUrl, tarFile, kwsArchiveSha256) { frac ->
                val overall = ((doneWeight + frac * 0.8f) / totalSteps.coerceAtLeast(1)).coerceIn(0f, 0.99f)
                _state.value = _state.value.copy(running = true, progress = overall, label = "Downloading wake word (${(overall * 100).toInt()}%)")
            }
            if (!ok || !extractTarBz2Safe(tarFile, root)) {
                tarFile.delete()
                _state.value = currentStatus().copy(running = false, error = "Wake-word archive failed verification", label = "Download failed")
                return@withContext false
            }
            tarFile.delete()
            // Write tuned HEY JARVIS keyword BPE entry for immediate hands-free use.
            sherpaVoice.findKwsDir()?.let { dir ->
                File(dir, "keywords.txt").writeText("${SherpaVoiceEngine.DEFAULT_HEY_JARVIS_BPE}\n")
            }
            doneWeight += 1f
        }

        if (needLlm && llmSpec != null) {
            val res = modelManager.downloadAndVerify(llmSpec) { frac, msg ->
                val overall = ((doneWeight + frac) / totalSteps.coerceAtLeast(1)).coerceIn(0f, 0.99f)
                _state.value = _state.value.copy(
                    running = true,
                    progress = overall,
                    label = "Downloading model ($msg)"
                )
            }
            if (!res.ok) {
                _state.value = currentStatus().copy(running = false, error = res.message, label = "Model download failed")
                return@withContext false
            }
        }

        val finalState = refreshStatus()
        finalState.allVoiceReady && finalState.llmReady
    }

    private fun downloadResumableVerified(
        urlStr: String,
        target: File,
        expectedSha256: String,
        onProgress: (Float) -> Unit
    ): Boolean {
        val part = File(target.parentFile, "${target.name}.part")
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                if (part.exists() && part.length() > 0) {
                    setRequestProperty("Range", "bytes=${part.length()}-")
                }
            }
            val code = conn.responseCode
            val resume = code == HttpURLConnection.HTTP_PARTIAL && part.exists()
            if (code !in 200..299) return false
            val startOffset = if (resume) part.length() else 0L
            val total = (startOffset + conn.contentLengthLong.coerceAtLeast(1L)).coerceAtLeast(1L)
            var downloaded = startOffset
            var lastEmit = 0L

            conn.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(part, resume).buffered(64 * 1024).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        out.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 180) {
                            lastEmit = now
                            onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }

            val actual = sha256(part)
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                part.delete()
                return false
            }
            if (target.exists()) target.delete()
            part.renameTo(target)
        }.getOrDefault(false)
    }

    private fun extractTarBz2Safe(archive: File, destRoot: File): Boolean = runCatching {
        val canonicalRoot = destRoot.canonicalPath
        archive.inputStream().buffered(64 * 1024).use { raw ->
            BZip2CompressorInputStream(raw).use { bz ->
                TarArchiveInputStream(bz).use { tar ->
                    var entry = tar.nextEntry
                    while (entry != null) {
                        val outFile = File(destRoot, entry.name)
                        // Strict zip-slip path traversal protection.
                        if (!outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                            return false
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).buffered(64 * 1024).use { out -> tar.copyTo(out) }
                        }
                        entry = tar.nextEntry
                    }
                }
            }
        }
        true
    }.getOrDefault(false)

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { input ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (input.read(buf).also { n = it } != -1) md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
