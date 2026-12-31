package com.ntaudio.updater.core

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.ntaudio.updater.model.AppSyncState
import com.ntaudio.updater.model.InstalledAppItem
import com.ntaudio.updater.model.RemoteAppItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object AppInventoryHelper {

    private val iconCache = LruCache<String, Drawable>(48)

    fun getCachedIcon(packageName: String): Drawable? = iconCache.get(packageName)

    fun evictIcon(packageName: String) {
        iconCache.remove(packageName)
    }

    fun clearIconCache() {
        iconCache.evictAll()
    }

    suspend fun loadAppIcon(context: Context, packageName: String): Drawable? {
        iconCache.get(packageName)?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val drawable = context.packageManager.getApplicationIcon(packageName)
                iconCache.put(packageName, drawable)
                drawable
            } catch (_: Exception) {
                null
            }
        }
    }

    fun syncRemoteItemWithDevice(context: Context, item: RemoteAppItem) {
        try {
            val pkgInfo = context.packageManager.getPackageInfo(item.packageName, 0)
            item.installedVersionCode = pkgInfo.longVersionCode
            item.installedVersionName = pkgInfo.versionName ?: item.installedVersionCode.toString()
            if (!item.isBusy) {
                item.state = if (item.versionCode > item.installedVersionCode) {
                    AppSyncState.UPDATE_AVAILABLE
                } else {
                    AppSyncState.INSTALLED_LATEST
                }
            }
        } catch (_: PackageManager.NameNotFoundException) {
            item.installedVersionCode = -1L
            item.installedVersionName = null
            if (!item.isBusy) {
                item.state = AppSyncState.NOT_INSTALLED
            }
        }
    }

    fun launchApp(context: Context, packageName: String): Boolean {
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun getInstalledApps(
        context: Context,
        includeSystemApps: Boolean
    ): List<InstalledAppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val packages = pm.getInstalledPackages(0)
        val result = ArrayList<InstalledAppItem>(packages.size)

        for (pkgInfo in packages) {
            val appInfo = pkgInfo.applicationInfo ?: continue
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem && !includeSystemApps) continue

            val apkSize = try {
                val src = appInfo.publicSourceDir ?: appInfo.sourceDir
                if (src != null) File(src).length() else 0L
            } catch (_: Exception) {
                0L
            }

            val label = try {
                pm.getApplicationLabel(appInfo).toString()
            } catch (_: Exception) {
                pkgInfo.packageName
            }

            result.add(
                InstalledAppItem(
                    name = label,
                    packageName = pkgInfo.packageName,
                    versionName = pkgInfo.versionName ?: "1.0",
                    versionCode = pkgInfo.longVersionCode,
                    apkSizeBytes = apkSize,
                    isSystemApp = isSystem
                )
            )
        }

        result.sortBy { it.name.lowercase() }
        result
    }
}
