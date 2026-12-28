package com.jarvis.agent

import com.jarvis.agent.agent.SchemaValidationResult
import com.jarvis.agent.agent.SubgoalStatus
import com.jarvis.agent.agent.SubgoalTracker
import com.jarvis.agent.agent.ToolSchemaRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests verifying ToolSchemaRegistry & SubgoalTracker invariants:
 * - Hallucinated/unexpected arg keys rejected strictly before execution.
 * - Missing required args and out-of-range values rejected.
 * - Pure advisory questions do not force unnecessary device probes.
 * - Multi-part goals explicitly track each subgoal and refuse premature verification.
 */
class AgentVerificationTest {

    @Test
    fun rejectsHallucinatedArgsAndUnknownTools() {
        val badConn = ToolSchemaRegistry.validate("device.connectivity", mapOf("status" to "wifi"))
        assertTrue("Hallucinated 'status' arg must be rejected", badConn is SchemaValidationResult.Invalid)

        val badBatt = ToolSchemaRegistry.validate("device.battery_status", mapOf("unit" to "percent"))
        assertTrue("Hallucinated 'unit' arg must be rejected", badBatt is SchemaValidationResult.Invalid)

        val unknown = ToolSchemaRegistry.validate("shell.exec", mapOf("cmd" to "rm -rf /"))
        assertTrue("Disallowed tool must be rejected", unknown is SchemaValidationResult.Invalid)

        val missingTap = ToolSchemaRegistry.validate("ui.tap_node", emptyMap())
        assertTrue("Missing required 'selector' must be rejected", missingTap is SchemaValidationResult.Invalid)

        val badUrl = ToolSchemaRegistry.validate("browser.open_url", mapOf("url" to "file:///etc/passwd"))
        assertTrue("Non-HTTP(S) url must be rejected", badUrl is SchemaValidationResult.Invalid)

        val badBrightness = ToolSchemaRegistry.validate("device.brightness", mapOf("level" to "500"))
        assertTrue("Out-of-range brightness must be rejected", badBrightness is SchemaValidationResult.Invalid)

        val badAlarm = ToolSchemaRegistry.validate("clock.set_alarm", mapOf("hour" to "29", "minute" to "0"))
        assertTrue("Out-of-range alarm hour must be rejected", badAlarm is SchemaValidationResult.Invalid)

        val badLaunch = ToolSchemaRegistry.validate("app.launch", emptyMap())
        assertTrue("app.launch with no identifier must be rejected", badLaunch is SchemaValidationResult.Invalid)
    }

    @Test
    fun acceptsValidSchemas() {
        assertEquals(SchemaValidationResult.Valid, ToolSchemaRegistry.validate("device.battery_status", emptyMap()))
        assertEquals(SchemaValidationResult.Valid, ToolSchemaRegistry.validate("device.connectivity", emptyMap()))
        assertEquals(SchemaValidationResult.Valid, ToolSchemaRegistry.validate("app.launch", mapOf("app_name" to "Files")))
        assertEquals(SchemaValidationResult.Valid, ToolSchemaRegistry.validate("device.brightness", mapOf("level" to "75")))
        assertEquals(SchemaValidationResult.Valid, ToolSchemaRegistry.validate("device.volume", mapOf("direction" to "up")))
        assertEquals(SchemaValidationResult.Valid, ToolSchemaRegistry.validate("browser.open_url", mapOf("url" to "https://example.com")))
        assertEquals(SchemaValidationResult.Valid, ToolSchemaRegistry.validate("clock.set_timer", mapOf("seconds" to "180", "label" to "Tea")))
    }

    @Test
    fun subgoalTrackerDecomposesMultiPartGoalsAndBlocksPrematureCompletion() {
        val tracker = SubgoalTracker("Check both my phone battery status and my connectivity status, then summarize both.")
        assertEquals("Expected 2 tool subgoals", 2, tracker.toolSubgoals().size)
        assertTrue(tracker.hasUnfinishedToolSubgoals())
        assertFalse(tracker.allToolSubgoalsVerified())

        // After only 1 verified call, goal MUST remain unfinished/unverified!
        tracker.recordToolResult("device.battery_status", ok = true, verified = true, evidence = "Battery 85%")
        assertTrue("Must still be unfinished after only 1 of 2 subgoals", tracker.hasUnfinishedToolSubgoals())
        assertFalse("Must NOT be marked all-verified", tracker.allToolSubgoalsVerified())
        assertTrue(tracker.unfinishedSummary().contains("connectivity", ignoreCase = true))

        // Unverified dispatch (ok=true, verified=false) must NOT mark VERIFIED!
        tracker.recordToolResult("device.connectivity", ok = true, verified = false, evidence = "dispatched")
        assertTrue("Unverified action must keep subgoal pending", tracker.hasUnfinishedToolSubgoals())

        // Verified second tool satisfies the entire goal!
        tracker.recordToolResult("device.connectivity", ok = true, verified = true, evidence = "Wi-Fi=true")
        assertFalse(tracker.hasUnfinishedToolSubgoals())
        assertTrue(tracker.allToolSubgoalsVerified())
    }

    @Test
    fun subgoalTrackerHandlesThreePartAndAdvisoryGoals() {
        val tri = SubgoalTracker("Check battery status, connectivity, and sensors.")
        assertEquals("Expected 3 subgoals", 3, tri.toolSubgoals().size)
        tri.recordToolResult("device.battery_status", true, true, "85%")
        tri.recordToolResult("sensors.snapshot", true, true, "14 sensors")
        assertTrue(tri.hasUnfinishedToolSubgoals())
        tri.recordToolResult("device.connectivity", false, false, "timeout")
        assertEquals(SubgoalStatus.FAILED, tri.failedToolSubgoals().single().status)
        assertFalse(tri.allToolSubgoalsVerified())

        val advice = SubgoalTracker("Give me two practical tips to save phone battery life.")
        assertEquals("Pure advisory question must require 0 tool calls", 0, advice.toolSubgoals().size)
        assertFalse(advice.hasUnfinishedToolSubgoals())
    }
}
