package com.jarvis.agent.services

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.agent.perception.OcrResult
import com.jarvis.agent.perception.ScreenOcrEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors

data class UiNodeSnapshot(
    val className: String,
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val isPassword: Boolean,
    val depth: Int,
    val bounds: String = ""
)

data class RecordedUiAction(
    val timestampMs: Long,
    val packageName: String,
    val actionType: String,
    val selector: String
)

/**
 * Full event-driven semantic Accessibility service supporting:
 * - Semantic tree inspection (with password/OTP masking)
 * - Tap, long-press, text entry (never on password fields), scroll, directional swipes, coordinate taps
 * - Global navigation actions (Home, Back, Recents, Notifications, Quick Settings, Lock)
 * - Consent-gated on-device screenshot OCR (Android 11+ AccessibilityService.takeScreenshot -> ML Kit)
 * - Event-driven selector waiters (zero busy polling)
 * - Teach-Once-Run-Forever action recorder (strictly skips sensitive/password fields)
 */
class JarvisAccessibilityService : AccessibilityService() {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val waiters = mutableListOf<Pair<String, CompletableDeferred<Boolean>>>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        val type = AccessibilityEvent.eventTypeToString(event.eventType)
        val label = event.text?.firstOrNull()?.toString()?.take(40).orEmpty()
        val isPwd = event.isPassword
        val safeLabel = if (isPwd) "[MASKED]" else label

        _recentEvents.value = (listOf("[$type] $pkg ${if (safeLabel.isNotBlank()) "($safeLabel)" else ""}") + _recentEvents.value).take(60)

        // Notify any event-driven selector waiters.
        if (safeLabel.isNotBlank() && !isPwd) {
            synchronized(waiters) {
                val matched = waiters.filter { (needle, _) -> safeLabel.contains(needle, ignoreCase = true) }
                matched.forEach { it.second.complete(true) }
                waiters.removeAll(matched.toSet())
            }
        }

        // Feed Teach-Once-Run-Forever recorder (NEVER records passwords or sensitive inputs).
        if (_isRecording.value && !isPwd && event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            val selector = safeLabel.ifBlank {
                event.contentDescription?.toString()?.take(40).orEmpty()
            }.ifBlank {
                event.source?.viewIdResourceName?.substringAfterLast('/').orEmpty()
            }
            if (selector.isNotBlank() && !pkg.contains("com.jarvis.agent")) {
                _recordedActions.value = _recordedActions.value + RecordedUiAction(
                    timestampMs = System.currentTimeMillis(),
                    packageName = pkg,
                    actionType = "ui.tap_node",
                    selector = selector
                )
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        _connected.value = false
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    fun dispatchGlobalActionByName(name: String): Boolean {
        val code = when (name.uppercase()) {
            "HOME" -> GLOBAL_ACTION_HOME
            "BACK" -> GLOBAL_ACTION_BACK
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS" -> GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> GLOBAL_ACTION_QUICK_SETTINGS
            "LOCK_SCREEN" -> GLOBAL_ACTION_LOCK_SCREEN
            else -> return false
        }
        return performGlobalAction(code)
    }

    fun tapNodeBySelector(selector: String, longPress: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findNode(root) { node ->
            !node.isPassword && (
                node.text?.toString()?.contains(selector, ignoreCase = true) == true ||
                    node.contentDescription?.toString()?.contains(selector, ignoreCase = true) == true ||
                    node.viewIdResourceName?.contains(selector, ignoreCase = true) == true
                )
        } ?: return false
        val action = if (longPress) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var cur: AccessibilityNodeInfo? = target
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur.isClickable || longPress) {
                if (cur.performAction(action)) return true
            }
            cur = cur.parent
            hops++
        }
        return false
    }

    fun typeTextIntoFocused(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findNode(root) { node -> node.isEditable && node.isFocused && !node.isPassword }
            ?: findNode(root) { node -> node.isEditable && !node.isPassword }
            ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun scrollContainer(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findNode(root) { it.isScrollable } ?: return false
        val action = if (direction.equals("backward", ignoreCase = true) || direction.equals("up", ignoreCase = true)) {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }
        return target.performAction(action)
    }

    fun dispatchSwipeGesture(direction: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val path = Path()
        when (direction.lowercase()) {
            "up" -> { path.moveTo(w * 0.5f, h * 0.72f); path.lineTo(w * 0.5f, h * 0.28f) }
            "down" -> { path.moveTo(w * 0.5f, h * 0.28f); path.lineTo(w * 0.5f, h * 0.72f) }
            "left" -> { path.moveTo(w * 0.80f, h * 0.5f); path.lineTo(w * 0.20f, h * 0.5f) }
            "right" -> { path.moveTo(w * 0.20f, h * 0.5f); path.lineTo(w * 0.80f, h * 0.5f) }
            else -> return false
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 260))
            .build()
        val hud = FloatingHudService.instance
        hud?.setPassThroughForGesture(true)
        return dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                hud?.setPassThroughForGesture(false)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                hud?.setPassThroughForGesture(false)
            }
        }, null)
    }

    fun dispatchTapCoordinates(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val hud = FloatingHudService.instance
        hud?.setPassThroughForGesture(true)
        return dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                hud?.setPassThroughForGesture(false)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                hud?.setPassThroughForGesture(false)
            }
        }, null)
    }

    suspend fun waitForText(selector: String, timeoutMs: Long = 3_000L): Boolean {
        // Check immediately first.
        val foundNow = dumpSemanticTree(80).any {
            it.text.contains(selector, ignoreCase = true) || it.contentDescription.contains(selector, ignoreCase = true)
        }
        if (foundNow) return true
        val deferred = CompletableDeferred<Boolean>()
        synchronized(waiters) { waiters.add(selector to deferred) }
        val res = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        synchronized(waiters) { waiters.removeAll { it.second === deferred } }
        return res
    }

    suspend fun captureScreenAndOcr(): OcrResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return OcrResult(false, "", 0, 0, "Accessibility screenshot requires Android 11+ (API 30)")
        }
        val bitmapDeferred = CompletableDeferred<Bitmap?>()
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val bmp = runCatching {
                            Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        }.getOrNull()
                        screenshot.hardwareBuffer.close()
                        bitmapDeferred.complete(bmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        bitmapDeferred.complete(null)
                    }
                }
            )
        }.onFailure { ex ->
            return OcrResult(false, "", 0, 0, "Screenshot denied by OS: ${ex.message}")
        }
        val bmp = withTimeoutOrNull(5_000L) { bitmapDeferred.await() }
            ?: return OcrResult(false, "", 0, 0, "Screenshot capture timed out or was denied (FLAG_SECURE?)")
        return try {
            ScreenOcrEngine.recognizeBitmap(bmp)
        } finally {
            bmp.recycle()
        }
    }

    fun activePackage(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    /**
     * Visual-grounding fallback: captures screen via consent-gated AccessibilityService.takeScreenshot,
     * runs offline ML Kit OCR with bounding boxes, and taps the matching text center coordinate.
     */
    suspend fun ocrAndTap(targetText: String): Pair<Boolean, String> {
        val ocr = captureScreenAndOcr()
        if (!ocr.ok) return false to (ocr.error ?: "OCR unavailable")
        val match = ocr.elements.firstOrNull { it.text.contains(targetText, ignoreCase = true) }
            ?: return false to "OCR found ${ocr.elements.size} lines, none matching '$targetText'"
        val tapped = dispatchTapCoordinates(match.centerX, match.centerY)
        return tapped to "OCR tapped '${match.text}' at (${match.centerX.toInt()},${match.centerY.toInt()}) in ${ocr.elapsedMs}ms"
    }

    fun dumpSemanticTree(maxNodes: Int = 80): List<UiNodeSnapshot> {
        val root = rootInActiveWindow ?: return emptyList()
        val out = mutableListOf<UiNodeSnapshot>()
        traverse(root, 0, maxNodes, out)
        return out
    }

    private fun findNode(root: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (root == null) return null
        if (predicate(root)) return root
        for (i in 0 until root.childCount) {
            val hit = findNode(root.getChild(i), predicate)
            if (hit != null) return hit
        }
        return null
    }

    private fun traverse(
        node: AccessibilityNodeInfo?,
        depth: Int,
        maxNodes: Int,
        out: MutableList<UiNodeSnapshot>
    ) {
        if (node == null || out.size >= maxNodes || depth > 14) return
        val isPwd = node.isPassword
        val text = if (isPwd) "[MASKED_PASSWORD]" else (node.text?.toString().orEmpty())
        val desc = if (isPwd) "" else (node.contentDescription?.toString().orEmpty())
        val viewId = node.viewIdResourceName.orEmpty()
        if (text.isNotBlank() || desc.isNotBlank() || node.isClickable || node.isEditable || node.isScrollable) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            out += UiNodeSnapshot(
                className = node.className?.toString()?.substringAfterLast('.') ?: "View",
                text = text.take(80),
                contentDescription = desc.take(80),
                viewId = viewId.substringAfterLast('/'),
                clickable = node.isClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                isPassword = isPwd,
                depth = depth,
                bounds = "[${rect.left},${rect.top}][${rect.right},${rect.bottom}]"
            )
        }
        for (i in 0 until node.childCount) {
            traverse(node.getChild(i), depth + 1, maxNodes, out)
        }
    }

    companion object {
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        private val _recentEvents = MutableStateFlow<List<String>>(emptyList())
        val recentEvents: StateFlow<List<String>> = _recentEvents.asStateFlow()

        private val _isRecording = MutableStateFlow(false)
        val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

        private val _recordedActions = MutableStateFlow<List<RecordedUiAction>>(emptyList())
        val recordedActions: StateFlow<List<RecordedUiAction>> = _recordedActions.asStateFlow()

        fun startRecording() {
            _recordedActions.value = emptyList()
            _isRecording.value = true
        }

        fun stopRecording(): List<RecordedUiAction> {
            _isRecording.value = false
            return _recordedActions.value
        }
    }
}
