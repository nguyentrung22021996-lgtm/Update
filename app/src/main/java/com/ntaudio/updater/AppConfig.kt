package com.ntaudio.updater

import android.content.Context

/**
 * Cấu hình trung tâm của NTaudio Update & Katniss Voice Bridge.
 */
object AppConfig {

    const val DEFAULT_UPDATE_JSON_URL =
        "https://raw.githubusercontent.com/nguyentrung22021996-lgtm/Update/main/update.json"

    const val DEFAULT_VOICE_JSON_URL =
        "https://raw.githubusercontent.com/nguyentrung22021996-lgtm/Update/main/voice.json"

    const val DEFAULT_AUTO_UPDATE_ON_LAUNCH = true
    const val DEFAULT_VOICE_BRIDGE_ENABLED = true
    const val AUTO_UPDATE_COUNTDOWN_SECONDS = 3

    private const val PREF_NAME = "ntaudio_updater_prefs"
    private const val KEY_JSON_URL = "update_json_url"
    private const val KEY_VOICE_URL = "voice_json_url"
    private const val KEY_AUTO_UPDATE = "auto_update_on_launch"
    private const val KEY_VOICE_ENABLED = "voice_bridge_enabled"

    fun getUpdateJsonUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_JSON_URL, DEFAULT_UPDATE_JSON_URL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_UPDATE_JSON_URL
    }

    fun setUpdateJsonUrl(context: Context, url: String) {
        val clean = url.trim().ifEmpty { DEFAULT_UPDATE_JSON_URL }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JSON_URL, clean)
            .apply()
    }

    fun getVoiceJsonUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_VOICE_URL, DEFAULT_VOICE_JSON_URL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_VOICE_JSON_URL
    }

    fun setVoiceJsonUrl(context: Context, url: String) {
        val clean = url.trim().ifEmpty { DEFAULT_VOICE_JSON_URL }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VOICE_URL, clean)
            .apply()
    }

    fun isAutoUpdateEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_AUTO_UPDATE, DEFAULT_AUTO_UPDATE_ON_LAUNCH)
    }

    fun setAutoUpdateEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_UPDATE, enabled)
            .apply()
    }

    fun isVoiceBridgeEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_VOICE_ENABLED, DEFAULT_VOICE_BRIDGE_ENABLED)
    }

    fun setVoiceBridgeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_VOICE_ENABLED, enabled)
            .apply()
    }
}
