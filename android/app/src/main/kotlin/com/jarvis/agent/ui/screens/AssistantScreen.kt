package com.jarvis.agent.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.core.ActionReceipt
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.ui.theme.JarvisColors
import com.jarvis.agent.voice.VoiceEngine
import com.jarvis.agent.voice.VoiceState
import kotlin.math.sin

@Composable
fun AssistantScreen(
    engine: UniversalExecutionEngine,
    voiceEngine: VoiceEngine
) {
    val isStopped by engine.isStopped.collectAsState()
    val receipts by engine.recentReceipts.collectAsState()
    val pending by engine.pendingConfirmation.collectAsState()
    val powerMode by engine.powerMode.collectAsState()
    val voiceState by voiceEngine.state.collectAsState()
    val partial by voiceEngine.partialTranscript.collectAsState()
    val localeTag by voiceEngine.localeTag.collectAsState()
    val rmsLevel by voiceEngine.rmsLevel.collectAsState()
    val lastTtfaMs by voiceEngine.lastTtfaMs.collectAsState()
    val micLabel = remember { voiceEngine.activeInputDeviceLabel() }

    var commandText by remember { mutableStateOf("") }
    var voiceNotice by remember { mutableStateOf<String?>(null) }

    val quickChips = listOf(
        "Open Calculator and compute 250 × 48",
        "Check battery status",
        "Check connectivity",
        "List apps",
        "Sensors",
        "Set a 5 minute timer",
        "Set alarm for 7:30 pm",
        "Read notifications",
        "calculator open pannu"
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
                    "Core: ${if (RustBridge.isNativeLoaded) "Rust Native" else "Kotlin Fallback"} • $powerMode",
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
                        voiceEngine.stopAll()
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

        Spacer(Modifier.height(12.dp))

        // Live Voice Waveform Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(82.dp)
                .background(JarvisColors.Surface, RoundedCornerShape(14.dp))
                .border(1.dp, if (isStopped) JarvisColors.Crimson else JarvisColors.Border, RoundedCornerShape(14.dp))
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
                            isStopped -> "EMERGENCY STOP ACTIVE — DISPATCH HALTED"
                            voiceState == VoiceState.LISTENING -> "LISTENING ($localeTag)..."
                            else -> "OFFLINE-FIRST • L0 READY ($localeTag)"
                        },
                        color = if (isStopped) JarvisColors.Crimson else JarvisColors.Cyan,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("en-IN" to "EN", "ta-IN" to "தமிழ்").forEach { (tag, label) ->
                            FilterChip(
                                selected = localeTag == tag,
                                onClick = { voiceEngine.setLocale(tag) },
                                label = { Text(label, fontSize = 10.sp) },
                                modifier = Modifier.height(24.dp)
                            )
                        }
                    }
                }
                VoiceWaveform(active = voiceState == VoiceState.LISTENING, stopped = isStopped, rmsLevel = rmsLevel)
                Text(
                    "$micLabel${if (lastTtfaMs > 0) " • TTFA=${lastTtfaMs}ms" else ""}",
                    color = JarvisColors.TextSecondary, fontSize = 9.sp, fontFamily = FontFamily.Monospace
                )
            }
        }

        if (!voiceNotice.isNullOrBlank() || partial.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                voiceNotice ?: "Heard: $partial",
                color = JarvisColors.Amber,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        // Explicit Owner Confirmation Gate for External/Irreversible Actions
        pending?.let { conf ->
            Spacer(Modifier.height(10.dp))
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

        Spacer(Modifier.height(10.dp))

        // Quick Command Chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(quickChips) { chip ->
                AssistChip(
                    onClick = { engine.executeCommand(chip) },
                    label = { Text(chip, fontSize = 11.sp, color = JarvisColors.TextPrimary) }
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Action Receipts Stream
        Text(
            "EXECUTION RECEIPTS (${receipts.size})",
            color = JarvisColors.TextSecondary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.2.sp
        )
        Spacer(Modifier.height(6.dp))
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(receipts, key = { it.actionId }) { receipt ->
                ReceiptCard(receipt)
            }
        }

        Spacer(Modifier.height(8.dp))

        // Command Input + Voice Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = commandText,
                onValueChange = { commandText = it },
                placeholder = { Text("EN / Tamil / Tanglish...", fontSize = 13.sp, maxLines = 1) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )
            IconButton(
                onClick = {
                    voiceNotice = null
                    voiceEngine.startListening(
                        onFinalResult = { heard -> engine.executeCommand(heard) },
                        onError = { err -> voiceNotice = err }
                    )
                },
                modifier = Modifier
                    .background(JarvisColors.SurfaceElevated, RoundedCornerShape(12.dp))
                    .border(1.dp, JarvisColors.Cyan, RoundedCornerShape(12.dp))
            ) {
                Icon(Icons.Default.Mic, contentDescription = "Voice", tint = JarvisColors.Cyan)
            }
            IconButton(
                onClick = {
                    if (commandText.isNotBlank()) {
                        engine.executeCommand(commandText)
                        commandText = ""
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
