package com.ntaudio.updater.core

import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.ntaudio.updater.receiver.InstallResultReceiver
import com.ntaudio.updater.receiver.PackageOpResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class InstallPrivilegeMode(val label: String, val isSilent: Boolean) {
    DEVICE_OWNER("Cài ngầm 100% (Device Owner)", true),
    SYSTEM_PRIV_APP("Cài ngầm 100% (App hệ thống)", true),
    ROOT_SU("Cài ngầm 100% (Root SU)", true),
    STANDARD_PROMPT("Cài chuẩn (Xác nhận 1 chạm)", false)
}

object SmartPackageInstaller {

    private val requestIdGen = AtomicInteger(1000)

    @Volatile
    private var cachedRootCheck: Boolean? = null

    fun invalidatePrivilegeCache() {
        cachedRootCheck = null
    }

    fun detectPrivilegeMode(context: Context): InstallPrivilegeMode {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(context.packageName)) {
            return InstallPrivilegeMode.DEVICE_OWNER
        }
        val hasSystemInstall = context.checkSelfPermission(
            "android.permission.INSTALL_PACKAGES"
        ) == PackageManager.PERMISSION_GRANTED
        if (hasSystemInstall) {
            return InstallPrivilegeMode.SYSTEM_PRIV_APP
        }
        if (isRootAvailable()) {
            return InstallPrivilegeMode.ROOT_SU
        }
        return InstallPrivilegeMode.STANDARD_PROMPT
    }

    fun isRootAvailable(): Boolean {
        cachedRootCheck?.let { return it }
        val result = try {
            val paths = listOf(
                "/system/bin/su",
                "/system/xbin/su",
                "/sbin/su",
                "/vendor/bin/su",
                "/debug_ramdisk/su",
                "/system/sbin/su",
                "/su/bin/su",
                "/data/adb/ksu/bin/su"
            )
            if (paths.none { File(it).exists() }) {
                false
            } else {
                val proc = ProcessBuilder("su", "-c", "id")
                    .redirectErrorStream(true)
                    .start()
                val finished = proc.waitFor(3, TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    false
                } else {
                    val out = proc.inputStream.bufferedReader().use { it.readText() }
                    proc.exitValue() == 0 && out.contains("uid=0")
                }
            }
        } catch (_: Exception) {
            false
        }
        cachedRootCheck = result
        return result
    }

    fun hasSystemDeletePermission(context: Context): Boolean {
        return context.checkSelfPermission(
            "android.permission.DELETE_PACKAGES"
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openUnknownSourcesSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    suspend fun installApk(context: Context, apkFile: File): PackageOpResult =
        withContext(Dispatchers.IO) {
            if (!apkFile.exists() || apkFile.length() <= 0L) {
                return@withContext PackageOpResult.Error("File APK không tồn tại hoặc rỗng")
            }

            val mode = detectPrivilegeMode(context)
            when (mode) {
                InstallPrivilegeMode.DEVICE_OWNER,
                InstallPrivilegeMode.SYSTEM_PRIV_APP -> {
                    installViaPackageInstaller(context, apkFile, silent = true)
                }

                InstallPrivilegeMode.ROOT_SU -> {
                    val rootRes = installViaRootStream(apkFile)
                    if (rootRes is PackageOpResult.Success) {
                        rootRes
                    } else {
                        installViaPackageInstaller(context, apkFile, silent = false)
                    }
                }

                InstallPrivilegeMode.STANDARD_PROMPT -> {
                    if (!canRequestPackageInstalls(context)) {
                        return@withContext PackageOpResult.Error(
                            "Chưa cấp quyền cài nguồn ngoài. Vào Tiện ích Box -> Quyền cài nguồn ngoài để bật."
                        )
                    }
                    val sessionRes = installViaPackageInstaller(context, apkFile, silent = false)
                    if (sessionRes is PackageOpResult.Error &&
                        sessionRes.message.contains("Không mở được bảng xác nhận")
                    ) {
                        openLegacyApkInstaller(context, apkFile)
                        PackageOpResult.Success
                    } else {
                        sessionRes
                    }
                }
            }
        }

    private suspend fun installViaPackageInstaller(
        context: Context,
        apkFile: File,
        silent: Boolean
    ): PackageOpResult {
        val requestId = requestIdGen.incrementAndGet()
        val deferred = InstallResultReceiver.registerPending(requestId)
        var session: PackageInstaller.Session? = null

        return try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setSize(apkFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && silent) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }

            val sessionId = installer.createSession(params)
            session = installer.openSession(sessionId)

            session.openWrite("base.apk", 0, apkFile.length()).use { out ->
                apkFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
                session.fsync(out)
            }

            val callbackIntent = Intent(context, InstallResultReceiver::class.java).apply {
                action = InstallResultReceiver.ACTION_INSTALL_COMPLETE
                putExtra(InstallResultReceiver.EXTRA_REQUEST_ID, requestId)
            }
            val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(context, requestId, callbackIntent, piFlags)

            session.commit(pendingIntent.intentSender)
            session.close()
            session = null

            val timeoutMs = if (silent) 120_000L else 180_000L
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: PackageOpResult.Error("Hết thời gian chờ cài đặt")
        } catch (e: CancellationException) {
            try {
                session?.abandon()
            } catch (_: Exception) {
            }
            throw e
        } catch (e: Exception) {
            try {
                session?.abandon()
            } catch (_: Exception) {
            }
            PackageOpResult.Error("Lỗi cài đặt: ${e.message}")
        } finally {
            InstallResultReceiver.unregisterPending(requestId)
        }
    }

    private fun installViaRootStream(apkFile: File): PackageOpResult {
        val firstTry = runRootPmInstall(apkFile, grantPermissions = true)
        if (firstTry is PackageOpResult.Success) return firstTry
        val errMsg = (firstTry as PackageOpResult.Error).message
        if (errMsg.contains("unknown option", ignoreCase = true) ||
            errMsg.contains("invalid option", ignoreCase = true) ||
            errMsg.contains("illegal option", ignoreCase = true)
        ) {
            return runRootPmInstall(apkFile, grantPermissions = false)
        }
        return firstTry
    }

    private fun runRootPmInstall(apkFile: File, grantPermissions: Boolean): PackageOpResult {
        return try {
            val size = apkFile.length()
            val cmd = if (grantPermissions) {
                "pm install -r -g -S $size"
            } else {
                "pm install -r -S $size"
            }
            val proc = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            proc.outputStream.use { out ->
                apkFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
                out.flush()
            }
            val finished = proc.waitFor(120, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return PackageOpResult.Error("Root install quá thời gian chờ")
            }
            val output = proc.inputStream.bufferedReader().use { it.readText().trim() }
            if (proc.exitValue() == 0 && output.contains("Success", ignoreCase = true)) {
                PackageOpResult.Success
            } else {
                PackageOpResult.Error("Root install lỗi: ${output.ifEmpty { "Exit ${proc.exitValue()}" }}")
            }
        } catch (e: Exception) {
            PackageOpResult.Error("Lỗi Root: ${e.message}")
        }
    }

    private fun openLegacyApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    suspend fun uninstallApp(context: Context, packageName: String): PackageOpResult =
        withContext(Dispatchers.IO) {
            if (packageName == context.packageName) {
                return@withContext PackageOpResult.Error("Không thể tự gỡ ứng dụng Update")
            }

            val mode = detectPrivilegeMode(context)
            when (mode) {
                InstallPrivilegeMode.DEVICE_OWNER -> {
                    uninstallViaPackageInstaller(context, packageName)
                }

                InstallPrivilegeMode.SYSTEM_PRIV_APP -> {
                    if (hasSystemDeletePermission(context)) {
                        uninstallViaPackageInstaller(context, packageName)
                    } else if (isRootAvailable()) {
                        uninstallViaRoot(packageName)
                    } else {
                        openStandardUninstall(context, packageName)
                    }
                }

                InstallPrivilegeMode.ROOT_SU -> {
                    uninstallViaRoot(packageName)
                }

                InstallPrivilegeMode.STANDARD_PROMPT -> {
                    openStandardUninstall(context, packageName)
                }
            }
        }

    private fun uninstallViaRoot(packageName: String): PackageOpResult {
        if (!Regex("^[a-zA-Z0-9._]+$").matches(packageName)) {
            return PackageOpResult.Error("Tên gói không hợp lệ: $packageName")
        }
        return try {
            val proc = ProcessBuilder("su", "-c", "pm uninstall $packageName")
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(60, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return PackageOpResult.Error("Gỡ qua Root quá thời gian chờ")
            }
            val output = proc.inputStream.bufferedReader().use { it.readText().trim() }
            if (proc.exitValue() == 0 && output.contains("Success", ignoreCase = true)) {
                PackageOpResult.Success
            } else {
                PackageOpResult.Error("Root gỡ lỗi: ${output.ifEmpty { "Exit ${proc.exitValue()}" }}")
            }
        } catch (e: Exception) {
            PackageOpResult.Error("Lỗi gỡ qua Root: ${e.message}")
        }
    }

    private fun openStandardUninstall(context: Context, packageName: String): PackageOpResult {
        return try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            PackageOpResult.Success
        } catch (e: Exception) {
            PackageOpResult.Error("Không mở được hộp thoại gỡ cài đặt: ${e.message}")
        }
    }

    private suspend fun uninstallViaPackageInstaller(
        context: Context,
        packageName: String
    ): PackageOpResult {
        val requestId = requestIdGen.incrementAndGet()
        val deferred = InstallResultReceiver.registerPending(requestId)
        return try {
            val callbackIntent = Intent(context, InstallResultReceiver::class.java).apply {
                action = InstallResultReceiver.ACTION_UNINSTALL_COMPLETE
                putExtra(InstallResultReceiver.EXTRA_REQUEST_ID, requestId)
            }
            val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(context, requestId, callbackIntent, piFlags)
            context.packageManager.packageInstaller.uninstall(packageName, pendingIntent.intentSender)
            withTimeoutOrNull(60_000L) { deferred.await() }
                ?: PackageOpResult.Error("Hết thời gian chờ gỡ ứng dụng")
        } catch (e: Exception) {
            PackageOpResult.Error("Lỗi gỡ ứng dụng: ${e.message}")
        } finally {
            InstallResultReceiver.unregisterPending(requestId)
        }
    }
}
