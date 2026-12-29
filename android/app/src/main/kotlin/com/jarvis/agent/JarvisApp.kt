package com.jarvis.agent

import android.app.Application
import com.jarvis.agent.agent.AgentLoop
import com.jarvis.agent.data.AppPreferences
import com.jarvis.agent.data.JarvisDatabase
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.execution.VirtualDisplayManager
import com.jarvis.agent.intelligence.ModelManager
import com.jarvis.agent.mcp.LocalMcpServer
import com.jarvis.agent.mcp.McpClient
import com.jarvis.agent.overlay.SkydiveSessionController
import com.jarvis.agent.perception.ScreenOcrEngine
import com.jarvis.agent.plugins.PluginRegistry
import com.jarvis.agent.voice.SherpaVoiceEngine
import com.jarvis.agent.voice.VoiceEngine
import com.jarvis.agent.voice.VoiceModelProvisioner
import com.jarvis.agent.web.WebIntelligence
import com.jarvis.agent.workflow.WorkflowExecutor

class JarvisApp : Application() {
    lateinit var database: JarvisDatabase
        private set
    lateinit var appPreferences: AppPreferences
        private set
    lateinit var webIntelligence: WebIntelligence
        private set
    lateinit var agentLoop: AgentLoop
        private set
    lateinit var engine: UniversalExecutionEngine
        private set
    lateinit var voiceEngine: VoiceEngine
        private set
    lateinit var sherpaVoice: SherpaVoiceEngine
        private set
    lateinit var skydiveController: SkydiveSessionController
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var voiceProvisioner: VoiceModelProvisioner
        private set
    lateinit var workflowExecutor: WorkflowExecutor
        private set
    lateinit var mcpServer: LocalMcpServer
        private set
    lateinit var mcpClient: McpClient
        private set
    lateinit var pluginRegistry: PluginRegistry
        private set
    lateinit var virtualDisplayManager: VirtualDisplayManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = JarvisDatabase(this)
        appPreferences = AppPreferences(this)
        webIntelligence = WebIntelligence(database)
        mcpClient = McpClient()
        agentLoop = AgentLoop(this, webIntelligence, mcpClient)
        engine = UniversalExecutionEngine(this, database).apply {
            attachAgentLoop(agentLoop)
        }
        voiceEngine = VoiceEngine(this)
        sherpaVoice = SherpaVoiceEngine(this)
        skydiveController = SkydiveSessionController(this, engine, sherpaVoice)
        modelManager = ModelManager(this)
        voiceProvisioner = VoiceModelProvisioner(this, sherpaVoice, modelManager)
        workflowExecutor = WorkflowExecutor(this, engine, database)
        mcpServer = LocalMcpServer(engine).apply {
            if (BuildConfig.DEBUG) {
                setDebugTokenFile(java.io.File(filesDir, "mcp_token"))
            }
        }
        pluginRegistry = PluginRegistry()
        virtualDisplayManager = VirtualDisplayManager(this)
    }
}
