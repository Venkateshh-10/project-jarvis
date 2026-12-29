package com.jarvis.agent

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.jarvis.agent.services.FloatingHudService
import com.jarvis.agent.ui.live.FirstTimeSetupScreen
import com.jarvis.agent.ui.live.JarvisHomeScreen
import com.jarvis.agent.ui.live.JarvisSettingsScreen
import com.jarvis.agent.ui.theme.JarvisTheme

private enum class LiveRoute { HOME, SETUP, SETTINGS }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as JarvisApp
        setContent {
            JarvisTheme {
                var readiness by remember { mutableStateOf(app.skydiveController.checkReadiness()) }
                val startRoute = remember {
                    if (!app.appPreferences.setupCompleted && !readiness.isReady) LiveRoute.SETUP
                    else LiveRoute.HOME
                }
                var route by remember { mutableStateOf(startRoute) }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            readiness = app.skydiveController.checkReadiness()
                            app.voiceProvisioner.refreshStatus()
                            // Automatically attach discreet floating orb only after leaving Setup onto Home.
                            if (route == LiveRoute.HOME &&
                                app.appPreferences.autoStartOrb &&
                                readiness.overlayGranted &&
                                !FloatingHudService.running.value
                            ) {
                                runCatching {
                                    ContextCompat.startForegroundService(
                                        this@MainActivity,
                                        Intent(this@MainActivity, FloatingHudService::class.java)
                                            .setAction(FloatingHudService.ACTION_SHOW_ORB)
                                    )
                                }
                            }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }

                when (route) {
                    LiveRoute.SETUP -> FirstTimeSetupScreen(
                        readiness = readiness,
                        provisioner = app.voiceProvisioner,
                        onRefreshPermissions = { readiness = app.skydiveController.checkReadiness() },
                        onContinue = {
                            app.appPreferences.setupCompleted = true
                            readiness = app.skydiveController.checkReadiness()
                            if (readiness.overlayGranted && app.appPreferences.autoStartOrb) {
                                runCatching {
                                    ContextCompat.startForegroundService(
                                        this@MainActivity,
                                        Intent(this@MainActivity, FloatingHudService::class.java)
                                            .setAction(FloatingHudService.ACTION_SHOW_ORB)
                                    )
                                }
                            }
                            route = LiveRoute.HOME
                        }
                    )

                    LiveRoute.HOME -> JarvisHomeScreen(
                        controller = app.skydiveController,
                        readiness = readiness,
                        onOpenSettings = { route = LiveRoute.SETTINGS },
                        onOrbPressed = {
                            readiness = app.skydiveController.checkReadiness()
                            if (!readiness.micGranted || !readiness.voiceReady) {
                                route = LiveRoute.SETUP
                            } else {
                                if (readiness.overlayGranted && !FloatingHudService.running.value) {
                                    runCatching {
                                        ContextCompat.startForegroundService(
                                            this@MainActivity,
                                            Intent(this@MainActivity, FloatingHudService::class.java)
                                                .setAction(FloatingHudService.ACTION_SHOW_ORB)
                                        )
                                    }
                                }
                                app.skydiveController.onOverlayTap()
                            }
                        }
                    )

                    LiveRoute.SETTINGS -> JarvisSettingsScreen(
                        app = app,
                        readiness = readiness,
                        onBackToHome = {
                            readiness = app.skydiveController.checkReadiness()
                            route = LiveRoute.HOME
                        },
                        onOpenSetup = { route = LiveRoute.SETUP }
                    )
                }
            }
        }
    }
}
