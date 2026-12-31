package com.ntaudio.updater.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

sealed class PackageOpResult {
    data object Success : PackageOpResult()
    data class Error(val message: String) : PackageOpResult()
}

class InstallResultReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_INSTALL_COMPLETE = "com.ntaudio.updater.ACTION_INSTALL_COMPLETE"
        const val ACTION_UNINSTALL_COMPLETE = "com.ntaudio.updater.ACTION_UNINSTALL_COMPLETE"
        const val EXTRA_REQUEST_ID = "extra_request_id"

        private val pendingCallbacks = ConcurrentHashMap<Int, CompletableDeferred<PackageOpResult>>()

        fun registerPending(requestId: Int): CompletableDeferred<PackageOpResult> {
            val deferred = CompletableDeferred<PackageOpResult>()
            pendingCallbacks[requestId] = deferred
            return deferred
        }

        fun unregisterPending(requestId: Int) {
            pendingCallbacks.remove(requestId)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getIntExtra(EXTRA_REQUEST_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val statusMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(confirmIntent)
                    } catch (e: Exception) {
                        pendingCallbacks.remove(requestId)?.complete(
                            PackageOpResult.Error("Không mở được bảng xác nhận cài đặt: ${e.message}")
                        )
                    }
                } else {
                    pendingCallbacks.remove(requestId)?.complete(
                        PackageOpResult.Error("Thiếu hộp thoại xác nhận hệ thống")
                    )
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                pendingCallbacks.remove(requestId)?.complete(PackageOpResult.Success)
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                pendingCallbacks.remove(requestId)?.complete(
                    PackageOpResult.Error("Đã hủy thao tác cài/gỡ")
                )
            }

            PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                pendingCallbacks.remove(requestId)?.complete(
                    PackageOpResult.Error("Xung đột gói hoặc chữ ký với ứng dụng đã cài")
                )
            }

            PackageInstaller.STATUS_FAILURE_INVALID -> {
                pendingCallbacks.remove(requestId)?.complete(
                    PackageOpResult.Error("File APK bị hỏng hoặc không hợp lệ")
                )
            }

            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                pendingCallbacks.remove(requestId)?.complete(
                    PackageOpResult.Error("APK không tương thích hoặc khác chữ ký với bản đã cài")
                )
            }

            PackageInstaller.STATUS_FAILURE_STORAGE -> {
                pendingCallbacks.remove(requestId)?.complete(
                    PackageOpResult.Error("Bộ nhớ Android Box không đủ dung lượng")
                )
            }

            else -> {
                val detail = if (statusMsg.isNotBlank()) statusMsg else "Mã lỗi $status"
                pendingCallbacks.remove(requestId)?.complete(
                    PackageOpResult.Error("Thất bại: $detail")
                )
            }
        }
    }
}
