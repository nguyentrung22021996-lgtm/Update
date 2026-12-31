package com.ntaudio.updater.model

enum class AppSyncState {
    NOT_INSTALLED,
    UPDATE_AVAILABLE,
    INSTALLED_LATEST,
    QUEUED,
    DOWNLOADING,
    VERIFYING,
    INSTALLING,
    UNINSTALLING,
    ERROR
}

data class RemoteAppItem(
    val name: String,
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val description: String = "",
    val sha256: String = "",
    val autoInstall: Boolean = true,
    var installedVersionCode: Long = -1L,
    var installedVersionName: String? = null,
    var state: AppSyncState = AppSyncState.NOT_INSTALLED,
    var progressPercent: Int = 0,
    var downloadedBytes: Long = 0L,
    var totalBytes: Long = 0L,
    var speedBytesPerSec: Long = 0L,
    var statusMessage: String = ""
) {
    val isInstalled: Boolean
        get() = installedVersionCode >= 0L

    val needsInstallOrUpdate: Boolean
        get() = !isInstalled || versionCode > installedVersionCode

    val isBusy: Boolean
        get() = state == AppSyncState.QUEUED ||
            state == AppSyncState.DOWNLOADING ||
            state == AppSyncState.VERIFYING ||
            state == AppSyncState.INSTALLING ||
            state == AppSyncState.UNINSTALLING
}
