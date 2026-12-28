package com.jarvis.agent.execution

import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings

data class ResolvedApp(
    val intent: Intent,
    val label: String,
    val packageName: String,
    val method: String // direct_package | label_exact | package_match | label_fuzzy | role_category | files_fallback
)

/**
 * Dynamic installed-app resolver (zero hardcoded OEM package requirements).
 * Works for ANY launchable app installed on the device, with standard Android
 * role/category and DocumentsUI fallbacks when a requested package is absent.
 */
object AppResolver {

    fun listLaunchable(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0)
            .map { info ->
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.activityInfo.packageName)
                label to info.activityInfo.packageName
            }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    fun resolve(context: Context, requestedPackage: String?, appName: String?): ResolvedApp? {
        val pm = context.packageManager

        // 1. Direct package match ONLY if actually installed and launchable.
        if (!requestedPackage.isNullOrBlank()) {
            pm.getLaunchIntentForPackage(requestedPackage)?.let { launch ->
                val label = runCatching {
                    val info = pm.getApplicationInfo(requestedPackage, 0)
                    pm.getApplicationLabel(info).toString()
                }.getOrDefault(requestedPackage)
                return ResolvedApp(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), label, requestedPackage, "direct_package")
            }
        }

        // Derive clean query from appName or trailing segment of requestedPackage.
        val rawQuery = appName?.trim().takeIf { !it.isNullOrBlank() }
            ?: requestedPackage?.substringAfterLast('.')?.trim()
            ?: return null
        val q = rawQuery.lowercase()
            .replace(Regex("(?i)\\b(app|application|the|my|please)\\b"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (q.isBlank()) return null

        // 2. Dynamic scan across ALL installed launchable apps.
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed: List<ResolveInfo> = pm.queryIntentActivities(main, 0)
        val scored = installed.mapNotNull { info ->
            val pkg = info.activityInfo.packageName
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
            val lLow = label.lowercase().trim()
            val pLow = pkg.lowercase()
            val pSegs = pLow.split('.')
            val score = when {
                lLow == q -> 100
                pLow == q -> 98
                pSegs.any { it == q } -> 90
                lLow.startsWith(q) -> 80
                q.length >= 3 && lLow.contains(q) -> 70
                q.length >= 3 && pLow.contains(q) -> 60
                q.split(' ').filter { it.length >= 3 }.any { tok -> lLow.contains(tok) } -> 50
                q.length >= 4 && !q.contains(' ') && (levenshtein(q, lLow) <= 2 || pSegs.any { it.length >= 4 && levenshtein(q, it) <= 2 }) -> 45
                else -> 0
            }
            if (score > 0) Triple(info, label, score) else null
        }.sortedByDescending { it.third }

        scored.firstOrNull()?.let { (info, label, score) ->
            val pkg = info.activityInfo.packageName
            val launch = pm.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ?: Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(pkg, info.activityInfo.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val method = when {
                score >= 98 -> "label_exact"
                score >= 90 -> "package_match"
                else -> "label_fuzzy"
            }
            return ResolvedApp(launch, label, pkg, method)
        }

        // 3. Standard Android role / category fallbacks (OEM-agnostic, no hardcoded brand packages).
        val categoryIntent: Intent? = when {
            q in setOf("files", "file", "file manager", "documents", "downloads", "explorer") -> {
                // Prefer installed DocumentsUI launcher activity if exposed, else ACTION_OPEN_DOCUMENT.
                val docsHit = installed.firstOrNull {
                    val p = it.activityInfo.packageName.lowercase()
                    p.contains("documentsui") || p.contains("filemanager") || p.contains("nbu.files")
                }
                if (docsHit != null) {
                    val pkg = docsHit.activityInfo.packageName
                    val label = runCatching { docsHit.loadLabel(pm).toString() }.getOrDefault("Files")
                    return ResolvedApp(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            .setClassName(pkg, docsHit.activityInfo.name)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        label, pkg, "files_fallback"
                    )
                }
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
            }
            q in setOf("calculator", "calc") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)
            q in setOf("calendar", "cal") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
            q in setOf("contacts", "people") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CONTACTS)
            q in setOf("messages", "messaging", "sms", "text") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)
            q in setOf("browser", "chrome", "web", "internet") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
            q in setOf("email", "mail", "gmail") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_EMAIL)
            q in setOf("gallery", "photos") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY)
            q in setOf("maps", "map") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MAPS)
            q in setOf("music", "audio") -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC)
            q in setOf("camera", "cam") -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            q in setOf("clock", "alarm", "timer") -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
            q in setOf("settings", "setting") -> Intent(Settings.ACTION_SETTINGS)
            q in setOf("phone", "dialer", "call") -> Intent(Intent.ACTION_DIAL)
            else -> null
        }

        if (categoryIntent != null) {
            categoryIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolved = pm.resolveActivity(categoryIntent, 0)
            if (resolved != null) {
                val pkg = resolved.activityInfo.packageName
                val label = runCatching { resolved.loadLabel(pm).toString() }.getOrDefault(rawQuery)
                return ResolvedApp(categoryIntent, label, pkg, "role_category")
            }
        }
        return null
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in a.indices) {
            curr[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                curr[j + 1] = minOf(prev[j + 1] + 1, curr[j] + 1, prev[j] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}
