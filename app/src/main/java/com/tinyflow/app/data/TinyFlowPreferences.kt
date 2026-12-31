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

enum class DockEdge { LEFT, RIGHT }

data class TinyFlowPrefsState(
    val bubbleTransparency: Int = 20, // 0..75, default 20%
    val dockEdge: DockEdge = DockEdge.RIGHT,
    val activeSpeechModelId: String = "tinyasr-en-ru-uk",
    val activeRefinementModelId: String = "local-rules-formatter",
    val activeStyleId: String = "style-clean-notes",
    val autoPunctuation: Boolean = true,
    val smartFormatting: Boolean = true,
    val tinyAsrAutoDownload: Boolean = true,
    val tinyAsrVadEnabled: Boolean = true,
    val tinyAsrLidEnabled: Boolean = true,
    val tinyAsrParEnabled: Boolean = true,
    val tinyAsrThreads: Int = 4,
    val onlyShowOnTextCursor: Boolean = true,
)

class TinyFlowPreferences(private val context: Context) {

    private object Keys {
        val BUBBLE_TRANSPARENCY = intPreferencesKey("bubble_transparency")
        val DOCK_EDGE = stringPreferencesKey("dock_edge")
        val SPEECH_MODEL = stringPreferencesKey("speech_model")
        val REFINEMENT_MODEL = stringPreferencesKey("refinement_model")
        val ACTIVE_STYLE = stringPreferencesKey("active_style")
        val AUTO_PUNCTUATION = booleanPreferencesKey("auto_punctuation")
        val SMART_FORMATTING = booleanPreferencesKey("smart_formatting")
        val TINYASR_AUTO_DOWNLOAD = booleanPreferencesKey("tinyasr_auto_download")
        val TINYASR_VAD = booleanPreferencesKey("tinyasr_vad")
        val TINYASR_LID = booleanPreferencesKey("tinyasr_lid")
        val TINYASR_PAR = booleanPreferencesKey("tinyasr_par")
        val TINYASR_THREADS = intPreferencesKey("tinyasr_threads")
        val ONLY_SHOW_ON_TEXT_CURSOR = booleanPreferencesKey("only_show_on_text_cursor")
    }

    val prefsFlow: Flow<TinyFlowPrefsState> = context.dataStore.data.map { prefs ->
        TinyFlowPrefsState(
            bubbleTransparency = (prefs[Keys.BUBBLE_TRANSPARENCY] ?: 20).coerceIn(0, 75),
            dockEdge = if (prefs[Keys.DOCK_EDGE] == DockEdge.LEFT.name) DockEdge.LEFT else DockEdge.RIGHT,
            activeSpeechModelId = prefs[Keys.SPEECH_MODEL] ?: "tinyasr-en-ru-uk",
            activeRefinementModelId = prefs[Keys.REFINEMENT_MODEL] ?: "local-rules-formatter",
            activeStyleId = prefs[Keys.ACTIVE_STYLE] ?: "style-clean-notes",
            autoPunctuation = prefs[Keys.AUTO_PUNCTUATION] ?: true,
            smartFormatting = prefs[Keys.SMART_FORMATTING] ?: true,
            tinyAsrAutoDownload = true, // always download newly detected spoken language packs when online
            tinyAsrVadEnabled = prefs[Keys.TINYASR_VAD] ?: true,
            tinyAsrLidEnabled = true, // tinylid auto-detect always enabled
            tinyAsrParEnabled = prefs[Keys.TINYASR_PAR] ?: true,
            tinyAsrThreads = prefs[Keys.TINYASR_THREADS] ?: 4,
            onlyShowOnTextCursor = prefs[Keys.ONLY_SHOW_ON_TEXT_CURSOR] ?: true,
        )
    }

    suspend fun setBubbleTransparency(percent: Int) {
        context.dataStore.edit { it[Keys.BUBBLE_TRANSPARENCY] = percent.coerceIn(0, 75) }
    }

    suspend fun setDockEdge(edge: DockEdge) {
        context.dataStore.edit { it[Keys.DOCK_EDGE] = edge.name }
    }

    suspend fun setSpeechModel(modelId: String) {
        context.dataStore.edit { it[Keys.SPEECH_MODEL] = modelId }
    }

    suspend fun setRefinementModel(modelId: String) {
        context.dataStore.edit { it[Keys.REFINEMENT_MODEL] = modelId }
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

    suspend fun setTinyAsrAutoDownload(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TINYASR_AUTO_DOWNLOAD] = enabled }
    }

    suspend fun setTinyAsrVadEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TINYASR_VAD] = enabled }
    }

    suspend fun setTinyAsrLidEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TINYASR_LID] = enabled }
    }

    suspend fun setTinyAsrParEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TINYASR_PAR] = enabled }
    }

    suspend fun setTinyAsrThreads(threads: Int) {
        context.dataStore.edit { it[Keys.TINYASR_THREADS] = threads }
    }

    suspend fun setOnlyShowOnTextCursor(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ONLY_SHOW_ON_TEXT_CURSOR] = enabled }
    }
}
