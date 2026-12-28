package com.jarvis.agent

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.intelligence.NativeLlamaEngine
import com.jarvis.agent.voice.SherpaVoiceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class JarvisPerfBenchmarkTest {

    private val app: JarvisApp
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as JarvisApp

    private fun pct(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        return sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)]
    }

    private fun decodeWav16k(file: File): FloatArray {
        val raw = file.readBytes()
        val count = (raw.size - 44) / 2
        return FloatArray(count) { i ->
            val lo = raw[44 + i * 2].toInt() and 0xFF
            val hi = raw[44 + i * 2 + 1].toInt()
            ((hi shl 8) or lo).toShort() / 32768.0f
        }
    }

    private fun memAndThermal(tag: String) {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val bat = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024 * 1024)
        val javaMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024)
        val availMb = mi.availMem / (1024 * 1024)
        println("SYS_STAT[$tag]: availRamMb=$availMb nativeHeapMb=$nativeMb javaHeapMb=$javaMb thermal=${pm.currentThermalStatus} battery=$level%")
    }

    @Test
    fun bench01_heyJarvisMultiSpeakerSweep() = runBlocking {
        assertTrue(app.sherpaVoice.ensureKwsLoaded())
        val suiteDir = File("/sdcard/Android/data/com.jarvis.agent.debug/files/kws_suite")
        val posFiles = suiteDir.listFiles()?.filter { it.name.startsWith("pos_") && it.name.endsWith(".wav") }?.sorted() ?: emptyList()
        val negFiles = suiteDir.listFiles()?.filter { it.name.startsWith("neg_") && it.name.endsWith(".wav") }?.sorted() ?: emptyList()
        assertTrue("Expected multi-speaker KWS suite pushed to ${suiteDir.absolutePath}", posFiles.isNotEmpty() && negFiles.isNotEmpty())

        val candidates = listOf(
            "▁HE Y ▁JA R V IS :1.5 #0.15",
            "▁HE Y ▁JA R V IS :2.0 #0.10",
            "▁HE Y ▁JA R V IS :2.5 #0.05",
            "▁HE Y ▁JA R VI S :2.0 #0.10",
            "▁HE Y ▁JA R V IS :3.0 #0.01",
            "▁JA R V IS :2.0 #0.10",
            "▁HE Y ▁JA R V IS"
        )
        for (kwSpec in candidates) {
            var tp = 0
            var fp = 0
            val posTimes = mutableListOf<Long>()
            val hitsDetail = mutableListOf<String>()
            for (f in posFiles) {
                val r = app.sherpaVoice.detectWakeWordPcm(decodeWav16k(f), customKeywordsBpe = kwSpec)
                posTimes += r.elapsedMs
                if (r.detected) {
                    tp++
                    hitsDetail += f.name.removeSuffix(".wav")
                }
            }
            for (f in negFiles) {
                val r = app.sherpaVoice.detectWakeWordPcm(decodeWav16k(f), customKeywordsBpe = kwSpec)
                if (r.detected) fp++
            }
            println("KWS_SWEEP: spec='$kwSpec' TP=$tp/${posFiles.size} FP=$fp/${negFiles.size} p50=${pct(posTimes.sorted(), 0.5)}ms hits=$hitsDetail")
        }
        // Also test real human speech 0.wav control
        val realWav = File(app.sherpaVoice.findKwsDir(), "test_wavs/0.wav")
        val realHit = app.sherpaVoice.detectWakeWordPcm(decodeWav16k(realWav), customKeywordsBpe = "▁ L IGHT ▁UP")
        println("KWS_HUMAN_CONTROL: detected=${realHit.detected} kw='${realHit.keyword}' ms=${realHit.elapsedMs}")
        assertTrue("Real human speech control must fire", realHit.detected)
    }

    @Test
    fun bench02_routingAndFirstActionLatencies() {
        val rustBench = RustBridge.runBenchmark(1000)
        println("BENCH_ROUTING_1000: rust_p50=${rustBench.rustP50Us}us rust_p95=${rustBench.rustP95Us}us rust_p99=${rustBench.rustP99Us}us kotlin_p95=${rustBench.kotlinP95Us}us")
        assertTrue("Rust routing p95 must be < 10ms (10000us)", (rustBench.rustP95Us ?: 99999) < 10_000)

        val cmds = listOf(
            "check battery status",
            "check connectivity",
            "sensors",
            "Open Calculator and compute 250 × 48",
            "volume get"
        )
        val warmTotals = mutableListOf<Long>()
        val warmRoutes = mutableListOf<Long>()
        for (i in 0 until 25) {
            val r = app.engine.executeCommand(cmds[i % cmds.size])
            assertEquals("OK", r.status)
            warmTotals += r.totalMs
            warmRoutes += r.routeUs
        }
        val st = warmTotals.sorted()
        val sr = warmRoutes.sorted()
        println("BENCH_FIRST_ACTION_WARM_25: route_p50=${pct(sr, 0.5)}us route_p95=${pct(sr, 0.95)}us total_p50=${pct(st, 0.5)}ms total_p95=${pct(st, 0.95)}ms total_p99=${pct(st, 0.99)}ms")
        assertTrue("First routine action p95 must be < 500ms", pct(st, 0.95) < 500)
    }

    @Test
    fun bench03_voiceThreadsAndSpokenAckTtfa() = runBlocking {
        val suiteDir = File("/sdcard/Android/data/com.jarvis.agent.debug/files/kws_suite")
        val cmdDaniel = decodeWav16k(File(suiteDir, "cmd_daniel_battery.wav"))
        val cmdAman = decodeWav16k(File(suiteDir, "cmd_aman_battery.wav"))

        for (threads in listOf(1, 2, 4)) {
            app.sherpaVoice.resetForThreadBenchmark(threads)
            val tLoad = System.currentTimeMillis()
            assertTrue(app.sherpaVoice.ensureRecognizerLoaded())
            val loadMs = System.currentTimeMillis() - tLoad
            val (t1, ms1) = app.sherpaVoice.transcribePcmSamples(cmdDaniel)
            val (t2, ms2) = app.sherpaVoice.transcribePcmSamples(cmdAman)
            println("BENCH_STT_THREADS[$threads]: loadMs=$loadMs daniel=${ms1}ms('$t1') aman=${ms2}ms('$t2')")
        }

        // Benchmark cached offline neural spoken acknowledgment TTFA (< 500ms target!)
        app.sherpaVoice.resetForThreadBenchmark(4)
        val tAckWarm = System.currentTimeMillis()
        val cachedCount = app.sherpaVoice.warmAckCache()
        val ackWarmMs = System.currentTimeMillis() - tAckWarm
        val ackTtfa = (0 until 20).map { app.sherpaVoice.playAckInstant("battery", actuallyWriteAudio = false) }.sorted()
        println("BENCH_SPOKEN_ACK: cached=$cachedCount warmMs=$ackWarmMs ttfa_p50=${pct(ackTtfa, 0.5)}ms ttfa_p95=${pct(ackTtfa, 0.95)}ms ttfa_p99=${pct(ackTtfa, 0.99)}ms")
        assertTrue("Ack cache must contain phrases", cachedCount >= 4)
        assertTrue("Spoken ack TTFA must be < 500ms", pct(ackTtfa, 0.95) < 500)

        // Compare dynamic uncached VITS TTS latency across thread counts (1, 2, 4)
        for (threads in listOf(1, 2, 4)) {
            app.sherpaVoice.resetForThreadBenchmark(threads)
            val r = app.sherpaVoice.synthesizeDetailed("Battery is full.", playAudio = false)
            println("BENCH_TTS_THREADS[$threads]: ttfaMs=${r.ttfaMs} totalMs=${r.totalMs} samples=${r.samples.size}")
        }
    }

    @Test
    fun bench04_emergencyStopAndLlamaMidPrefillAbort() = runBlocking {
        memAndThermal("before_stop_and_llm")
        // 1. Emergency stop: dispatch halt + playback silence MUST be < 100ms
        val tStop0 = System.nanoTime()
        val silenceMs = app.sherpaVoice.cancelSpeechOnly()
        val stopState = app.engine.triggerEmergencyStop("perf_bench")
        val totalStopMs = (System.nanoTime() - tStop0) / 1_000_000L
        val blocked = app.engine.executeCommand("check battery status")
        app.engine.resetEmergencyStop()
        println("BENCH_EMERGENCY_STOP: dispatchAndSilenceMs=${totalStopMs}ms silenceCallMs=${silenceMs}ms state=$stopState blockedStatus=${blocked.status}")
        assertEquals("STOPPED", blocked.status)
        assertTrue("Emergency stop must halt within 100ms (got ${totalStopMs}ms)", totalStopMs < 100)

        // 2. llama.cpp thread sweep (2 vs 4) + mid-prefill ggml_abort_callback latency
        val modelFile = app.modelManager.catalog().first().let { app.modelManager.localFileFor(it) }
        if (modelFile.exists()) {
            for (threads in listOf(2, 4)) {
                val tL = System.currentTimeMillis()
                assertTrue(NativeLlamaEngine.loadModel(modelFile.absolutePath, nCtx = 512, nThreads = threads))
                val loadMs = System.currentTimeMillis() - tL
                val g = NativeLlamaEngine.generate("Answer briefly: 2 + 2 = ?", maxTokens = 16, temperature = 0.0f)
                println("BENCH_LLAMA_THREADS[$threads]: loadMs=$loadMs ttftMs=${g.ttftMs} totalMs=${g.totalMs} tps=${g.tokensPerSec} text='${g.text.trim()}'")
                if (threads == 4) {
                    memAndThermal("during_llama_loaded")
                    // Test mid-prefill abort with a longer prompt
                    val longPrompt = "Summarize the engineering principles of offline-first software systems. " .repeat(6)
                    val job = async(Dispatchers.IO) {
                        NativeLlamaEngine.generate(longPrompt, maxTokens = 96, temperature = 0.1f)
                    }
                    delay(120)
                    val tC = System.currentTimeMillis()
                    NativeLlamaEngine.cancelGeneration()
                    val aborted = job.await()
                    val abortMs = System.currentTimeMillis() - tC
                    println("BENCH_LLAMA_ABORT: cancelled=${aborted.cancelled} abortLatencyMs=$abortMs totalMs=${aborted.totalMs} tokens=${aborted.tokens}")
                    assertTrue("Expected llama.cpp abort cancelled=true", aborted.cancelled)
                }
                NativeLlamaEngine.unloadModel()
            }
        }
        memAndThermal("after_llama_unload")
    }

    @Test
    fun bench05_calculatorUiFastNoFixedSleeps() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(inst)
        val intent = Intent().apply {
            setClassName(inst.targetContext.packageName, "com.jarvis.agent.debug.CalculatorTestActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        inst.targetContext.startActivity(intent)
        assertTrue(device.wait(Until.hasObject(By.desc("calc_display")), 4_000))

        // Cache element references once — ZERO fixed sleeps, ZERO redundant UI dumps!
        val keys = listOf("2", "5", "0", "×", "4", "8", "=")
        val buttons = keys.associateWith { k ->
            device.findObject(By.desc("calc_btn_$k")) ?: throw AssertionError("Missing button $k")
        }
        val display = device.findObject(By.desc("calc_display"))
        assertNotNull(display)

        val runs = mutableListOf<Long>()
        val clearBtn = device.findObject(By.desc("calc_btn_C"))
        for (i in 0 until 5) {
            if (i > 0) clearBtn?.click()
            val t0 = System.nanoTime()
            for (k in keys) buttons[k]!!.click()
            val shown = display!!.text
            val ms = (System.nanoTime() - t0) / 1_000_000L
            assertEquals("12000", shown)
            runs += ms
        }
        val sorted = runs.sorted()
        println("BENCH_CALC_UI_FAST_5: p50=${pct(sorted, 0.5)}ms p95=${pct(sorted, 0.95)}ms p99=${pct(sorted, 0.99)}ms runs=$runs")
    }
}
