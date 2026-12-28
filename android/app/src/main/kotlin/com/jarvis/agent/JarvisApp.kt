package com.jarvis.agent

import android.app.Application
import com.jarvis.agent.data.JarvisDatabase
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.execution.VirtualDisplayManager
import com.jarvis.agent.intelligence.ModelManager
import com.jarvis.agent.mcp.LocalMcpServer
import com.jarvis.agent.plugins.PluginRegistry
import com.jarvis.agent.voice.SherpaVoiceEngine
import com.jarvis.agent.voice.VoiceEngine
import com.jarvis.agent.workflow.WorkflowExecutor

class JarvisApp : Application() {
    lateinit var database: JarvisDatabase
        private set
    lateinit var engine: UniversalExecutionEngine
        private set
    lateinit var voiceEngine: VoiceEngine
        private set
    lateinit var sherpaVoice: SherpaVoiceEngine
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var workflowExecutor: WorkflowExecutor
        private set
    lateinit var mcpServer: LocalMcpServer
        private set
    lateinit var pluginRegistry: PluginRegistry
        private set
    lateinit var virtualDisplayManager: VirtualDisplayManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = JarvisDatabase(this)
        engine = UniversalExecutionEngine(this, database)
        voiceEngine = VoiceEngine(this)
        sherpaVoice = SherpaVoiceEngine(this)
        modelManager = ModelManager(this)
        workflowExecutor = WorkflowExecutor(this, engine, database)
        mcpServer = LocalMcpServer(engine)
        pluginRegistry = PluginRegistry()
        virtualDisplayManager = VirtualDisplayManager(this)
    }
}
