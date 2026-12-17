package com.prirai.android.nira.backup

import android.content.Context
import androidx.core.content.edit
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.components.UserJsManager
import com.prirai.android.nira.components.UserJsParser
import org.json.JSONArray
import org.json.JSONObject

/**
 * App settings as JSON: every preference with its type, plus the uploaded per-profile `user.js`
 * overlays (the "keep suggested prefs" switch is an ordinary preference and travels with them).
 */
object SettingsBackup {
    const val PREFERENCES = "scw_preferences"

    private const val VERSION = 2
    private const val KEY_TYPES = "_types"
    private const val KEY_USERJS = "_userjs"

    fun export(context: Context): String {
        val root = JSONObject()
        root.put("_version", VERSION)
        root.put("_timestamp", System.currentTimeMillis())

        val types = JSONObject()
        for ((key, value) in context.getSharedPreferences(PREFERENCES, 0).all) {
            if (key.startsWith("_")) continue
            when (value) {
                is Boolean, is Int, is String -> root.put(key, value)
                is Long -> { root.put(key, value); types.put(key, "long") }
                is Float -> { root.put(key, value.toDouble()); types.put(key, "float") }
                is Set<*> -> { root.put(key, JSONArray(value.map { it.toString() })); types.put(key, "set") }
            }
        }
        root.put(KEY_TYPES, types)

        val userJs = JSONObject()
        UserJsManager.allOverlays(context).forEach { (profileId, text) -> userJs.put(profileId, text) }
        root.put(KEY_USERJS, userJs)
        return root.toString(2)
    }

    /** Applies [content] over the current settings. Returns how many preferences were written. */
    fun import(context: Context, content: String): Int {
        val root = JSONObject(content)
        val types = root.optJSONObject(KEY_TYPES)
        var written = 0
        context.getSharedPreferences(PREFERENCES, 0).edit {
            for (key in root.keys()) {
                if (key.startsWith("_")) continue
                when (val value = root.get(key)) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> if (types?.optString(key) == "long") putLong(key, value.toLong())
                        else if (types?.optString(key) == "float") putFloat(key, value.toFloat())
                        else putInt(key, value)
                    is Long -> putLong(key, value)
                    is Double -> putFloat(key, value.toFloat())
                    is String -> putString(key, value)
                    is JSONArray -> putStringSet(key, (0 until value.length()).map { value.getString(it) }.toSet())
                    else -> continue
                }
                written++
            }
        }

        val known = ProfileManager.getInstance(context).getAllProfiles().map { it.id }.toSet()
        root.optJSONObject(KEY_USERJS)?.let { userJs ->
            for (profileId in userJs.keys()) {
                if (profileId !in known) continue
                val overlay = UserJsParser.parse(userJs.getString(profileId)).prefs
                UserJsManager.saveOverlay(context, listOf(profileId), overlay)
            }
        }
        return written
    }
}
