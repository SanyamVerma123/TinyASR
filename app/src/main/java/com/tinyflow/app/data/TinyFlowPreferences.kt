package com.tinyflow.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "tinyflow_prefs")

enum class BarDockPosition { BOTTOM, LEFT, RIGHT }

data class TinyFlowPrefsState(
    val activeLanguageCode: String = "en", // explicit default prevents en->ru/uk mis-detection
    val lastConfidentLanguage: String = "en",
    val activeStyleId: String = "style-clean",
    val autoPunctuation: Boolean = true,
    val smartFormatting: Boolean = true,
    val tinyParEnabled: Boolean = true,
    val tinyAsrThreads: Int = 4,
    val hapticsEnabled: Boolean = true,
    val barOpacity: Int = 94, // 45..100
    val barDock: BarDockPosition = BarDockPosition.BOTTOM,
    val fullContextPass: Boolean = true, // runs tinyasr_file beam=4 second pass on finish
)

class TinyFlowPreferences(private val context: Context) {

    private object Keys {
        val ACTIVE_LANG = stringPreferencesKey("active_language")
        val LAST_CONFIDENT_LANG = stringPreferencesKey("last_confident_language")
        val ACTIVE_STYLE = stringPreferencesKey("active_style")
        val AUTO_PUNCTUATION = booleanPreferencesKey("auto_punctuation")
        val SMART_FORMATTING = booleanPreferencesKey("smart_formatting")
        val TINYPAR_ENABLED = booleanPreferencesKey("tinypar_enabled")
        val TINYASR_THREADS = intPreferencesKey("tinyasr_threads")
        val HAPTICS = booleanPreferencesKey("haptics_enabled")
        val BAR_OPACITY = intPreferencesKey("bar_opacity")
        val BAR_DOCK = stringPreferencesKey("bar_dock")
        val FULL_CONTEXT = booleanPreferencesKey("full_context_pass")
    }

    val prefsFlow: Flow<TinyFlowPrefsState> = context.dataStore.data.map { prefs ->
        val dockStr = prefs[Keys.BAR_DOCK]
        val dock = runCatching {
            if (dockStr != null) BarDockPosition.valueOf(dockStr) else BarDockPosition.BOTTOM
        }.getOrDefault(BarDockPosition.BOTTOM)

        TinyFlowPrefsState(
            activeLanguageCode = prefs[Keys.ACTIVE_LANG] ?: "en",
            lastConfidentLanguage = prefs[Keys.LAST_CONFIDENT_LANG] ?: "en",
            activeStyleId = prefs[Keys.ACTIVE_STYLE] ?: "style-clean",
            autoPunctuation = prefs[Keys.AUTO_PUNCTUATION] ?: true,
            smartFormatting = prefs[Keys.SMART_FORMATTING] ?: true,
            tinyParEnabled = prefs[Keys.TINYPAR_ENABLED] ?: true,
            tinyAsrThreads = (prefs[Keys.TINYASR_THREADS] ?: 4).coerceIn(1, 8),
            hapticsEnabled = prefs[Keys.HAPTICS] ?: true,
            barOpacity = (prefs[Keys.BAR_OPACITY] ?: 94).coerceIn(45, 100),
            barDock = dock,
            fullContextPass = prefs[Keys.FULL_CONTEXT] ?: true,
        )
    }

    suspend fun setActiveLanguage(code: String) {
        context.dataStore.edit { it[Keys.ACTIVE_LANG] = code }
    }

    suspend fun setLastConfidentLanguage(code: String) {
        context.dataStore.edit { it[Keys.LAST_CONFIDENT_LANG] = code }
    }

    suspend fun setActiveStyle(styleId: String) {
        context.dataStore.edit { it[Keys.ACTIVE_STYLE] = styleId }
    }

    suspend fun setAutoPunctuation(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_PUNCTUATION] = enabled }
    }

    suspend fun setSmartFormatting(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SMART_FORMATTING] = enabled }
    }

    suspend fun setTinyParEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TINYPAR_ENABLED] = enabled }
    }

    suspend fun setTinyAsrThreads(threads: Int) {
        context.dataStore.edit { it[Keys.TINYASR_THREADS] = threads.coerceIn(1, 8) }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.HAPTICS] = enabled }
    }

    suspend fun setBarOpacity(value: Int) {
        context.dataStore.edit { it[Keys.BAR_OPACITY] = value.coerceIn(45, 100) }
    }

    suspend fun setBarDock(dock: BarDockPosition) {
        context.dataStore.edit { it[Keys.BAR_DOCK] = dock.name }
    }

    suspend fun setFullContextPass(enabled: Boolean) {
        context.dataStore.edit { it[Keys.FULL_CONTEXT] = enabled }
    }
}
