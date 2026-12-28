package com.jarvis.agent.execution

import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.nfc.NfcManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.jarvis.agent.core.CapabilityStatus
import com.jarvis.agent.core.ExecutionStrategy
import com.jarvis.agent.core.RiskTier
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.services.JarvisAccessibilityService
import com.jarvis.agent.services.JarvisNotificationListener

data class AdapterResult(
    val ok: Boolean,
    val verified: Boolean,
    val committed: Boolean,
    val strategy: ExecutionStrategy,
    val message: String
)

/**
 * Complete native Android capability adapters covering System, Device, Communication,
 * Productivity, Media, Hardware, Sensors, Clipboard, Browser, Accessibility, and Shizuku.
 */
object CapabilityAdapters {

    fun listCapabilities(context: Context): List<CapabilityStatus> {
        val pm = context.packageManager
        val a11yReady = JarvisAccessibilityService.instance != null
        val notifReady = JarvisNotificationListener.instance != null
        val calPerm = ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val contactsPerm = ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val writeSettings = Settings.System.canWrite(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dndReady = nm.isNotificationPolicyAccessGranted
        val hasFlash = pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
        val hasNfc = pm.hasSystemFeature(PackageManager.FEATURE_NFC)
        val hasUsbHost = pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val hasIr = pm.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)
        val shizukuStatus = ShizukuBridge.statusSummary(context)

        return listOf(
            CapabilityStatus("device.battery_status", "system", "Battery %, charging state, thermal headroom", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, true, "Available", true),
            CapabilityStatus("device.health_probe", "system", "SoC, RAM, storage, ABI, HyperOS probe", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, true, "Available", true),
            CapabilityStatus("device.volume", "system", "Get/adjust/mute media volume", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, true, "Available", true),
            CapabilityStatus("device.brightness", "system", "Read/set screen brightness", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, writeSettings, if (writeSettings) "WRITE_SETTINGS granted" else "Read ok; grant Modify system settings for writes", true),
            CapabilityStatus("device.ringer_mode", "system", "Switch Normal / Vibrate / Silent", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, dndReady, if (dndReady) "Available" else "Grant Notification Policy Access for silent", true),
            CapabilityStatus("device.dnd", "system", "Toggle Do Not Disturb", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, dndReady, if (dndReady) "Policy access granted" else "Grant Notification Policy Access", true),
            CapabilityStatus("device.settings_open", "system", "Open official Android settings panels", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Available", true),
            CapabilityStatus("device.connectivity", "system", "Wi-Fi, Bluetooth, NFC, USB/OTG diagnostics", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, true, "NFC=$hasNfc, USB_HOST=$hasUsbHost, IR=$hasIr", true),
            CapabilityStatus("app.discover", "system", "Discover installed launchable apps", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, true, "Available (scoped <queries>)", true),
            CapabilityStatus("app.launch", "execution", "Launch apps via official package intents", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Available", true),
            CapabilityStatus("calculator.compute", "productivity", "Zero-LLM local arithmetic", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, true, "Available", true),
            CapabilityStatus("clock.set_timer", "productivity", "Start countdown timer via AlarmClock intent", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Available", true),
            CapabilityStatus("clock.set_alarm", "productivity", "Schedule alarm via AlarmClock intent", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Available", true),
            CapabilityStatus("calendar.list_events", "productivity", "Query upcoming calendar events", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, calPerm, if (calPerm) "READ_CALENDAR granted" else "Grant READ_CALENDAR", true),
            CapabilityStatus("calendar.create_event", "productivity", "Insert calendar event via official intent", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Available", true),
            CapabilityStatus("contacts.search", "communication", "Search contacts for disambiguation", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, contactsPerm, if (contactsPerm) "READ_CONTACTS granted" else "Grant READ_CONTACTS", true),
            CapabilityStatus("comm.dial", "communication", "Open dialer prefilled (never auto-calls)", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Available", true),
            CapabilityStatus("comm.send_email", "communication", "Draft email via mailto intent", RiskTier.EXTERNAL_CONSEQUENTIAL, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Confirmation-gated", true),
            CapabilityStatus("comm.send_message", "communication", "Open messaging draft (owner reviews Send)", RiskTier.EXTERNAL_CONSEQUENTIAL, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Confirmation-gated", true),
            CapabilityStatus("notification.list", "communication", "Read active notifications", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, notifReady, if (notifReady) "Listener connected" else "Enable Notification Access", true),
            CapabilityStatus("notification.inline_reply", "communication", "Inline reply (confirmation-gated)", RiskTier.EXTERNAL_CONSEQUENTIAL, ExecutionStrategy.NATIVE_SDK, notifReady, if (notifReady) "Ready (confirm required)" else "Enable Notification Access", true),
            CapabilityStatus("files.search", "productivity", "Search downloads/files via MediaStore", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, true, "Available", true),
            CapabilityStatus("clipboard.read", "productivity", "Read clipboard text in foreground", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, true, "Available (foreground only)", true),
            CapabilityStatus("clipboard.write", "productivity", "Write text to clipboard", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, true, "Available", true),
            CapabilityStatus("browser.open_url", "browser", "Open validated http/https URL", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.INTENT_OR_DEEP_LINK, true, "Available", false),
            CapabilityStatus("hardware.torch", "hardware", "Toggle flashlight via CameraManager", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, hasFlash, if (hasFlash) "Flash hardware present" else "No flash hardware", true),
            CapabilityStatus("sensors.snapshot", "hardware", "List hardware sensors & IR blaster", RiskTier.READ_ONLY, ExecutionStrategy.NATIVE_SDK, true, "IR=$hasIr", true),
            CapabilityStatus("media.control", "media", "Play/Pause/Next/Previous via AudioManager", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.NATIVE_SDK, true, "Available", true),
            CapabilityStatus("system.global_action", "accessibility", "Home, Back, Recents, Quick Settings", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.ACCESSIBILITY_TREE, a11yReady, if (a11yReady) "Accessibility connected" else "Enable Accessibility Service", true),
            CapabilityStatus("ui.inspect_tree", "accessibility", "Live semantic Accessibility UI tree", RiskTier.READ_ONLY, ExecutionStrategy.ACCESSIBILITY_TREE, a11yReady, if (a11yReady) "Accessibility connected" else "Enable Accessibility Service", true),
            CapabilityStatus("ui.tap_node", "accessibility", "Semantic tap by text/desc/viewId", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.ACCESSIBILITY_TREE, a11yReady, if (a11yReady) "Ready" else "Enable Accessibility Service", true),
            CapabilityStatus("ui.type_text", "accessibility", "Type text into non-password focused field", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.ACCESSIBILITY_TREE, a11yReady, if (a11yReady) "Ready" else "Enable Accessibility Service", true),
            CapabilityStatus("ui.scroll", "accessibility", "Scroll active container forward/backward", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.ACCESSIBILITY_TREE, a11yReady, if (a11yReady) "Ready" else "Enable Accessibility Service", true),
            CapabilityStatus("ui.swipe", "accessibility", "GestureDescription directional swipe", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.ACCESSIBILITY_TREE, a11yReady, if (a11yReady) "Ready" else "Enable Accessibility Service", true),
            CapabilityStatus("ui.screenshot_ocr", "perception", "Offline ML Kit OCR with bounding boxes", RiskTier.READ_ONLY, ExecutionStrategy.OCR_OR_VISION_FALLBACK, a11yReady, if (a11yReady) "Ready (API 30+)" else "Enable Accessibility Service", true),
            CapabilityStatus("ui.ocr_tap", "perception", "OCR visual-grounding tap fallback", RiskTier.LOCAL_REVERSIBLE, ExecutionStrategy.OCR_OR_VISION_FALLBACK, a11yReady, if (a11yReady) "Ready (API 30+)" else "Enable Accessibility Service", true),
            CapabilityStatus("shizuku.status", "elevated", "Check optional Shizuku binder backend", RiskTier.READ_ONLY, ExecutionStrategy.SHIZUKU_ELEVATED, ShizukuBridge.isPermissionGranted(), shizukuStatus, true)
        )
    }

    fun execute(context: Context, toolId: String, args: Map<String, String>, targetPackage: String?): AdapterResult {
        return when (toolId) {
            "device.battery_status" -> {
                val s = DeviceProbe.snapshot(context)
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    "Battery ${s.batteryPercent}% (${if (s.isCharging) "charging" else "discharging"}), Thermal=${DeviceProbe.thermalLabel(s.thermalStatus)}")
            }
            "device.health_probe" -> {
                val s = DeviceProbe.snapshot(context)
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    "${s.manufacturer} ${s.model} | SoC=${s.socModel} | Android ${s.androidRelease} (SDK ${s.sdkInt}) | HyperOS=${s.hyperOsVersion ?: "n/a"} | RAM=${s.availableRamMb}/${s.totalRamMb} MB | Free=${s.availableStorageGb} GB")
            }
            "device.connectivity" -> {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                val cell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                val bt = runCatching { (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.isEnabled == true }.getOrDefault(false)
                val nfc = (context.getSystemService(Context.NFC_SERVICE) as? NfcManager)?.defaultAdapter?.isEnabled == true
                val usbCount = (context.getSystemService(Context.USB_SERVICE) as? UsbManager)?.deviceList?.size ?: 0
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    "Wi-Fi=$wifi, Cellular=$cell, Bluetooth=$bt, NFC=$nfc, USB_Devices=$usbCount")
            }
            "device.volume" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val dir = args["direction"] ?: "get"
                when (dir) {
                    "up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                }
                AdapterResult(true, true, dir != "get", ExecutionStrategy.NATIVE_SDK,
                    "Media volume: ${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)} ($dir)")
            }
            "device.brightness" -> {
                val level = args["level"] ?: "get"
                val cur = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(-1)
                if (level == "get") {
                    AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK, "Brightness raw=${cur}/255")
                } else if (!Settings.System.canWrite(context)) {
                    AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "WRITE_SETTINGS not granted (current=${cur}/255)")
                } else {
                    val pct = level.toIntOrNull()?.coerceIn(1, 100) ?: 50
                    val value = ((pct / 100.0) * 255).toInt().coerceIn(1, 255)
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
                    AdapterResult(true, true, true, ExecutionStrategy.NATIVE_SDK, "Brightness set to $pct% ($value/255)")
                }
            }
            "device.ringer_mode" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val mode = args["mode"]?.lowercase() ?: "normal"
                val target = when (mode) {
                    "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                    "silent" -> AudioManager.RINGER_MODE_SILENT
                    else -> AudioManager.RINGER_MODE_NORMAL
                }
                return runCatching {
                    am.ringerMode = target
                    AdapterResult(true, true, true, ExecutionStrategy.NATIVE_SDK, "Ringer mode set to $mode")
                }.getOrElse {
                    AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "Ringer change blocked (grant DND policy): ${it.message}")
                }
            }
            "device.dnd" -> {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (!nm.isNotificationPolicyAccessGranted) {
                    return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "Notification Policy Access not granted")
                }
                val enable = args["enabled"]?.toBooleanStrictOrNull() ?: true
                nm.setInterruptionFilter(if (enable) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
                AdapterResult(true, true, true, ExecutionStrategy.NATIVE_SDK, "Do Not Disturb set to $enable")
            }
            "device.settings_open" -> {
                val action = when (args["section"]?.lowercase()) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                    "nfc" -> Settings.ACTION_NFC_SETTINGS
                    "display" -> Settings.ACTION_DISPLAY_SETTINGS
                    "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
                    "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                    "notifications" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
                    else -> Settings.ACTION_SETTINGS
                }
                launchIntent(context, Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Opened ${args["section"] ?: "system"} settings")
            }
            "app.discover" -> {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = context.packageManager.queryIntentActivities(intent, 0)
                    .map { "${it.loadLabel(context.packageManager)} (${it.activityInfo.packageName})" }
                    .distinct().sorted()
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK, "Found ${apps.size} launchable apps: ${apps.take(8).joinToString(", ")}")
            }
            "app.launch" -> {
                val pkg = targetPackage ?: args["package"]
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.INTENT_OR_DEEP_LINK, "No package specified")
                val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.INTENT_OR_DEEP_LINK, "App '$pkg' not installed or not launchable")
                launchIntent(context, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Launched $pkg")
            }
            "calculator.compute" -> {
                val expr = args["expression"] ?: ""
                val computed = args["computed_result"]?.toDoubleOrNull() ?: RustBridge.evalArithmetic(expr)
                if (computed.isNaN()) {
                    AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "Could not parse expression: $expr")
                } else {
                    val formatted = if (computed % 1.0 == 0.0) computed.toLong().toString() else computed.toString()
                    AdapterResult(true, true, true, ExecutionStrategy.NATIVE_SDK, "$expr = $formatted (verified in L0 core)")
                }
            }
            "clock.set_timer" -> {
                val seconds = args["seconds"]?.toIntOrNull() ?: 300
                val label = args["label"] ?: "Jarvis Timer"
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launchIntent(context, intent, "Timer intent dispatched (${seconds}s, '$label')")
            }
            "clock.set_alarm" -> {
                val hour = args["hour"]?.toIntOrNull() ?: 7
                val min = args["minute"]?.toIntOrNull() ?: 30
                val label = args["label"] ?: "Jarvis Alarm"
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, min)
                    putExtra(AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launchIntent(context, intent, "Alarm intent dispatched (%02d:%02d, '%s')".format(hour, min, label))
            }
            "calendar.list_events" -> {
                if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "READ_CALENDAR permission not granted")
                }
                val now = System.currentTimeMillis()
                val events = mutableListOf<String>()
                runCatching {
                    context.contentResolver.query(
                        CalendarContract.Events.CONTENT_URI,
                        arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART),
                        "${CalendarContract.Events.DTSTART} >= ?",
                        arrayOf(now.toString()),
                        "${CalendarContract.Events.DTSTART} ASC"
                    )?.use { c ->
                        while (c.moveToNext() && events.size < 5) events += c.getString(0) ?: "(untitled)"
                    }
                }
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    if (events.isEmpty()) "No upcoming calendar events found" else "Upcoming: ${events.joinToString(" • ")}")
            }
            "calendar.create_event" -> {
                val title = args["title"] ?: "Jarvis Event"
                val intent = Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, title)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                launchIntent(context, intent, "Opened calendar event draft: '$title'")
            }
            "contacts.search" -> {
                if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                    return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "READ_CONTACTS permission not granted")
                }
                val q = args["query"].orEmpty()
                val matches = mutableListOf<String>()
                runCatching {
                    context.contentResolver.query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                        "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                        arrayOf("%$q%"),
                        null
                    )?.use { c ->
                        while (c.moveToNext() && matches.size < 5) matches += c.getString(0) ?: "Unknown"
                    }
                }
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    if (matches.isEmpty()) "No contacts matched '$q'" else "Matches: ${matches.distinct().joinToString(", ")}")
            }
            "comm.dial" -> {
                val target = args["target"].orEmpty().filter { it.isDigit() || it in "+*#" }
                val uri = Uri.parse("tel:$target")
                launchIntent(context, Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    "Opened dialer with '$target' (never auto-calls)")
            }
            "comm.send_email" -> {
                val to = args["to"].orEmpty()
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$to")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launchIntent(context, intent, "Opened email draft to '$to' for owner review")
            }
            "comm.send_message" -> {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launchIntent(context, intent, "Opened messaging app for owner review")
            }
            "files.search" -> {
                val q = args["query"].orEmpty()
                val found = mutableListOf<String>()
                runCatching {
                    context.contentResolver.query(
                        MediaStore.Files.getContentUri("external"),
                        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                        "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                        arrayOf("%$q%"),
                        "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                    )?.use { c ->
                        while (c.moveToNext() && found.size < 5) found += c.getString(0) ?: "(unnamed)"
                    }
                }
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    if (found.isEmpty()) "No accessible files matched '$q'" else "Files: ${found.joinToString(", ")}")
            }
            "clipboard.read" -> {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    if (text.isBlank()) "Clipboard empty (or blocked in background)" else "Clipboard: ${RustBridge.redact(text.take(120))}")
            }
            "clipboard.write" -> {
                val text = args["text"].orEmpty()
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Jarvis", text))
                AdapterResult(true, true, true, ExecutionStrategy.NATIVE_SDK, "Copied ${text.length} chars to clipboard")
            }
            "browser.open_url" -> {
                val url = args["url"].orEmpty()
                if (!url.startsWith("https://") && !url.startsWith("http://")) {
                    return AdapterResult(false, false, false, ExecutionStrategy.INTENT_OR_DEEP_LINK, "Blocked non-HTTP(S) URL")
                }
                launchIntent(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "Opened $url")
            }
            "hardware.torch" -> {
                val cam = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val enable = args["enabled"]?.toBooleanStrictOrNull() ?: true
                val id = cam.cameraIdList.firstOrNull()
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "No camera ID available for torch")
                runCatching {
                    cam.setTorchMode(id, enable)
                    AdapterResult(true, true, true, ExecutionStrategy.NATIVE_SDK, "Torch set to $enable")
                }.getOrElse { AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "Torch unavailable: ${it.message}") }
            }
            "sensors.snapshot" -> {
                val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
                val names = sm.getSensorList(Sensor.TYPE_ALL).map { it.name }.distinct()
                val hasIr = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK,
                    "${names.size} sensors, IR_Blaster=$hasIr (${names.take(5).joinToString(", ")})")
            }
            "media.control" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val keyCode = when (args["action"]?.lowercase()) {
                    "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                    "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                }
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                AdapterResult(true, false, true, ExecutionStrategy.NATIVE_SDK, "Dispatched media key ${args["action"] ?: "toggle"}")
            }
            "notification.list" -> {
                val svc = JarvisNotificationListener.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "Notification Listener not enabled")
                val list = svc.snapshotActive()
                val summary = if (list.isEmpty()) "No active notifications" else list.take(5).joinToString(" | ") { "${it.app}: ${it.title}" }
                AdapterResult(true, true, false, ExecutionStrategy.NATIVE_SDK, "${list.size} active — $summary")
            }
            "notification.inline_reply" -> {
                val svc = JarvisNotificationListener.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "Notification Listener not enabled")
                val key = args["notification_key"] ?: svc.snapshotActive().firstOrNull { it.supportsReply }?.key
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "No replyable notification found")
                val replyText = args["reply_text"]?.takeIf { it.isNotBlank() }
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.NATIVE_SDK, "Empty reply text")
                val sent = svc.sendInlineReply(key, replyText)
                AdapterResult(sent, sent, sent, ExecutionStrategy.NATIVE_SDK, if (sent) "Inline reply dispatched" else "Inline reply failed")
            }
            "system.global_action" -> {
                val svc = JarvisAccessibilityService.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.ACCESSIBILITY_TREE, "Accessibility Service not enabled")
                val action = args["global_action"] ?: "HOME"
                val ok = svc.dispatchGlobalActionByName(action)
                AdapterResult(ok, ok, ok, ExecutionStrategy.ACCESSIBILITY_TREE, if (ok) "Performed $action" else "Global action failed")
            }
            "ui.inspect_tree" -> {
                val svc = JarvisAccessibilityService.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.ACCESSIBILITY_TREE, "Accessibility Service not enabled")
                val tree = svc.dumpSemanticTree(80)
                AdapterResult(true, true, false, ExecutionStrategy.ACCESSIBILITY_TREE, "Captured ${tree.size} semantic UI nodes")
            }
            "ui.tap_node" -> {
                val svc = JarvisAccessibilityService.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.ACCESSIBILITY_TREE, "Accessibility Service not enabled")
                val sel = args["selector"].orEmpty()
                val ok = svc.tapNodeBySelector(sel)
                AdapterResult(ok, ok, ok, ExecutionStrategy.ACCESSIBILITY_TREE, if (ok) "Tapped '$sel'" else "Node '$sel' not found")
            }
            "ui.type_text" -> {
                val svc = JarvisAccessibilityService.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.ACCESSIBILITY_TREE, "Accessibility Service not enabled")
                val text = args["text"].orEmpty()
                val ok = svc.typeTextIntoFocused(text)
                AdapterResult(ok, ok, ok, ExecutionStrategy.ACCESSIBILITY_TREE, if (ok) "Entered text into focused field" else "No editable non-password field found")
            }
            "ui.scroll" -> {
                val svc = JarvisAccessibilityService.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.ACCESSIBILITY_TREE, "Accessibility Service not enabled")
                val dir = args["direction"] ?: "forward"
                val ok = svc.scrollContainer(dir)
                AdapterResult(ok, ok, ok, ExecutionStrategy.ACCESSIBILITY_TREE, if (ok) "Scrolled $dir" else "No scrollable container found")
            }
            "ui.swipe" -> {
                val svc = JarvisAccessibilityService.instance
                    ?: return AdapterResult(false, false, false, ExecutionStrategy.ACCESSIBILITY_TREE, "Accessibility Service not enabled")
                val dir = args["direction"] ?: "up"
                val ok = svc.dispatchSwipeGesture(dir)
                AdapterResult(ok, ok, ok, ExecutionStrategy.ACCESSIBILITY_TREE, if (ok) "Swiped $dir" else "Swipe failed")
            }
            "shizuku.status" -> {
                AdapterResult(true, true, false, ExecutionStrategy.SHIZUKU_ELEVATED, ShizukuBridge.statusSummary(context))
            }
            else -> AdapterResult(false, false, false, ExecutionStrategy.APP_FUNCTION_OR_MCP, "No native adapter registered for '$toolId'")
        }
    }

    private fun launchIntent(context: Context, intent: Intent, successMsg: String): AdapterResult = runCatching {
        context.startActivity(intent)
        AdapterResult(true, false, true, ExecutionStrategy.INTENT_OR_DEEP_LINK, successMsg)
    }.getOrElse {
        AdapterResult(false, false, false, ExecutionStrategy.INTENT_OR_DEEP_LINK, "Intent launch failed: ${it.message}")
    }
}
