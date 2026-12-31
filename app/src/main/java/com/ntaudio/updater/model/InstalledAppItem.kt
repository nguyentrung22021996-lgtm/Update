package com.ntaudio.updater.model

data class InstalledAppItem(
    val name: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val apkSizeBytes: Long,
    val isSystemApp: Boolean
)
