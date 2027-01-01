package com.ntaudio.updater.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ntaudio.updater.AppConfig
import com.ntaudio.updater.remote.RemoteKeyManager
import com.ntaudio.updater.voice.KatnissVoiceService
import com.ntaudio.updater.voice.VoiceAutoEnabler
import com.ntaudio.updater.voice.VoiceConfigRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val pendingResult = goAsync()
        val appCtx = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (action != Intent.ACTION_LOCKED_BOOT_COMPLETED) {
                    RemoteKeyManager.syncConfigToDaemon(appCtx)
                }
                if (AppConfig.isVoiceBridgeEnabled(appCtx)) {
                    val isPackageReplace = action == Intent.ACTION_MY_PACKAGE_REPLACED
                    if (isPackageReplace) {
                        delay(1500L)
                    }
                    VoiceAutoEnabler.tryEnableSilently(
                        appCtx,
                        forceRebind = isPackageReplace && !KatnissVoiceService.isServiceConnected
                    )
                    VoiceConfigRepository.syncFromGithub(appCtx)
                }
            } catch (_: Exception) {
            } finally {
                pendingResult.finish()
            }
        }
    }
}
