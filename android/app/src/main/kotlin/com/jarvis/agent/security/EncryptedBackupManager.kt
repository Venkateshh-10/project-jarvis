package com.jarvis.agent.security

import com.jarvis.agent.core.RustBridge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class RestoreResult(
    val ok: Boolean,
    val schemaVersion: Int,
    val decryptedJson: String?,
    val message: String
)

/**
 * Full encrypted backup & restore workflow for JVBK AES-256-GCM envelopes.
 * Verifies magic header, schema compatibility, and Rust SHA-256 checksum BEFORE decrypting.
 */
object EncryptedBackupManager {
    private val json = Json { ignoreUnknownKeys = true }

    fun createBackup(payloadJson: String, schemaVersion: Int = 1): String =
        KeystoreVault.exportEncryptedBackupJson(payloadJson, schemaVersion)

    fun verifyAndRestore(envelopeJson: String): RestoreResult {
        if (!RustBridge.verifyBackupEnvelope(envelopeJson)) {
            return RestoreResult(false, -1, null, "Backup failed Rust JVBK integrity/schema verification")
        }
        return runCatching {
            val obj = json.parseToJsonElement(envelopeJson).jsonObject
            val version = obj["schema_version"]?.jsonPrimitive?.intOrNull ?: 1
            val iv = obj["iv_base64"]?.jsonPrimitive?.contentOrNull
                ?: return@runCatching RestoreResult(false, version, null, "Missing IV")
            val ct = obj["ciphertext_base64"]?.jsonPrimitive?.contentOrNull
                ?: return@runCatching RestoreResult(false, version, null, "Missing ciphertext")
            val plaintext = KeystoreVault.decrypt(iv, ct)
            RestoreResult(true, version, plaintext, "Verified & decrypted schema v$version backup (${plaintext.length} chars)")
        }.getOrElse {
            RestoreResult(false, -1, null, "Decrypt failed: ${it.message}")
        }
    }
}
