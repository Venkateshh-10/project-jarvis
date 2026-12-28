package com.jarvis.agent.intelligence

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ModelSpec(
    val id: String,
    val displayName: String,
    val kind: String,
    val filename: String,
    val url: String,
    val sha256: String,
    val approxSizeMb: Int,
    val license: String
)

data class ModelDownloadResult(
    val ok: Boolean,
    val file: File?,
    val verifiedSha256: String?,
    val message: String
)

/**
 * Functional on-device model downloader & SHA-256 integrity verifier.
 * Stores all downloaded weights inside app-private storage (no broad storage permissions required).
 */
class ModelManager(private val context: Context) {

    fun modelsDir(): File = File(context.filesDir, "models").apply { mkdirs() }

    fun catalog(): List<ModelSpec> = listOf(
        ModelSpec(
            id = "qwen2.5-0.5b-q4",
            displayName = "Qwen2.5 0.5B Instruct (Q4_K_M)",
            kind = "llm_gguf",
            filename = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            sha256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
            approxSizeMb = 469,
            license = "Apache-2.0"
        ),
        ModelSpec(
            id = "qwen2.5-1.5b-q4",
            displayName = "Qwen2.5 1.5B Instruct (Q4_K_M)",
            kind = "llm_gguf",
            filename = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            url = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            sha256 = "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
            approxSizeMb = 1065,
            license = "Apache-2.0"
        )
    )

    fun localFileFor(spec: ModelSpec): File {
        val privateFile = File(modelsDir(), spec.filename)
        if (privateFile.exists()) return privateFile
        // Also check app-specific external files dir (convenient for adb push during testing).
        val ext = context.getExternalFilesDir("models")?.let { File(it, spec.filename) }
        if (ext != null && ext.exists()) return ext
        return privateFile
    }

    fun isInstalled(spec: ModelSpec): Boolean = localFileFor(spec).exists()

    fun verifyFileSha256(file: File, expectedSha256: String): Pair<Boolean, String> {
        if (!file.exists()) return false to ""
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { input ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (input.read(buf).also { n = it } != -1) {
                md.update(buf, 0, n)
            }
        }
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        return (expectedSha256.isBlank() || actual.equals(expectedSha256, ignoreCase = true)) to actual
    }

    suspend fun downloadAndVerify(
        spec: ModelSpec,
        onProgress: (Float, String) -> Unit
    ): ModelDownloadResult = withContext(Dispatchers.IO) {
        val dir = modelsDir()
        val stat = StatFs(dir.path)
        val freeMb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)
        if (freeMb < spec.approxSizeMb + 100) {
            return@withContext ModelDownloadResult(
                false, null, null,
                "Insufficient storage: need ${spec.approxSizeMb + 100} MB free, have $freeMb MB"
            )
        }

        val target = File(dir, spec.filename)
        val temp = File(dir, "${spec.filename}.part")

        return@withContext runCatching {
            val conn = (URL(spec.url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                if (temp.exists() && temp.length() > 0) {
                    setRequestProperty("Range", "bytes=${temp.length()}-")
                }
            }
            val code = conn.responseCode
            val resume = code == HttpURLConnection.HTTP_PARTIAL && temp.exists()
            if (code !in 200..299) {
                return@runCatching ModelDownloadResult(false, null, null, "HTTP $code downloading ${spec.displayName}")
            }
            val existing = if (resume) temp.length() else 0L
            val totalBytes = existing + conn.contentLengthLong.coerceAtLeast(1L)
            var downloaded = existing

            conn.inputStream.buffered(64 * 1024).use { input ->
                FileOutputStream(temp, resume).buffered(64 * 1024).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    var lastEmit = 0L
                    while (input.read(buf).also { read = it } != -1) {
                        out.write(buf, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 250) {
                            lastEmit = now
                            val pct = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            onProgress(pct, "${downloaded / (1024 * 1024)} / ${totalBytes / (1024 * 1024)} MB")
                        }
                    }
                }
            }

            onProgress(0.99f, "Verifying SHA-256 checksum...")
            val (ok, actualHash) = verifyFileSha256(temp, spec.sha256)
            if (!ok) {
                temp.delete()
                return@runCatching ModelDownloadResult(
                    false, null, actualHash,
                    "SHA-256 mismatch! Expected ${spec.sha256.take(12)}..., got ${actualHash.take(12)}..."
                )
            }
            if (target.exists()) target.delete()
            temp.renameTo(target)
            onProgress(1f, "Verified & ready (${actualHash.take(12)}...)")
            ModelDownloadResult(true, target, actualHash, "Downloaded & SHA-256 verified")
        }.getOrElse {
            ModelDownloadResult(false, null, null, "Download failed: ${it.message}")
        }
    }

    fun deleteModel(spec: ModelSpec): Boolean = runCatching {
        if (NativeLlamaEngine.loadedModelPath?.endsWith(spec.filename) == true) {
            NativeLlamaEngine.unloadModel()
        }
        val f = localFileFor(spec)
        f.exists() && f.delete()
    }.getOrDefault(false)
}
