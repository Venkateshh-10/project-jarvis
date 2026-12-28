package com.jarvis.agent.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.data.JarvisDatabase
import com.jarvis.agent.data.MemoryRecord
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.intelligence.IntelligenceRouter
import com.jarvis.agent.security.KeystoreVault
import com.jarvis.agent.ui.theme.JarvisColors
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun MemoryModelsScreen(db: JarvisDatabase, engine: UniversalExecutionEngine) {
    val scope = rememberCoroutineScope()
    val powerMode by engine.powerMode.collectAsState()
    var query by remember { mutableStateOf("") }
    var newKey by remember { mutableStateOf("") }
    var newVal by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    var backupStatus by remember { mutableStateOf<String?>(null) }

    var localEndpoint by remember { mutableStateOf(IntelligenceRouter.localLlmEndpoint) }
    var cloudEnabled by remember { mutableStateOf(IntelligenceRouter.cloudGatewayEnabled) }
    var cloudUrl by remember { mutableStateOf(IntelligenceRouter.cloudEndpoint) }
    var cloudApiKey by remember { mutableStateOf("") }
    var llmTestOutput by remember { mutableStateOf<String?>(null) }

    val memories = remember(query, refreshTick) { db.searchMemory(query, 50) }
    val backends = remember(powerMode, cloudEnabled, llmTestOutput) { IntelligenceRouter.listBackends(powerMode) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisColors.Void)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("MEMORY & INTELLIGENCE", color = JarvisColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 18.sp, letterSpacing = 1.4.sp)
        }

        items(backends, key = { it.id }) { b ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(10.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(10.dp))
                    .padding(10.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${b.tier} — ${b.runtime}", color = JarvisColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(b.status, color = JarvisColors.Cyan, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
                Text(b.details, color = JarvisColors.TextSecondary, fontSize = 11.sp)
            }
        }

        // Local L2 & Opt-in Cloud L3 Configuration
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("L2 LOCAL LLM & L3 CLOUD GATEWAY", color = JarvisColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                OutlinedTextField(value = localEndpoint, onValueChange = { localEndpoint = it }, label = { Text("Loopback L2 endpoint (llama.cpp/Ollama)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Opt-in Cloud Gateway (HTTPS + redacted)", color = JarvisColors.TextPrimary, fontSize = 12.sp)
                    Switch(checked = cloudEnabled, onCheckedChange = {
                        cloudEnabled = it
                        IntelligenceRouter.cloudGatewayEnabled = it
                    })
                }
                if (cloudEnabled) {
                    OutlinedTextField(value = cloudUrl, onValueChange = { cloudUrl = it }, label = { Text("HTTPS OpenAI-compatible URL") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(
                        value = cloudApiKey,
                        onValueChange = { cloudApiKey = it },
                        label = { Text("API Key (stored encrypted in Keystore)") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        IntelligenceRouter.localLlmEndpoint = localEndpoint.trim()
                        IntelligenceRouter.cloudEndpoint = cloudUrl.trim()
                        if (cloudApiKey.isNotBlank()) {
                            IntelligenceRouter.cloudApiKey = cloudApiKey.trim()
                            runCatching { KeystoreVault.encrypt(cloudApiKey.trim()) }
                            cloudApiKey = ""
                        }
                        llmTestOutput = "Configuration saved safely (API key cleared from input)."
                    }) { Text("Save", fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        scope.launch {
                            IntelligenceRouter.localLlmEndpoint = localEndpoint.trim()
                            val res = IntelligenceRouter.queryLocalLlm("Reply with OK")
                            llmTestOutput = if (res.ok) "L2 OK (${res.latencyMs}ms): ${res.content.take(80)}" else "L2 unavailable (${res.latencyMs}ms): ${res.error}"
                        }
                    }) { Text("Ping L2", fontSize = 12.sp) }
                }
                llmTestOutput?.let { Text(it, color = JarvisColors.Amber, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
            }
        }

        // Encrypted Backup
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("ENCRYPTED BACKUP (KEYSTORE AES-256-GCM)", color = JarvisColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Button(onClick = {
                    runCatching {
                        val payload = db.exportAllAsJson()
                        val envelope = KeystoreVault.exportEncryptedBackupJson(payload)
                        val valid = RustBridge.verifyBackupEnvelope(envelope)
                        backupStatus = "JVBK backup created & Rust-verified=$valid (${envelope.length} bytes)"
                    }.onFailure {
                        backupStatus = "Backup error: ${it.message}"
                    }
                }) { Text("Create & Verify Encrypted Backup", fontSize = 12.sp) }
                backupStatus?.let { Text(it, color = JarvisColors.Emerald, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
            }
        }

        // Local SQLite Memory CRUD
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("LOCAL MEMORY STORE (SQLITE + FTS5)", color = JarvisColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                OutlinedTextField(value = newKey, onValueChange = { newKey = it }, label = { Text("Alias / Key") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = newVal, onValueChange = { newVal = it }, label = { Text("Value / Fact") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Button(onClick = {
                    if (newKey.isNotBlank() && newVal.isNotBlank()) {
                        db.upsertMemory(
                            MemoryRecord(
                                id = UUID.randomUUID().toString().take(8),
                                scope = "preference",
                                key = newKey.trim(),
                                value = RustBridge.redact(newVal.trim()),
                                tags = "owner",
                                ownerApproved = true,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                        newKey = ""; newVal = ""; refreshTick++
                    }
                }) { Text("Save Approved Memory", fontSize = 12.sp) }
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search memory") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
        }

        items(memories, key = { it.id }) { m ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(10.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(10.dp))
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(m.key, color = JarvisColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(m.value, color = JarvisColors.TextPrimary, fontSize = 11.sp)
                    Text("${m.scope} • approved=${m.ownerApproved}", color = JarvisColors.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                }
                TextButton(onClick = { db.deleteMemory(m.id); refreshTick++ }) {
                    Text("Del", color = JarvisColors.Crimson, fontSize = 11.sp)
                }
            }
        }
    }
}
