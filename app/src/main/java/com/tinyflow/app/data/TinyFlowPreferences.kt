package com.tinyflow.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "tinyflow_prefs")

enum class DockSide { LEFT, RIGHT }

data class TinyFlowPrefsState(
    val activeLanguageCode: String = "en",
    val lastConfidentLanguage: String = "en",
    val activeStyleId: String = "style-clean",
    val autoPunctuation: Boolean = true,
    val smartFormatting: Boolean = true,
    val tinyParEnabled: Boolean = true,
    val tinyAsrThreads: Int = 4,
    val hapticsEnabled: Boolean = true,
    val barOpacity: Int = 95,
    val dockSide: DockSide = DockSide.RIGHT,
    val barYFraction: Float = 0.58f,
    val onlyShowOnCursor: Boolean = true,
    val fullContextPass: Boolean = false, // real-time session already decodes continuously; false = instant finish
    val liveAnimatedInsert: Boolean = false, // stream words live to cursor with grain flight as you speak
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
        val DOCK_SIDE = stringPreferencesKey("dock_side")
        val BAR_Y_FRACTION = floatPreferencesKey("bar_y_fraction")
        val ONLY_SHOW_ON_CURSOR = booleanPreferencesKey("only_show_on_cursor")
        val FULL_CONTEXT = booleanPreferencesKey("full_context_pass")
        val LIVE_ANIMATED_INSERT = booleanPreferencesKey("live_animated_insert")
    }

    val prefsFlow: Flow<TinyFlowPrefsState> = context.dataStore.data.map { prefs ->
        val side = if (prefs[Keys.DOCK_SIDE] == DockSide.LEFT.name) DockSide.LEFT else DockSide.RIGHT
        TinyFlowPrefsState(
            activeLanguageCode = prefs[Keys.ACTIVE_LANG] ?: "en",
            lastConfidentLanguage = prefs[Keys.LAST_CONFIDENT_LANG] ?: "en",
            activeStyleId = prefs[Keys.ACTIVE_STYLE] ?: "style-clean",
            autoPunctuation = prefs[Keys.AUTO_PUNCTUATION] ?: true,
            smartFormatting = prefs[Keys.SMART_FORMATTING] ?: true,
            tinyParEnabled = prefs[Keys.TINYPAR_ENABLED] ?: true,
            tinyAsrThreads = (prefs[Keys.TINYASR_THREADS] ?: 4).coerceIn(1, 8),
            hapticsEnabled = prefs[Keys.HAPTICS] ?: true,
            barOpacity = (prefs[Keys.BAR_OPACITY] ?: 95).coerceIn(45, 100),
            dockSide = side,
            barYFraction = (prefs[Keys.BAR_Y_FRACTION] ?: 0.58f).coerceIn(0.08f, 0.88f),
            onlyShowOnCursor = prefs[Keys.ONLY_SHOW_ON_CURSOR] ?: true,
            fullContextPass = prefs[Keys.FULL_CONTEXT] ?: false,
            liveAnimatedInsert = prefs[Keys.LIVE_ANIMATED_INSERT] ?: false,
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

    suspend fun setDockPosition(side: DockSide, yFraction: Float) {
        context.dataStore.edit {
            it[Keys.DOCK_SIDE] = side.name
            it[Keys.BAR_Y_FRACTION] = yFraction.coerceIn(0.08f, 0.88f)
        }
    }

    suspend fun setOnlyShowOnCursor(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ONLY_SHOW_ON_CURSOR] = enabled }
    }

    suspend fun setFullContextPass(enabled: Boolean) {
        context.dataStore.edit { it[Keys.FULL_CONTEXT] = enabled }
    }

    suspend fun setLiveAnimatedInsert(enabled: Boolean) {
        context.dataStore.edit { it[Keys.LIVE_ANIMATED_INSERT] = enabled }
    }
}
