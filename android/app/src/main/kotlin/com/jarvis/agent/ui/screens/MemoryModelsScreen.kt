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
import androidx.compose.ui.platform.LocalContext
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
import com.jarvis.agent.intelligence.LocalLlmBackendSelector
import com.jarvis.agent.intelligence.ModelManager
import com.jarvis.agent.intelligence.NativeLlamaEngine
import com.jarvis.agent.security.EncryptedBackupManager
import com.jarvis.agent.security.KeystoreVault
import com.jarvis.agent.ui.theme.JarvisColors
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun MemoryModelsScreen(
    db: JarvisDatabase,
    engine: UniversalExecutionEngine,
    modelManager: ModelManager
) {
    val scope = rememberCoroutineScope()
    val powerMode by engine.powerMode.collectAsState()
    var query by remember { mutableStateOf("") }
    var newKey by remember { mutableStateOf("") }
    var newVal by remember { mutableStateOf("") }
    var refreshTick by remember { mutableIntStateOf(0) }
    var lastBackupEnvelope by remember { mutableStateOf<String?>(null) }
    var backupStatus by remember { mutableStateOf<String?>(null) }

    val models = remember { modelManager.catalog() }
    var llamaStatus by remember {
        mutableStateOf(
            "libjarvis_llama=${NativeLlamaEngine.isNativeLibLoaded} | loaded=${NativeLlamaEngine.isModelLoaded()}"
        )
    }
    var llmPrompt by remember { mutableStateOf("Give one short sentence explaining what an offline phone agent does.") }
    var llmOutput by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }

    var cloudEnabled by remember { mutableStateOf(IntelligenceRouter.cloudGatewayEnabled) }
    var cloudUrl by remember { mutableStateOf(IntelligenceRouter.cloudEndpoint) }
    var cloudApiKey by remember { mutableStateOf("") }

    val context = LocalContext.current
    val backendReport = remember(llamaStatus) { LocalLlmBackendSelector.probe(context) }
    val memories = remember(query, refreshTick) { db.searchMemory(query, 50) }
    val backends = remember(powerMode, cloudEnabled, llamaStatus) { IntelligenceRouter.listBackends(powerMode) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisColors.Void)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("MEMORY & ON-DEVICE AI", color = JarvisColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 18.sp, letterSpacing = 1.4.sp)
        }

        // Real On-Device llama.cpp Inference Engine & Model Downloader
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Cyan.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("ON-DEVICE LLAMA.CPP ENGINE (IN-PROCESS)", color = JarvisColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Text(llamaStatus, color = JarvisColors.Emerald, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Text(backendReport.summary, color = JarvisColors.TextSecondary, fontSize = 9.sp, fontFamily = FontFamily.Monospace)

                models.forEach { spec ->
                    val installed = modelManager.isInstalled(spec)
                    Text("${spec.displayName} • ${spec.approxSizeMb} MB • ${spec.license} • ${if (installed) "INSTALLED" else "NOT DOWNLOADED"}", color = JarvisColors.TextPrimary, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!installed) {
                            Button(onClick = {
                                scope.launch {
                                    llamaStatus = "Downloading ${spec.displayName}..."
                                    val res = modelManager.downloadAndVerify(spec) { p, msg ->
                                        downloadProgress = p
                                        llamaStatus = msg
                                    }
                                    llamaStatus = res.message
                                }
                            }) { Text("Download", fontSize = 11.sp) }
                        } else {
                            Button(onClick = {
                                scope.launch {
                                    val f = modelManager.localFileFor(spec)
                                    val ok = NativeLlamaEngine.loadModel(f.absolutePath, nCtx = 1024, nThreads = 4)
                                    llamaStatus = if (ok) "LOADED ${spec.filename}" else "Failed to load ${spec.filename}"
                                }
                            }) { Text("Load", fontSize = 11.sp) }
                            OutlinedButton(onClick = {
                                NativeLlamaEngine.unloadModel()
                                llamaStatus = "Unloaded model (RAM released)"
                            }) { Text("Unload", fontSize = 11.sp) }
                        }
                    }
                }
                if (downloadProgress > 0f && downloadProgress < 1f) {
                    LinearProgressIndicator(progress = { downloadProgress }, modifier = Modifier.fillMaxWidth())
                }

                OutlinedTextField(value = llmPrompt, onValueChange = { llmPrompt = it }, label = { Text("On-device LLM prompt") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        scope.launch {
                            llmOutput = "Generating locally on CPU..."
                            val res = NativeLlamaEngine.generate(llmPrompt, maxTokens = 48, temperature = 0.1f)
                            llmOutput = if (res.ok) {
                                "[${res.tokens} tok | TTFT=${res.ttftMs}ms | total=${res.totalMs}ms | %.2f tok/s | cancel=${res.cancelled}]\n${res.text}".format(res.tokensPerSec)
                            } else {
                                "LLM unavailable: ${res.error}"
                            }
                        }
                    }) { Text("Generate Offline", fontSize = 11.sp) }
                    OutlinedButton(onClick = { NativeLlamaEngine.cancelGeneration() }) { Text("Cancel", fontSize = 11.sp) }
                }
                llmOutput?.let { Text(it, color = JarvisColors.TextPrimary, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
            }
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

        // Opt-in Cloud L3
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Opt-in Cloud Gateway (HTTPS + redacted)", color = JarvisColors.TextPrimary, fontSize = 12.sp)
                    Switch(checked = cloudEnabled, onCheckedChange = {
                        cloudEnabled = it
                        IntelligenceRouter.cloudGatewayEnabled = it
                    })
                }
                if (cloudEnabled) {
                    OutlinedTextField(value = cloudUrl, onValueChange = { cloudUrl = it }, label = { Text("HTTPS endpoint") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = cloudApiKey, onValueChange = { cloudApiKey = it }, label = { Text("API Key (Keystore)") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Button(onClick = {
                        IntelligenceRouter.cloudEndpoint = cloudUrl.trim()
                        if (cloudApiKey.isNotBlank()) {
                            IntelligenceRouter.cloudApiKey = cloudApiKey.trim()
                            runCatching { KeystoreVault.encrypt(cloudApiKey.trim()) }
                            cloudApiKey = ""
                        }
                    }) { Text("Save Cloud Config", fontSize = 11.sp) }
                }
            }
        }

        // Encrypted Backup EXPORT + RESTORE
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("ENCRYPTED BACKUP & RESTORE (AES-256-GCM)", color = JarvisColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        runCatching {
                            val env = EncryptedBackupManager.createBackup(db.exportAllAsJson())
                            lastBackupEnvelope = env
                            backupStatus = "Exported JVBK (${env.length} bytes), Rust-verified=${RustBridge.verifyBackupEnvelope(env)}"
                        }.onFailure { backupStatus = "Export error: ${it.message}" }
                    }) { Text("Export", fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        val env = lastBackupEnvelope
                        backupStatus = if (env == null) "Export a backup first."
                        else EncryptedBackupManager.verifyAndRestore(env).message
                    }) { Text("Verify & Restore", fontSize = 12.sp) }
                }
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
                            MemoryRecord(UUID.randomUUID().toString().take(8), "preference", newKey.trim(), RustBridge.redact(newVal.trim()), "owner", true, System.currentTimeMillis())
                        )
                        newKey = ""; newVal = ""; refreshTick++
                    }
                }) { Text("Save Memory", fontSize = 12.sp) }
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
                }
                TextButton(onClick = { db.deleteMemory(m.id); refreshTick++ }) {
                    Text("Del", color = JarvisColors.Crimson, fontSize = 11.sp)
                }
            }
        }
    }
}
