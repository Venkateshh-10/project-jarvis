package com.jarvis.agent.services

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.jarvis.agent.JarvisApp
import com.jarvis.agent.MainActivity
import com.jarvis.agent.R

/** Optional Default Digital Assistant surface. */
class JarvisVoiceInteractionService : VoiceInteractionService()

/**
 * Optional privacy-respecting Input Method (IME) offering quick Jarvis actions.
 * Strictly NEVER logs keystrokes or interacts with password/PIN/OTP fields.
 */
class JarvisImeService : InputMethodService() {
    override fun onCreateInputView(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xFF0E1524.toInt())
            setPadding(16, 16, 16, 16)
        }
        val info = currentInputEditorInfo
        val isSensitive = info != null && (
            (info.inputType and InputType.TYPE_MASK_VARIATION) in setOf(
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            ) || (info.inputType and InputType.TYPE_NUMBER_VARIATION_PASSWORD) != 0
        )

        val askBtn = Button(this).apply {
            text = if (isSensitive) "Protected Field (Jarvis Paused)" else "Ask Jarvis"
            isEnabled = !isSensitive
            setOnClickListener {
                startActivity(Intent(this@JarvisImeService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
        val stopBtn = Button(this).apply {
            text = "STOP"
            setOnClickListener {
                (application as? JarvisApp)?.engine?.triggerEmergencyStop("IME")
            }
        }
        bar.addView(askBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(stopBtn)
        return bar
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // Intentionally never buffers or logs editor input.
    }
}

/** Quick Settings Tile for instant Jarvis launch. */
class JarvisQsTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            val stopped = (application as? JarvisApp)?.engine?.isStopped?.value == true
            state = if (stopped) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            label = if (stopped) "Jarvis (Stopped)" else "Jarvis"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (Settings.canDrawOverlays(this)) {
            val svcIntent = Intent(this, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_ACTIVATE)
            runCatching { ContextCompat.startForegroundService(this, svcIntent) }
            return
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

/** Home-screen widget with one-tap Skydive orb launch and out-of-band STOP button. */
class JarvisWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        val openPi = if (Settings.canDrawOverlays(context)) {
            PendingIntent.getForegroundService(
                context, 10,
                Intent(context, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_ACTIVATE),
                PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            PendingIntent.getActivity(
                context, 10, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
        }
        val stopPi = PendingIntent.getService(
            context, 11, Intent(context, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        for (id in appWidgetIds) {
            val rv = RemoteViews(context.packageName, R.layout.jarvis_widget).apply {
                setOnClickPendingIntent(R.id.widget_open_btn, openPi)
                setOnClickPendingIntent(R.id.widget_stop_btn, stopPi)
            }
            manager.updateAppWidget(id, rv)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, JarvisWidgetProvider::class.java))
        if (ids.isNotEmpty() && intent.action == AppWidgetManager.ACTION_APPWIDGET_UPDATE) {
            onUpdate(context, manager, ids)
        }
    }
}

/** Safe reboot & app-upgrade recovery receiver. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            (context.applicationContext as? JarvisApp)?.engine?.logEvent(
                "INFO", "BOOT", "Recovered cleanly after ${intent.action}"
            )
        }
    }
}
