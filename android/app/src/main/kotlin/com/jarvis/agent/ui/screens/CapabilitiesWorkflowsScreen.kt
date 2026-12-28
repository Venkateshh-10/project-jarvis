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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Intent
import android.provider.Settings
import com.jarvis.agent.core.PowerMode
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.data.JarvisDatabase
import com.jarvis.agent.execution.CapabilityAdapters
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.execution.VirtualDisplayManager
import com.jarvis.agent.plugins.PluginRegistry
import com.jarvis.agent.services.FloatingHudService
import com.jarvis.agent.services.JarvisAccessibilityService
import com.jarvis.agent.ui.theme.JarvisColors
import com.jarvis.agent.voice.SherpaVoiceEngine
import com.jarvis.agent.workflow.WorkflowExecutor
import com.jarvis.agent.workflow.WorkflowRecorderHelper
import kotlinx.coroutines.launch

@Composable
fun CapabilitiesWorkflowsScreen(
    engine: UniversalExecutionEngine,
    workflowExecutor: WorkflowExecutor,
    db: JarvisDatabase,
    sherpaVoice: SherpaVoiceEngine,
    virtualDisplayManager: VirtualDisplayManager,
    pluginRegistry: PluginRegistry
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val powerMode by engine.powerMode.collectAsState()
    val isRecording by JarvisAccessibilityService.isRecording.collectAsState()
    val recordedActions by JarvisAccessibilityService.recordedActions.collectAsState()
    val capabilities = remember(powerMode) { CapabilityAdapters.listCapabilities(context) }

    var simOutput by remember { mutableStateOf<String?>(null) }
    var wfOutput by remember { mutableStateOf<String?>(null) }
    var ocrOutput by remember { mutableStateOf<String?>(null) }
    var voiceTestOutput by remember { mutableStateOf<String?>(null) }
    var vdStatus by remember { mutableStateOf(virtualDisplayManager.status().message) }
    var pluginTick by remember { mutableIntStateOf(0) }
    val plugins = remember(pluginTick) { pluginRegistry.list() }
    var refreshTick by remember { mutableIntStateOf(0) }
    val savedWorkflows = remember(refreshTick) { db.listSavedWorkflows() }

    val morningWorkflowJson = remember {
        """{"workflow_id":"wf-morning","name":"Morning Briefing","version":1,"description":"Read battery, connectivity, and sensors in parallel.","triggers":["morning briefing"],"approved":true,"offline_capable":true,"variables":{},"steps":[{"step_id":"s1","title":"Battery","kind":"action","tool_id":"device.battery_status","target_package":null,"args":{},"depends_on":[],"preferred_strategy":"native_sdk","risk_tier":"read_only","preconditions":[],"postconditions":["battery_known"],"ui_selector":null,"resource_lock":null},{"step_id":"s2","title":"Connectivity","kind":"action","tool_id":"device.connectivity","target_package":null,"args":{},"depends_on":[],"preferred_strategy":"native_sdk","risk_tier":"read_only","preconditions":[],"postconditions":["conn_known"],"ui_selector":null,"resource_lock":null},{"step_id":"s3","title":"Sensors","kind":"action","tool_id":"sensors.snapshot","target_package":null,"args":{},"depends_on":["s1","s2"],"preferred_strategy":"native_sdk","risk_tier":"read_only","preconditions":[],"postconditions":["sensors_listed"],"ui_selector":null,"resource_lock":null}]}"""
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisColors.Void)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("CAPABILITIES & WORKFLOWS", color = JarvisColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 18.sp, letterSpacing = 1.4.sp)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PowerMode.entries.forEach { mode ->
                    FilterChip(
                        selected = powerMode == mode,
                        onClick = { engine.setPowerMode(mode) },
                        label = { Text(mode.name, fontSize = 11.sp) }
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("A11y", fontSize = 11.sp) }
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("Notif", fontSize = 11.sp) }
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("IME", fontSize = 11.sp) }
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("WriteSet", fontSize = 11.sp) }
            }
        }

        // Teach-Once-Run-Forever Recorder
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, if (isRecording) JarvisColors.Crimson else JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    if (isRecording) "● RECORDING (${recordedActions.size} safe actions)" else "TEACH ONCE, RUN FOREVER RECORDER",
                    color = if (isRecording) JarvisColors.Crimson else JarvisColors.Cyan,
                    fontWeight = FontWeight.Bold, fontSize = 11.sp, fontFamily = FontFamily.Monospace
                )
                Text("Captures clicks into a parameterized DAG while strictly skipping passwords & secure screens.", color = JarvisColors.TextSecondary, fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            if (!isRecording) {
                                JarvisAccessibilityService.startRecording()
                            } else {
                                val actions = JarvisAccessibilityService.stopRecording()
                                if (actions.isNotEmpty()) {
                                    val wfJson = WorkflowRecorderHelper.buildWorkflowJson("Recorded Workflow", "run recorded", actions)
                                    db.saveWorkflow("wf-rec-${System.currentTimeMillis() % 10000}", "Recorded (${actions.size} steps)", 1, false, wfJson)
                                    simOutput = RustBridge.simulateWorkflow(wfJson)
                                    refreshTick++
                                } else {
                                    wfOutput = "No non-sensitive UI actions recorded yet (enable Accessibility first)."
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = if (isRecording) JarvisColors.Crimson else JarvisColors.Cyan)
                    ) { Text(if (isRecording) "Stop & Save" else "Start Recording", color = if (isRecording) JarvisColors.TextPrimary else JarvisColors.Void, fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val svc = JarvisAccessibilityService.instance
                            ocrOutput = if (svc == null) {
                                "Enable Accessibility Service to run on-device ML Kit OCR."
                            } else {
                                val res = svc.captureScreenAndOcr()
                                if (res.ok) "OCR ${res.elapsedMs}ms (${res.blockCount} blocks): ${res.text.take(220)}" else "OCR failed: ${res.error}"
                            }
                        }
                    }) { Text("OCR Screen", fontSize = 11.sp) }
                }
                ocrOutput?.let { Text(it, color = JarvisColors.Emerald, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
            }
        }

        // Workflow DAG Simulator & Parallel Executor
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("WORKFLOW DAG SIMULATOR & CHECKPOINTED RUNNER", color = JarvisColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { simOutput = RustBridge.simulateWorkflow(morningWorkflowJson) }) {
                        Text("Simulate", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val res = workflowExecutor.runFromJson(morningWorkflowJson)
                            wfOutput = "${res.message} [run=${res.runId}, steps=${res.completedSteps}]"
                        }
                    }) { Text("Run Parallel DAG", fontSize = 12.sp) }
                }
                simOutput?.let { Text(it, color = JarvisColors.Emerald, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                wfOutput?.let { Text(it, color = JarvisColors.Cyan, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                if (savedWorkflows.isNotEmpty()) {
                    Text("Saved workflows: ${savedWorkflows.joinToString { it.second }}", color = JarvisColors.TextSecondary, fontSize = 10.sp)
                }
            }
        }

        // Offline Sherpa-ONNX Voice, VirtualDisplay, HUD & Plugin Controls
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("OFFLINE VOICE (SHERPA-ONNX), VIRTUAL DISPLAY & HUD", color = JarvisColors.Cyan, fontWeight = FontWeight.Bold, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                Text(sherpaVoice.statusSummary(), color = JarvisColors.Emerald, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = {
                        scope.launch {
                            val (ok, msg, _) = sherpaVoice.synthesizeOffline("Project Jarvis offline voice ready", playAudio = true)
                            voiceTestOutput = if (ok) msg else "TTS error: $msg"
                        }
                    }) { Text("Test Offline TTS", fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        val st = if (virtualDisplayManager.status().active) {
                            virtualDisplayManager.release()
                            virtualDisplayManager.status()
                        } else {
                            virtualDisplayManager.create(720, 1280, 320)
                        }
                        vdStatus = st.message
                    }) { Text("Toggle VD", fontSize = 11.sp) }
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startForegroundService(Intent(context, FloatingHudService::class.java))
                        }
                    }) { Text("Start HUD", fontSize = 11.sp) }
                }
                voiceTestOutput?.let { Text(it, color = JarvisColors.Emerald, fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                Text("VirtualDisplay: $vdStatus", color = JarvisColors.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                plugins.forEach { p ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${p.name} v${p.version} (${p.maxRiskTier})", color = JarvisColors.TextPrimary, fontSize = 10.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            if (p.approved) pluginRegistry.revoke(p.pluginId) else pluginRegistry.approve(p.pluginId)
                            pluginTick++
                        }) { Text(if (p.approved) "Revoke" else "Approve", fontSize = 10.sp) }
                    }
                }
            }
        }

        item {
            Text("REGISTERED ADAPTERS (${capabilities.size})", color = JarvisColors.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.2.sp)
        }

        items(capabilities, key = { it.toolId }) { cap ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.Surface, RoundedCornerShape(10.dp))
                    .border(1.dp, JarvisColors.Border, RoundedCornerShape(10.dp))
                    .padding(10.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(cap.toolId, color = JarvisColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    Text(
                        if (cap.available) "READY" else "SETUP",
                        color = if (cap.available) JarvisColors.Emerald else JarvisColors.Amber,
                        fontSize = 10.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace
                    )
                }
                Text(cap.description, color = JarvisColors.TextSecondary, fontSize = 11.sp)
                Text("${cap.category} • ${cap.preferredStrategy} • ${cap.riskTier} • ${cap.statusReason}", color = JarvisColors.TextSecondary, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
            }
        }
    }
}
