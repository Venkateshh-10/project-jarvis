package com.jarvis.agent.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.jarvis.agent.agent.AgentStepTrace
import com.jarvis.agent.core.ActionReceipt
import com.jarvis.agent.core.IntelligenceMode
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.services.FloatingHudService
import com.jarvis.agent.services.JarvisAccessibilityService
import com.jarvis.agent.services.JarvisVoiceService
import com.jarvis.agent.ui.theme.JarvisColors
import com.jarvis.agent.voice.SherpaVoiceEngine
import com.jarvis.agent.voice.VoiceEngine
import com.jarvis.agent.voice.VoiceState
import com.jarvis.agent.web.WebSource
import kotlinx.coroutines.launch
import kotlin.math.sin

@Composable
fun AssistantScreen(
    engine: UniversalExecutionEngine,
    voiceEngine: VoiceEngine,
    sherpaVoice: SherpaVoiceEngine
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val isStopped by engine.isStopped.collectAsState()
    val isThinking by engine.isThinking.collectAsState()
    val agentSteps by engine.agentSteps.collectAsState()
    val lastSources by engine.lastSources.collectAsState()
    val receipts by engine.recentReceipts.collectAsState()
    val pending by engine.pendingConfirmation.collectAsState()
    val powerMode by engine.powerMode.collectAsState()
    val intelMode by engine.intelligenceMode.collectAsState()

    val voiceState by voiceEngine.state.collectAsState()
    val partial by voiceEngine.partialTranscript.collectAsState()
    val localeTag by voiceEngine.localeTag.collectAsState()
    val rmsLevel by voiceEngine.rmsLevel.collectAsState()
    val lastTtfaMs by voiceEngine.lastTtfaMs.collectAsState()

    val handsFreeActive by JarvisVoiceService.active.collectAsState()
    val handsFreeRms by JarvisVoiceService.rms.collectAsState()
    val handsFreeTranscript by JarvisVoiceService.liveTranscript.collectAsState()
    val orbRunning by FloatingHudService.running.collectAsState()
    val a11yConnected by JarvisAccessibilityService.connected.collectAsState()
    val micLabel = remember { voiceEngine.activeInputDeviceLabel() }

    var hasMicPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                hasOverlayPerm = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var commandText by remember { mutableStateOf("") }
    var voiceNotice by remember { mutableStateOf<String?>(null) }
    var pttActive by remember { mutableStateOf(false) }
    var pttRms by remember { mutableFloatStateOf(0f) }
    var pttPartial by remember { mutableStateOf("") }

    val startHandsFree = {
        val intent = Intent(context, JarvisVoiceService::class.java)
        ContextCompat.startForegroundService(context, intent)
    }
    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPerm = granted
        if (granted) {
            voiceNotice = null
            startHandsFree()
        } else {
            voiceNotice = "RECORD_AUDIO permission denied"
        }
    }

    val toggleOrb: () -> Unit = {
        hasOverlayPerm = Settings.canDrawOverlays(context)
        hasMicPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (orbRunning) {
            context.startService(Intent(context, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_HIDE))
        } else if (!hasOverlayPerm) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        } else {
            ContextCompat.startForegroundService(
                context,
                Intent(context, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_SHOW_ORB)
            )
        }
    }

    val toggleHandsFree: () -> Unit = {
        if (handsFreeActive) {
            context.startService(Intent(context, JarvisVoiceService::class.java).setAction(JarvisVoiceService.ACTION_STOP))
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voiceNotice = null
            startHandsFree()
        } else {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val runSmart: (String, Boolean) -> Unit = { cmd, speakReply ->
        if (cmd.isNotBlank()) {
            scope.launch {
                if (speakReply) {
                    sherpaVoice.playAckInstant("on_it", actuallyWriteAudio = true)
                }
                val receipt = engine.executeSmart(cmd)
                if (speakReply) {
                    sherpaVoice.synthesizeDetailed(receipt.message.take(180), playAudio = true)
                }
            }
        }
    }

    val quickChips = listOf(
        "What is the weather in Chennai?",
        "Latest news about Android",
        "Who invented Rust programming language?",
        "Open Settings",
        "Open Calculator and compute 250 × 48",
        "Check battery status",
        "Check connectivity",
        "Set a 5 minute timer"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisColors.Void)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Header + Out-of-band Emergency Stop
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    "PROJECT JARVIS",
                    color = JarvisColors.Cyan,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp
                )
                Text(
                    "Core: ${if (RustBridge.isNativeLoaded) "Rust Native" else "Kotlin"} • $powerMode",
                    color = JarvisColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
            Button(
                onClick = {
                    if (isStopped) {
                        engine.resetEmergencyStop()
                    } else {
                        pttActive = false
                        pttRms = 0f
                        voiceEngine.stopAll()
                        sherpaVoice.stopAll()
                        if (handsFreeActive) {
                            context.startService(Intent(context, JarvisVoiceService::class.java).setAction(JarvisVoiceService.ACTION_STOP))
                        }
                        engine.triggerEmergencyStop("ui_button")
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isStopped) JarvisColors.Emerald else JarvisColors.Crimson
                ),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (isStopped) "RESET" else "STOP", fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(10.dp))

        // Live Voice Waveform Card + Hands-Free Sherpa-ONNX Wake-Word Toggle
        val effectiveListening = handsFreeActive || pttActive || voiceState == VoiceState.LISTENING
        val effectiveRms = when {
            handsFreeActive -> handsFreeRms
            pttActive -> pttRms
            else -> rmsLevel
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(88.dp)
                .background(JarvisColors.Surface, RoundedCornerShape(14.dp))
                .border(
                    1.dp,
                    when {
                        isStopped -> JarvisColors.Crimson
                        handsFreeActive -> JarvisColors.Emerald
                        else -> JarvisColors.Border
                    },
                    RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        when {
                            isStopped -> "EMERGENCY STOP ACTIVE — ALL HALTED"
                            isThinking -> "THINKING / PLANNING ($intelMode)..."
                            handsFreeActive -> "HANDS-FREE 'HEY JARVIS' (SHERPA-ONNX)"
                            pttActive -> "LISTENING OFFLINE (SHERPA-ONNX)..."
                            voiceState == VoiceState.LISTENING -> "LISTENING ($localeTag)..."
                            else -> "$intelMode • L0 + AGENT READY"
                        },
                        color = when {
                            isStopped -> JarvisColors.Crimson
                            isThinking -> JarvisColors.Amber
                            handsFreeActive || pttActive -> JarvisColors.Emerald
                            else -> JarvisColors.Cyan
                        },
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = orbRunning,
                            onClick = { toggleOrb() },
                            label = { Text(if (orbRunning) "ORB ON" else "ORB", fontSize = 9.sp) },
                            modifier = Modifier.height(24.dp)
                        )
                        FilterChip(
                            selected = handsFreeActive,
                            onClick = { toggleHandsFree() },
                            label = { Text(if (handsFreeActive) "WAKE ON" else "WAKE OFF", fontSize = 9.sp) },
                            modifier = Modifier.height(24.dp)
                        )
                    }
                }
                VoiceWaveform(active = effectiveListening || isThinking, stopped = isStopped, rmsLevel = if (isThinking) 0.65f else effectiveRms)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "$micLabel • EN${if (lastTtfaMs > 0) " • TTFA=${lastTtfaMs}ms" else ""}",
                        color = JarvisColors.TextSecondary, fontSize = 9.sp, fontFamily = FontFamily.Monospace
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IntelligenceMode.entries.forEach { mode ->
                            Text(
                                mode.name.take(3),
                                color = if (intelMode == mode) JarvisColors.Cyan else JarvisColors.TextSecondary,
                                fontSize = 9.sp,
                                fontWeight = if (intelMode == mode) FontWeight.Bold else FontWeight.Normal,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .clickable { engine.setIntelligenceMode(mode) }
                                    .padding(horizontal = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        // One-time setup pill (auto-disappears once Mic + Overlay + Accessibility are granted)
        if (!hasMicPerm || !hasOverlayPerm || !a11yConnected) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(JarvisColors.SurfaceElevated, RoundedCornerShape(10.dp))
                    .border(1.dp, JarvisColors.Amber.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "Setup:",
                    color = JarvisColors.Amber,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
                if (!hasMicPerm) {
                    Text(
                        "Mic",
                        color = JarvisColors.Cyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clickable { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) }.padding(horizontal = 4.dp)
                    )
                }
                if (!hasOverlayPerm) {
                    Text(
                        "Overlay",
                        color = JarvisColors.Cyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clickable { toggleOrb() }.padding(horizontal = 4.dp)
                    )
                }
                if (!a11yConnected) {
                    Text(
                        "Accessibility",
                        color = JarvisColors.Cyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clickable {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        }.padding(horizontal = 4.dp)
                    )
                }
            }
        }

        val liveLine = voiceNotice
            ?: pttPartial.takeIf { it.isNotBlank() }?.let { "Sherpa: $it" }
            ?: handsFreeTranscript.takeIf { it.isNotBlank() }?.let { "Voice: $it" }
            ?: partial.takeIf { it.isNotBlank() }?.let { "Heard: $it" }
        if (!liveLine.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                liveLine,
                color = JarvisColors.Amber,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Explicit Owner Confirmation Gate for External/Irreversible Actions
        pending?.let { conf ->
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = JarvisColors.CrimsonDark),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, JarvisColors.Amber, RoundedCornerShape(12.dp))
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        "APPROVAL REQUIRED // ${conf.riskTier}",
                        color = JarvisColors.Amber,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    Text("Tool: ${conf.toolId}", color = JarvisColors.TextPrimary, fontSize = 12.sp)
                    Text(conf.reason, color = JarvisColors.TextSecondary, fontSize = 11.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { engine.confirmPending() },
                            colors = ButtonDefaults.buttonColors(containerColor = JarvisColors.Emerald)
                        ) { Text("Approve & Execute", fontSize = 12.sp) }
                        OutlinedButton(onClick = { engine.dismissConfirmation() }) {
                            Text("Cancel", fontSize = 12.sp, color = JarvisColors.TextPrimary)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Quick Command Chips (Web Intelligence + Native + Agent)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(quickChips) { chip ->
                AssistChip(
                    onClick = { runSmart(chip, false) },
                    label = { Text(chip, fontSize = 11.sp, color = JarvisColors.TextPrimary) }
                )
            }
        }

        // Live AgentLoop Trace Chips
        if (agentSteps.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(agentSteps, key = { "${it.stepIndex}_${it.phase}" }) { s ->
                    AgentStepChip(s)
                }
            }
        }

        // Clickable Grounded Web Source Citations
        if (lastSources.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(lastSources, key = { it.url }) { src ->
                    SourceChip(src) {
                        if (src.url.startsWith("https://")) {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(src.url))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Action Receipts Stream
        Text(
            "EXECUTION RECEIPTS (${receipts.size})${if (isThinking) " • RUNNING AGENT..." else ""}",
            color = if (isThinking) JarvisColors.Amber else JarvisColors.TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.2.sp
        )
        Spacer(Modifier.height(6.dp))
        val receiptsListState = rememberLazyListState()
        LaunchedEffect(receipts.firstOrNull()?.actionId) {
            if (receipts.isNotEmpty()) {
                receiptsListState.animateScrollToItem(0)
            }
        }
        LazyColumn(
            state = receiptsListState,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(receipts, key = { it.actionId }) { receipt ->
                ReceiptCard(receipt)
            }
        }

        Spacer(Modifier.height(8.dp))

        // Command Input + Offline Voice Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = commandText,
                onValueChange = { commandText = it },
                placeholder = { Text("Ask anything or command Jarvis...", fontSize = 13.sp, maxLines = 1) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )
            IconButton(
                onClick = {
                    voiceNotice = null
                    if (pttActive) {
                        sherpaVoice.stopAll()
                        pttActive = false
                        pttRms = 0f
                        return@IconButton
                    }
                    // Production push-to-talk uses verified offline Sherpa-ONNX Zipformer STT -> executeSmart() -> VITS TTS.
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        return@IconButton
                    }
                    if (sherpaVoice.findSttDir() != null) {
                        pttActive = true
                        pttPartial = "Warming offline STT..."
                        scope.launch {
                            sherpaVoice.prewarmAll()
                            sherpaVoice.warmAckCache()
                            sherpaVoice.startLiveStreamingCapture(
                                useWakeWord = false,
                                onRms = { pttRms = it },
                                onPartial = { pttPartial = it },
                                onWake = {},
                                onFinal = { heard ->
                                    pttPartial = heard
                                    pttActive = false
                                    pttRms = 0f
                                    sherpaVoice.stopAll()
                                    runSmart(heard, true)
                                },
                                onError = { err ->
                                    pttActive = false
                                    pttRms = 0f
                                    voiceNotice = err
                                }
                            )
                        }
                    } else {
                        // Explicit fallback if offline Sherpa weights have not been installed yet.
                        voiceEngine.startListening(
                            onFinalResult = { heard -> runSmart(heard, true) },
                            onError = { err -> voiceNotice = err }
                        )
                    }
                },
                modifier = Modifier
                    .background(if (pttActive) JarvisColors.Emerald.copy(alpha = 0.25f) else JarvisColors.SurfaceElevated, RoundedCornerShape(12.dp))
                    .border(1.dp, if (pttActive) JarvisColors.Emerald else JarvisColors.Cyan, RoundedCornerShape(12.dp))
            ) {
                Icon(Icons.Default.Mic, contentDescription = "Offline Voice", tint = if (pttActive) JarvisColors.Emerald else JarvisColors.Cyan)
            }
            IconButton(
                onClick = {
                    if (commandText.isNotBlank()) {
                        val toRun = commandText
                        commandText = ""
                        runSmart(toRun, false)
                    }
                },
                modifier = Modifier.background(JarvisColors.Cyan, RoundedCornerShape(12.dp))
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Run", tint = JarvisColors.Void)
            }
        }
    }
}

@Composable
private fun AgentStepChip(step: AgentStepTrace) {
    val color = when (step.phase) {
        "OBSERVE" -> JarvisColors.Cyan
        "PLAN" -> JarvisColors.Amber
        "AUTHORIZE" -> JarvisColors.Crimson
        "ACT", "VERIFY", "ANSWER" -> JarvisColors.Emerald
        else -> JarvisColors.Crimson
    }
    Column(
        modifier = Modifier
            .widthIn(max = 220.dp)
            .background(JarvisColors.SurfaceElevated, RoundedCornerShape(8.dp))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text("[${step.phase}]", color = color, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Text(step.detail, color = JarvisColors.TextSecondary, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SourceChip(src: WebSource, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .widthIn(max = 200.dp)
            .background(JarvisColors.Surface, RoundedCornerShape(8.dp))
            .border(1.dp, JarvisColors.Cyan.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "↗ ${src.title}",
            color = JarvisColors.Cyan,
            fontSize = 9.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun VoiceWaveform(active: Boolean, stopped: Boolean, rmsLevel: Float) {
    val transition = rememberInfiniteTransition(label = "wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 6.283f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "phase"
    )
    Canvas(modifier = Modifier.fillMaxWidth().height(26.dp)) {
        val bars = 36
        val spacing = size.width / bars
        val mid = size.height / 2f
        val color = when {
            stopped -> JarvisColors.Crimson
            active -> JarvisColors.Cyan
            else -> JarvisColors.Border
        }
        val gain = (0.35f + 0.65f * rmsLevel).coerceIn(0.35f, 1f)
        for (i in 0 until bars) {
            val amp = if (active) (0.25f + 0.75f * kotlin.math.abs(sin(phase + i * 0.45f)) * gain) else 0.16f
            val h = size.height * amp * 0.8f
            val x = i * spacing + spacing / 2f
            drawLine(color, Offset(x, mid - h / 2f), Offset(x, mid + h / 2f), strokeWidth = 4f, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun ReceiptCard(r: ActionReceipt) {
    val badgeColor = when (r.status) {
        "OK" -> JarvisColors.Emerald
        "STOPPED", "DENIED", "FAILED" -> JarvisColors.Crimson
        else -> JarvisColors.Amber
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(JarvisColors.Surface, RoundedCornerShape(12.dp))
            .border(1.dp, JarvisColors.Border, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(r.toolId, color = JarvisColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text(r.status, color = badgeColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        }
        Spacer(Modifier.height(2.dp))
        Text("> ${r.inputCommand}", color = JarvisColors.TextSecondary, fontSize = 11.sp)
        Spacer(Modifier.height(4.dp))
        Text(r.message, color = JarvisColors.TextPrimary, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            "${r.engineSource} • route=${r.routeUs}µs • policy=${r.policyUs}µs • exec=${r.execMs}ms • total=${r.totalMs}ms • verified=${r.verified}",
            color = JarvisColors.TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}
