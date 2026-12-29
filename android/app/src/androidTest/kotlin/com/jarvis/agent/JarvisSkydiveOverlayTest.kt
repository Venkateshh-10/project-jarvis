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
 * End-to-end verification of JARVIS LIVE overlay-first continuous assistant:
 * - Collapsed orb attaches cleanly with mic OFF.
 * - Tap #1 expands bottom-anchored pill and starts streaming STT (measures tap-to-listening ms).
 * - After a task completes, stays persistently in LISTENING ("Done • Listening...") with NO timeout!
 * - Second tap OR spoken "stop" immediately cancels (<100ms) and collapses back to orb.
 * - Real multi-app navigation (Settings -> Files) & graceful accessibility-loss status.
 */
@RunWith(AndroidJUnit4::class)
class JarvisSkydiveOverlayTest {

    private val app: JarvisApp
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as JarvisApp

    @Test
    fun oneTapOverlayLifecycleLatencyAndInterruptWork() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation

        uiAutomation.executeShellCommand("appops set ${ctx.packageName} SYSTEM_ALERT_WINDOW allow").close()
        uiAutomation.executeShellCommand("pm grant ${ctx.packageName} android.permission.RECORD_AUDIO").close()
        delay(250)

        // Truthful readiness check (must not crash when accessibility is off).
        val r = app.skydiveController.checkReadiness()
        println("LIVE_READINESS: $r")
        assertTrue(r.micGranted && r.overlayGranted)

        // 1. Start FloatingHudService -> collapsed silver mic orb, mic OFF.
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_SHOW_ORB)
        )
        delay(700)
        assertTrue("FloatingHudService should be running", FloatingHudService.running.value)
        assertTrue("Floating overlay orb should be attached", FloatingHudService.overlayAttached.value)
        assertEquals(OverlayPhase.COLLAPSED, app.skydiveController.state.value.phase)
        assertFalse("Mic MUST be OFF while collapsed", app.skydiveController.state.value.micOpen)

        // 2. Tap #1 -> instant LISTENING + tap-to-listening latency measurement.
        app.sherpaVoice.prewarmAll()
        val tapStart = System.currentTimeMillis()
        assertEquals(OverlayPhase.LISTENING, app.skydiveController.onOverlayTap())
        var listenReadyMs = -1L
        repeat(30) {
            listenReadyMs = app.skydiveController.state.value.lastTapToListenMs
            if (listenReadyMs >= 0L) return@repeat
            delay(50)
        }
        println("SKYDIVE_TAP_TO_LISTEN: audioRecordReadyMs=$listenReadyMs wallMs=${System.currentTimeMillis() - tapStart}")
        assertTrue("Expected AudioRecord ready after one tap", listenReadyMs >= 0L)

        // 3. Persistent continuous listening after task completion ("Done • Listening..." — NO timeout!).
        app.skydiveController.handleTranscript("Check battery status")
        var completedToListening = false
        repeat(120) {
            val st = app.skydiveController.state.value
            if (st.phase == OverlayPhase.LISTENING && st.statusText.startsWith("Done")) {
                completedToListening = true
                return@repeat
            }
            delay(100)
        }
        assertTrue("Task should finish speaking and return to 'Done • Listening...'", completedToListening)
        // Wait 3.2s to prove NO premature auto-collapse timeout occurs!
        delay(3200)
        val afterWait = app.skydiveController.state.value
        println("LIVE_PERSISTENT_LISTEN: phase=${afterWait.phase} text='${afterWait.statusText}' active=${afterWait.sessionActive} firstActionMs=${afterWait.lastFirstActionMs}")
        assertEquals("Must STAY LISTENING after task completes (no timeout!)", OverlayPhase.LISTENING, afterWait.phase)
        assertTrue("Must keep session active", afterWait.sessionActive)
        assertTrue("Must show 'Done • Listening...'", afterWait.statusText.contains("Listening", ignoreCase = true))

        // 4. Second tap -> immediate stop (<100ms) -> auto-collapse back to orb.
        val interruptMs = app.skydiveController.stopSession("test_second_tap")
        println("SKYDIVE_SECOND_TAP_STOP: interruptMs=$interruptMs phase=${app.skydiveController.state.value.phase}")
        assertTrue("Second-tap stop must be <100ms, got ${interruptMs}ms", interruptMs < 100L)
        assertEquals(OverlayPhase.STOPPED, app.skydiveController.state.value.phase)
        delay(650)
        assertEquals(OverlayPhase.COLLAPSED, app.skydiveController.state.value.phase)
        assertFalse("Mic must be OFF after collapse", app.skydiveController.state.value.micOpen)

        // 5. Spoken "stop" + real multi-app navigation (Settings -> Files).
        app.engine.resetEmergencyStop()
        val modelSpec = app.modelManager.catalog().first()
        val modelFile = app.modelManager.localFileFor(modelSpec)
        val hasLlm = modelFile.exists() && NativeLlamaEngine.loadModel(modelFile.absolutePath, nCtx = 1024, nThreads = 4)
        try {
            val tStop = System.nanoTime()
            app.skydiveController.handleTranscript("stop")
            val spokenStopMs = (System.nanoTime() - tStop) / 1_000_000L
            println("SKYDIVE_SPOKEN_STOP: ms=$spokenStopMs phase=${app.skydiveController.state.value.phase}")
            assertTrue("Spoken stop must halt in <100ms, got ${spokenStopMs}ms", spokenStopMs < 100L)

            app.engine.resetEmergencyStop()
            app.skydiveController.handleTranscript("Open Settings")
            delay(400)
            val settingsMs = app.skydiveController.state.value.lastFirstActionMs
            app.skydiveController.handleTranscript("Open Files")
            delay(500)
            val filesMs = app.skydiveController.state.value.lastFirstActionMs
            println("SKYDIVE_MULTIAPP: settingsMs=$settingsMs filesMs=$filesMs hasLlm=$hasLlm")
            assertTrue(settingsMs >= 0L && filesMs >= 0L)

            app.skydiveController.collapseNow()
            ctx.startService(Intent(ctx, FloatingHudService::class.java).setAction(FloatingHudService.ACTION_HIDE))
            repeat(15) {
                if (!FloatingHudService.running.value) return@repeat
                delay(100)
            }
            assertFalse("Service should stop on ACTION_HIDE", FloatingHudService.running.value)
            assertFalse("Overlay must detach on ACTION_HIDE", FloatingHudService.overlayAttached.value)
        } finally {
            if (hasLlm) NativeLlamaEngine.unloadModel()
            app.engine.resetEmergencyStop()
        }
    }
}
