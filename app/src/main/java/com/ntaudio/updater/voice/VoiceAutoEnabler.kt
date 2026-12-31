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
     * Nếu forceRebind = true (vd sau khi tự cập nhật OTA mà Android chưa rebind), tự tắt rồi bật lại ngầm.
     */
    fun tryEnableSilently(context: Context, forceRebind: Boolean = false): Pair<Boolean, String> {
        val alreadyListed = isAccessibilityServiceEnabled(context)
        if (alreadyListed && (KatnissVoiceService.isServiceConnected || !forceRebind)) {
            return true to "Dịch vụ giọng nói Katniss đã được bật sẵn."
        }

        val myService = getServiceComponentString(context)
        val myShort = ComponentName(context.packageName, KatnissVoiceService::class.java.name)
            .flattenToShortString()
        val currentParts = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty().split(':').filter { it.isNotBlank() }

        val withoutMine = currentParts.filterNot {
            it.equals(myService, ignoreCase = true) || it.equals(myShort, ignoreCase = true)
        }
        val withoutMineVal = withoutMine.joinToString(":")
        val updatedValue = (withoutMine + myService).joinToString(":")

        // Tầng 1: priv-app có quyền WRITE_SECURE_SETTINGS
        if (hasWriteSecureSettings(context)) {
            return try {
                if (alreadyListed && forceRebind) {
                    Settings.Secure.putString(
                        context.contentResolver,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        withoutMineVal
                    )
                    Thread.sleep(220L)
                }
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
                true to if (alreadyListed && forceRebind) {
                    "Đã kết nối lại dịch vụ giọng nói Katniss!"
                } else {
                    "Đã tự động bật NTaudio Voice Bridge (priv-app)!"
                }
            } catch (e: Exception) {
                false to "Lỗi bật qua WRITE_SECURE_SETTINGS: ${e.message}"
            }
        }

        // Tầng 2: Root (su)
        if (SmartPackageInstaller.isRootAvailable()) {
            return try {
                val safeWithout = withoutMineVal.replace("\"", "")
                val safeVal = updatedValue.replace("\"", "")
                val cmd = if (alreadyListed && forceRebind) {
                    "settings put secure enabled_accessibility_services \"$safeWithout\" && sleep 0.25 && settings put secure enabled_accessibility_services \"$safeVal\" && settings put secure accessibility_enabled 1"
                } else {
                    "settings put secure enabled_accessibility_services \"$safeVal\" && settings put secure accessibility_enabled 1"
                }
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
