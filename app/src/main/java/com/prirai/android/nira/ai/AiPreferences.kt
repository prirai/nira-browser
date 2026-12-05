package com.prirai.android.nira.ai

import android.content.Context
import androidx.core.content.edit

/** Settings for the AI assistant. Stored privately; the key never leaves the device except to the configured endpoint. */
class AiPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("nira_ai", Context.MODE_PRIVATE)

    var providerId: String
        get() = prefs.getString("provider", AiProviders.all.first().id) ?: AiProviders.all.first().id
        set(v) = prefs.edit { putString("provider", v) }

    var endpoint: String
        get() = prefs.getString("endpoint", "") ?: ""
        set(v) = prefs.edit { putString("endpoint", v.trim()) }

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) = prefs.edit { putString("api_key", v.trim()) }

    var model: String
        get() = prefs.getString("model", "") ?: ""
        set(v) = prefs.edit { putString("model", v.trim()) }

    val hasEndpoint: Boolean get() = endpoint.isNotBlank() && model.isNotBlank()
}
