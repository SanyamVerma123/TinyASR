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

data class TinyFlowPrefsState(
    val activeLanguageCode: String = "auto",
    val lastConfidentLanguage: String = "en",
    val activeStyleId: String = "style-clean",
    val autoPunctuation: Boolean = true,
    val smartFormatting: Boolean = true,
    val tinyParEnabled: Boolean = true,
    val tinyAsrThreads: Int = 4,
    val hapticsEnabled: Boolean = true,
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
    }

    val prefsFlow: Flow<TinyFlowPrefsState> = context.dataStore.data.map { prefs ->
        TinyFlowPrefsState(
            activeLanguageCode = prefs[Keys.ACTIVE_LANG] ?: "auto",
            lastConfidentLanguage = prefs[Keys.LAST_CONFIDENT_LANG] ?: "en",
            activeStyleId = prefs[Keys.ACTIVE_STYLE] ?: "style-clean",
            autoPunctuation = prefs[Keys.AUTO_PUNCTUATION] ?: true,
            smartFormatting = prefs[Keys.SMART_FORMATTING] ?: true,
            tinyParEnabled = prefs[Keys.TINYPAR_ENABLED] ?: true,
            tinyAsrThreads = (prefs[Keys.TINYASR_THREADS] ?: 4).coerceIn(1, 8),
            hapticsEnabled = prefs[Keys.HAPTICS] ?: true,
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
}
