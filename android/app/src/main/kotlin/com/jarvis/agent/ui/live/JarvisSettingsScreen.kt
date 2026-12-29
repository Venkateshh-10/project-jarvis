package com.jarvis.agent.ui.live

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.BuildConfig
import com.jarvis.agent.JarvisApp
import com.jarvis.agent.core.IntelligenceMode
import com.jarvis.agent.intelligence.NativeLlamaEngine
import com.jarvis.agent.overlay.AssistantReadiness
import com.jarvis.agent.services.FloatingHudService
import com.jarvis.agent.ui.devtools.DevCommandCentreScreen
import com.jarvis.agent.ui.screens.AssistantScreen
import com.jarvis.agent.ui.screens.CapabilitiesWorkflowsScreen
import com.jarvis.agent.ui.screens.MemoryModelsScreen
import com.jarvis.agent.ui.theme.JarvisLiveColors
import kotlinx.coroutines.launch

enum class SettingsPage {
    MAIN, VOICE, OFFLINE_AI, PERMISSIONS, PRIVACY, ADVANCED_HUB,
    ADV_ASSISTANT, ADV_TOOLS, ADV_MEMORY, ADV_DEVCC, ABOUT
}

/**
 * 03 SETTINGS — Pure black-and-silver minimal list matching Image 1.
 * All legacy engineering dashboards & developer tools live cleanly under "Advanced tools".
 */
@Composable
fun JarvisSettingsScreen(
    app: JarvisApp,
    readiness: AssistantReadiness,
    onBackToHome: () -> Unit,
    onOpenSetup: () -> Unit
) {
    var page by remember { mutableStateOf(SettingsPage.MAIN) }
    val prov by app.voiceProvisioner.state.collectAsState()
    val intelMode by app.engine.intelligenceMode.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisLiveColors.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Minimal back header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                if (page == SettingsPage.MAIN) onBackToHome()
                else if (page in setOf(SettingsPage.ADV_ASSISTANT, SettingsPage.ADV_TOOLS, SettingsPage.ADV_MEMORY, SettingsPage.ADV_DEVCC)) {
                    page = SettingsPage.ADVANCED_HUB
                } else page = SettingsPage.MAIN
            }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = JarvisLiveColors.SilverBright
                )
            }
            if (page != SettingsPage.MAIN) {
                Spacer(Modifier.width(4.dp))
                Text(
                    text = when (page) {
                        SettingsPage.VOICE -> "Voice"
                        SettingsPage.OFFLINE_AI -> "Offline intelligence"
                        SettingsPage.PERMISSIONS -> "Permissions"
                        SettingsPage.PRIVACY -> "Privacy & safety"
                        SettingsPage.ADVANCED_HUB -> "Advanced tools"
                        SettingsPage.ADV_ASSISTANT -> "Assistant console"
                        SettingsPage.ADV_TOOLS -> "Capabilities & workflows"
                        SettingsPage.ADV_MEMORY -> "Memory & models"
                        SettingsPage.ADV_DEVCC -> "Developer command centre"
                        SettingsPage.ABOUT -> "About JARVIS"
                        SettingsPage.MAIN -> "Settings"
                    },
                    color = JarvisLiveColors.SilverBright,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        when (page) {
            SettingsPage.MAIN -> {
                Text(
                    text = "Settings",
                    color = JarvisLiveColors.SilverBright,
                    fontSize = 31.sp,
                    fontWeight = FontWeight.Normal,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.GraphicEq, "Voice") { page = SettingsPage.VOICE }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(
                    Icons.Outlined.Memory,
                    "Offline intelligence",
                    trailingStatus = if (prov.allVoiceReady && prov.llmReady) "Ready" else "Setup",
                    statusReady = prov.allVoiceReady && prov.llmReady
                ) { page = SettingsPage.OFFLINE_AI }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.VerifiedUser, "Permissions") { page = SettingsPage.PERMISSIONS }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.Lock, "Privacy & safety") { page = SettingsPage.PRIVACY }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.Layers, "Advanced tools") { page = SettingsPage.ADVANCED_HUB }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.Info, "About JARVIS") { page = SettingsPage.ABOUT }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
            }

            SettingsPage.VOICE -> LazyColumn(
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    DetailCard(
                        title = "English offline speech",
                        body = "Streaming STT: ${if (app.sherpaVoice.findSttDir() != null) "Ready" else "Missing"}\n" +
                            "Neural TTS: ${if (app.sherpaVoice.findTtsDir() != null) "Ready" else "Missing"}\n" +
                            "Wake word: ${if (app.sherpaVoice.findKwsDir() != null) "Ready" else "Missing"}"
                    )
                }
                item {
                    val orbRunning by FloatingHudService.running.collectAsState()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            onClick = {
                                if (orbRunning) {
                                    context.startService(Intent(context, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_HIDE))
                                } else {
                                    context.startForegroundService(Intent(context, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_SHOW_ORB))
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = JarvisLiveColors.CardElevated)
                        ) {
                            Text(if (orbRunning) "Hide floating orb" else "Show floating orb", color = JarvisLiveColors.SilverBright)
                        }
                        if (!prov.allVoiceReady) {
                            Button(
                                onClick = { scope.launch { app.voiceProvisioner.provisionAllMissing() } },
                                colors = ButtonDefaults.buttonColors(containerColor = JarvisLiveColors.SilverBright)
                            ) {
                                Text("Download voice", color = JarvisLiveColors.ButtonTextDark)
                            }
                        }
                    }
                }
            }

            SettingsPage.OFFLINE_AI -> LazyColumn(
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    DetailCard(
                        title = "On-device model status",
                        body = "${prov.label}\nLoaded in RAM: ${if (NativeLlamaEngine.isModelLoaded()) NativeLlamaEngine.loadedModelPath?.substringAfterLast('/') ?: "Yes" else "Idle (lazy-loaded on demand)"}"
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IntelligenceMode.entries.forEach { mode ->
                            FilterChip(
                                selected = intelMode == mode,
                                onClick = { app.engine.setIntelligenceMode(mode) },
                                label = { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }
                }
                item {
                    if (prov.running) {
                        LinearProgressIndicator(progress = { prov.progress }, modifier = Modifier.fillMaxWidth(), color = JarvisLiveColors.ReadyGreen)
                        Spacer(Modifier.height(6.dp))
                        Text(prov.label, color = JarvisLiveColors.SilverMuted, fontSize = 13.sp)
                    } else if (!prov.allVoiceReady || !prov.llmReady) {
                        Button(
                            onClick = { scope.launch { app.voiceProvisioner.provisionAllMissing() } },
                            colors = ButtonDefaults.buttonColors(containerColor = JarvisLiveColors.SilverBright)
                        ) { Text("Download missing models", color = JarvisLiveColors.ButtonTextDark) }
                    } else {
                        Text("All offline speech & language assets verified.", color = JarvisLiveColors.ReadyGreen, fontSize = 13.sp)
                    }
                }
            }

            SettingsPage.PERMISSIONS -> LazyColumn(
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    DetailCard(
                        title = "Required permissions",
                        body = "Microphone: ${if (readiness.micGranted) "Granted" else "Not granted"}\n" +
                            "Appear over apps: ${if (readiness.overlayGranted) "Granted" else "Not granted"}\n" +
                            "App control (Accessibility): ${if (readiness.accessibilityGranted) "Granted" else "Not granted"}"
                    )
                }
                item {
                    Button(
                        onClick = onOpenSetup,
                        colors = ButtonDefaults.buttonColors(containerColor = JarvisLiveColors.CardElevated)
                    ) { Text("Open guided setup", color = JarvisLiveColors.SilverBright) }
                }
                item {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = JarvisLiveColors.CardElevated)
                    ) { Text("Android app settings", color = JarvisLiveColors.SilverBright) }
                }
            }

            SettingsPage.PRIVACY -> LazyColumn(
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    DetailCard(
                        title = "On-device protection",
                        body = "• Microphone is active ONLY during live sessions with Android's system mic indicator visible.\n" +
                            "• Passwords, OTPs, and protected screens are masked and never captured.\n" +
                            "• Sensitive sends (messages, emails) always require owner confirmation.\n" +
                            "• Emergency STOP immediately halts audio, inference, and action dispatch."
                    )
                }
                item {
                    val stopped by app.engine.isStopped.collectAsState()
                    Button(
                        onClick = {
                            if (stopped) app.engine.resetEmergencyStop()
                            else app.skydiveController.stopSession("privacy_settings")
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (stopped) JarvisLiveColors.ReadyGreen else JarvisLiveColors.Crimson
                        )
                    ) {
                        Text(if (stopped) "Resume JARVIS" else "Emergency STOP now", color = JarvisLiveColors.SilverBright)
                    }
                }
            }

            SettingsPage.ADVANCED_HUB -> {
                Spacer(Modifier.height(6.dp))
                SettingsRow(Icons.Outlined.GraphicEq, "Assistant console") { page = SettingsPage.ADV_ASSISTANT }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.Layers, "Capabilities & workflows") { page = SettingsPage.ADV_TOOLS }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.Memory, "Memory & models") { page = SettingsPage.ADV_MEMORY }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
                SettingsRow(Icons.Outlined.Info, "Developer command centre") { page = SettingsPage.ADV_DEVCC }
                HorizontalDivider(color = JarvisLiveColors.Hairline, thickness = 0.8.dp, modifier = Modifier.padding(horizontal = 24.dp))
            }

            SettingsPage.ADV_ASSISTANT -> Box(Modifier.weight(1f)) {
                AssistantScreen(app.engine, app.voiceEngine, app.sherpaVoice)
            }
            SettingsPage.ADV_TOOLS -> Box(Modifier.weight(1f)) {
                CapabilitiesWorkflowsScreen(app.engine, app.workflowExecutor, app.database, app.sherpaVoice, app.virtualDisplayManager, app.pluginRegistry)
            }
            SettingsPage.ADV_MEMORY -> Box(Modifier.weight(1f)) {
                MemoryModelsScreen(app.database, app.engine, app.modelManager)
            }
            SettingsPage.ADV_DEVCC -> Box(Modifier.weight(1f)) {
                DevCommandCentreScreen(app.engine, app.mcpServer, app.mcpClient, app.database)
            }

            SettingsPage.ABOUT -> LazyColumn(
                contentPadding = PaddingValues(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    DetailCard(
                        title = "JARVIS LIVE ${BuildConfig.VERSION_NAME}",
                        body = "Native Rust + Kotlin Android assistant.\n" +
                            "Offline voice: Sherpa-ONNX 2.0.4 (Apache-2.0).\n" +
                            "Local inference: llama.cpp + Qwen2.5 (Apache-2.0).\n" +
                            "UI references: OpenSky & Freefall (MIT).\n" +
                            "Archive helper: Apache Commons Compress (Apache-2.0).\n" +
                            "Note: Android 12+ hides non-system overlays inside Settings by OS security policy."
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    trailingStatus: String? = null,
    statusReady: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = JarvisLiveColors.Silver,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(18.dp))
        Text(
            text = title,
            color = JarvisLiveColors.SilverBright,
            fontSize = 16.sp,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (!trailingStatus.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(if (statusReady) JarvisLiveColors.ReadyGreen else JarvisLiveColors.Amber, CircleShape)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = trailingStatus,
                color = JarvisLiveColors.SilverMuted,
                fontSize = 14.sp
            )
            Spacer(Modifier.width(8.dp))
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = JarvisLiveColors.SilverMuted,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun DetailCard(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(JarvisLiveColors.Card)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, color = JarvisLiveColors.SilverBright, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Text(body, color = JarvisLiveColors.SilverMuted, fontSize = 13.5.sp, lineHeight = 20.sp)
    }
}
