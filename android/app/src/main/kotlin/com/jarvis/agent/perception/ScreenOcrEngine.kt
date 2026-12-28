package com.jarvis.agent.perception

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.jarvis.agent.core.RustBridge
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class OcrElement(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class OcrResult(
    val ok: Boolean,
    val text: String,
    val blockCount: Int,
    val elapsedMs: Long,
    val error: String? = null,
    val elements: List<OcrElement> = emptyList()
)

/**
 * Fully offline on-device OCR powered by bundled ML Kit Text Recognition.
 * Emits both redacted text and bounding-box coordinates for visual-grounding tap fallback.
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
                    val els = result.textBlocks.flatMap { block ->
                        block.lines.mapNotNull { line ->
                            val b = line.boundingBox ?: return@mapNotNull null
                            val t = RustBridge.redact(line.text).trim()
                            if (t.isBlank()) null else OcrElement(t, b.left, b.top, b.right, b.bottom)
                        }
                    }
                    if (cont.isActive) {
                        cont.resume(
                            OcrResult(
                                ok = true,
                                text = redacted,
                                blockCount = result.textBlocks.size,
                                elapsedMs = ms,
                                elements = els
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
