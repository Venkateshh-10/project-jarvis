package com.jarvis.agent.ui.live

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.overlay.AssistantReadiness
import com.jarvis.agent.ui.theme.JarvisLiveColors
import com.jarvis.agent.voice.VoiceModelProvisioner
import kotlinx.coroutines.launch

/**
 * 02 FIRST-TIME SETUP — Matches the mandatory black-and-silver design reference.
 * Shown once on fresh install; provisions offline voice & LLM with verified resumable downloads.
 */
@Composable
fun FirstTimeSetupScreen(
    readiness: AssistantReadiness,
    provisioner: VoiceModelProvisioner,
    onRefreshPermissions: () -> Unit,
    onContinue: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prov by provisioner.state.collectAsState()

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onRefreshPermissions()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisLiveColors.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Let\u2019s get you ready",
                color = JarvisLiveColors.SilverBright,
                fontSize = 27.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
            Spacer(Modifier.height(26.dp))

            SetupRowCard(
                icon = Icons.Outlined.Mic,
                title = "Microphone",
                subtitle = "Required to hear your voice",
                statusLabel = if (readiness.micGranted) "Granted" else "Not granted",
                granted = readiness.micGranted,
                onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            )
            Spacer(Modifier.height(12.dp))

            SetupRowCard(
                icon = Icons.Outlined.Layers,
                title = "Appear over apps",
                subtitle = "Shows a discreet overlay on top of your apps",
                statusLabel = if (readiness.overlayGranted) "Granted" else "Not granted",
                granted = readiness.overlayGranted,
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
            Spacer(Modifier.height(12.dp))

            SetupRowCard(
                icon = Icons.Outlined.GridView,
                title = "App control",
                subtitle = "Lets JARVIS take actions in your apps",
                statusLabel = if (readiness.accessibilityGranted) "Granted" else "Not granted",
                granted = readiness.accessibilityGranted,
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            )
            Spacer(Modifier.height(12.dp))

            // Offline intelligence provisioning card with live green progress bar.
            val modelReady = prov.allVoiceReady && prov.llmReady
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(JarvisLiveColors.Card)
                    .border(1.dp, JarvisLiveColors.CardBorder, RoundedCornerShape(16.dp))
                    .clickable(enabled = !prov.running && !modelReady) {
                        scope.launch { provisioner.provisionAllMissing() }
                    }
                    .padding(horizontal = 16.dp, vertical = 16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = JarvisLiveColors.Silver,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Offline intelligence",
                            color = JarvisLiveColors.SilverBright,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = prov.error ?: when {
                                prov.running -> prov.label
                                modelReady -> "Voice & local model ready"
                                else -> "Tap to download (~640 MB verified)"
                            },
                            color = if (prov.error != null) JarvisLiveColors.Crimson else JarvisLiveColors.SilverMuted,
                            fontSize = 12.5.sp
                        )
                    }
                    Text(
                        text = when {
                            prov.running -> "${(prov.progress * 100).toInt()}%"
                            modelReady -> "Ready"
                            else -> "Download"
                        },
                        color = if (modelReady) JarvisLiveColors.ReadyGreen else JarvisLiveColors.Silver,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (prov.running || prov.progress > 0f) {
                    Spacer(Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFF23262C))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(prov.progress.coerceIn(0f, 1f))
                                .clip(RoundedCornerShape(3.dp))
                                .background(JarvisLiveColors.ReadyGreen)
                        )
                    }
                }
            }
        }

        // Brushed-silver gradient Continue CTA matching Image 1.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            Color(0xFF9EA5AF),
                            Color(0xFFECEFF4),
                            Color(0xFF9EA5AF)
                        )
                    )
                )
                .clickable { onContinue() },
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Continue",
                color = JarvisLiveColors.ButtonTextDark,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun SetupRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    statusLabel: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(JarvisLiveColors.Card)
            .border(1.dp, JarvisLiveColors.CardBorder, RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = JarvisLiveColors.Silver,
            modifier = Modifier.size(26.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = JarvisLiveColors.SilverBright,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            color = JarvisLiveColors.SilverMuted,
            fontSize = 12.sp,
            maxLines = 2
        )
        }
        Spacer(Modifier.width(8.dp))
            Text(
                text = statusLabel,
                color = if (granted) JarvisLiveColors.ReadyGreen else JarvisLiveColors.SilverMuted,
                fontSize = 12.sp,
                maxLines = 1
            )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = JarvisLiveColors.SilverMuted,
            modifier = Modifier.size(20.dp)
        )
    }
}
