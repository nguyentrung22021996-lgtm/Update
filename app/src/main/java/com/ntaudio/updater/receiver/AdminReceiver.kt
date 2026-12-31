package com.ntaudio.updater.receiver

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

/**
 * Kích hoạt Device Owner (cài/gỡ ngầm 100% không cần Root) bằng lệnh ADB:
 * adb shell dpm set-device-owner com.ntaudio.updater/.receiver.AdminReceiver
 */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
    }
}
