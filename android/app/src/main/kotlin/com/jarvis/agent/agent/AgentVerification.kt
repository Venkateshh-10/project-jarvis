package com.jarvis.agent.agent

/**
 * Strict schema validation for every tool registered with AgentLoop.
 * Rejects unknown tools, missing required args, unexpected/hallucinated arg keys,
 * and out-of-range/invalid arg values BEFORE authorization or execution.
 */
data class ToolSchema(
    val toolId: String,
    val requiredArgs: Set<String> = emptySet(),
    val allowedArgs: Set<String> = emptySet(),
    val requireAtLeastOneOf: Set<String> = emptySet(),
    val validators: Map<String, (String) -> Boolean> = emptyMap(),
    val hint: String = ""
)

sealed class SchemaValidationResult {
    data object Valid : SchemaValidationResult()
    data class Invalid(val reason: String, val hint: String) : SchemaValidationResult()
}

object ToolSchemaRegistry {
    private val settingsSections = setOf(
        "wifi", "bluetooth", "nfc", "display", "battery", "accessibility", "notifications", "system", ""
    )

    val schemas: Map<String, ToolSchema> = listOf(
        ToolSchema("device.battery_status", hint = "takes no arguments: {}"),
        ToolSchema("device.health_probe", hint = "takes no arguments: {}"),
        ToolSchema("device.connectivity", hint = "takes no arguments: {}"),
        ToolSchema("sensors.snapshot", hint = "takes no arguments: {}"),
        ToolSchema("app.discover", hint = "takes no arguments: {}"),
        ToolSchema("ui.inspect_tree", hint = "takes no arguments: {}"),
        ToolSchema(
            toolId = "device.volume",
            allowedArgs = setOf("direction"),
            validators = mapOf("direction" to { it.lowercase() in setOf("get", "up", "down", "mute") }),
            hint = "optional direction in [get, up, down, mute]"
        ),
        ToolSchema(
            toolId = "device.brightness",
            allowedArgs = setOf("level"),
            validators = mapOf("level" to { it.equals("get", true) || it.toIntOrNull()?.let { v -> v in 1..100 } == true }),
            hint = "optional level='get' or integer 1..100"
        ),
        ToolSchema(
            toolId = "device.settings_open",
            allowedArgs = setOf("section"),
            validators = mapOf("section" to { it.lowercase() in settingsSections }),
            hint = "optional section in $settingsSections"
        ),
        ToolSchema(
            toolId = "app.launch",
            allowedArgs = setOf("app_name", "name", "package"),
            requireAtLeastOneOf = setOf("app_name", "name", "package"),
            hint = "requires app_name, name, or package"
        ),
        ToolSchema(
            toolId = "calculator.compute",
            requiredArgs = setOf("expression"),
            allowedArgs = setOf("expression", "computed_result"),
            validators = mapOf("expression" to { it.isNotBlank() && it.any { c -> c.isDigit() } }),
            hint = "requires arithmetic expression"
        ),
        ToolSchema(
            toolId = "clock.set_timer",
            allowedArgs = setOf("seconds", "label"),
            validators = mapOf("seconds" to { it.toIntOrNull()?.let { v -> v > 0 && v <= 86400 } == true }),
            hint = "optional positive integer seconds (<=86400) and label"
        ),
        ToolSchema(
            toolId = "clock.set_alarm",
            allowedArgs = setOf("hour", "minute", "label"),
            validators = mapOf(
                "hour" to { it.toIntOrNull()?.let { v -> v in 0..23 } == true },
                "minute" to { it.toIntOrNull()?.let { v -> v in 0..59 } == true }
            ),
            hint = "optional hour (0..23), minute (0..59), label"
        ),
        ToolSchema(
            toolId = "ui.tap_node",
            requiredArgs = setOf("selector"),
            allowedArgs = setOf("selector"),
            validators = mapOf("selector" to { it.isNotBlank() }),
            hint = "requires non-empty selector"
        ),
        ToolSchema(
            toolId = "ui.ocr_tap",
            requiredArgs = setOf("selector"),
            allowedArgs = setOf("selector"),
            validators = mapOf("selector" to { it.isNotBlank() }),
            hint = "requires non-empty selector"
        ),
        ToolSchema(
            toolId = "ui.scroll",
            allowedArgs = setOf("direction"),
            validators = mapOf("direction" to { it.lowercase() in setOf("forward", "backward", "up", "down") }),
            hint = "optional direction in [forward, backward, up, down]"
        ),
        ToolSchema(
            toolId = "ui.type_text",
            requiredArgs = setOf("text"),
            allowedArgs = setOf("text"),
            validators = mapOf("text" to { it.isNotEmpty() }),
            hint = "requires non-empty text"
        ),
        ToolSchema(
            toolId = "browser.open_url",
            requiredArgs = setOf("url"),
            allowedArgs = setOf("url"),
            validators = mapOf("url" to { it.startsWith("https://") || it.startsWith("http://") }),
            hint = "requires http(s):// url"
        ),
        ToolSchema(
            toolId = "mcp.call",
            requiredArgs = setOf("server_id", "name"),
            allowedArgs = setOf("server_id", "name", "query", "path", "input", "value", "text", "id", "key"),
            validators = mapOf(
                "server_id" to { it.isNotBlank() },
                "name" to { it.isNotBlank() }
            ),
            hint = "requires server_id and name"
        )
    ).associateBy { it.toolId }

    val allowedToolIds: List<String> = schemas.keys.toList()

    fun validate(toolId: String, args: Map<String, String>): SchemaValidationResult {
        val schema = schemas[toolId]
            ?: return SchemaValidationResult.Invalid(
                reason = "Unknown or disallowed tool '$toolId'",
                hint = "Allowed tools: ${allowedToolIds.joinToString(", ")}"
            )

        val unexpected = args.keys.filterNot { it in schema.allowedArgs }
        if (unexpected.isNotEmpty()) {
            val allowedDesc = if (schema.allowedArgs.isEmpty()) "none ({})" else schema.allowedArgs.joinToString(", ")
            return SchemaValidationResult.Invalid(
                reason = "Unexpected argument(s) ${unexpected.joinToString(", ")} for '$toolId'",
                hint = "Allowed args for '$toolId': $allowedDesc. ${schema.hint}"
            )
        }

        val missing = schema.requiredArgs.filter { args[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            return SchemaValidationResult.Invalid(
                reason = "Missing required argument(s) ${missing.joinToString(", ")} for '$toolId'",
                hint = schema.hint
            )
        }

        if (schema.requireAtLeastOneOf.isNotEmpty() && schema.requireAtLeastOneOf.none { !args[it].isNullOrBlank() }) {
            return SchemaValidationResult.Invalid(
                reason = "Tool '$toolId' requires at least one of ${schema.requireAtLeastOneOf.joinToString(", ")}",
                hint = schema.hint
            )
        }

        for ((key, validator) in schema.validators) {
            val value = args[key] ?: continue
            if (!validator(value)) {
                return SchemaValidationResult.Invalid(
                    reason = "Invalid value '$value' for argument '$key' of '$toolId'",
                    hint = schema.hint
                )
            }
        }

        return SchemaValidationResult.Valid
    }
}

enum class SubgoalStatus { PENDING, VERIFIED, FAILED }

data class Subgoal(
    val index: Int,
    val text: String,
    val requiresTool: Boolean,
    val candidateTools: Set<String>,
    var status: SubgoalStatus = SubgoalStatus.PENDING,
    var evidence: String = ""
)

/**
 * Explicit subgoal decomposition & verification tracker.
 * Guarantees that a single tool call, model-generated done:true, plain-English reply,
 * or duplicate-call guard can NEVER mark a multi-part goal as verified while any
 * required subgoal remains PENDING or FAILED.
 */
class SubgoalTracker(val goal: String) {
    val subgoals: List<Subgoal> = decompose(goal)

    fun toolSubgoals(): List<Subgoal> = subgoals.filter { it.requiresTool }

    fun pendingToolSubgoals(): List<Subgoal> = subgoals.filter { it.requiresTool && it.status == SubgoalStatus.PENDING }

    fun failedToolSubgoals(): List<Subgoal> = subgoals.filter { it.requiresTool && it.status == SubgoalStatus.FAILED }

    fun hasUnfinishedToolSubgoals(): Boolean = subgoals.any { it.requiresTool && it.status != SubgoalStatus.VERIFIED }

    fun allToolSubgoalsVerified(): Boolean {
        val req = toolSubgoals()
        return req.isNotEmpty() && req.all { it.status == SubgoalStatus.VERIFIED }
    }

    /**
     * Records a tool execution result against matching subgoal(s).
     * Only marks VERIFIED when `ok && verified`.
     */
    fun recordToolResult(toolId: String, ok: Boolean, verified: Boolean, evidence: String) {
        val matching = subgoals.filter { it.requiresTool && toolId in it.candidateTools && it.status != SubgoalStatus.VERIFIED }
        if (matching.isEmpty()) return
        for (sg in matching) {
            if (ok && verified) {
                sg.status = SubgoalStatus.VERIFIED
                sg.evidence = evidence.take(140)
            } else if (!ok) {
                sg.status = SubgoalStatus.FAILED
                sg.evidence = "failed via $toolId: ${evidence.take(110)}"
            } else {
                // Dispatched (ok=true) but NOT synchronously verified — keep PENDING unless another check verifies it!
                sg.evidence = "dispatched via $toolId (unverified): ${evidence.take(100)}"
            }
        }
    }

    fun compactStatusForPrompt(): String {
        if (subgoals.isEmpty()) return "none"
        return subgoals.joinToString("\n") { sg ->
            val tools = if (sg.candidateTools.isEmpty()) "answer" else sg.candidateTools.joinToString("/")
            val ev = if (sg.evidence.isNotBlank()) " [${sg.evidence.take(60)}]" else ""
            "- [${sg.status}] #${sg.index} '${sg.text}' (tool: $tools)$ev"
        }
    }

    fun unfinishedSummary(): String {
        val unfinished = subgoals.filter { it.requiresTool && it.status != SubgoalStatus.VERIFIED }
        if (unfinished.isEmpty()) return "All required subgoals verified."
        val done = subgoals.filter { it.requiresTool && it.status == SubgoalStatus.VERIFIED }
        val doneStr = if (done.isEmpty()) "none" else done.joinToString("; ") { "#${it.index} '${it.text}': ${it.evidence}" }
        val todoStr = unfinished.joinToString("; ") { "#${it.index} '${it.text}' (${it.status}${if (it.evidence.isNotBlank()) ": ${it.evidence}" else ""})" }
        return "Incomplete goal — verified: [$doneStr] | unfinished/unverified: [$todoStr]."
    }

    companion object {
        private val actionVerbRegex = Regex(
            "\\b(check|get|read|show|tell|list|find|discover|open|launch|start|set|change|turn|adjust|mute|increase|decrease|compute|calculate|tap|click|scroll|type|inspect|summarize|report|status|current|now|right now|installed|available|battery|charge|connectivity|wifi|wi-fi|bluetooth|network|sensor|sensors|health|ram|storage|memory|thermal|volume|brightness|timer|alarm|settings)\\b"
        )
        private val advisoryRegex = Regex(
            "\\b(tips?|advice|suggest|suggestions?|explain|why|how to|how do i|best ways?|difference between|pros and cons|ideas?|recommend|what causes|help me understand)\\b"
        )

        private val domainToolMap: List<Pair<Regex, Set<String>>> = listOf(
            Regex("\\b(battery|charge|charging|power|thermal)\\b") to setOf("device.battery_status"),
            Regex("\\b(connectivity|wifi|wi-fi|bluetooth|network|nfc|usb|internet|cellular)\\b") to setOf("device.connectivity"),
            Regex("\\b(health|specs|ram|memory|storage|soc|cpu|hyperos|device info)\\b") to setOf("device.health_probe"),
            Regex("\\b(sensor|sensors|ir blaster|gyro|accelerometer)\\b") to setOf("sensors.snapshot"),
            Regex("\\b(volume|sound|audio|mute)\\b") to setOf("device.volume"),
            Regex("\\b(brightness|screen dim|dim screen)\\b") to setOf("device.brightness"),
            Regex("\\b(settings|wifi settings|bluetooth settings|display settings)\\b") to setOf("device.settings_open"),
            Regex("\\b(list apps|discover apps|installed apps|what apps)\\b") to setOf("app.discover"),
            Regex("\\b(open|launch)\\s+(?!https?://)\\S+") to setOf("app.launch"),
            Regex("\\b(timer|countdown)\\b") to setOf("clock.set_timer"),
            Regex("\\b(alarm|wake me)\\b") to setOf("clock.set_alarm"),
            Regex("\\b(compute|calculate|multiply|divide|plus|minus|\\d+\\s*[+\\-*/×÷]\\s*\\d+)\\b") to setOf("calculator.compute"),
            Regex("https?://|\\b(website|webpage|url)\\b") to setOf("browser.open_url"),
            Regex("\\b(inspect screen|read screen|what is on screen|ui tree)\\b") to setOf("ui.inspect_tree"),
            Regex("\\b(tap|click|press)\\b") to setOf("ui.tap_node", "ui.ocr_tap"),
            Regex("\\b(scroll|swipe)\\b") to setOf("ui.scroll"),
            Regex("\\b(type|enter text)\\b") to setOf("ui.type_text"),
            Regex("\\bmcp\\b") to setOf("mcp.call")
        )

        private val metaTailRegex = Regex(
            "(?i)(?:,\\s*|\\s+and\\s+|\\s+then\\s+|\\s+and\\s+then\\s+)(?:then\\s+)?(?:summarize|summarise|report|compare|explain|share|give\\s+me|tell\\s+me)(?:\\s+(?:both|all|them|those|the\\s+results?|everything|back|to\\s+me))?\\.?$"
        )

        fun decompose(rawGoal: String): List<Subgoal> {
            val cleaned = rawGoal.trim()
                .replace(Regex("(?i)^(please\\s+|could you\\s+|can you\\s+)"), "")
                .replace(metaTailRegex, "")
                .trim()
                .trimEnd('.', '?', '!')
            if (cleaned.isBlank()) return emptyList()

            val lowFull = cleaned.lowercase()
            // Pure advisory questions (e.g. "Give me two practical tips to save phone battery life")
            // must NOT be coerced into executing a telemetry probe!
            val hasExplicitProbe = Regex("\\b(check|get|read|current|right now|my\\s+(phone\\s+)?(battery|connectivity|wifi|bluetooth|sensors|health|volume|brightness)|how much charge|list apps|open\\s+|launch\\s+|set\\s+(a\\s+)?(timer|alarm)|tap\\s+|scroll\\s+|type\\s+)\\b")
                .containsMatchIn(lowFull)
            if (advisoryRegex.containsMatchIn(lowFull) && !hasExplicitProbe) {
                return listOf(Subgoal(1, cleaned, requiresTool = false, candidateTools = emptySet()))
            }

            // Generic compound clause splitter: splits sequential & conjunctive clauses.
            val rawParts = cleaned
                .replace(Regex("(?i)\\b(both)\\b"), " ")
                .replace(Regex("\\s+"), " ")
                .split(Regex("(?i),\\s*and\\s+then\\s+|\\s+and\\s+then\\s+|,\\s*then\\s+|\\s+then\\s+|;\\s*|,\\s*and\\s+|\\s+and\\s+|,\\s+"))
                .map { it.replace(Regex("\\s+"), " ").trim().trimEnd('.', '?', '!') }
                .filter { it.length >= 2 }

            // Propagate leading verb context ONLY when a following noun phrase lacks a verb
            // (e.g., "Check my battery status, connectivity, and sensors" -> each inherits tool matching).
            val parts = if (rawParts.size >= 2) rawParts else listOf(cleaned)
            val result = mutableListOf<Subgoal>()
            for (part in parts) {
                val pLow = part.lowercase()
                val tools = inferCandidateTools(pLow)
                val isMetaOnly = pLow in setOf("summarize", "summarize both", "summarize all", "report both", "tell me", "both")
                if (isMetaOnly) continue
                val isAdvisory = advisoryRegex.containsMatchIn(pLow) && !actionVerbRegex.containsMatchIn(pLow)
                if (tools.isNotEmpty() && !isAdvisory) {
                    result += Subgoal(result.size + 1, part, requiresTool = true, candidateTools = tools)
                } else if (parts.size == 1) {
                    result += Subgoal(result.size + 1, part, requiresTool = false, candidateTools = emptySet())
                }
            }

            // Fallback: ensure single-clause actionable goals still stay tracked.
            if (result.isEmpty()) {
                val fallbackTools = inferCandidateTools(lowFull)
                result += Subgoal(1, cleaned, requiresTool = fallbackTools.isNotEmpty(), candidateTools = fallbackTools)
            }
            return result
        }

        private fun inferCandidateTools(lowerClause: String): Set<String> {
            val matched = linkedSetOf<String>()
            for ((rx, tools) in domainToolMap) {
                if (rx.containsMatchIn(lowerClause)) matched.addAll(tools)
            }
            // Don't attach app.launch if a specific higher-signal tool already matched (e.g. "open wifi settings").
            if ("app.launch" in matched && ("device.settings_open" in matched || "calculator.compute" in matched || "browser.open_url" in matched)) {
                matched.remove("app.launch")
            }
            return matched
        }
    }
}
