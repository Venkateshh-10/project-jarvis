package com.jarvis.agent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.jarvis.agent.ui.devtools.DevCommandCentreScreen
import com.jarvis.agent.ui.screens.AssistantScreen
import com.jarvis.agent.ui.screens.CapabilitiesWorkflowsScreen
import com.jarvis.agent.ui.screens.MemoryModelsScreen
import com.jarvis.agent.ui.theme.JarvisColors
import com.jarvis.agent.ui.theme.JarvisTheme

private enum class JarvisTab(val label: String, val icon: ImageVector) {
    ASSISTANT("Jarvis", Icons.Default.Mic),
    CAPABILITIES("Tools", Icons.Default.Build),
    MEMORY("Memory", Icons.Default.Memory),
    DEV_CC("DevCC", Icons.Default.Terminal)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as JarvisApp
        setContent {
            JarvisTheme {
                var selectedTab by remember { mutableStateOf(JarvisTab.ASSISTANT) }
                Scaffold(
                    containerColor = JarvisColors.Void,
                    bottomBar = {
                        NavigationBar(containerColor = JarvisColors.Surface) {
                            JarvisTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = selectedTab == tab,
                                    onClick = { selectedTab = tab },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = JarvisColors.Cyan,
                                        selectedTextColor = JarvisColors.Cyan,
                                        unselectedIconColor = JarvisColors.TextSecondary,
                                        unselectedTextColor = JarvisColors.TextSecondary,
                                        indicatorColor = JarvisColors.SurfaceElevated
                                    )
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        when (selectedTab) {
                            JarvisTab.ASSISTANT -> AssistantScreen(app.engine, app.voiceEngine, app.sherpaVoice)
                            JarvisTab.CAPABILITIES -> CapabilitiesWorkflowsScreen(app.engine, app.workflowExecutor, app.database, app.sherpaVoice, app.virtualDisplayManager, app.pluginRegistry)
                            JarvisTab.MEMORY -> MemoryModelsScreen(app.database, app.engine, app.modelManager)
                            JarvisTab.DEV_CC -> DevCommandCentreScreen(app.engine, app.mcpServer, app.mcpClient, app.database)
                        }
                    }
                }
            }
        }
    }
}
