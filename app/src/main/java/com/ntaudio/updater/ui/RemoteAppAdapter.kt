package com.ntaudio.updater.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.ntaudio.updater.R
import com.ntaudio.updater.core.AppInventoryHelper
import com.ntaudio.updater.core.SystemToolsHelper
import com.ntaudio.updater.databinding.ItemRemoteAppBinding
import com.ntaudio.updater.model.AppSyncState
import com.ntaudio.updater.model.RemoteAppItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class RemoteAppAdapter(
    private val scope: CoroutineScope,
    private val onPrimaryClick: (RemoteAppItem) -> Unit,
    private val onOpenClick: (RemoteAppItem) -> Unit,
    private val onUninstallClick: (RemoteAppItem) -> Unit
) : RecyclerView.Adapter<RemoteAppAdapter.ViewHolder>() {

    companion object {
        const val PAYLOAD_PROGRESS = "payload_progress"
    }

    private val items = mutableListOf<RemoteAppItem>()

    fun submitList(newItems: List<RemoteAppItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    fun getItems(): List<RemoteAppItem> = items

    fun findIndexByPackage(packageName: String): Int =
        items.indexOfFirst { it.packageName == packageName }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRemoteAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bindFull(items[position])
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_PROGRESS)) {
            holder.bindProgressOnly(items[position])
        } else {
            holder.bindFull(items[position])
        }
    }

    inner class ViewHolder(private val b: ItemRemoteAppBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bindFull(item: RemoteAppItem) {
            val ctx = b.root.context
            b.tvAppName.text = item.name

            b.ivAppIcon.tag = item.packageName
            if (item.isInstalled) {
                val cached = AppInventoryHelper.getCachedIcon(item.packageName)
                if (cached != null) {
                    b.ivAppIcon.setImageDrawable(cached)
                } else {
                    b.ivAppIcon.setImageResource(R.mipmap.ic_launcher)
                    scope.launch {
                        val icon = AppInventoryHelper.loadAppIcon(ctx, item.packageName)
                        if (icon != null && b.ivAppIcon.tag == item.packageName) {
                            b.ivAppIcon.setImageDrawable(icon)
                        }
                    }
                }
            } else {
                b.ivAppIcon.setImageResource(R.mipmap.ic_launcher)
            }

            b.tvVersionInfo.text = if (item.isInstalled) {
                "Đang cài: v${item.installedVersionName} (${item.installedVersionCode})  •  GitHub: v${item.versionName} (${item.versionCode})"
            } else {
                "Phiên bản GitHub: v${item.versionName} (${item.versionCode})  •  ${item.packageName}"
            }

            b.tvDescription.text = item.description
            b.tvDescription.visibility = if (item.description.isNotBlank()) View.VISIBLE else View.GONE

            val isSelf = item.packageName == ctx.packageName
            b.btnActionOpen.visibility = if (item.isInstalled && !item.isBusy && !isSelf) View.VISIBLE else View.GONE
            b.btnActionUninstall.visibility = if (item.isInstalled && !item.isBusy && !isSelf) View.VISIBLE else View.GONE

            b.btnActionPrimary.setOnClickListener { onPrimaryClick(item) }
            b.btnActionOpen.setOnClickListener { onOpenClick(item) }
            b.btnActionUninstall.setOnClickListener { onUninstallClick(item) }

            bindProgressOnly(item)
        }

        fun bindProgressOnly(item: RemoteAppItem) {
            val ctx = b.root.context
            val (badgeText, badgeColorRes) = when (item.state) {
                AppSyncState.INSTALLED_LATEST -> "ĐÃ CÀI MỚI NHẤT" to R.color.status_installed
                AppSyncState.UPDATE_AVAILABLE -> "CẦN CẬP NHẬT" to R.color.status_update
                AppSyncState.NOT_INSTALLED -> "CHƯA CÀI" to R.color.status_not_installed
                AppSyncState.QUEUED -> "CHỜ TẢI..." to R.color.status_downloading
                AppSyncState.DOWNLOADING -> "ĐANG TẢI ${item.progressPercent}%" to R.color.status_downloading
                AppSyncState.VERIFYING -> "KIỂM TRA FILE..." to R.color.status_installing
                AppSyncState.INSTALLING -> "ĐANG CÀI ĐẶT..." to R.color.status_installing
                AppSyncState.UNINSTALLING -> "ĐANG GỠ BỎ..." to R.color.danger_red
                AppSyncState.ERROR -> "LỖI" to R.color.status_error
            }
            b.tvStatusBadge.text = badgeText
            b.tvStatusBadge.backgroundTintList =
                ColorStateList.valueOf(ctx.getColor(badgeColorRes))

            b.btnActionPrimary.isEnabled = !item.isBusy || item.state == AppSyncState.DOWNLOADING
            b.btnActionPrimary.text = when (item.state) {
                AppSyncState.NOT_INSTALLED -> ctx.getString(R.string.btn_install)
                AppSyncState.UPDATE_AVAILABLE -> ctx.getString(R.string.btn_update)
                AppSyncState.INSTALLED_LATEST -> ctx.getString(R.string.btn_reinstall)
                AppSyncState.DOWNLOADING -> ctx.getString(R.string.btn_cancel)
                AppSyncState.QUEUED -> "Đang chờ..."
                AppSyncState.VERIFYING -> "Kiểm tra..."
                AppSyncState.INSTALLING -> "Đang cài..."
                AppSyncState.UNINSTALLING -> "Đang gỡ..."
                AppSyncState.ERROR -> "Thử lại"
            }

            when (item.state) {
                AppSyncState.DOWNLOADING -> {
                    b.layoutProgress.visibility = View.VISIBLE
                    b.progressItem.isIndeterminate = item.totalBytes <= 0L
                    b.progressItem.progress = item.progressPercent
                    val dl = SystemToolsHelper.formatBytes(item.downloadedBytes)
                    val total = if (item.totalBytes > 0L) SystemToolsHelper.formatBytes(item.totalBytes) else "?"
                    val spd = SystemToolsHelper.formatBytes(item.speedBytesPerSec)
                    b.tvProgressDetail.text = "Đang tải: ${item.progressPercent}%  •  $dl / $total  •  $spd/s"
                    b.tvProgressDetail.setTextColor(ctx.getColor(R.color.accent_cyan))
                }

                AppSyncState.VERIFYING, AppSyncState.INSTALLING, AppSyncState.UNINSTALLING, AppSyncState.QUEUED -> {
                    b.layoutProgress.visibility = View.VISIBLE
                    b.progressItem.isIndeterminate = true
                    b.tvProgressDetail.text = item.statusMessage.ifBlank { badgeText }
                    b.tvProgressDetail.setTextColor(ctx.getColor(R.color.status_update))
                }

                AppSyncState.ERROR -> {
                    b.layoutProgress.visibility = View.VISIBLE
                    b.progressItem.isIndeterminate = false
                    b.progressItem.progress = 0
                    b.tvProgressDetail.text = item.statusMessage.ifBlank { "Không thể cài đặt ứng dụng" }
                    b.tvProgressDetail.setTextColor(ctx.getColor(R.color.status_error))
                }

                else -> {
                    if (item.statusMessage.isNotBlank()) {
                        b.layoutProgress.visibility = View.VISIBLE
                        b.progressItem.isIndeterminate = false
                        b.progressItem.progress = 100
                        b.tvProgressDetail.text = item.statusMessage
                        b.tvProgressDetail.setTextColor(ctx.getColor(R.color.status_installed))
                    } else {
                        b.layoutProgress.visibility = View.GONE
                    }
                }
            }
        }
    }
}
