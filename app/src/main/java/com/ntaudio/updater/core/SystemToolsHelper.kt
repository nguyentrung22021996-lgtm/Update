package com.ntaudio.updater.core

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import com.ntaudio.updater.BuildConfig
import com.ntaudio.updater.audio.AudioBoostManager
import com.ntaudio.updater.receiver.AdminReceiver
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

data class DeviceMetrics(
    val ramAvailBytes: Long,
    val ramTotalBytes: Long,
    val storageFreeBytes: Long,
    val storageTotalBytes: Long,
    val ipAddress: String,
    val model: String,
    val androidVersion: String,
    val privilegeMode: InstallPrivilegeMode,
    val cacheBytes: Long
)

object SystemToolsHelper {

    fun collectMetrics(context: Context): DeviceMetrics {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val stat = StatFs(Environment.getDataDirectory().path)
        val freeStorage = stat.availableBytes
        val totalStorage = stat.totalBytes

        return DeviceMetrics(
            ramAvailBytes = memInfo.availMem,
            ramTotalBytes = memInfo.totalMem,
            storageFreeBytes = freeStorage,
            storageTotalBytes = totalStorage,
            ipAddress = getLocalIpAddress(),
            model = "${Build.MANUFACTURER} ${Build.MODEL} (${Build.HARDWARE})",
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            privilegeMode = SmartPackageInstaller.detectPrivilegeMode(context),
            cacheBytes = ApkDownloader.getCacheSizeBytes(context)
        )
    }

    fun getLocalIpAddress(): String {
        return try {
            var fallbackIp: String? = null
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback || intf.isVirtual) continue
                val name = intf.name.lowercase(Locale.US)
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val host = addr.hostAddress
                        if (!host.isNullOrBlank()) {
                            if (name.startsWith("eth") || name.startsWith("wlan")) {
                                return host
                            }
                            if (fallbackIp == null && !name.startsWith("tun") && !name.startsWith("dummy")) {
                                fallbackIp = host
                            }
                        }
                    }
                }
            }
            fallbackIp ?: "Chưa có mạng"
        } catch (_: Exception) {
            "Không xác định"
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "--"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatDiagnosticsReport(metrics: DeviceMetrics): String {
        return buildString {
            appendLine("• Thiết bị: ${metrics.model}")
            appendLine("• Hệ điều hành: ${metrics.androidVersion}")
            appendLine("• Địa chỉ IP (LAN / Wi-Fi): ${metrics.ipAddress}")
            appendLine("• RAM trống: ${formatBytes(metrics.ramAvailBytes)} / ${formatBytes(metrics.ramTotalBytes)}")
            appendLine("• Bộ nhớ trong trống: ${formatBytes(metrics.storageFreeBytes)} / ${formatBytes(metrics.storageTotalBytes)}")
            appendLine("• Bộ nhớ đệm APK tạm: ${formatBytes(metrics.cacheBytes)}")
            appendLine("• Chế độ cài đặt: ${metrics.privilegeMode.label}")
            appendLine("• Tăng Gain Bluetooth / Hệ thống: ${AudioBoostManager.activeEngineName}")
            append("• Phiên bản NTaudio Update: v${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})")
        }
    }

    fun openAndroidSettings(context: Context): Boolean {
        return try {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openWifiSettings(context: Context): Boolean {
        return try {
            context.startActivity(
                Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (_: Exception) {
            openAndroidSettings(context)
        }
    }

    fun isAdbEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        } catch (_: Exception) {
            false
        }
    }

    fun setAdbEnabled(context: Context, enabled: Boolean): Pair<Boolean, String> {
        val hasPerm = context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            return false to "Cần quyền hệ thống WRITE_SECURE_SETTINGS (chèn app vào priv-app) để bật/tắt ADB không cần mật khẩu."
        }
        return try {
            Settings.Global.putInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
            Settings.Global.putInt(
                context.contentResolver,
                Settings.Global.ADB_ENABLED,
                if (enabled) 1 else 0
            )
            val ip = getLocalIpAddress()
            if (enabled) {
                true to "Đã BẬT ADB thành công (USB & Wi-Fi $ip:5555) — không cần nhập mật khẩu!"
            } else {
                true to "Đã TẮT ADB thành công."
            }
        } catch (e: Exception) {
            false to "Không thể đổi trạng thái ADB: ${e.message}"
        }
    }

    fun rebootDevice(context: Context): Pair<Boolean, String> {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(context.packageName)) {
            return try {
                dpm.reboot(ComponentName(context, AdminReceiver::class.java))
                true to "Đang khởi động lại Android Box..."
            } catch (e: Exception) {
                false to "Không thể reboot qua Device Owner: ${e.message}"
            }
        }
        if (SmartPackageInstaller.isRootAvailable()) {
            return try {
                Runtime.getRuntime().exec(arrayOf("su", "-c", "reboot"))
                true to "Đang khởi động lại Android Box qua Root..."
            } catch (e: Exception) {
                false to "Lỗi reboot qua Root: ${e.message}"
            }
        }
        return false to "Cần quyền Device Owner hoặc Root để khởi động lại Box tự động."
    }
}
