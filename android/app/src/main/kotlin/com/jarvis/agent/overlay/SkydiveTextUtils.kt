package com.jarvis.agent.overlay

/**
 * Pure Kotlin helpers for Skydive-style voice interaction:
 * - Instant spoken stop/interrupt detection (on both partial and final transcripts)
 * - Natural spoken text cleanup (strips markdown, URLs, citation blocks, raw JSON)
 * - Concise human-friendly live activity labels for the minimal floating pill
 */
object SkydiveTextUtils {

    private val exactStopPhrases = setOf(
        "stop",
        "jarvis stop",
        "hey jarvis stop",
        "ok jarvis stop",
        "stop it",
        "stop now",
        "cancel",
        "abort",
        "stop everything",
        "cancel everything",
        "quiet",
        "be quiet",
        "shut up",
        "never mind",
        "nevermind"
    )

    private val leadingStopRegex = Regex("^(?:hey\\s+jarvis|ok\\s+jarvis|jarvis)?\\s*(?:stop|abort|cancel)\\s+(?:now|everything|that|it|listening|speaking)?$")

    fun isSpokenStop(transcript: String, isPartial: Boolean): Boolean {
        val norm = transcript.trim()
            .lowercase()
            .replace(Regex("[^a-z\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (norm.isEmpty()) return false
        if (norm in exactStopPhrases) return true
        if (!isPartial && leadingStopRegex.matches(norm)) return true
        return false
    }

    /** Formats a live AgentStepTrace into a crisp <=32-char pill status line. */
    fun friendlyStepLabel(phase: String, detail: String): String {
        val dLow = detail.lowercase()
        return when (phase) {
            "OBSERVE" -> when {
                dLow.contains("internet") || dLow.contains("research") -> "Searching the web..."
                dLow.contains("cycle") -> "Reading screen..."
                else -> "Understanding..."
            }
            "PLAN" -> "Thinking..."
            "AUTHORIZE" -> when {
                dLow.contains("blocked") || dLow.contains("denied") -> "Needs approval"
                else -> "Checking safety..."
            }
            "ACT" -> when {
                dLow.contains("battery") -> "Checking battery..."
                dLow.contains("connectivity") -> "Checking network..."
                dLow.contains("health_probe") -> "Checking device health..."
                dLow.contains("sensors") -> "Reading sensors..."
                dLow.contains("app.launch") -> "Opening app..."
                dLow.contains("settings_open") -> "Opening settings..."
                dLow.contains("browser.open_url") -> "Opening link..."
                dLow.contains("clock.set_timer") -> "Setting timer..."
                dLow.contains("clock.set_alarm") -> "Setting alarm..."
                dLow.contains("calculator") -> "Calculating..."
                dLow.contains("ui.tap") || dLow.contains("ui.ocr_tap") -> "Tapping screen..."
                dLow.contains("ui.type") -> "Typing..."
                dLow.contains("ui.scroll") -> "Scrolling..."
                dLow.contains("retrieved") -> "Reading sources..."
                dLow.contains("cache") -> "Loaded from cache"
                else -> "Working..."
            }
            "VERIFY" -> "Verifying..."
            "RECOVER" -> "Adjusting plan..."
            "ANSWER" -> "Responding..."
            "ERROR" -> "Stopped"
            else -> "Working..."
        }
    }

    /** Strips citations, URLs, markdown symbols, and raw JSON so TTS speaks naturally. */
    fun toNaturalSpeech(raw: String, maxChars: Int = 200): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""

        // Drop "Sources:" footer block so TTS never spells URLs aloud.
        val withoutSources = trimmed.substringBefore("\nSources:").substringBefore("\n\nSources:")

        // Avoid speaking raw JSON objects aloud if a tiny model leaked one.
        if (withoutSources.startsWith("{") && withoutSources.endsWith("}")) {
            return "Done."
        }

        val cleaned = withoutSources
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("\\[\\d+]"), "")
            .replace(Regex("\\*\\*|__|`|#"), "")
            .replace(Regex("\\(verified=[^)]+\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('-', '•', '|')
            .trim()

        if (cleaned.isEmpty()) return "Done."
        if (cleaned.length <= maxChars) return cleaned
        // Trim cleanly at sentence boundary if possible.
        val slice = cleaned.take(maxChars)
        val dot = slice.lastIndexOfAny(charArrayOf('.', '!', '?'))
        return if (dot >= 40) slice.substring(0, dot + 1) else slice.substringBeforeLast(' ').ifBlank { slice } + "."
    }
}
