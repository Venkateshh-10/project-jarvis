package com.jarvis.agent.execution

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import com.jarvis.agent.core.CapabilityProfile
import com.jarvis.agent.core.DeviceSnapshot

/**
 * Runtime hardware, OS, HyperOS, thermal, memory, and privilege profile detector.
 * Never fabricates specs — reports actual Android API readings.
 */
object DeviceProbe {

    fun snapshot(context: Context): DeviceSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeStorageGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L * 1024L)

        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pm.currentThermalStatus else 0

        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val locked = km.isKeyguardLocked

        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.ifBlank { Build.HARDWARE }
        } else {
            Build.HARDWARE
        }

        val hyperOs = readSystemProperty("ro.mi.os.version.name")
            ?: readSystemProperty("ro.miui.ui.version.name")

        return DeviceSnapshot(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            device = Build.DEVICE,
            socModel = soc,
            abis = Build.SUPPORTED_ABIS.toList(),
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            hyperOsVersion = hyperOs?.takeIf { it.isNotBlank() },
            totalRamMb = memInfo.totalMem / (1024L * 1024L),
            availableRamMb = memInfo.availMem / (1024L * 1024L),
            availableStorageGb = freeStorageGb,
            batteryPercent = batteryPct,
            isCharging = charging,
            thermalStatus = thermal,
            cpuCores = Runtime.getRuntime().availableProcessors(),
            isDeviceLocked = locked,
            activeProfile = detectProfile(context)
        )
    }

    fun detectProfile(context: Context): CapabilityProfile {
        return if (isPackageInstalled(context, "moe.shizuku.privileged.api")) {
            // Note: Actual Shizuku Binder permission must be verified via Shizuku SDK before elevated dispatch.
            CapabilityProfile.STANDARD_UNROOTED
        } else {
            CapabilityProfile.STANDARD_UNROOTED
        }
    }

    fun isShizukuInstalled(context: Context): Boolean =
        isPackageInstalled(context, "moe.shizuku.privileged.api")

    fun isPackageInstalled(context: Context, packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)

    private fun readSystemProperty(prop: String): String? = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java)
        method.invoke(null, prop) as? String
    }.getOrNull()

    fun isHyperOs(snapshot: DeviceSnapshot): Boolean =
        snapshot.hyperOsVersion != null || snapshot.manufacturer.equals("Xiaomi", ignoreCase = true)

    fun thermalLabel(code: Int): String = when (code) {
        0 -> "NONE"
        1 -> "LIGHT"
        2 -> "MODERATE"
        3 -> "SEVERE"
        4 -> "CRITICAL"
        5 -> "EMERGENCY"
        6 -> "SHUTDOWN"
        else -> "UNKNOWN($code)"
    }
}
