package com.ntaudio.updater.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.ntaudio.updater.R
import com.ntaudio.updater.core.AppInventoryHelper
import com.ntaudio.updater.core.SystemToolsHelper
import com.ntaudio.updater.databinding.ItemInstalledAppBinding
import com.ntaudio.updater.model.InstalledAppItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class InstalledAppAdapter(
    private val selfPackageName: String,
    private val scope: CoroutineScope,
    private val onOpenClick: (InstalledAppItem) -> Unit,
    private val onUninstallClick: (InstalledAppItem) -> Unit
) : RecyclerView.Adapter<InstalledAppAdapter.ViewHolder>() {

    private val items = mutableListOf<InstalledAppItem>()

    fun submitList(newItems: List<InstalledAppItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemInstalledAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    inner class ViewHolder(private val b: ItemInstalledAppBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(item: InstalledAppItem) {
            val ctx = b.root.context
            b.tvInstalledName.text = item.name
            val sizeStr = SystemToolsHelper.formatBytes(item.apkSizeBytes)
            val tag = if (item.isSystemApp) " [Hệ thống]" else ""
            b.tvInstalledMeta.text = "${item.packageName}  •  v${item.versionName} (${item.versionCode})  •  $sizeStr$tag"

            b.ivInstalledIcon.tag = item.packageName
            val cached = AppInventoryHelper.getCachedIcon(item.packageName)
            if (cached != null) {
                b.ivInstalledIcon.setImageDrawable(cached)
            } else {
                b.ivInstalledIcon.setImageResource(R.mipmap.ic_launcher)
                scope.launch {
                    val icon = AppInventoryHelper.loadAppIcon(ctx, item.packageName)
                    if (icon != null && b.ivInstalledIcon.tag == item.packageName) {
                        b.ivInstalledIcon.setImageDrawable(icon)
                    }
                }
            }

            val isSelf = item.packageName == selfPackageName
            b.btnInstalledOpen.visibility = if (isSelf) View.GONE else View.VISIBLE
            b.btnInstalledUninstall.visibility = if (isSelf) View.GONE else View.VISIBLE

            b.btnInstalledOpen.setOnClickListener { onOpenClick(item) }
            b.btnInstalledUninstall.setOnClickListener { onUninstallClick(item) }
        }
    }
}
