package com.ntaudio.updater

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.SimpleItemAnimator
import com.ntaudio.updater.core.ApkDownloader
import com.ntaudio.updater.core.AppInventoryHelper
import com.ntaudio.updater.core.GithubRepository
import com.ntaudio.updater.core.InstallPrivilegeMode
import com.ntaudio.updater.core.SmartPackageInstaller
import com.ntaudio.updater.core.SystemToolsHelper
import com.ntaudio.updater.databinding.ActivityMainBinding
import com.ntaudio.updater.model.AppSyncState
import com.ntaudio.updater.model.InstalledAppItem
import com.ntaudio.updater.model.RemoteAppItem
import com.ntaudio.updater.receiver.PackageOpResult
import com.ntaudio.updater.ui.InstalledAppAdapter
import com.ntaudio.updater.ui.RemoteAppAdapter
import com.ntaudio.updater.voice.KatnissVoiceService
import com.ntaudio.updater.voice.VoiceActionExecutor
import com.ntaudio.updater.voice.VoiceAutoEnabler
import com.ntaudio.updater.voice.VoiceCommandMatcher
import com.ntaudio.updater.voice.VoiceConfigRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var remoteAdapter: RemoteAppAdapter
    private lateinit var installedAdapter: InstalledAppAdapter
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeTab = 0
    private var showSystemApps = false
    private var showVoiceRuleDetails = false
    private var batchJob: Job? = null
    private var countdownJob: Job? = null
    private var packageSyncJob: Job? = null
    private var singleJobs = mutableMapOf<String, Job>()
    private var hasAutoTriggeredOnce = false
    private var isFirstResume = true

    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val changedPkg = intent?.data?.schemeSpecificPart
            if (!changedPkg.isNullOrBlank()) {
                AppInventoryHelper.evictIcon(changedPkg)
            }
            packageSyncJob?.cancel()
            packageSyncJob = uiScope.launch {
                delay(300L)
                syncAllRemoteItemsStatusAsync()
                if (activeTab == 1) {
                    loadInstalledApps()
                }
                refreshHeaderMetrics()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        setupRecyclerViews()
        setupTabsAndButtons()
        setupVoiceButtons()
        setupUtilityButtons()
        registerPackageListener()

        uiScope.launch(Dispatchers.IO) {
            ApkDownloader.getApkCacheDir(this@MainActivity).listFiles()
                ?.filter { it.name.endsWith(".part") }
                ?.forEach { it.delete() }
            if (AppConfig.isVoiceBridgeEnabled(this@MainActivity)) {
                VoiceAutoEnabler.tryEnableSilently(this@MainActivity)
                try {
                    VoiceConfigRepository.syncFromGithub(this@MainActivity)
                } catch (_: Exception) {
                }
                delay(1500L)
                if (!KatnissVoiceService.isServiceConnected) {
                    VoiceAutoEnabler.tryEnableSilently(this@MainActivity, forceRebind = true)
                }
            }
        }

        selectTab(0)
        b.btnTabStore.requestFocus()
        refreshHeaderMetrics()
        loadGithubCatalog(allowAutoStart = true)
    }

    override fun onResume() {
        super.onResume()
        if (isFirstResume) {
            isFirstResume = false
            return
        }
        refreshHeaderMetrics()
        uiScope.launch {
            syncAllRemoteItemsStatusAsync()
        }
        if (activeTab == 1) {
            loadInstalledApps()
        } else if (activeTab == 2) {
            refreshVoicePanel()
        } else if (activeTab == 3) {
            refreshToolsPanel()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            AppInventoryHelper.clearIconCache()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
        AppInventoryHelper.clearIconCache()
        try {
            unregisterReceiver(packageChangeReceiver)
        } catch (_: Exception) {
        }
    }

    private fun registerPackageListener() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageChangeReceiver, filter, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(packageChangeReceiver, filter)
        }
    }

    private fun setupRecyclerViews() {
        remoteAdapter = RemoteAppAdapter(
            scope = uiScope,
            onPrimaryClick = { item -> handleRemotePrimaryClick(item) },
            onOpenClick = { item ->
                if (!AppInventoryHelper.launchApp(this, item.packageName)) {
                    toast("Ứng dụng này không có giao diện mở trực tiếp")
                }
            },
            onUninstallClick = { item -> confirmAndUninstall(item.name, item.packageName) }
        )
        b.rvRemoteApps.layoutManager = LinearLayoutManager(this)
        b.rvRemoteApps.adapter = remoteAdapter
        b.rvRemoteApps.setHasFixedSize(false)
        (b.rvRemoteApps.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        installedAdapter = InstalledAppAdapter(
            selfPackageName = packageName,
            scope = uiScope,
            onOpenClick = { item ->
                if (!AppInventoryHelper.launchApp(this, item.packageName)) {
                    toast("Ứng dụng này không có giao diện mở trực tiếp")
                }
            },
            onUninstallClick = { item -> confirmAndUninstall(item.name, item.packageName) }
        )
        b.rvInstalledApps.layoutManager = LinearLayoutManager(this)
        b.rvInstalledApps.adapter = installedAdapter
        b.rvInstalledApps.setHasFixedSize(true)
        (b.rvInstalledApps.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
    }

    private fun setupTabsAndButtons() {
        b.btnTabStore.setOnClickListener { selectTab(0) }
        b.btnTabInstalled.setOnClickListener {
            cancelAutoCountdown()
            selectTab(1)
            loadInstalledApps()
        }
        b.btnTabVoice.setOnClickListener {
            cancelAutoCountdown()
            selectTab(2)
            refreshVoicePanel()
        }
        b.btnTabTools.setOnClickListener {
            cancelAutoCountdown()
            selectTab(3)
            refreshToolsPanel()
        }

        b.btnRefresh.setOnClickListener {
            cancelAutoCountdown()
            when (activeTab) {
                0 -> loadGithubCatalog(allowAutoStart = false)
                1 -> loadInstalledApps()
                2 -> syncVoiceConfigFromGithub()
                else -> refreshToolsPanel()
            }
            refreshHeaderMetrics()
        }

        b.btnUpdateAll.setOnClickListener {
            cancelAutoCountdown()
            if (batchJob?.isActive == true) {
                stopAllTasks()
            } else {
                startBatchUpdate(onlyAutoInstall = false)
            }
        }

        b.btnCancelBatch.setOnClickListener {
            cancelAutoCountdown()
            stopAllTasks()
        }

        b.btnToggleSystemApps.setOnClickListener {
            showSystemApps = !showSystemApps
            b.btnToggleSystemApps.text =
                if (showSystemApps) "Đang hiện cả app hệ thống" else "Chỉ hiện app người dùng"
            loadInstalledApps()
        }
    }

    private fun setupVoiceButtons() {
        b.btnVoiceToggle.setOnClickListener {
            val next = !AppConfig.isVoiceBridgeEnabled(this)
            AppConfig.setVoiceBridgeEnabled(this, next)
            if (next) {
                uiScope.launch(Dispatchers.IO) {
                    VoiceAutoEnabler.tryEnableSilently(this@MainActivity)
                    withContext(Dispatchers.Main) { refreshVoicePanel() }
                }
            } else {
                refreshVoicePanel()
            }
            toast(if (next) "Đã BẬT cầu nối giọng nói Katniss" else "Đã TẮT cầu nối giọng nói Katniss")
        }

        b.btnVoiceEnableService.setOnClickListener {
            uiScope.launch {
                val (ok, msg) = withContext(Dispatchers.IO) {
                    VoiceAutoEnabler.tryEnableSilently(
                        this@MainActivity,
                        forceRebind = !KatnissVoiceService.isServiceConnected
                    )
                }
                toast(msg)
                if (!ok) {
                    VoiceAutoEnabler.openAccessibilitySettings(this@MainActivity)
                }
                delay(450L)
                refreshVoicePanel()
            }
        }

        b.btnVoiceSyncGithub.setOnClickListener { syncVoiceConfigFromGithub() }

        b.btnVoiceEnableAll.setOnClickListener {
            AppConfig.resetAllVoiceToggles(this)
            toast("Đã bật lại toàn bộ ứng dụng & lệnh giọng nói!")
            refreshVoicePanel()
        }

        b.btnVoiceShowDetails.setOnClickListener {
            showVoiceRuleDetails = !showVoiceRuleDetails
            b.layoutVoiceRuleToggles.visibility = if (showVoiceRuleDetails) View.VISIBLE else View.GONE
            refreshVoicePanel()
        }

        b.btnVoiceTestRun.setOnClickListener {
            val sample = b.etVoiceTestInput.text.toString().trim()
            if (sample.isEmpty()) {
                toast("Hãy nhập câu nói thử nghiệm (vd: mở vtv1 hoặc mở kênh vĩnh long 1)")
                return@setOnClickListener
            }
            val cfg = VoiceConfigRepository.getCurrentConfig(this)
            val matched = VoiceCommandMatcher.match(
                sample,
                cfg,
                AppConfig.getDisabledVoiceGroups(this),
                AppConfig.getDisabledVoiceRules(this)
            )
            if (matched == null) {
                toast("Câu \"$sample\" không khớp (hoặc app đang TẮT) → sẽ để Katniss tự xử lý")
            } else {
                val (_, detail) = VoiceActionExecutor.execute(this, matched)
                b.tvVoiceLastHeard.text = "Test lệnh \"$sample\"  →  ${matched.displayTitle} ($detail)"
            }
        }
    }

    private fun syncVoiceConfigFromGithub() {
        b.tvVoiceStatus.text = "Đang tải bảng lệnh voice.json từ GitHub..."
        uiScope.launch {
            try {
                val cfg = VoiceConfigRepository.syncFromGithub(this@MainActivity)
                toast("Đã đồng bộ ${cfg.commands.size} lệnh giọng nói từ GitHub!")
                refreshVoicePanel()
            } catch (e: Exception) {
                toast("Lỗi tải voice.json: ${e.message}")
                refreshVoicePanel()
            }
        }
    }

    private fun refreshVoicePanel() {
        val enabledByUser = AppConfig.isVoiceBridgeEnabled(this)
        val a11yEnabled = VoiceAutoEnabler.isAccessibilityServiceEnabled(this)
        val serviceLive = KatnissVoiceService.isServiceConnected
        val hasWriteSecure = VoiceAutoEnabler.hasWriteSecureSettings(this)
        val cfg = VoiceConfigRepository.getCurrentConfig(this)
        val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
        val disabledRules = AppConfig.getDisabledVoiceRules(this)

        b.btnVoiceToggle.text =
            if (enabledByUser) "Đang BẬT bắt lệnh Katniss" else "Đang TẮT bắt lệnh Katniss"

        val stateLabel = when {
            !enabledByUser -> "ĐANG TẠM TẮT (bấm nút bên dưới để bật)"
            serviceLive -> "ĐANG HOẠT ĐỘNG (Sẵn sàng bắt lệnh từ Katniss)"
            a11yEnabled -> "ĐÃ BẬT ACCESSIBILITY (Đang chờ dịch vụ kết nối)"
            else -> "CHƯA BẬT QUYỀN ACCESSIBILITY (bấm 'Kích hoạt quyền Accessibility')"
        }

        val secureLabel = if (hasWriteSecure) {
            "Có quyền hệ thống WRITE_SECURE_SETTINGS (tự kích hoạt 100%)"
        } else {
            "Chế độ chuẩn (nếu không phải priv-app/Root thì bật 1 lần trong Hỗ trợ tiếp cận)"
        }

        val activeRuleCount = cfg.commands.count {
            VoiceCommandMatcher.getGroupKey(it) !in disabledGroups &&
                VoiceCommandMatcher.getRuleId(it) !in disabledRules
        }
        val dynamicActive = cfg.channelRule.enabled &&
            AppConfig.RULE_CHANNEL_DYNAMIC !in disabledRules &&
            cfg.channelRule.targetPackage !in disabledGroups

        val karaokeForward = AppConfig.isKaraokeVoiceForwardEnabled(this)
        b.tvVoiceStatus.text = buildString {
            appendLine("• Trạng thái: $stateLabel")
            appendLine("• Quyền tự bật: $secureLabel")
            appendLine("• Nguồn lệnh: ${AppConfig.getVoiceJsonUrl(this@MainActivity)}")
            append("• Đang bật: $activeRuleCount/${cfg.commands.size} lệnh  •  Gọi kênh tự do: ${if (dynamicActive) "BẬT" else "TẮT"}  •  Mic trong NT Karaoke: ${if (karaokeForward) "BẬT" else "TẮT"}")
        }

        val heard = KatnissVoiceService.lastHeardText.ifBlank { "(chưa ghi nhận)" }
        val act = KatnissVoiceService.lastActionSummary.ifBlank { "--" }
        b.tvVoiceLastHeard.text = "Câu gần nhất từ Katniss: \"$heard\"  •  Thực thi: $act"

        b.btnVoiceShowDetails.text = if (showVoiceRuleDetails) {
            "▲ Ẩn chi tiết từng lệnh (${cfg.commands.size} lệnh)"
        } else {
            "▼ Xem / Bật tắt từng lệnh chi tiết (${cfg.commands.size} lệnh)"
        }
        b.layoutVoiceRuleToggles.visibility = if (showVoiceRuleDetails) View.VISIBLE else View.GONE

        renderVoiceAppToggles(cfg, disabledGroups, disabledRules)
        if (showVoiceRuleDetails) {
            renderVoiceRuleToggles(cfg, disabledGroups, disabledRules)
        } else {
            b.layoutVoiceRuleToggles.removeAllViews()
        }
    }

    private fun renderVoiceAppToggles(
        cfg: com.ntaudio.updater.voice.VoiceBridgeConfig,
        disabledGroups: Set<String>,
        disabledRules: Set<String>
    ) {
        val container = b.layoutVoiceAppToggles
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)

        // Thẻ bật/tắt cầu nối nút Voice (Mic) ngay bên trong app NT Karaoke
        val karaokeForwardCard = inflater.inflate(R.layout.item_voice_toggle, container, false)
        val karaokeForwardEnabled = AppConfig.isKaraokeVoiceForwardEnabled(this)
        bindToggleCard(
            card = karaokeForwardCard,
            title = "Tìm bài bằng nút Voice trong NT Karaoke",
            subtitle = "Đang mở NT Karaoke → bấm nút Mic remote nói tên bài sẽ tìm thẳng trong NT Karaoke (ở ngoài vẫn tìm YouTube bình thường)",
            iconPackage = AppConfig.PACKAGE_NT_KARAOKE,
            isEnabled = karaokeForwardEnabled,
            mutedOverrideText = null
        ) {
            val next = !AppConfig.isKaraokeVoiceForwardEnabled(this)
            AppConfig.setKaraokeVoiceForwardEnabled(this, next)
            toast(
                if (next) "Đã BẬT dùng nút Voice tìm bài trong NT Karaoke"
                else "Đã TẮT dùng nút Voice trong NT Karaoke"
            )
            updateToggleBadgeView(karaokeForwardCard, next, null)
            updateVoiceStatusSummaryOnly(cfg)
        }
        container.addView(karaokeForwardCard)

        // Gom các lệnh theo từng ứng dụng đích / nhóm hệ thống
        val grouped = LinkedHashMap<String, MutableList<com.ntaudio.updater.voice.VoiceCommandRule>>()
        for (rule in cfg.commands) {
            val key = VoiceCommandMatcher.getGroupKey(rule)
            grouped.getOrPut(key) { ArrayList() }.add(rule)
        }
        if (cfg.channelRule.enabled && cfg.channelRule.targetPackage.isNotBlank()) {
            grouped.getOrPut(cfg.channelRule.targetPackage) { ArrayList() }
        }

        var dynamicChannelCard: View? = null

        for ((groupKey, rules) in grouped) {
            val isSystemGroup = groupKey == AppConfig.GROUP_SYSTEM
            val isPkg = !isSystemGroup && !groupKey.startsWith("custom:")
            val isEnabled = groupKey !in disabledGroups

            val title = when {
                isSystemGroup -> "Lệnh hệ thống Android Box"
                isPkg -> resolveAppDisplayName(groupKey, rules.firstOrNull()?.name ?: groupKey)
                else -> "Lệnh tùy chỉnh ($groupKey)"
            }

            val hasDynamicChannel = cfg.channelRule.enabled && cfg.channelRule.targetPackage == groupKey
            val sampleKws = rules.flatMap { it.keywords }.distinct().take(5).joinToString(", ")
            val countDesc = buildString {
                append("${rules.size} lệnh")
                if (hasDynamicChannel) append(" + gọi kênh tự do")
                if (isPkg) append("  •  $groupKey")
                if (sampleKws.isNotBlank()) append("\nTừ khóa: $sampleKws...")
            }

            val card = inflater.inflate(R.layout.item_voice_toggle, container, false)
            bindToggleCard(
                card = card,
                title = title,
                subtitle = countDesc,
                iconPackage = if (isPkg) groupKey else null,
                isEnabled = isEnabled,
                mutedOverrideText = null
            ) {
                val next = !AppConfig.isVoiceGroupEnabled(this, groupKey)
                AppConfig.setVoiceGroupEnabled(this, groupKey, next)
                toast(if (next) "Đã BẬT giọng nói cho $title" else "Đã TẮT giọng nói cho $title")
                updateToggleBadgeView(card, next, null)
                if (hasDynamicChannel) {
                    dynamicChannelCard?.let { dynCard ->
                        val dynEnabled = next && AppConfig.isVoiceRuleEnabled(this, AppConfig.RULE_CHANNEL_DYNAMIC)
                        updateToggleBadgeView(dynCard, dynEnabled, if (!next) "TẮT THEO APP" else null)
                    }
                }
                updateVoiceStatusSummaryOnly(cfg)
                if (showVoiceRuleDetails) {
                    renderVoiceRuleToggles(cfg, AppConfig.getDisabledVoiceGroups(this), AppConfig.getDisabledVoiceRules(this))
                }
            }
            container.addView(card)
        }

        // Thẻ bật/tắt riêng luật "Gọi kênh tự do" (mở kênh <tên kênh>)
        if (cfg.channelRule.enabled) {
            val parentDisabled = cfg.channelRule.targetPackage in disabledGroups
            val ruleEnabled = AppConfig.RULE_CHANNEL_DYNAMIC !in disabledRules && !parentDisabled
            val card = inflater.inflate(R.layout.item_voice_toggle, container, false)
            dynamicChannelCard = card
            bindToggleCard(
                card = card,
                title = "Gọi kênh tự do (\"${cfg.channelRule.prefixes.take(3).joinToString(" / ")} <tên>\")",
                subtitle = "Tự chuyển bất kỳ tên kênh nào sang ${cfg.channelRule.targetPackage}",
                iconPackage = cfg.channelRule.targetPackage,
                isEnabled = ruleEnabled,
                mutedOverrideText = if (parentDisabled) "TẮT THEO APP" else null
            ) {
                if (cfg.channelRule.targetPackage !in AppConfig.getDisabledVoiceGroups(this)) {
                    val next = !AppConfig.isVoiceRuleEnabled(this, AppConfig.RULE_CHANNEL_DYNAMIC)
                    AppConfig.setVoiceRuleEnabled(this, AppConfig.RULE_CHANNEL_DYNAMIC, next)
                    toast(if (next) "Đã BẬT gọi kênh tự do" else "Đã TẮT gọi kênh tự do")
                    updateToggleBadgeView(card, next, null)
                    updateVoiceStatusSummaryOnly(cfg)
                } else {
                    toast("Hãy bật lại ứng dụng ${cfg.channelRule.targetPackage} ở trên trước")
                }
            }
            container.addView(card)
        }
    }

    private fun renderVoiceRuleToggles(
        cfg: com.ntaudio.updater.voice.VoiceBridgeConfig,
        disabledGroups: Set<String>,
        disabledRules: Set<String>
    ) {
        val container = b.layoutVoiceRuleToggles
        container.removeAllViews()
        val inflater = LayoutInflater.from(this)

        for (rule in cfg.commands) {
            val groupKey = VoiceCommandMatcher.getGroupKey(rule)
            val ruleId = VoiceCommandMatcher.getRuleId(rule)
            val parentDisabled = groupKey in disabledGroups
            val ruleEnabled = ruleId !in disabledRules && !parentDisabled
            val kws = rule.keywords.take(5).joinToString(", ")
            val targetLabel = rule.packageName.ifBlank { rule.uri.ifBlank { rule.systemCommand } }

            val card = inflater.inflate(R.layout.item_voice_toggle, container, false)
            bindToggleCard(
                card = card,
                title = rule.name,
                subtitle = "[$kws]  →  ${rule.action} ($targetLabel)",
                iconPackage = rule.packageName.takeIf { it.isNotBlank() },
                isEnabled = ruleEnabled,
                mutedOverrideText = if (parentDisabled) "TẮT THEO APP" else null
            ) {
                if (groupKey in AppConfig.getDisabledVoiceGroups(this)) {
                    toast("Ứng dụng chứa lệnh này đang bị TẮT ở danh sách trên")
                } else {
                    val next = !AppConfig.isVoiceRuleEnabled(this, ruleId)
                    AppConfig.setVoiceRuleEnabled(this, ruleId, next)
                    toast(if (next) "Đã BẬT lệnh: ${rule.name}" else "Đã TẮT lệnh: ${rule.name}")
                    updateToggleBadgeView(card, next, null)
                    updateVoiceStatusSummaryOnly(cfg)
                }
            }
            container.addView(card)
        }
    }

    private fun bindToggleCard(
        card: View,
        title: String,
        subtitle: String,
        iconPackage: String?,
        isEnabled: Boolean,
        mutedOverrideText: String?,
        onClick: () -> Unit
    ) {
        val iv = card.findViewById<ImageView>(R.id.ivVoiceIcon)
        val tvTitle = card.findViewById<TextView>(R.id.tvVoiceTitle)
        val tvSub = card.findViewById<TextView>(R.id.tvVoiceSub)

        tvTitle.text = title
        tvSub.text = subtitle
        updateToggleBadgeView(card, isEnabled, mutedOverrideText)

        if (!iconPackage.isNullOrBlank()) {
            iv.tag = iconPackage
            val cached = AppInventoryHelper.getCachedIcon(iconPackage)
            if (cached != null) {
                iv.setImageDrawable(cached)
            } else {
                iv.setImageResource(R.mipmap.ic_launcher)
                uiScope.launch {
                    val drawable = AppInventoryHelper.loadAppIcon(this@MainActivity, iconPackage)
                    if (drawable != null && iv.tag == iconPackage) {
                        iv.setImageDrawable(drawable)
                    }
                }
            }
        } else {
            iv.setImageResource(R.mipmap.ic_launcher)
        }

        card.setOnClickListener { onClick() }
    }

    private fun updateToggleBadgeView(card: View, isEnabled: Boolean, overrideText: String?) {
        val badge = card.findViewById<TextView>(R.id.tvVoiceToggleBadge)
        val tvTitle = card.findViewById<TextView>(R.id.tvVoiceTitle)
        badge.text = overrideText ?: if (isEnabled) "ĐANG BẬT" else "ĐÃ TẮT"
        val colorRes = if (isEnabled) R.color.status_installed else R.color.status_not_installed
        badge.backgroundTintList = ColorStateList.valueOf(getColor(colorRes))
        tvTitle.alpha = if (isEnabled) 1.0f else 0.55f
    }

    private fun updateVoiceStatusSummaryOnly(cfg: com.ntaudio.updater.voice.VoiceBridgeConfig) {
        val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
        val disabledRules = AppConfig.getDisabledVoiceRules(this)
        val activeRuleCount = cfg.commands.count {
            VoiceCommandMatcher.getGroupKey(it) !in disabledGroups &&
                VoiceCommandMatcher.getRuleId(it) !in disabledRules
        }
        val dynamicActive = cfg.channelRule.enabled &&
            AppConfig.RULE_CHANNEL_DYNAMIC !in disabledRules &&
            cfg.channelRule.targetPackage !in disabledGroups

        val enabledByUser = AppConfig.isVoiceBridgeEnabled(this)
        val a11yEnabled = VoiceAutoEnabler.isAccessibilityServiceEnabled(this)
        val serviceLive = KatnissVoiceService.isServiceConnected
        val hasWriteSecure = VoiceAutoEnabler.hasWriteSecureSettings(this)
        val stateLabel = when {
            !enabledByUser -> "ĐANG TẠM TẮT (bấm nút bên dưới để bật)"
            serviceLive -> "ĐANG HOẠT ĐỘNG (Sẵn sàng bắt lệnh từ Katniss)"
            a11yEnabled -> "ĐÃ BẬT ACCESSIBILITY (Đang chờ dịch vụ kết nối)"
            else -> "CHƯA BẬT QUYỀN ACCESSIBILITY (bấm 'Kích hoạt quyền Accessibility')"
        }
        val secureLabel = if (hasWriteSecure) {
            "Có quyền hệ thống WRITE_SECURE_SETTINGS (tự kích hoạt 100%)"
        } else {
            "Chế độ chuẩn (nếu không phải priv-app/Root thì bật 1 lần trong Hỗ trợ tiếp cận)"
        }
        val karaokeForward = AppConfig.isKaraokeVoiceForwardEnabled(this)
        b.tvVoiceStatus.text = buildString {
            appendLine("• Trạng thái: $stateLabel")
            appendLine("• Quyền tự bật: $secureLabel")
            appendLine("• Nguồn lệnh: ${AppConfig.getVoiceJsonUrl(this@MainActivity)}")
            append("• Đang bật: $activeRuleCount/${cfg.commands.size} lệnh  •  Gọi kênh tự do: ${if (dynamicActive) "BẬT" else "TẮT"}  •  Mic trong NT Karaoke: ${if (karaokeForward) "BẬT" else "TẮT"}")
        }
    }

    private fun resolveAppDisplayName(pkg: String, fallback: String): String {
        return try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            when (pkg) {
                "com.apptv.tvplus" -> "TVPlus (Chưa cài)"
                "com.ntaudio.ntkaraoke" -> "NT Karaoke (Chưa cài)"
                "com.google.android.youtube.tv" -> "Youtube TV (Chưa cài)"
                else -> fallback
            }
        }
    }

    private fun setupUtilityButtons() {
        b.btnToolPingGithub.setOnClickListener {
            b.tvToolLog.text = "Đang kiểm tra kết nối tới máy chủ GitHub..."
            uiScope.launch {
                val report = GithubRepository.pingGithub()
                b.tvToolLog.text = "Kết quả kiểm tra mạng:\n$report"
            }
        }

        b.btnToolClearCache.setOnClickListener {
            uiScope.launch {
                val freedBytes = withContext(Dispatchers.IO) {
                    val before = ApkDownloader.getCacheSizeBytes(this@MainActivity)
                    ApkDownloader.clearAllCachedApks(this@MainActivity)
                    before
                }
                val msg = "Đã dọn sạch file APK tạm (giải phóng ${SystemToolsHelper.formatBytes(freedBytes)})."
                b.tvToolLog.text = msg
                toast(msg)
                refreshToolsPanel()
                refreshHeaderMetrics()
            }
        }

        b.btnToolConfigUrl.setOnClickListener { showSettingsDialog() }

        b.btnToolUnknownSources.setOnClickListener {
            SmartPackageInstaller.openUnknownSourcesSettings(this)
            b.tvToolLog.text = "Đã mở cài đặt cấp quyền cài ứng dụng không rõ nguồn gốc."
        }

        b.btnToolWifiSettings.setOnClickListener {
            if (!SystemToolsHelper.openWifiSettings(this)) {
                toast("Không mở được cài đặt Wi-Fi trên thiết bị này")
            }
        }

        b.btnToolAndroidSettings.setOnClickListener {
            if (!SystemToolsHelper.openAndroidSettings(this)) {
                toast("Không mở được Cài đặt hệ thống trên thiết bị này")
            }
        }

        b.btnToolRefreshDiag.setOnClickListener {
            SmartPackageInstaller.invalidatePrivilegeCache()
            refreshToolsPanel()
            refreshHeaderMetrics()
            b.tvToolLog.text = "Đã làm mới thông số RAM, Bộ nhớ, quyền cài đặt và IP mạng."
        }

        b.btnToolRebootBox.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Khởi động lại Android Box")
                .setMessage("Bạn có chắc muốn khởi động lại thiết bị ngay bây giờ?")
                .setPositiveButton("Khởi động lại") { _, _ ->
                    val (ok, msg) = SystemToolsHelper.rebootDevice(this)
                    b.tvToolLog.text = msg
                    if (!ok) toast(msg)
                }
                .setNegativeButton("Hủy", null)
                .show()
        }
    }

    private fun selectTab(index: Int) {
        activeTab = index
        b.btnTabStore.isSelected = index == 0
        b.btnTabInstalled.isSelected = index == 1
        b.btnTabVoice.isSelected = index == 2
        b.btnTabTools.isSelected = index == 3

        b.panelStore.visibility = if (index == 0) View.VISIBLE else View.GONE
        b.panelInstalled.visibility = if (index == 1) View.VISIBLE else View.GONE
        b.panelVoice.visibility = if (index == 2) View.VISIBLE else View.GONE
        b.panelTools.visibility = if (index == 3) View.VISIBLE else View.GONE
        b.btnUpdateAll.visibility = if (index == 0) View.VISIBLE else View.GONE
    }

    private fun refreshHeaderMetrics() {
        uiScope.launch {
            val metrics = withContext(Dispatchers.IO) { SystemToolsHelper.collectMetrics(this@MainActivity) }
            b.tvInstallModeBadge.text = metrics.privilegeMode.label
            val badgeColor = if (metrics.privilegeMode.isSilent) R.color.status_installed else R.color.accent_cyan
            b.tvInstallModeBadge.setTextColor(getColor(badgeColor))

            b.tvHeaderSystemInfo.text =
                "RAM trống: ${SystemToolsHelper.formatBytes(metrics.ramAvailBytes)}  •  " +
                    "Bộ nhớ trống: ${SystemToolsHelper.formatBytes(metrics.storageFreeBytes)}  •  " +
                    "IP: ${metrics.ipAddress}"
        }
    }

    private fun refreshToolsPanel() {
        uiScope.launch {
            val metrics = withContext(Dispatchers.IO) { SystemToolsHelper.collectMetrics(this@MainActivity) }
            b.tvDeviceDiagnostics.text = SystemToolsHelper.formatDiagnosticsReport(metrics)
            b.tvAdbHint.text = if (metrics.privilegeMode == InstallPrivilegeMode.STANDARD_PROMPT) {
                "Mẹo kích hoạt cài ngầm 100% không cần Root (chạy qua ADB trước khi đăng nhập Google):\n" +
                    "adb shell dpm set-device-owner $packageName/.receiver.AdminReceiver"
            } else {
                "Thiết bị đã có quyền cài đặt & gỡ bỏ ngầm tự động hoàn toàn."
            }
        }
    }

    private fun loadGithubCatalog(allowAutoStart: Boolean) {
        val url = AppConfig.getUpdateJsonUrl(this)
        setOverallBanner("Đang tải danh sách cập nhật từ GitHub...", indeterminate = true, showCancel = false)
        b.tvStoreEmpty.visibility = View.GONE

        uiScope.launch {
            try {
                val catalog = GithubRepository.fetchCatalog(url)
                withContext(Dispatchers.IO) {
                    catalog.apps.forEach { AppInventoryHelper.syncRemoteItemWithDevice(this@MainActivity, it) }
                }
                remoteAdapter.submitList(catalog.apps)

                if (catalog.apps.isEmpty()) {
                    b.tvStoreEmpty.visibility = View.VISIBLE
                    b.tvStoreEmpty.text = "Danh sách ứng dụng trên GitHub đang trống."
                    setOverallBanner("Không tìm thấy ứng dụng nào trong update.json.", showProgress = false)
                    return@launch
                }

                val needCount = catalog.apps.count { it.needsInstallOrUpdate }
                val autoNeedCount = catalog.apps.count { it.needsInstallOrUpdate && it.autoInstall }
                val installedCount = catalog.apps.count { !it.needsInstallOrUpdate }
                val prefix = if (catalog.announcement.isNotBlank()) "${catalog.announcement}  •  " else ""

                if (needCount == 0) {
                    setOverallBanner(
                        "${prefix}Tất cả $installedCount/${catalog.apps.size} ứng dụng đã ở phiên bản mới nhất!",
                        showProgress = false
                    )
                } else {
                    setOverallBanner(
                        "${prefix}Phát hiện $needCount ứng dụng cần cài/cập nhật ($installedCount đã mới nhất).",
                        showProgress = false
                    )
                    if (allowAutoStart && !hasAutoTriggeredOnce && autoNeedCount > 0 &&
                        AppConfig.isAutoUpdateEnabled(this@MainActivity)
                    ) {
                        hasAutoTriggeredOnce = true
                        startAutoUpdateCountdown(autoNeedCount)
                    }
                }
            } catch (e: Exception) {
                b.tvStoreEmpty.visibility = View.VISIBLE
                val hint = if (url.contains("YOUR_GITHUB_USER", ignoreCase = true)) {
                    "\n\nBạn đang dùng link mẫu mặc định. Vào tab 'Tiện ích Box' -> 'Cấu hình link & Tự động' để nhập link raw update.json thật."
                } else {
                    "\n\nVào tab 'Tiện ích Box' -> 'Cấu hình link & Tự động' để đổi URL hoặc kiểm tra mạng."
                }
                b.tvStoreEmpty.text = "Không tải được danh sách từ GitHub:\n${e.message}\n\nLink hiện tại:\n$url$hint"
                setOverallBanner("Lỗi kết nối GitHub: ${e.message}", showProgress = false)
            }
        }
    }

    private fun startAutoUpdateCountdown(needCount: Int) {
        cancelAutoCountdown()
        countdownJob = uiScope.launch {
            for (sec in AppConfig.AUTO_UPDATE_COUNTDOWN_SECONDS downTo 1) {
                setOverallBanner(
                    "Tự động tải & cài đặt $needCount ứng dụng sau $sec giây...",
                    showProgress = false,
                    showCancel = true
                )
                delay(1000L)
            }
            startBatchUpdate(onlyAutoInstall = true)
        }
    }

    private fun cancelAutoCountdown() {
        countdownJob?.cancel()
        countdownJob = null
    }

    private fun startBatchUpdate(onlyAutoInstall: Boolean) {
        val candidates = remoteAdapter.getItems().filter { item ->
            item.needsInstallOrUpdate && (!onlyAutoInstall || item.autoInstall)
        }
        if (candidates.isEmpty()) {
            toast("Tất cả ứng dụng đều đã là phiên bản mới nhất!")
            setOverallBanner("Thiết bị đã ở phiên bản mới nhất.", showProgress = false)
            return
        }

        val ordered = candidates.sortedBy { it.packageName == packageName }

        batchJob?.cancel()
        b.btnUpdateAll.text = getString(R.string.btn_stop)

        batchJob = uiScope.launch {
            var successCount = 0
            var failCount = 0

            ordered.forEach { item ->
                updateItemState(item, AppSyncState.QUEUED, "Đang chờ trong hàng đợi...")
            }

            try {
                for ((index, item) in ordered.withIndex()) {
                    val step = index + 1
                    val total = ordered.size
                    val basePct = ((index * 100) / total)
                    setOverallBanner(
                        "Đang xử lý ($step/$total): ${item.name}...",
                        progress = basePct,
                        showProgress = true,
                        showCancel = true
                    )

                    val ok = downloadAndInstallSingle(item) { itemPct ->
                        val overallPct = (((index * 100) + itemPct) / total).coerceIn(0, 100)
                        b.progressOverall.isIndeterminate = false
                        b.progressOverall.progress = overallPct
                        b.tvOverallPercent.text = "$overallPct%"
                    }
                    if (ok) successCount++ else failCount++
                }

                val summary = if (failCount == 0) {
                    "Hoàn tất! Đã cài đặt thành công $successCount/${ordered.size} ứng dụng."
                } else {
                    "Hoàn tất: Thành công $successCount, Lỗi $failCount ứng dụng."
                }
                setOverallBanner(summary, progress = 100, showProgress = true, showCancel = false)
                toast(summary)
            } catch (_: CancellationException) {
                ordered.filter { it.isBusy }.forEach {
                    it.state = AppSyncState.NOT_INSTALLED
                    it.statusMessage = ""
                    AppInventoryHelper.syncRemoteItemWithDevice(this@MainActivity, it)
                    notifyItemFull(it)
                }
                setOverallBanner("Đã dừng tiến trình cập nhật.", showProgress = false, showCancel = false)
            } finally {
                b.btnUpdateAll.text = getString(R.string.btn_update_all)
                refreshHeaderMetrics()
            }
        }
    }

    private fun stopAllTasks() {
        batchJob?.cancel()
        batchJob = null
        singleJobs.values.forEach { it.cancel() }
        singleJobs.clear()
        remoteAdapter.getItems().forEachIndexed { idx, item ->
            if (item.isBusy) {
                item.state = AppSyncState.NOT_INSTALLED
                item.statusMessage = ""
                AppInventoryHelper.syncRemoteItemWithDevice(this, item)
                remoteAdapter.notifyItemChanged(idx)
            }
        }
        b.btnUpdateAll.text = getString(R.string.btn_update_all)
        setOverallBanner("Đã hủy thao tác tải/cài đặt.", showProgress = false, showCancel = false)
    }

    private fun handleRemotePrimaryClick(item: RemoteAppItem) {
        cancelAutoCountdown()
        if (item.state == AppSyncState.DOWNLOADING) {
            singleJobs[item.packageName]?.cancel()
            batchJob?.cancel()
            return
        }
        if (item.isBusy) return
        if (batchJob?.isActive == true || singleJobs.values.any { it.isActive }) {
            toast("Đang có ứng dụng khác tải/cài đặt, vui lòng đợi xong hoặc bấm Hủy")
            return
        }

        val job = uiScope.launch {
            try {
                setOverallBanner("Đang tải ${item.name}...", progress = 0, showProgress = true, showCancel = true)
                val ok = downloadAndInstallSingle(item) { pct ->
                    b.progressOverall.isIndeterminate = false
                    b.progressOverall.progress = pct
                    b.tvOverallPercent.text = "$pct%"
                }
                val msg = if (ok) "Đã cài đặt xong ${item.name}!" else "Cài đặt ${item.name} thất bại."
                setOverallBanner(msg, progress = if (ok) 100 else 0, showProgress = ok, showCancel = false)
            } finally {
                singleJobs.remove(item.packageName)
                refreshHeaderMetrics()
            }
        }
        singleJobs[item.packageName] = job
    }

    private suspend fun downloadAndInstallSingle(
        item: RemoteAppItem,
        onPercentUpdate: (Int) -> Unit
    ): Boolean {
        var apkFile: java.io.File? = null
        return try {
            item.progressPercent = 0
            item.downloadedBytes = 0L
            item.totalBytes = 0L
            item.speedBytesPerSec = 0L
            item.statusMessage = ""
            updateItemState(item, AppSyncState.DOWNLOADING, "Đang kết nối máy chủ tải...")

            apkFile = ApkDownloader.downloadApk(
                context = this,
                url = item.apkUrl,
                safeFileName = "${item.packageName}_v${item.versionCode}",
                expectedSha256 = item.sha256
            ) { prog ->
                runOnUiThread {
                    if (!isDestroyed && item.state == AppSyncState.DOWNLOADING) {
                        item.progressPercent = prog.percent
                        item.downloadedBytes = prog.downloadedBytes
                        item.totalBytes = prog.totalBytes
                        item.speedBytesPerSec = prog.speedBytesPerSec
                        notifyItemProgress(item)
                        onPercentUpdate(prog.percent)
                    }
                }
            }

            updateItemState(item, AppSyncState.INSTALLING, "Đang cài đặt vào hệ thống...")
            onPercentUpdate(100)

            val result = SmartPackageInstaller.installApk(this, apkFile)
            when (result) {
                is PackageOpResult.Success -> {
                    AppInventoryHelper.evictIcon(item.packageName)
                    item.state = AppSyncState.INSTALLED_LATEST
                    withContext(Dispatchers.IO) {
                        AppInventoryHelper.syncRemoteItemWithDevice(this@MainActivity, item)
                    }
                    item.statusMessage = "Đã cài đặt thành công!"
                    notifyItemFull(item)
                    true
                }

                is PackageOpResult.Error -> {
                    updateItemState(item, AppSyncState.ERROR, result.message)
                    false
                }
            }
        } catch (e: CancellationException) {
            item.state = AppSyncState.NOT_INSTALLED
            AppInventoryHelper.syncRemoteItemWithDevice(this, item)
            item.statusMessage = ""
            notifyItemFull(item)
            throw e
        } catch (e: Exception) {
            updateItemState(item, AppSyncState.ERROR, e.message ?: "Lỗi tải file")
            false
        } finally {
            if (apkFile != null && apkFile.exists()) {
                val mode = SmartPackageInstaller.detectPrivilegeMode(this)
                if (mode.isSilent) {
                    apkFile.delete()
                }
            }
        }
    }

    private fun loadInstalledApps() {
        b.tvInstalledSummary.text = "Đang quét ứng dụng đã cài trên Android Box..."
        uiScope.launch {
            val list: List<InstalledAppItem> = AppInventoryHelper.getInstalledApps(
                this@MainActivity,
                includeSystemApps = showSystemApps
            )
            installedAdapter.submitList(list)
            val totalSize = list.sumOf { it.apkSizeBytes }
            b.tvInstalledSummary.text =
                "Tổng cộng: ${list.size} ứng dụng (${SystemToolsHelper.formatBytes(totalSize)})"
        }
    }

    private fun confirmAndUninstall(appName: String, targetPackage: String) {
        if (targetPackage == packageName) {
            toast("Không thể tự gỡ ứng dụng Update")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Gỡ bỏ ứng dụng")
            .setMessage("Bạn có chắc muốn gỡ bỏ \"$appName\" ($targetPackage) khỏi Android Box?")
            .setPositiveButton("Gỡ bỏ") { _, _ ->
                uiScope.launch {
                    val idx = remoteAdapter.findIndexByPackage(targetPackage)
                    val remoteItem = if (idx >= 0) remoteAdapter.getItems()[idx] else null
                    if (remoteItem != null) {
                        updateItemState(remoteItem, AppSyncState.UNINSTALLING, "Đang gỡ bỏ...")
                    }
                    setOverallBanner("Đang gỡ bỏ $appName...", indeterminate = true, showCancel = false)

                    val res = SmartPackageInstaller.uninstallApp(this@MainActivity, targetPackage)
                    when (res) {
                        is PackageOpResult.Success -> {
                            val mode = SmartPackageInstaller.detectPrivilegeMode(this@MainActivity)
                            val okMsg = if (mode.isSilent) "Đã gỡ bỏ $appName thành công" else "Đã mở hộp thoại gỡ $appName"
                            toast(okMsg)
                            setOverallBanner(okMsg, showProgress = false)
                            if (remoteItem != null) {
                                remoteItem.state = AppSyncState.NOT_INSTALLED
                                remoteItem.statusMessage = ""
                            }
                            AppInventoryHelper.evictIcon(targetPackage)
                            delay(400L)
                            syncAllRemoteItemsStatusAsync()
                        }

                        is PackageOpResult.Error -> {
                            toast(res.message)
                            setOverallBanner(res.message, showProgress = false)
                            if (remoteItem != null) {
                                updateItemState(remoteItem, AppSyncState.ERROR, res.message)
                            }
                        }
                    }
                    if (activeTab == 1) loadInstalledApps()
                    refreshHeaderMetrics()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val etUrl = view.findViewById<EditText>(R.id.etUpdateUrl)
        val etVoiceUrl = view.findViewById<EditText>(R.id.etVoiceUrl)
        val cbAuto = view.findViewById<CheckBox>(R.id.cbAutoUpdateOnLaunch)
        val cbVoice = view.findViewById<CheckBox>(R.id.cbVoiceBridgeEnabled)

        etUrl.setText(AppConfig.getUpdateJsonUrl(this))
        etVoiceUrl.setText(AppConfig.getVoiceJsonUrl(this))
        cbAuto.isChecked = AppConfig.isAutoUpdateEnabled(this)
        cbVoice.isChecked = AppConfig.isVoiceBridgeEnabled(this)

        AlertDialog.Builder(this)
            .setTitle("Cấu hình NTaudio Update & Voice")
            .setView(view)
            .setPositiveButton("Lưu & Tải lại") { _, _ ->
                val normalizedUpdate = GithubRepository.normalizeCatalogUrl(etUrl.text.toString())
                val normalizedVoice = GithubRepository.normalizeCatalogUrl(etVoiceUrl.text.toString())
                AppConfig.setUpdateJsonUrl(this, normalizedUpdate)
                AppConfig.setVoiceJsonUrl(this, normalizedVoice)
                AppConfig.setAutoUpdateEnabled(this, cbAuto.isChecked)
                AppConfig.setVoiceBridgeEnabled(this, cbVoice.isChecked)
                toast("Đã lưu cấu hình!")
                selectTab(0)
                loadGithubCatalog(allowAutoStart = false)
                uiScope.launch {
                    try { VoiceConfigRepository.syncFromGithub(this@MainActivity) } catch (_: Exception) {}
                }
            }
            .setNeutralButton("Khôi phục mặc định") { _, _ ->
                AppConfig.setUpdateJsonUrl(this, AppConfig.DEFAULT_UPDATE_JSON_URL)
                AppConfig.setVoiceJsonUrl(this, AppConfig.DEFAULT_VOICE_JSON_URL)
                AppConfig.setAutoUpdateEnabled(this, AppConfig.DEFAULT_AUTO_UPDATE_ON_LAUNCH)
                AppConfig.setVoiceBridgeEnabled(this, AppConfig.DEFAULT_VOICE_BRIDGE_ENABLED)
                toast("Đã khôi phục cấu hình mặc định")
                selectTab(0)
                loadGithubCatalog(allowAutoStart = false)
                uiScope.launch {
                    try { VoiceConfigRepository.syncFromGithub(this@MainActivity) } catch (_: Exception) {}
                }
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private suspend fun syncAllRemoteItemsStatusAsync() {
        val list = remoteAdapter.getItems().toList()
        if (list.isEmpty()) return
        val updatedIndices = withContext(Dispatchers.IO) {
            val changed = ArrayList<Int>()
            list.forEachIndexed { idx, item ->
                if (!item.isBusy) {
                    val prevCode = item.installedVersionCode
                    val prevState = item.state
                    AppInventoryHelper.syncRemoteItemWithDevice(this@MainActivity, item)
                    if (prevCode != item.installedVersionCode || prevState != item.state) {
                        changed.add(idx)
                    }
                }
            }
            changed
        }
        updatedIndices.forEach { idx ->
            if (idx < remoteAdapter.itemCount) {
                remoteAdapter.notifyItemChanged(idx)
            }
        }
    }

    private fun updateItemState(item: RemoteAppItem, newState: AppSyncState, msg: String = "") {
        item.state = newState
        item.statusMessage = msg
        notifyItemFull(item)
    }

    private fun notifyItemProgress(item: RemoteAppItem) {
        val idx = remoteAdapter.findIndexByPackage(item.packageName)
        if (idx >= 0) {
            remoteAdapter.notifyItemChanged(idx, RemoteAppAdapter.PAYLOAD_PROGRESS)
        }
    }

    private fun notifyItemFull(item: RemoteAppItem) {
        val idx = remoteAdapter.findIndexByPackage(item.packageName)
        if (idx >= 0) {
            remoteAdapter.notifyItemChanged(idx)
        }
    }

    private fun setOverallBanner(
        text: String,
        progress: Int = 0,
        indeterminate: Boolean = false,
        showProgress: Boolean = indeterminate,
        showCancel: Boolean = false
    ) {
        b.tvOverallStatus.text = text
        b.progressOverall.visibility = if (showProgress) View.VISIBLE else View.GONE
        b.progressOverall.isIndeterminate = indeterminate
        if (!indeterminate) {
            b.progressOverall.progress = progress
            b.tvOverallPercent.text = if (showProgress) "$progress%" else ""
        } else {
            b.tvOverallPercent.text = ""
        }
        b.btnCancelBatch.visibility = if (showCancel) View.VISIBLE else View.GONE
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
