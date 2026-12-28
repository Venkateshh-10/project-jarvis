package com.jarvis.agent.execution

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader

data class VirtualDisplayStatus(
    val active: Boolean,
    val displayId: Int,
    val width: Int,
    val height: Int,
    val message: String
)

/**
 * Manages real Android VirtualDisplay instances backed by an ImageReader surface.
 * Note: Launching arbitrary third-party apps onto a private virtual display requires
 * Shizuku/system-level ActivityOptions on Android 12+, which is reported honestly.
 */
class VirtualDisplayManager(private val context: Context) {
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    fun create(width: Int = 720, height: Int = 1280, dpi: Int = 320): VirtualDisplayStatus {
        release()
        return runCatching {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            val vd = dm.createVirtualDisplay(
                "JarvisVirtualScreen",
                width,
                height,
                dpi,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            )
            virtualDisplay = vd
            val id = vd?.display?.displayId ?: -1
            val shizukuNote = if (ShizukuBridge.isPermissionGranted()) {
                "Shizuku authorized for background launch"
            } else {
                "Standard profile: virtual display ready for Jarvis Presentations (3rd-party app launch needs Shizuku)"
            }
            VirtualDisplayStatus(true, id, width, height, "Created VirtualDisplay #$id (${width}x$height) — $shizukuNote")
        }.getOrElse {
            release()
            VirtualDisplayStatus(false, -1, 0, 0, "VirtualDisplay failed: ${it.message}")
        }
    }

    fun status(): VirtualDisplayStatus {
        val vd = virtualDisplay
        return if (vd != null) {
            VirtualDisplayStatus(true, vd.display.displayId, 720, 1280, "Active VirtualDisplay #${vd.display.displayId}")
        } else {
            VirtualDisplayStatus(false, -1, 0, 0, "Inactive")
        }
    }

    fun release() {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        virtualDisplay = null
        imageReader = null
    }
}
