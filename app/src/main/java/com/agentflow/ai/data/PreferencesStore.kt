package com.agentflow.ai.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.agentFlowDataStore by preferencesDataStore(name = "agentflow_preferences")
class PreferencesStore(private val context: Context) {
    private val languageKey = stringPreferencesKey("language")
    val language = context.agentFlowDataStore.data.map { it[languageKey] ?: "system" }
    suspend fun setLanguage(value: String) { context.agentFlowDataStore.edit { it[languageKey] = value } }
}
