package com.jarvis.agent.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.jarvis.agent.JarvisApp
import com.jarvis.agent.MainActivity
import com.jarvis.agent.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Foreground hands-free background assistant service wiring the tested offline Sherpa-ONNX
 * pipeline ("HEY JARVIS" KWS -> Streaming Zipformer STT -> UniversalExecutionEngine/AgentLoop -> Ack + VITS TTS).
 */
class JarvisVoiceService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Jarvis Voice Assistant", NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(NOTIF_ID, buildNotification("Warming offline voice engine..."))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? JarvisApp ?: return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) {
            app.sherpaVoice.stopAll()
            app.engine.triggerEmergencyStop("voice_service_stop")
            _active.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        _active.value = true
        serviceScope.launch {
            app.sherpaVoice.prewarmAll()
            app.sherpaVoice.warmAckCache()
            updateNotification("Listening offline for 'Hey Jarvis'")
            app.sherpaVoice.startLiveStreamingCapture(
                useWakeWord = true,
                onRms = { _rms.value = it },
                onPartial = { _liveTranscript.value = it },
                onWake = { kw ->
                    _liveTranscript.value = "[WAKE: $kw]"
                    app.sherpaVoice.playAckInstant("on_it", actuallyWriteAudio = true)
                },
                onFinal = { heard ->
                    _liveTranscript.value = heard
                    serviceScope.launch {
                        val receipt = app.engine.executeSmart(heard)
                        app.sherpaVoice.synthesizeDetailed(receipt.message.take(180), playAudio = true)
                    }
                },
                onError = { err ->
                    _liveTranscript.value = err
                    updateNotification("Voice note: $err")
                }
            )
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        _active.value = false
        (application as? JarvisApp)?.sherpaVoice?.stopAll()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openPi = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stopPi = PendingIntent.getService(this, 2, Intent(this, JarvisVoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Project Jarvis Voice")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_jarvis_launcher)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "STOP", stopPi).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "jarvis_voice_channel"
        const val NOTIF_ID = 7002
        const val ACTION_STOP = "com.jarvis.agent.VOICE_STOP"

        private val _active = MutableStateFlow(false)
        val active: StateFlow<Boolean> = _active.asStateFlow()

        private val _rms = MutableStateFlow(0f)
        val rms: StateFlow<Float> = _rms.asStateFlow()

        private val _liveTranscript = MutableStateFlow("")
        val liveTranscript: StateFlow<String> = _liveTranscript.asStateFlow()
    }
}
