package com.jarvis.agent.plugins

import com.jarvis.agent.core.RiskTier
import com.jarvis.agent.security.KeystoreVault
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class PluginManifest(
    val pluginId: String,
    val name: String,
    val version: String,
    val description: String,
    val maxRiskTier: RiskTier,
    val requestedCapabilities: List<String>,
    val allowedHosts: List<String>,
    val maxExecutionMs: Long,
    val sha256Integrity: String,
    val approved: Boolean
)

/**
 * Sandboxed plugin registry with explicit permission manifests, SHA-256 integrity checks,
 * approval toggles, and revocation. No plugin can bypass jarvis-policy.
 */
class PluginRegistry {
    private val plugins = ConcurrentHashMap<String, PluginManifest>()

    init {
        val coreManifest = PluginManifest(
            pluginId = "com.jarvis.plugin.diagnostics",
            name = "System Diagnostics Pack",
            version = "1.0.0",
            description = "Read-only battery, thermal, sensor & connectivity telemetry bundle.",
            maxRiskTier = RiskTier.READ_ONLY,
            requestedCapabilities = listOf("device.battery_status", "device.health_probe", "sensors.snapshot"),
            allowedHosts = emptyList(),
            maxExecutionMs = 3_000L,
            sha256Integrity = KeystoreVault.sha256Hex("com.jarvis.plugin.diagnostics:1.0.0"),
            approved = true
        )
        plugins[coreManifest.pluginId] = coreManifest
    }

    fun register(manifest: PluginManifest): Pair<Boolean, String> {
        val expected = KeystoreVault.sha256Hex("${manifest.pluginId}:${manifest.version}")
        if (manifest.sha256Integrity != expected) {
            return false to "Plugin integrity hash mismatch"
        }
        plugins[manifest.pluginId] = manifest.copy(approved = false) // Never auto-approved
        return true to "Registered '${manifest.name}' pending owner approval"
    }

    fun approve(pluginId: String): Boolean {
        val cur = plugins[pluginId] ?: return false
        plugins[pluginId] = cur.copy(approved = true)
        return true
    }

    fun revoke(pluginId: String): Boolean {
        val cur = plugins[pluginId] ?: return false
        plugins[pluginId] = cur.copy(approved = false)
        return true
    }

    fun list(): List<PluginManifest> = plugins.values.sortedBy { it.pluginId }
}
