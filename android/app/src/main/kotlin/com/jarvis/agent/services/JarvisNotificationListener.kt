package com.jarvis.agent.services

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NotificationSnapshot(
    val key: String,
    val app: String,
    val title: String,
    val text: String,
    val supportsReply: Boolean,
    val timestampMs: Long
)

/**
 * Authorized NotificationListener with supported inline reply execution.
 * Sensitive OTP/code contents are masked in diagnostics snapshots.
 */
class JarvisNotificationListener : NotificationListenerService() {

    private val replyActions = mutableMapOf<String, Pair<PendingIntent, RemoteInput>>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        _connected.value = true
    }

    override fun onListenerDisconnected() {
        instance = null
        _connected.value = false
        replyActions.clear()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val replyPair = findInlineReplyAction(sbn.notification)
        if (replyPair != null) {
            replyActions[sbn.key] = replyPair
        }
        snapshotActive()
    }

    fun snapshotActive(): List<NotificationSnapshot> {
        val current = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        return current.map { sbn ->
            val extras = sbn.notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            val masked = if (rawText.contains("otp", ignoreCase = true) || rawText.contains("verification code", ignoreCase = true)) {
                "[MASKED_SENSITIVE_CODE]"
            } else rawText.take(120)
            val reply = findInlineReplyAction(sbn.notification)
            if (reply != null) replyActions[sbn.key] = reply
            NotificationSnapshot(
                key = sbn.key,
                app = sbn.packageName,
                title = title.take(60),
                text = masked,
                supportsReply = reply != null,
                timestampMs = sbn.postTime
            )
        }
    }

    fun sendInlineReply(notificationKey: String, message: String): Boolean {
        val (pendingIntent, remoteInput) = replyActions[notificationKey] ?: return false
        return runCatching {
            val intent = Intent()
            val bundle = Bundle().apply { putCharSequence(remoteInput.resultKey, message) }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
            pendingIntent.send(this, 0, intent)
            true
        }.getOrDefault(false)
    }

    private fun findInlineReplyAction(notification: Notification): Pair<PendingIntent, RemoteInput>? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            val first = inputs.firstOrNull() ?: continue
            val pi = action.actionIntent ?: continue
            return pi to first
        }
        return null
    }

    companion object {
        @Volatile
        var instance: JarvisNotificationListener? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()
    }
}
