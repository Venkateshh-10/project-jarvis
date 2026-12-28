package com.jarvis.agent

import android.app.Application
import com.jarvis.agent.data.JarvisDatabase
import com.jarvis.agent.execution.UniversalExecutionEngine
import com.jarvis.agent.mcp.LocalMcpServer
import com.jarvis.agent.voice.VoiceEngine
import com.jarvis.agent.workflow.WorkflowExecutor

class JarvisApp : Application() {
    lateinit var database: JarvisDatabase
        private set
    lateinit var engine: UniversalExecutionEngine
        private set
    lateinit var voiceEngine: VoiceEngine
        private set
    lateinit var workflowExecutor: WorkflowExecutor
        private set
    lateinit var mcpServer: LocalMcpServer
        private set

    override fun onCreate() {
        super.onCreate()
        database = JarvisDatabase(this)
        engine = UniversalExecutionEngine(this, database)
        voiceEngine = VoiceEngine(this)
        workflowExecutor = WorkflowExecutor(this, engine, database)
        mcpServer = LocalMcpServer(engine)
    }
}
