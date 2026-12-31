package com.ntaudio.updater.voice

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.ntaudio.updater.AppConfig
import com.ntaudio.updater.core.AppInventoryHelper
import com.ntaudio.updater.core.SystemToolsHelper

object VoiceActionExecutor {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun execute(context: Context, match: MatchedVoiceAction): Pair<Boolean, String> {
        val rule = match.rule
        val result: Pair<Boolean, String> = when (rule.action) {
            "open_app" -> openApp(context, rule)
            "media_search" -> launchMediaSearch(context, rule, match.resolvedQuery)
            "karaoke_search" -> forwardToKaraokeSearch(context, rule, match.resolvedQuery)
            "deep_link", "intent" -> launchCustomIntent(context, rule, match.resolvedQuery)
            "broadcast" -> sendCustomBroadcast(context, rule, match.resolvedQuery)
            "system" -> executeSystemCommand(context, rule.systemCommand)
            else -> openApp(context, rule)
        }

        val toastText = if (result.first) {
            "NTaudio Voice: ${match.displayTitle}"
        } else {
            "NTaudio Voice lỗi: ${result.second}"
        }
        mainHandler.post {
            Toast.makeText(context.applicationContext, toastText, Toast.LENGTH_SHORT).show()
        }
        return result
    }

    private fun openApp(context: Context, rule: VoiceCommandRule): Pair<Boolean, String> {
        if (rule.packageName.isBlank()) return false to "Thiếu packageName"
        if (rule.activityName.isNotBlank()) {
            return try {
                val intent = Intent(Intent.ACTION_MAIN).apply {
                    component = ComponentName(rule.packageName, rule.activityName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                    rule.extras.forEach { (k, v) -> putExtra(k, v) }
                }
                context.startActivity(intent)
                true to "Đã mở ${rule.name}"
            } catch (e: Exception) {
                false to (e.message ?: "Không mở được activity")
            }
        }
        return if (AppInventoryHelper.launchApp(context, rule.packageName)) {
            true to "Đã mở ${rule.name}"
        } else {
            false to "Chưa cài ứng dụng ${rule.packageName}"
        }
    }

    private fun launchMediaSearch(
        context: Context,
        rule: VoiceCommandRule,
        query: String
    ): Pair<Boolean, String> {
        val actionStr = rule.intentAction.ifBlank { "android.media.action.MEDIA_PLAY_FROM_SEARCH" }
        return try {
            val intent = Intent(actionStr).apply {
                if (rule.packageName.isNotBlank()) {
                    setPackage(rule.packageName)
                }
                if (rule.packageName.isNotBlank() && rule.activityName.isNotBlank()) {
                    component = ComponentName(rule.packageName, rule.activityName)
                }
                putExtra(SearchManager.QUERY, query)
                putExtra("voice_query", query)
                putExtra("channel", query)
                rule.extras.forEach { (k, v) -> putExtra(k, v.replace("{query}", query)) }
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            context.startActivity(intent)
            true to "Đã gửi kênh '$query' tới ${rule.packageName}"
        } catch (e: Exception) {
            // Nếu app chưa hỗ trợ MEDIA_PLAY_FROM_SEARCH, dự phòng mở thẳng app đó
            if (rule.packageName.isNotBlank() && AppInventoryHelper.launchApp(context, rule.packageName)) {
                true to "Đã mở ${rule.packageName} (dự phòng)"
            } else {
                false to "Không gọi được ${rule.packageName}: ${e.message}"
            }
        }
    }

    private fun forwardToKaraokeSearch(
        context: Context,
        rule: VoiceCommandRule,
        query: String
    ): Pair<Boolean, String> {
        val pkg = rule.packageName.ifBlank { AppConfig.PACKAGE_NT_KARAOKE }
        val actionStr = rule.intentAction.ifBlank { AppConfig.ACTION_KARAOKE_VOICE_QUERY }
        val clean = query.trim()
        if (clean.isEmpty()) return false to "Câu tìm kiếm trống"

        var sentBroadcast = false
        try {
            val broadcast = Intent(actionStr).apply {
                setPackage(pkg)
                putExtra("voice_query", clean)
                putExtra(SearchManager.QUERY, clean)
            }
            context.sendBroadcast(broadcast)
            sentBroadcast = true
        } catch (_: Exception) {
        }

        return try {
            val activityIntent = Intent(actionStr).apply {
                setClassName(pkg, "com.ntaudio.ntkaraoke.ui.MainActivity")
                putExtra("voice_query", clean)
                putExtra(SearchManager.QUERY, clean)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            context.startActivity(activityIntent)
            true to "Đã tìm bài \"$clean\" trong NT Karaoke"
        } catch (e: Exception) {
            if (sentBroadcast) {
                true to "Đã gửi \"$clean\" tới NT Karaoke"
            } else {
                false to "Không gửi được tới NT Karaoke: ${e.message}"
            }
        }
    }

    private fun launchCustomIntent(
        context: Context,
        rule: VoiceCommandRule,
        query: String
    ): Pair<Boolean, String> {
        return try {
            val actionStr = rule.intentAction.ifBlank { Intent.ACTION_VIEW }
            val resolvedUri = rule.uri.replace("{query}", Uri.encode(query))
            val intent = Intent(actionStr).apply {
                if (resolvedUri.isNotBlank()) {
                    data = Uri.parse(resolvedUri)
                }
                if (rule.packageName.isNotBlank()) {
                    setPackage(rule.packageName)
                }
                if (rule.packageName.isNotBlank() && rule.activityName.isNotBlank()) {
                    component = ComponentName(rule.packageName, rule.activityName)
                }
                rule.extras.forEach { (k, v) -> putExtra(k, v.replace("{query}", query)) }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(intent)
            true to "Đã thực thi ${rule.name}"
        } catch (e: Exception) {
            false to "Lỗi mở liên kết: ${e.message}"
        }
    }

    private fun sendCustomBroadcast(
        context: Context,
        rule: VoiceCommandRule,
        query: String
    ): Pair<Boolean, String> {
        if (rule.intentAction.isBlank()) return false to "Thiếu intentAction cho broadcast"
        return try {
            val intent = Intent(rule.intentAction).apply {
                if (rule.packageName.isNotBlank()) setPackage(rule.packageName)
                putExtra(SearchManager.QUERY, query)
                rule.extras.forEach { (k, v) -> putExtra(k, v.replace("{query}", query)) }
            }
            context.sendBroadcast(intent)
            true to "Đã gửi lệnh ${rule.intentAction}"
        } catch (e: Exception) {
            false to "Lỗi gửi broadcast: ${e.message}"
        }
    }

    private fun executeSystemCommand(context: Context, cmd: String): Pair<Boolean, String> {
        return when (cmd) {
            "wifi_settings" -> SystemToolsHelper.openWifiSettings(context) to "Mở Cài đặt Wi-Fi"
            "android_settings" -> SystemToolsHelper.openAndroidSettings(context) to "Mở Cài đặt hệ thống"
            "reboot" -> SystemToolsHelper.rebootDevice(context)
            "home" -> {
                val home = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(home)
                true to "Về màn hình chính"
            }
            "volume_up" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                true to "Tăng âm lượng"
            }
            "volume_down" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                true to "Giảm âm lượng"
            }
            "mute" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                true to "Tắt/Bật tiếng"
            }
            else -> false to "Lệnh hệ thống không hỗ trợ: $cmd"
        }
    }
}
