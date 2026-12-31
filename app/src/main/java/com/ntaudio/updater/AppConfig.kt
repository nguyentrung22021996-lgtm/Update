package com.ntaudio.updater

import android.content.Context

/**
 * Cấu hình trung tâm của NTaudio Update.
 * CHỈ CẦN ĐỔI DEFAULT_UPDATE_JSON_URL sang link raw update.json trên GitHub của bạn rồi Build APK!
 */
object AppConfig {

    const val DEFAULT_UPDATE_JSON_URL =
        "https://raw.githubusercontent.com/nguyentrung22021996-lgtm/Update/main/update.json"

    // Mặc định bật tự động kéo & cài đặt app thiếu/cũ sau 3 giây khi khách mở app Update
    const val DEFAULT_AUTO_UPDATE_ON_LAUNCH = true

    // Số giây đếm ngược trước khi tự chạy cập nhật (để khách/kỹ thuật viên kịp bấm Hủy nếu muốn vào gỡ app)
    const val AUTO_UPDATE_COUNTDOWN_SECONDS = 3

    private const val PREF_NAME = "ntaudio_updater_prefs"
    private const val KEY_JSON_URL = "update_json_url"
    private const val KEY_AUTO_UPDATE = "auto_update_on_launch"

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
}
