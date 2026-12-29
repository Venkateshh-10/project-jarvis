package com.jarvis.agent.ui.live

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.agent.overlay.AssistantReadiness
import com.jarvis.agent.overlay.OverlayPhase
import com.jarvis.agent.overlay.SkydiveSessionController
import com.jarvis.agent.ui.theme.JarvisLiveColors

/**
 * 01 HOME — Pure OLED black-and-silver JARVIS LIVE screen matching mandatory design reference.
 * No dashboard, no bottom tabs, no extra buttons: centered metallic-silver mic orb,
 * truthful status dot + label, "Tap once to talk", and a single Settings gear icon.
 */
@Composable
fun JarvisHomeScreen(
    controller: SkydiveSessionController,
    readiness: AssistantReadiness,
    onOpenSettings: () -> Unit,
    onOrbPressed: () -> Unit
) {
    val snap by controller.state.collectAsState()
    val isActive = snap.phase != OverlayPhase.COLLAPSED && snap.phase != OverlayPhase.NEEDS_PERMISSION

    val dotColor = when {
        snap.phase == OverlayPhase.STOPPED -> JarvisLiveColors.Crimson
        isActive -> JarvisLiveColors.ReadyGreen
        readiness.isReady -> JarvisLiveColors.ReadyGreen
        else -> JarvisLiveColors.Amber
    }
    val statusText = when (snap.phase) {
        OverlayPhase.LISTENING -> snap.statusText.ifBlank { "Listening..." }
        OverlayPhase.THINKING -> snap.statusText.ifBlank { "Thinking..." }
        OverlayPhase.ACTING -> snap.statusText.ifBlank { "Working..." }
        OverlayPhase.SPEAKING -> "Speaking..."
        OverlayPhase.STOPPED -> "Stopped"
        OverlayPhase.NEEDS_PERMISSION -> snap.statusText.ifBlank { "Setup needed" }
        OverlayPhase.COLLAPSED -> readiness.label
    }
    val subtitleText = when {
        isActive -> "Tap again or say STOP"
        readiness.isReady -> "Tap once to talk"
        else -> "Finish setup in Settings"
    }

    val pulseTransition = rememberInfiniteTransition(label = "orbPulse")
    val pulse by pulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(JarvisLiveColors.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp)
    ) {
        // Top header: spaced JARVIS wordmark + minimal Settings gear icon.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(top = 12.dp)
        ) {
            Text(
                text = "JARVIS",
                color = JarvisLiveColors.SilverBright,
                fontSize = 21.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 6.sp,
                modifier = Modifier.align(Alignment.Center)
            )
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = JarvisLiveColors.Silver,
                    modifier = Modifier.size(26.dp)
                )
            }
        }

        // Centerpiece: glowing concentric brushed-silver microphone orb + truthful status.
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(224.dp)
                    .clip(CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onOrbPressed
                    ),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val maxR = size.minDimension / 2f
                    val glowStrength = if (isActive) (0.28f + 0.16f * pulse + snap.rmsLevel * 0.18f) else (0.14f + 0.05f * pulse)
                    val glowTint = if (isActive) Color(0xFF22C55E) else Color(0xFFE8ECF2)

                    // Soft radial outer halo
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glowTint.copy(alpha = glowStrength), Color.Transparent),
                            center = c,
                            radius = maxR
                        ),
                        radius = maxR,
                        center = c
                    )

                    // Outer metallic-silver brushed ring
                    val outerRingR = maxR * 0.78f
                    drawCircle(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFFF3F6FA),
                                Color(0xFF6B727D),
                                Color(0xFFDCE1E8),
                                Color(0xFF424750),
                                Color(0xFFEAEEF3)
                            ),
                            start = Offset(c.x - outerRingR, c.y - outerRingR),
                            end = Offset(c.x + outerRingR, c.y + outerRingR)
                        ),
                        radius = outerRingR,
                        center = c,
                        style = Stroke(width = 9f)
                    )

                    // Subtle recessed dark bezel gap
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0xFF1D2026), Color(0xFF07080A)),
                            center = c,
                            radius = outerRingR * 0.94f
                        ),
                        radius = outerRingR * 0.94f,
                        center = c
                    )

                    // Inner crisp silver specular ring
                    val innerRingR = maxR * 0.56f
                    drawCircle(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xFFD7DCE4),
                                Color(0xFF555B64),
                                Color(0xFFF0F3F7)
                            ),
                            start = Offset(c.x - innerRingR, c.y - innerRingR),
                            end = Offset(c.x + innerRingR, c.y + innerRingR)
                        ),
                        radius = innerRingR,
                        center = c,
                        style = Stroke(width = 3.5f)
                    )

                    // Glossy obsidian inner core
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0xFF23272F), Color(0xFF08090B)),
                            center = Offset(c.x, c.y - innerRingR * 0.25f),
                            radius = innerRingR * 0.98f
                        ),
                        radius = innerRingR * 0.98f,
                        center = c
                    )
                }

                Icon(
                    imageVector = Icons.Outlined.Mic,
                    contentDescription = if (isActive) "Stop JARVIS" else "Talk to JARVIS",
                    tint = JarvisLiveColors.SilverBright,
                    modifier = Modifier.size(52.dp)
                )
            }

            Spacer(Modifier.height(22.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(dotColor, CircleShape)
                )
                Text(
                    text = statusText,
                    color = JarvisLiveColors.SilverBright,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(Modifier.height(6.dp))

            Text(
                text = subtitleText,
                color = JarvisLiveColors.SilverMuted,
                fontSize = 14.sp
            )
        }

        // Bottom minimal caption
        Text(
            text = "Available across your apps",
            color = JarvisLiveColors.SilverMuted,
            fontSize = 13.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp)
        )
    }
}
