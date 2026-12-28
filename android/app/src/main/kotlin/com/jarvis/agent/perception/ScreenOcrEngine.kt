package com.jarvis.agent.perception

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.jarvis.agent.core.RustBridge
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class OcrResult(
    val ok: Boolean,
    val text: String,
    val blockCount: Int,
    val elapsedMs: Long,
    val error: String? = null
)

/**
 * Fully offline on-device OCR powered by bundled ML Kit Text Recognition.
 * All recognized text is redacted before logging/diagnostics to avoid leaking OTPs/secrets.
 */
object ScreenOcrEngine {
    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun recognizeBitmap(bitmap: Bitmap): OcrResult {
        val t0 = System.nanoTime()
        return suspendCancellableCoroutine { cont ->
            val image = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    val ms = (System.nanoTime() - t0) / 1_000_000L
                    val redacted = RustBridge.redact(result.text)
                    if (cont.isActive) {
                        cont.resume(
                            OcrResult(
                                ok = true,
                                text = redacted,
                                blockCount = result.textBlocks.size,
                                elapsedMs = ms
                            )
                        )
                    }
                }
                .addOnFailureListener { ex ->
                    val ms = (System.nanoTime() - t0) / 1_000_000L
                    if (cont.isActive) {
                        cont.resume(
                            OcrResult(
                                ok = false,
                                text = "",
                                blockCount = 0,
                                elapsedMs = ms,
                                error = ex.message ?: "OCR failed"
                            )
                        )
                    }
                }
        }
    }
}
