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
    const val DEFAULT_KARAOKE_VOICE_FORWARD = true
    const val AUTO_UPDATE_COUNTDOWN_SECONDS = 3

    const val GROUP_SYSTEM = "__system__"
    const val RULE_CHANNEL_DYNAMIC = "__channel_rule__"
    const val PACKAGE_NT_KARAOKE = "com.ntaudio.ntkaraoke"
    const val ACTION_KARAOKE_VOICE_QUERY = "com.ntaudio.ntkaraoke.ACTION_VOICE_QUERY"

    private const val PREF_NAME = "ntaudio_updater_prefs"
    private const val KEY_JSON_URL = "update_json_url"
    private const val KEY_VOICE_URL = "voice_json_url"
    private const val KEY_AUTO_UPDATE = "auto_update_on_launch"
    private const val KEY_VOICE_ENABLED = "voice_bridge_enabled"
    private const val KEY_KARAOKE_VOICE_FORWARD = "karaoke_voice_forward"
    private const val KEY_DISABLED_VOICE_GROUPS = "disabled_voice_groups"
    private const val KEY_DISABLED_VOICE_RULES = "disabled_voice_rules"

    @Volatile
    private var cachedDisabledGroups: Set<String>? = null

    @Volatile
    private var cachedDisabledRules: Set<String>? = null

    @Volatile
    private var cachedKaraokeForward: Boolean? = null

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

    fun getDisabledVoiceGroups(context: Context): Set<String> {
        cachedDisabledGroups?.let { return it }
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY_DISABLED_VOICE_GROUPS, emptySet())?.toSet() ?: emptySet()
        cachedDisabledGroups = set
        return set
    }

    fun isVoiceGroupEnabled(context: Context, groupKey: String): Boolean =
        groupKey !in getDisabledVoiceGroups(context)

    fun setVoiceGroupEnabled(context: Context, groupKey: String, enabled: Boolean) {
        val next = getDisabledVoiceGroups(context).toMutableSet()
        if (enabled) next.remove(groupKey) else next.add(groupKey)
        val immutable = next.toSet()
        cachedDisabledGroups = immutable
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_DISABLED_VOICE_GROUPS, immutable)
            .apply()
    }

    fun getDisabledVoiceRules(context: Context): Set<String> {
        cachedDisabledRules?.let { return it }
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY_DISABLED_VOICE_RULES, emptySet())?.toSet() ?: emptySet()
        cachedDisabledRules = set
        return set
    }

    fun isVoiceRuleEnabled(context: Context, ruleId: String): Boolean =
        ruleId !in getDisabledVoiceRules(context)

    fun setVoiceRuleEnabled(context: Context, ruleId: String, enabled: Boolean) {
        val next = getDisabledVoiceRules(context).toMutableSet()
        if (enabled) next.remove(ruleId) else next.add(ruleId)
        val immutable = next.toSet()
        cachedDisabledRules = immutable
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_DISABLED_VOICE_RULES, immutable)
            .apply()
    }

    fun isKaraokeVoiceForwardEnabled(context: Context): Boolean {
        cachedKaraokeForward?.let { return it }
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_KARAOKE_VOICE_FORWARD, DEFAULT_KARAOKE_VOICE_FORWARD)
        cachedKaraokeForward = enabled
        return enabled
    }

    fun setKaraokeVoiceForwardEnabled(context: Context, enabled: Boolean) {
        cachedKaraokeForward = enabled
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KARAOKE_VOICE_FORWARD, enabled)
            .apply()
    }

    fun resetAllVoiceToggles(context: Context) {
        cachedDisabledGroups = emptySet()
        cachedDisabledRules = emptySet()
        cachedKaraokeForward = true
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_DISABLED_VOICE_GROUPS)
            .remove(KEY_DISABLED_VOICE_RULES)
            .putBoolean(KEY_KARAOKE_VOICE_FORWARD, true)
            .apply()
    }
}
