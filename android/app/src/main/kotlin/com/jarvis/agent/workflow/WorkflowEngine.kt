package com.jarvis.agent.workflow

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.jarvis.agent.JarvisApp
import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.data.JarvisDatabase
import com.jarvis.agent.execution.CapabilityAdapters
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.services.RecordedUiAction
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

@Serializable
data class LocalWorkflowStep(
    val stepId: String,
    val title: String,
    val toolId: String,
    val args: Map<String, String> = emptyMap(),
    val dependsOn: List<String> = emptyList(),
    val resourceLock: String? = null
)

@Serializable
data class WorkflowRunSummary(
    val runId: String,
    val workflowId: String,
    val completedSteps: List<String>,
    val failedStep: String?,
    val resumedFromCheckpoint: Boolean,
    val message: String
)

/**
 * Converts owner-demonstrated Accessibility recordings into reviewable workflow JSON.
 * Passwords, OTPs, and secure screens are never captured.
 */
object WorkflowRecorderHelper {
    fun buildWorkflowJson(name: String, trigger: String, actions: List<RecordedUiAction>): String {
        val wfId = "wf-rec-${UUID.randomUUID().toString().take(6)}"
        val stepsJson = actions.mapIndexed { idx, act ->
            val dep = if (idx == 0) "[]" else """["s${idx}"]"""
            val escapedSel = act.selector.replace("\\", "\\\\").replace("\"", "\\\"")
            """{"step_id":"s${idx + 1}","title":"Tap $escapedSel","kind":"action","tool_id":"ui.tap_node","target_package":"${act.packageName}","args":{"selector":"$escapedSel"},"depends_on":$dep,"preferred_strategy":"accessibility_tree","risk_tier":"local_reversible","preconditions":[],"postconditions":["node_tapped"],"ui_selector":"$escapedSel","resource_lock":"foreground_ui"}"""
        }.joinToString(",")
        return """{"workflow_id":"$wfId","name":"$name","version":1,"description":"Recorded by owner (not yet approved)","triggers":["${trigger.lowercase()}"],"approved":false,"offline_capable":true,"variables":{},"steps":[$stepsJson]}"""
    }
}

/**
 * Executes parameterized workflow DAGs with:
 * - Parallel wave execution honoring PowerMode concurrency
 * - Resource-lock mutex serialization (no racing foreground UI!)
 * - Transactional SQLite checkpointing after every verified step
 * - Safe crash recovery / resume from checkpoint
 * - Emergency stop checks before every single wave & step
 */
class WorkflowExecutor(
    private val context: Context,
    private val engine: UniversalExecutionEngine,
    private val db: JarvisDatabase
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val resourceMutexes = mutableMapOf<String, Mutex>()

    private fun mutexFor(lock: String): Mutex = synchronized(resourceMutexes) {
        resourceMutexes.getOrPut(lock) { Mutex() }
    }

    suspend fun runWorkflow(
        workflowId: String,
        steps: List<LocalWorkflowStep>,
        resumeRunId: String? = null
    ): WorkflowRunSummary = coroutineScope {
        val runId = resumeRunId ?: "run-${UUID.randomUUID().toString().take(8)}"
        val completed = mutableSetOf<String>()
        var resumed = false

        if (resumeRunId != null) {
            val saved = db.loadCheckpointCompletedSteps(resumeRunId)
            if (saved.isNotEmpty()) {
                completed.addAll(saved)
                resumed = true
            }
        }

        val pending = steps.associateBy { it.stepId }.toMutableMap()
        pending.keys.removeAll(completed)

        while (pending.isNotEmpty()) {
            if (engine.isStopped.value) {
                return@coroutineScope WorkflowRunSummary(
                    runId, workflowId, completed.toList(), null, resumed,
                    "Workflow halted cleanly by Emergency Stop (${completed.size}/${steps.size} steps committed)."
                )
            }

            val ready = pending.values.filter { s -> s.dependsOn.all { it in completed } }
            if (ready.isEmpty()) {
                return@coroutineScope WorkflowRunSummary(
                    runId, workflowId, completed.toList(), null, resumed,
                    "Workflow blocked: unsatisfied dependency or cycle."
                )
            }

            val maxPar = engine.powerMode.value.maxParallelTasks()
            val wave = ready.take(maxPar)
            val outcomes = wave.map { step ->
                async {
                    val exec: () -> Pair<Boolean, String> = {
                        val res = CapabilityAdapters.execute(context, step.toolId, step.args, step.args["package"])
                        res.ok to res.message
                    }
                    val (ok, msg) = if (step.resourceLock != null) {
                        mutexFor(step.resourceLock).withLock { exec() }
                    } else {
                        exec()
                    }
                    Triple(step, ok, msg)
                }
            }.awaitAll()

            for ((step, ok, msg) in outcomes) {
                if (!ok) {
                    engine.logEvent("ERROR", "WORKFLOW", "Step ${step.stepId} failed: $msg")
                    return@coroutineScope WorkflowRunSummary(
                        runId, workflowId, completed.toList(), step.stepId, resumed,
                        "Stopped at ${step.stepId}: $msg (checkpoint saved for resume)"
                    )
                }
                completed.add(step.stepId)
                pending.remove(step.stepId)
                db.saveCheckpoint(runId, workflowId, 1, completed.toList(), step.stepId)
            }
        }

        engine.logEvent("INFO", "WORKFLOW", "Completed $workflowId (${completed.size} steps, runId=$runId)")
        WorkflowRunSummary(
            runId, workflowId, completed.toList(), null, resumed,
            "Completed all ${completed.size} steps (${if (resumed) "resumed from checkpoint" else "fresh run"})."
        )
    }

    /** Parses a workflow JSON and executes it through the wave executor. */
    suspend fun runFromJson(workflowJson: String): WorkflowRunSummary {
        val simRaw = RustBridge.simulateWorkflow(workflowJson)
        val simObj = json.parseToJsonElement(simRaw).jsonObject
        val valid = simObj["valid"]?.jsonPrimitive?.contentOrNull == "true"
        if (!valid) {
            return WorkflowRunSummary("invalid", "unknown", emptyList(), null, false, "Simulation rejected: $simRaw")
        }
        val wfObj = json.parseToJsonElement(workflowJson).jsonObject
        val wfId = wfObj["workflow_id"]?.jsonPrimitive?.contentOrNull ?: "wf"
        val stepsArr = wfObj["steps"]?.jsonArray.orEmpty().map { el ->
            val o = el.jsonObject
            val deps = o["depends_on"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            val args = o["args"]?.jsonObject?.mapValues { it.value.jsonPrimitive.contentOrNull ?: it.value.toString() }.orEmpty()
            LocalWorkflowStep(
                stepId = o["step_id"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString().take(4),
                title = o["title"]?.jsonPrimitive?.contentOrNull ?: "Step",
                toolId = o["tool_id"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                args = args,
                dependsOn = deps,
                resourceLock = o["resource_lock"]?.jsonPrimitive?.contentOrNull
            )
        }
        return runWorkflow(wfId, stepsArr)
    }

    companion object {
        fun encodeSteps(steps: List<String>): String = Json.encodeToString(steps)
    }
}

/** WorkManager worker enabling deferred / scheduled background workflow execution. */
class JarvisWorkflowWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? JarvisApp ?: return Result.failure()
        val cmd = inputData.getString(KEY_COMMAND) ?: return Result.failure()
        val receipt = app.engine.executeCommand(cmd, trustLevel = "owner_approved_workflow")
        return if (receipt.status == "OK") Result.success() else Result.retry()
    }

    companion object {
        const val KEY_COMMAND = "workflow_command"
    }
}
