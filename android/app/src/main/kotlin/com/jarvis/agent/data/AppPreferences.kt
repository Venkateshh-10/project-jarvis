package com.jarvis.agent.data

import android.content.Context

/** Minimal persisted UX state (first-time setup completion & owner preferences). */
class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_live_prefs", Context.MODE_PRIVATE)

    var setupCompleted: Boolean
        get() = prefs.getBoolean(KEY_SETUP_COMPLETED, false)
        set(value) = prefs.edit().putBoolean(KEY_SETUP_COMPLETED, value).apply()

    var autoStartOrb: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START_ORB, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START_ORB, value).apply()

    var selectedLlmId: String
        get() = prefs.getString(KEY_SELECTED_LLM, "qwen2.5-0.5b-q4") ?: "qwen2.5-0.5b-q4"
        set(value) = prefs.edit().putString(KEY_SELECTED_LLM, value).apply()

    companion object {
        private const val KEY_SETUP_COMPLETED = "setup_completed"
        private const val KEY_AUTO_START_ORB = "auto_start_orb"
        private const val KEY_SELECTED_LLM = "selected_llm_id"
    }
}
