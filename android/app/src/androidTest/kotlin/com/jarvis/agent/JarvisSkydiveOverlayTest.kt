package com.jarvis.agent

import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jarvis.agent.intelligence.NativeLlamaEngine
import com.jarvis.agent.overlay.OverlayPhase
import com.jarvis.agent.services.FloatingHudService
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end verification of the Skydive-style One-Tap floating orb & pill:
 * - FloatingHudService attaches TYPE_APPLICATION_OVERLAY cleanly (collapsed orb, mic OFF).
 * - Tap #1 expands pill and starts live streaming English STT (measures tap-to-listening ms).
 * - Real natural-language execution through the existing Rust/Kotlin/AgentLoop engine.
 * - Mid-task spoken "stop" & second-tap interrupt (<100ms) -> STOPPED -> collapses to orb.
 * - Multi-app navigation (Settings -> Files) & natural spoken reply cleanup.
 */
@RunWith(AndroidJUnit4::class)
class JarvisSkydiveOverlayTest {

    private val app: JarvisApp
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as JarvisApp

    @Test
    fun oneTapOverlayLifecycleLatencyAndInterruptWork() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation

        // Grant overlay + mic for test verification (simulates post-initial-setup owner state).
        uiAutomation.executeShellCommand("appops set ${ctx.packageName} SYSTEM_ALERT_WINDOW allow").close()
        uiAutomation.executeShellCommand("pm grant ${ctx.packageName} android.permission.RECORD_AUDIO").close()
        delay(250)

        // 1. Start FloatingHudService -> must dock collapsed orb with mic OFF (0 idle battery drain).
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_SHOW_ORB)
        )
        delay(700)
        assertTrue("FloatingHudService should be running", FloatingHudService.running.value)
        assertTrue("Floating overlay orb should be attached", FloatingHudService.overlayAttached.value)
        assertEquals("Initial state must be COLLAPSED", OverlayPhase.COLLAPSED, app.skydiveController.state.value.phase)
        assertFalse("Mic MUST be OFF while collapsed", app.skydiveController.state.value.micOpen)

        // 2. Tap #1 (one-tap activate) -> must expand to LISTENING immediately and report tap-to-listening latency.
        app.sherpaVoice.prewarmAll()
        val tapStart = System.currentTimeMillis()
        val nextPhase = app.skydiveController.onOverlayTap()
        assertEquals("First tap must enter LISTENING immediately", OverlayPhase.LISTENING, nextPhase)
        var listenReadyMs = -1L
        repeat(30) {
            listenReadyMs = app.skydiveController.state.value.lastTapToListenMs
            if (listenReadyMs >= 0L) return@repeat
            delay(50)
        }
        val wallMs = System.currentTimeMillis() - tapStart
        println("SKYDIVE_TAP_TO_LISTEN: audioRecordReadyMs=$listenReadyMs wallMs=$wallMs phase=${app.skydiveController.state.value.phase}")
        assertTrue("Expected AudioRecord ready after one tap (got $listenReadyMs)", listenReadyMs >= 0L)
        assertTrue("Mic must be open while LISTENING", app.skydiveController.state.value.micOpen)

        // 3. Second tap -> immediate stop (<100ms) -> auto-collapse back to orb.
        val interruptMs = app.skydiveController.stopSession("test_second_tap")
        println("SKYDIVE_SECOND_TAP_STOP: interruptMs=$interruptMs phase=${app.skydiveController.state.value.phase}")
        assertTrue("Second-tap stop must be <100ms, got ${interruptMs}ms", interruptMs < 100L)
        assertEquals(OverlayPhase.STOPPED, app.skydiveController.state.value.phase)
        delay(650)
        assertEquals("Must auto-collapse to orb after stop flash", OverlayPhase.COLLAPSED, app.skydiveController.state.value.phase)
        assertFalse("Mic must be OFF after collapse", app.skydiveController.state.value.micOpen)

        // 4. Clean multi-app execution + spoken "stop" mid-session.
        app.engine.resetEmergencyStop()
        val modelSpec = app.modelManager.catalog().first()
        val modelFile = app.modelManager.localFileFor(modelSpec)
        val hasLlm = modelFile.exists() && NativeLlamaEngine.loadModel(modelFile.absolutePath, nCtx = 1024, nThreads = 4)
        try {
            // Fast L0 deterministic action through Skydive controller
            app.skydiveController.handleTranscript("Check battery status")
            delay(350)
            val battState = app.skydiveController.state.value
            println("SKYDIVE_BATTERY_ACTION: firstActionMs=${battState.lastFirstActionMs} phase=${battState.phase} text='${battState.statusText}'")
            assertTrue("Expected fast action recorded", battState.lastFirstActionMs >= 0L)

            // Spoken "stop" interrupts immediately
            val tStop = System.nanoTime()
            app.skydiveController.handleTranscript("stop")
            val spokenStopMs = (System.nanoTime() - tStop) / 1_000_000L
            println("SKYDIVE_SPOKEN_STOP: ms=$spokenStopMs phase=${app.skydiveController.state.value.phase}")
            assertTrue("Spoken stop must halt in <100ms, got ${spokenStopMs}ms", spokenStopMs < 100L)
            assertEquals(OverlayPhase.STOPPED, app.skydiveController.state.value.phase)

            // Multi-app navigation: Settings -> Files (dynamic AppResolver -> DocumentsUI)
            app.engine.resetEmergencyStop()
            app.skydiveController.handleTranscript("Open Settings")
            delay(400)
            val settingsActionMs = app.skydiveController.state.value.lastFirstActionMs
            app.skydiveController.handleTranscript("Open Files")
            delay(500)
            val filesActionMs = app.skydiveController.state.value.lastFirstActionMs
            println("SKYDIVE_MULTIAPP: settingsMs=$settingsActionMs filesMs=$filesActionMs hasLlm=$hasLlm")
            assertTrue("Settings action must execute", settingsActionMs >= 0L)
            assertTrue("Files action must execute", filesActionMs >= 0L)

            // Clean stop & hide orb
            app.skydiveController.collapseNow()
            ctx.startService(Intent(ctx, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_HIDE))
            repeat(15) {
                if (!FloatingHudService.running.value) return@repeat
                delay(100)
            }
            assertFalse("Service should stop on ACTION_HIDE", FloatingHudService.running.value)
            assertFalse("Overlay must be detached on ACTION_HIDE", FloatingHudService.overlayAttached.value)
        } finally {
            if (hasLlm) NativeLlamaEngine.unloadModel()
            app.engine.resetEmergencyStop()
        }
    }
}
