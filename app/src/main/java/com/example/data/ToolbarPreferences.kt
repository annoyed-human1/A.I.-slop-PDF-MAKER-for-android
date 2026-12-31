package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.toolbarDataStore by preferencesDataStore(name = "toolbar_prefs")

class ToolbarPreferences(private val context: Context) {

    private fun keyFor(tool: EditorTool) = booleanPreferencesKey("tool_enabled_${tool.name}")

    val enabledTools: Flow<Set<EditorTool>> = context.toolbarDataStore.data.map { prefs ->
        buildSet {
            EditorTool.entries.forEach { tool ->
                val isEnabled = prefs[keyFor(tool)] ?: true
                if (isEnabled) add(tool)
            }
            if (isEmpty()) add(EditorTool.ADD_PAGE)
        }
    }

    suspend fun setToolEnabled(tool: EditorTool, enabled: Boolean) {
        context.toolbarDataStore.edit { prefs ->
            val currentEnabled = EditorTool.entries.filter { prefs[keyFor(it)] ?: true }
            if (!enabled && currentEnabled.size <= 1 && currentEnabled.contains(tool)) {
                return@edit
            }
            prefs[keyFor(tool)] = enabled
        }
    }

    suspend fun resetAllToEnabled() {
        context.toolbarDataStore.edit { prefs ->
            EditorTool.entries.forEach { tool ->
                prefs[keyFor(tool)] = true
            }
        }
    }
}
