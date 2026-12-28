package com.jarvis.agent.execution

import android.content.Context
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/**
 * Legitimate, optional Shizuku binder bridge.
 * Never activates or escalates privileges silently; owner must install Shizuku,
 * start it via Wireless Debugging/ADB, and explicitly grant Jarvis permission.
 */
object ShizukuBridge {
    const val REQUEST_CODE_SHIZUKU = 4107

    fun isInstalled(context: Context): Boolean =
        DeviceProbe.isPackageInstalled(context, "moe.shizuku.privileged.api")

    fun isBinderAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun isPermissionGranted(): Boolean = runCatching {
        isBinderAlive() &&
            !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestPermission(): Boolean = runCatching {
        if (!isBinderAlive() || Shizuku.isPreV11()) return false
        Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
        true
    }.getOrDefault(false)

    fun statusSummary(context: Context): String {
        val installed = isInstalled(context)
        val alive = isBinderAlive()
        val granted = isPermissionGranted()
        return when {
            !installed -> "Shizuku not installed (Standard Unrooted profile active)"
            !alive -> "Shizuku installed, service not running (start via Wireless Debugging or ADB)"
            !granted -> "Shizuku running, permission not granted to Project Jarvis"
            else -> "Shizuku binder authorized (UID=${runCatching { Shizuku.getUid() }.getOrDefault(-1)})"
        }
    }
}
