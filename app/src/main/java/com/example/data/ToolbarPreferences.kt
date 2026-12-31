package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.toolbarDataStore by preferencesDataStore(name = "toolbar_prefs")

class ToolbarPreferences(private val context: Context) {

    private fun keyFor(tool: EditorTool) = booleanPreferencesKey("tool_enabled_${tool.name}")
    private val homeModeKey = stringPreferencesKey("home_layout_mode")
    private val homeSizeKey = stringPreferencesKey("home_card_size")
    private val homeShowDateKey = booleanPreferencesKey("home_show_date")
    private val homeShowPagesKey = booleanPreferencesKey("home_show_page_count")

    val enabledTools: Flow<Set<EditorTool>> = context.toolbarDataStore.data.map { prefs ->
        buildSet {
            EditorTool.entries.forEach { tool ->
                val isEnabled = prefs[keyFor(tool)] ?: true
                if (isEnabled) add(tool)
            }
            if (isEmpty()) add(EditorTool.ADD_PAGE)
        }
    }

    val homeLayoutConfig: Flow<HomeLayoutConfig> = context.toolbarDataStore.data.map { prefs ->
        val mode = prefs[homeModeKey]?.let { name ->
            HomeLayoutMode.entries.firstOrNull { it.name == name }
        } ?: HomeLayoutMode.BLOCKS
        val size = prefs[homeSizeKey]?.let { name ->
            HomeCardSize.entries.firstOrNull { it.name == name }
        } ?: HomeCardSize.MEDIUM
        HomeLayoutConfig(
            mode = mode,
            size = size,
            showDate = prefs[homeShowDateKey] ?: true,
            showPageCount = prefs[homeShowPagesKey] ?: true,
        )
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

    suspend fun updateHomeLayout(transform: (HomeLayoutConfig) -> HomeLayoutConfig) {
        context.toolbarDataStore.edit { prefs ->
            val current = HomeLayoutConfig(
                mode = prefs[homeModeKey]?.let { name ->
                    HomeLayoutMode.entries.firstOrNull { it.name == name }
                } ?: HomeLayoutMode.BLOCKS,
                size = prefs[homeSizeKey]?.let { name ->
                    HomeCardSize.entries.firstOrNull { it.name == name }
                } ?: HomeCardSize.MEDIUM,
                showDate = prefs[homeShowDateKey] ?: true,
                showPageCount = prefs[homeShowPagesKey] ?: true,
            )
            val updated = transform(current)
            prefs[homeModeKey] = updated.mode.name
            prefs[homeSizeKey] = updated.size.name
            prefs[homeShowDateKey] = updated.showDate
            prefs[homeShowPagesKey] = updated.showPageCount
        }
    }

    suspend fun resetHomeLayout() {
        context.toolbarDataStore.edit { prefs ->
            prefs[homeModeKey] = HomeLayoutMode.BLOCKS.name
            prefs[homeSizeKey] = HomeCardSize.MEDIUM.name
            prefs[homeShowDateKey] = true
            prefs[homeShowPagesKey] = true
        }
    }
}
