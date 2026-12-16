package com.asterlike.zapret2ui.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.asterlike.zapret2ui.proxy.TgProxyCore
import com.asterlike.zapret2ui.proxy.MtProtoSession
import org.json.JSONObject

// Retain the previous store/key so an update preserves Telegram's configured secret.
private val Context.dataStore by preferencesDataStore(name = "settings")
private val key = stringPreferencesKey("app_settings_json")

class SettingsRepository(private val context: Context) {
    data class ProxySettings(val port: Int, val secret: String)

    suspend fun proxy(): ProxySettings {
        val preferences = context.dataStore.edit { prefs ->
            val settings = JSONObject(prefs[key] ?: "{}")
            if (settings.optString("tgProxySecret").isEmpty()) {
                settings.put("tgProxySecret", TgProxyCore.generateSecret())
                prefs[key] = settings.toString()
            }
        }
        val settings = JSONObject(preferences[key]!!)
        return ProxySettings(settings.optInt("tgProxyPort", 1443), settings.getString("tgProxySecret")).also {
            require(it.port in 1024..65535 && MtProtoSession.validSecret(it.secret)) { "Invalid local proxy configuration" }
        }
    }
}
