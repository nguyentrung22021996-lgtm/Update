package com.ntaudio.updater.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.ntaudio.updater.core.SmartPackageInstaller
import java.util.concurrent.TimeUnit

object VoiceAutoEnabler {

    fun getServiceComponentString(context: Context): String {
        val cn = ComponentName(context.packageName, KatnissVoiceService::class.java.name)
        return cn.flattenToString()
    }

    fun isAccessibilityServiceEnabled(context: Context): Boolean {
        val expected = getServiceComponentString(context)
        val expectedShort = ComponentName(context.packageName, KatnissVoiceService::class.java.name)
            .flattenToShortString()
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        if (enabled.isBlank()) return false
        val parts = enabled.split(':')
        return parts.any { it.equals(expected, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true) }
    }

    fun hasWriteSecureSettings(context: Context): Boolean {
        return context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * Tự động kích hoạt KatnissVoiceService không cần bấm tay nếu app có WRITE_SECURE_SETTINGS (priv-app)
     * hoặc Root (su). Giữ nguyên các AccessibilityService đang bật khác.
     */
    fun tryEnableSilently(context: Context): Pair<Boolean, String> {
        if (isAccessibilityServiceEnabled(context)) {
            return true to "Dịch vụ giọng nói Katniss đã được bật sẵn."
        }

        val myService = getServiceComponentString(context)
        val current = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty().trim(':')

        val updatedValue = if (current.isBlank()) myService else "$current:$myService"

        // Tầng 1: priv-app có quyền WRITE_SECURE_SETTINGS
        if (hasWriteSecureSettings(context)) {
            return try {
                Settings.Secure.putString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    updatedValue
                )
                Settings.Secure.putInt(
                    context.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    1
                )
                true to "Đã tự động bật NTaudio Voice Bridge (priv-app)!"
            } catch (e: Exception) {
                false to "Lỗi bật qua WRITE_SECURE_SETTINGS: ${e.message}"
            }
        }

        // Tầng 2: Root (su)
        if (SmartPackageInstaller.isRootAvailable()) {
            return try {
                val safeVal = updatedValue.replace("\"", "")
                val cmd = "settings put secure enabled_accessibility_services \"$safeVal\" && settings put secure accessibility_enabled 1"
                val proc = ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(true)
                    .start()
                val ok = proc.waitFor(5, TimeUnit.SECONDS) && proc.exitValue() == 0
                if (ok) {
                    true to "Đã tự động bật NTaudio Voice Bridge qua Root!"
                } else {
                    false to "Không bật được qua Root."
                }
            } catch (e: Exception) {
                false to "Lỗi bật qua Root: ${e.message}"
            }
        }

        return false to "Chưa có quyền WRITE_SECURE_SETTINGS. Hãy bật thủ công trong Hỗ trợ tiếp cận (Accessibility)."
    }

    fun openAccessibilitySettings(context: Context): Boolean {
        return try {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (_: Exception) {
            false
        }
    }
}
