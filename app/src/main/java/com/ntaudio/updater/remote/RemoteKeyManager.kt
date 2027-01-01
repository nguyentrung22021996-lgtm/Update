package com.ntaudio.updater.remote

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings
import android.view.KeyEvent
import com.ntaudio.updater.core.AppInventoryHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RemoteKeyMapping(
    val token: String,
    val target: String,
    val component: String = ""
)

data class DaemonStatus(
    val binaryInstalled: Boolean,
    val isAlive: Boolean,
    val version: String,
    val pid: Int,
    val activeRuleCount: Int
)

data class LaunchableAppOption(
    val label: String,
    val target: String,
    val component: String,
    val isSystem: Boolean
)

/**
 * Quản lý cấu hình tắt tiếng Katniss + bảng gán phím Remote tùy chỉnh,
 * đồng bộ trực tiếp với daemon native /system/bin/ntaudio_keyd qua file cấu hình chung.
 */
object RemoteKeyManager {

    const val ACTION_KEY_LEARNED = "com.ntaudio.updater.ACTION_KEY_LEARNED"
    const val ACTION_SETTINGS_TARGET = "ACTION:android.settings.SETTINGS"
    private const val SETTINGS_COMPONENT = "com.android.tv.settings/com.android.tv.settings.MainSettings"

    private const val DAEMON_BIN_PATH = "/system/bin/ntaudio_keyd"
    private const val CONF_FILE_NAME = "remote_keys.conf"
    private const val LEARN_FILE_NAME = "learn_until.txt"
    private const val ALIVE_FILE_NAME = "keyd_alive.txt"

    private const val PREF_NAME = "ntaudio_remote_keys_prefs"
    private const val KEY_ENABLED = "keys_enabled"
    private const val KEY_KATNISS_MUTE = "katniss_mute"
    private const val KEY_MAPPINGS_JSON = "mappings_json"

    private val LINUX_KEY_NAMES = mapOf(
        1 to "KEY_ESC",
        2 to "KEY_1", 3 to "KEY_2", 4 to "KEY_3", 5 to "KEY_4", 6 to "KEY_5",
        7 to "KEY_6", 8 to "KEY_7", 9 to "KEY_8", 10 to "KEY_9", 11 to "KEY_0",
        59 to "KEY_F1", 60 to "KEY_F2", 61 to "KEY_F3", 62 to "KEY_F4",
        63 to "KEY_F5", 64 to "KEY_F6", 65 to "KEY_F7", 66 to "KEY_F8",
        67 to "KEY_F9", 68 to "KEY_F10", 87 to "KEY_F11", 88 to "KEY_F12",
        119 to "KEY_PAUSE", 128 to "KEY_STOP", 139 to "KEY_MENU", 141 to "KEY_SETUP",
        156 to "KEY_BOOKMARKS", 163 to "KEY_NEXTSONG", 164 to "KEY_PLAYPAUSE",
        165 to "KEY_PREVIOUSSONG", 167 to "KEY_RECORD", 168 to "KEY_REWIND",
        172 to "KEY_HOMEPAGE", 183 to "KEY_F13", 184 to "KEY_F14", 185 to "KEY_F15",
        186 to "KEY_F16", 187 to "KEY_F17", 188 to "KEY_F18", 189 to "KEY_F19",
        190 to "KEY_F20", 191 to "KEY_F21", 192 to "KEY_F22", 193 to "KEY_F23", 194 to "KEY_F24",
        207 to "KEY_PLAY", 208 to "KEY_FASTFORWARD", 217 to "KEY_SEARCH", 226 to "KEY_MEDIA",
        358 to "KEY_INFO", 362 to "KEY_PROGRAM", 364 to "KEY_FAVORITES", 365 to "KEY_EPG",
        366 to "KEY_PVR", 370 to "KEY_SUBTITLE", 377 to "KEY_TV", 378 to "KEY_TV2",
        384 to "KEY_TAPE", 385 to "KEY_RADIO", 388 to "KEY_TEXT", 392 to "KEY_AUDIO",
        393 to "KEY_VIDEO", 395 to "KEY_LIST",
        398 to "KEY_RED", 399 to "KEY_GREEN", 400 to "KEY_YELLOW", 401 to "KEY_BLUE",
        405 to "KEY_LAST", 439 to "KEY_MEDIA_REPEAT", 580 to "KEY_APPSELECT", 627 to "KEY_VOD"
    )

    fun defaultMappings(): List<RemoteKeyMapping> = listOf(
        RemoteKeyMapping("KEY_BLUE", "com.google.android.youtube.tv", "com.google.android.youtube.tv/dev.cobalt.app.MainActivity"),
        RemoteKeyMapping("KEY_F16", "com.google.android.youtube.tv", "com.google.android.youtube.tv/dev.cobalt.app.MainActivity"),
        RemoteKeyMapping("KEY_TV2", "com.google.android.youtube.tv", "com.google.android.youtube.tv/dev.cobalt.app.MainActivity"),
        RemoteKeyMapping("SCAN_000c0097", "com.google.android.youtube.tv", "com.google.android.youtube.tv/dev.cobalt.app.MainActivity"),
        RemoteKeyMapping("KEY_RED", "com.cxinventor.file.explorer", "com.cxinventor.file.explorer/com.alphainventor.filemanager.activity.MainActivity"),
        RemoteKeyMapping("KEY_GREEN", "org.xbmc.kodi", "org.xbmc.kodi/org.xbmc.kodi.Splash"),
        RemoteKeyMapping("KEY_F8", "org.xbmc.kodi", "org.xbmc.kodi/org.xbmc.kodi.Splash"),
        RemoteKeyMapping("KEY_F17", "org.xbmc.kodi", "org.xbmc.kodi/org.xbmc.kodi.Splash"),
        RemoteKeyMapping("KEY_F11", "com.netflix.ninja", "com.netflix.ninja/com.netflix.ninja.MainActivity"),
        RemoteKeyMapping("KEY_PROGRAM", "com.netflix.ninja", "com.netflix.ninja/com.netflix.ninja.MainActivity"),
        RemoteKeyMapping("KEY_F19", ACTION_SETTINGS_TARGET, SETTINGS_COMPONENT),
        RemoteKeyMapping("KEY_TAPE", ACTION_SETTINGS_TARGET, SETTINGS_COMPONENT)
    )

    fun isRemoteKeysEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setRemoteKeysEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        syncConfigToDaemon(context)
    }

    fun isKatnissMuteEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_KATNISS_MUTE, true)

    fun setKatnissMuteEnabled(context: Context, mute: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_KATNISS_MUTE, mute)
            .apply()
        syncConfigToDaemon(context)
    }

    fun getMappings(context: Context): List<RemoteKeyMapping> {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_MAPPINGS_JSON, null) ?: return defaultMappings()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<RemoteKeyMapping>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val token = obj.optString("token", "").trim()
                val target = obj.optString("target", "").trim()
                val comp = obj.optString("component", "").trim()
                if (token.isNotEmpty() && target.isNotEmpty()) {
                    list.add(RemoteKeyMapping(token, target, comp))
                }
            }
            list
        } catch (_: Exception) {
            defaultMappings()
        }
    }

    fun saveMappings(context: Context, mappings: List<RemoteKeyMapping>) {
        val arr = JSONArray()
        for (m in mappings) {
            val obj = JSONObject()
            obj.put("token", m.token.trim())
            obj.put("target", m.target.trim())
            obj.put("component", m.component.trim())
            arr.put(obj)
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MAPPINGS_JSON, arr.toString())
            .apply()
        syncConfigToDaemon(context)
    }

    fun upsertMapping(context: Context, token: String, target: String, component: String) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty() || target.isBlank()) return
        val current = getMappings(context).toMutableList()
        val idx = current.indexOfFirst { it.token.equals(cleanToken, ignoreCase = true) }
        val entry = RemoteKeyMapping(cleanToken, target.trim(), component.trim())
        if (idx >= 0) {
            current[idx] = entry
        } else {
            current.add(0, entry)
        }
        saveMappings(context, current)
    }

    fun removeMapping(context: Context, token: String) {
        val next = getMappings(context).filterNot { it.token.equals(token, ignoreCase = true) }
        saveMappings(context, next)
    }

    fun resetToDefaults(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, true)
            .putBoolean(KEY_KATNISS_MUTE, true)
            .remove(KEY_MAPPINGS_JSON)
            .apply()
        syncConfigToDaemon(context)
    }

    /**
     * Ghi file /storage/emulated/0/Android/data/com.ntaudio.updater/files/remote_keys.conf
     * (UTF-8 LF) để daemon native ntaudio_keyd tự nạp lại ngay lập tức (trong <= 1 giây).
     */
    fun syncConfigToDaemon(context: Context): Boolean {
        val dir = context.getExternalFilesDir(null) ?: return false
        if (!dir.exists()) dir.mkdirs()

        val enabled = isRemoteKeysEnabled(context)
        val mute = isKatnissMuteEnabled(context)
        val mappings = getMappings(context)

        val content = buildString {
            append("# NTaudio Remote Key Config v1\n")
            append("ENABLED=").append(if (enabled) "1" else "0").append('\n')
            append("KATNISS_MUTE=").append(if (mute) "1" else "0").append('\n')
            for (m in mappings) {
                val safeTok = m.token.replace("|", "").replace("\n", "").replace("\r", "").trim()
                val safeTgt = m.target.replace("|", "").replace("\n", "").replace("\r", "").trim()
                val safeCmp = m.component.replace("|", "").replace("\n", "").replace("\r", "").trim()
                if (safeTok.isNotEmpty() && safeTgt.isNotEmpty()) {
                    append("KEY|").append(safeTok).append('|').append(safeTgt)
                    if (safeCmp.isNotEmpty()) {
                        append('|').append(safeCmp)
                    }
                    append('\n')
                }
            }
        }

        return try {
            val dst = File(dir, CONF_FILE_NAME)
            val tmp = File(dir, "$CONF_FILE_NAME.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(dst)) {
                dst.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun startLearnWindow(context: Context, durationSeconds: Int = 15): Boolean {
        val dir = context.getExternalFilesDir(null) ?: return false
        if (!dir.exists()) dir.mkdirs()
        val untilEpochSec = (System.currentTimeMillis() / 1000L) + durationSeconds
        return try {
            File(dir, LEARN_FILE_NAME).writeText("$untilEpochSec\n", Charsets.UTF_8)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopLearnWindow(context: Context) {
        try {
            val dir = context.getExternalFilesDir(null) ?: return
            val f = File(dir, LEARN_FILE_NAME)
            if (f.exists()) f.delete()
        } catch (_: Exception) {
        }
    }

    fun getDaemonStatus(context: Context): DaemonStatus {
        val binExists = try {
            File(DAEMON_BIN_PATH).exists()
        } catch (_: Exception) {
            false
        }

        var alive = false
        var version = ""
        var pid = 0
        var rules = 0
        try {
            val dir = context.getExternalFilesDir(null)
            val f = if (dir != null) File(dir, ALIVE_FILE_NAME) else null
            if (f != null && f.exists()) {
                var ts = 0L
                f.readLines(Charsets.UTF_8).forEach { line ->
                    when {
                        line.startsWith("version=") -> version = line.substringAfter('=').trim()
                        line.startsWith("pid=") -> pid = line.substringAfter('=').trim().toIntOrNull() ?: 0
                        line.startsWith("time=") -> ts = line.substringAfter('=').trim().toLongOrNull() ?: 0L
                        line.startsWith("rules=") -> rules = line.substringAfter('=').trim().toIntOrNull() ?: 0
                    }
                }
                val nowSec = System.currentTimeMillis() / 1000L
                if (pid > 0 && ts > 0 && kotlin.math.abs(nowSec - ts) <= 60L) {
                    alive = true
                }
            }
        } catch (_: Exception) {
        }

        return DaemonStatus(
            binaryInstalled = binExists,
            isAlive = alive,
            version = version.ifBlank { "1.0.0" },
            pid = pid,
            activeRuleCount = rules
        )
    }

    fun resolveLaunchComponent(context: Context, target: String): String {
        if (target == ACTION_SETTINGS_TARGET) return SETTINGS_COMPONENT
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(target)
            ?: pm.getLaunchIntentForPackage(target)
            ?: return ""
        val comp = intent.component ?: return ""
        return "${comp.packageName}/${comp.className}"
    }

    fun launchMapping(context: Context, mapping: RemoteKeyMapping): Boolean {
        if (mapping.target.startsWith("ACTION:")) {
            val action = mapping.target.removePrefix("ACTION:").trim()
            return try {
                val i = Intent(action.ifEmpty { Settings.ACTION_SETTINGS })
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                true
            } catch (_: Exception) {
                false
            }
        }
        return AppInventoryHelper.launchApp(context, mapping.target)
    }

    suspend fun getLaunchableAppOptions(context: Context): List<LaunchableAppOption> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val packages = pm.getInstalledPackages(0)
            val userApps = ArrayList<LaunchableAppOption>()
            val sysApps = ArrayList<LaunchableAppOption>()

            for (pkgInfo in packages) {
                val pkg = pkgInfo.packageName ?: continue
                val launchIntent = pm.getLeanbackLaunchIntentForPackage(pkg)
                    ?: pm.getLaunchIntentForPackage(pkg)
                    ?: continue
                val comp = launchIntent.component
                val compStr = if (comp != null) "${comp.packageName}/${comp.className}" else ""
                val appInfo = pkgInfo.applicationInfo
                val isSystem = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val label = try {
                    if (appInfo != null) pm.getApplicationLabel(appInfo).toString() else pkg
                } catch (_: Exception) {
                    pkg
                }
                val opt = LaunchableAppOption(label, pkg, compStr, isSystem)
                if (isSystem) sysApps.add(opt) else userApps.add(opt)
            }

            userApps.sortBy { it.label.lowercase() }
            sysApps.sortBy { it.label.lowercase() }

            val result = ArrayList<LaunchableAppOption>(userApps.size + sysApps.size + 1)
            result.add(
                LaunchableAppOption(
                    label = "Cài đặt hệ thống (Android Settings)",
                    target = ACTION_SETTINGS_TARGET,
                    component = SETTINGS_COMPONENT,
                    isSystem = true
                )
            )
            result.addAll(userApps)
            result.addAll(sysApps)
            result
        }

    fun getFriendlyKeyLabel(token: String): String {
        val up = token.trim().uppercase()
        return when (up) {
            "KEY_BLUE" -> "Nút Xanh Dương (KEY_BLUE)"
            "KEY_RED" -> "Nút Đỏ (KEY_RED)"
            "KEY_GREEN" -> "Nút Xanh Lá (KEY_GREEN)"
            "KEY_YELLOW" -> "Nút Vàng (KEY_YELLOW)"
            "KEY_TV2" -> "Nút TV2 (KEY_TV2)"
            "SCAN_000C0097" -> "Mã phím TV2 / YouTube (000c0097)"
            "KEY_PROGRAM" -> "Nút Program / Kênh (KEY_PROGRAM)"
            "KEY_TAPE" -> "Nút Tape / Cài đặt (KEY_TAPE)"
            "KEY_MENU" -> "Nút Menu (KEY_MENU)"
            "KEY_INFO" -> "Nút Info (KEY_INFO)"
            "KEY_SUBTITLE" -> "Nút Phụ đề (KEY_SUBTITLE)"
            "KEY_AUDIO" -> "Nút Audio (KEY_AUDIO)"
            "KEY_EPG" -> "Nút EPG / Lịch phát (KEY_EPG)"
            "KEY_TV" -> "Nút TV (KEY_TV)"
            "KEY_MEDIA" -> "Nút Media (KEY_MEDIA)"
            "KEY_MEDIA_REPEAT" -> "Nút Phím Tìm / Repeat (CODE 439)"
            else -> when {
                up.startsWith("KEY_F") -> "Phím chức năng ${up.removePrefix("KEY_")} ($up)"
                up.startsWith("KEY_") -> "Phím ${up.removePrefix("KEY_")} ($up)"
                up.startsWith("CODE_") -> "Phím mở rộng (Mã ${up.removePrefix("CODE_")})"
                up.startsWith("SCAN_") -> "Mã phần cứng (${up.removePrefix("SCAN_").lowercase()})"
                else -> token
            }
        }
    }

    fun getFriendlyTargetLabel(context: Context, target: String): String {
        if (target == ACTION_SETTINGS_TARGET) return "Cài đặt hệ thống (Settings)"
        return try {
            val info = context.packageManager.getApplicationInfo(target, 0)
            context.packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            when (target) {
                "com.google.android.youtube.tv" -> "YouTube TV (Chưa cài)"
                "org.xbmc.kodi" -> "Kodi (Chưa cài)"
                "com.netflix.ninja" -> "Netflix (Chưa cài)"
                "com.cxinventor.file.explorer" -> "CX File Explorer (Chưa cài)"
                "com.ntaudio.ntkaraoke" -> "NT Karaoke (Chưa cài)"
                "com.apptv.tvplus" -> "TVPlus (Chưa cài)"
                "com.ntaudio.appstore" -> "KHO APP (Chưa cài)"
                else -> target
            }
        }
    }

    /** Fallback nhận phím trực tiếp từ Android KeyEvent nếu hộp chưa chèn ntaudio_keyd. */
    fun keyEventToToken(event: KeyEvent): String? {
        if (event.keyCode == KeyEvent.KEYCODE_BACK ||
            event.keyCode == KeyEvent.KEYCODE_ESCAPE ||
            event.keyCode == KeyEvent.KEYCODE_POWER
        ) {
            return null
        }
        val scan = event.scanCode
        if (scan > 0) {
            return LINUX_KEY_NAMES[scan] ?: "CODE_$scan"
        }
        return when (event.keyCode) {
            KeyEvent.KEYCODE_PROG_RED -> "KEY_RED"
            KeyEvent.KEYCODE_PROG_GREEN -> "KEY_GREEN"
            KeyEvent.KEYCODE_PROG_YELLOW -> "KEY_YELLOW"
            KeyEvent.KEYCODE_PROG_BLUE -> "KEY_BLUE"
            KeyEvent.KEYCODE_F8 -> "KEY_F8"
            KeyEvent.KEYCODE_F11 -> "KEY_F11"
            KeyEvent.KEYCODE_MENU -> "KEY_MENU"
            KeyEvent.KEYCODE_INFO -> "KEY_INFO"
            KeyEvent.KEYCODE_GUIDE -> "KEY_PROGRAM"
            else -> null
        }
    }
}
