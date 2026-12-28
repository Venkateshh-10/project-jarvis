package com.jarvis.agent

import com.jarvis.agent.core.RiskTier
import com.jarvis.agent.core.RustBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JarvisUnitTest {

    @Test
    fun kotlinFallbackRoutesCalculator250Times48() {
        val eval = RustBridge.kotlinFallbackRoute("Open Calculator and compute 250 × 48", locked = false, confirmed = false)
        assertEquals("matched", eval.kind)
        assertEquals("calculator.compute", eval.toolId)
        assertEquals("12000.0", eval.args["computed_result"])
        assertEquals("allow", eval.decision)
    }

    @Test
    fun kotlinFallbackEnforcesLockScreenAndConfirmation() {
        val locked = RustBridge.kotlinFallbackRoute("open settings", locked = true, confirmed = false)
        assertEquals("deny", locked.decision)

        val sms = RustBridge.kotlinFallbackRoute("send sms hi mom", locked = false, confirmed = false)
        assertEquals(RiskTier.EXTERNAL_CONSEQUENTIAL, sms.riskTier)
        assertEquals("require_confirmation", sms.decision)

        val smsConfirmed = RustBridge.kotlinFallbackRoute("send sms hi mom", locked = false, confirmed = true)
        assertEquals("allow", smsConfirmed.decision)
    }

    @Test
    fun kotlinFallbackRecognizesTamilAndEnglishStop() {
        assertEquals("emergency_stop", RustBridge.kotlinFallbackRoute("jarvis stop", false, false).kind)
        assertEquals("emergency_stop", RustBridge.kotlinFallbackRoute("niruthu", false, false).kind)
        assertEquals("emergency_stop", RustBridge.kotlinFallbackRoute("நிறுத்து", false, false).kind)
    }

    @Test
    fun redactsSensitiveTokensInFallback() {
        val raw = "Authorization: Bearer abcdef1234567890 api_key=sk-testsecret123456 card 4111222233334444 otp=991122"
        val clean = RustBridge.redact(raw)
        assertFalse(clean.contains("abcdef1234567890"))
        assertFalse(clean.contains("4111222233334444"))
        assertFalse(clean.contains("991122"))
        assertTrue(clean.contains("[REDACTED]"))
        assertTrue(clean.contains("[REDACTED_NUMBER]"))
    }
}
