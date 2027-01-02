package com.ntaudio.updater.voice

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ntaudio.updater.AppConfig
import com.ntaudio.updater.audio.AudioBoostManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class KatnissVoiceService : AccessibilityService() {

    companion object {
        @Volatile
        var isServiceConnected: Boolean = false
            private set

        @Volatile
        var lastHeardText: String = ""
            private set

        @Volatile
        var lastActionSummary: String = ""
            private set

        @Volatile
        var lastActionTimestamp: Long = 0L
            private set

        @Volatile
        var lastForegroundAppPackage: String = ""
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var pendingRunnable: Runnable? = null
    private var lastCandidateText: String = ""
    private var lastEventTimeMs: Long = 0L
    private var lastTriggeredTimeMs: Long = 0L
    private var lastTriggeredNormalized: String = ""
    private var karaokeAccelerated: Boolean = false
    private var lastDispatchedWasKaraoke: Boolean = false

    // Cửa sổ dọn dẹp overlay phản hồi trễ của Katniss ("Không tìm thấy kênh"...) sau khi đã thực thi lệnh
    private var suppressKatnissUntilMs: Long = 0L
    private var lastSuppressDismissMs: Long = 0L
    private var suppressDismissCount: Int = 0
    private var activeAudioFocusRequest: AudioFocusRequest? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        isServiceConnected = true
        seedCurrentForegroundApp()
        AudioBoostManager.apply(applicationContext)
        serviceScope.launch {
            try {
                VoiceConfigRepository.syncFromGithub(applicationContext)
            } catch (_: Exception) {
                VoiceConfigRepository.getCurrentConfig(applicationContext)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isServiceConnected = false
        pendingRunnable?.let { handler.removeCallbacks(it) }
        abandonTransientAudioFocus()
        serviceScope.cancel()
    }

    override fun onInterrupt() {
        pendingRunnable?.let { handler.removeCallbacks(it) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!AppConfig.isVoiceBridgeEnabled(this)) return

        val pkg = event.packageName?.toString() ?: return
        val config = VoiceConfigRepository.getCurrentConfig(this)

        // Ghi nhớ ứng dụng thật đang mở trước khi Katniss bật lên (để biết đang ở trong NT Karaoke hay không)
        trackForegroundApp(event, pkg, config)

        if (!config.enabled || pkg !in config.katnissPackages) {
            // Nếu Katniss vừa kịp mở YouTube trễ ngay sau khi ta đã chuyển câu nói vào NT Karaoke -> đưa NT Karaoke lại trước mặt
            if (lastDispatchedWasKaraoke &&
                pkg == "com.google.android.youtube.tv" &&
                System.currentTimeMillis() < suppressKatnissUntilMs
            ) {
                lastDispatchedWasKaraoke = false
                bringKaraokeBackToFront()
            }
            return
        }

        val now = System.currentTimeMillis()

        // Nếu đang trong cửa sổ chặn phản hồi trễ của Katniss ("Không tìm thấy kênh") -> tự đóng overlay Katniss an toàn
        if (now < suppressKatnissUntilMs) {
            if (suppressDismissCount < 4 && now - lastSuppressDismissMs >= 260L) {
                val katnissFocused = isKatnissFocusedWindow(config)
                if (katnissFocused || isKatnissOverlayActive(config)) {
                    lastSuppressDismissMs = now
                    suppressDismissCount++
                    dismissKatnissOverlay(sendBack = katnissFocused)
                }
            }
            return
        }

        // Phiên giọng nói mới sau hơn 2.5 giây -> reset lastCandidateText để nói lại cùng 1 kênh/bài vẫn ăn
        if (now - lastEventTimeMs > 2500L) {
            lastCandidateText = ""
            karaokeAccelerated = false
        }
        lastEventTimeMs = now

        val candidate = extractBestKatnissText(event, config) ?: return
        if (VoiceCommandMatcher.isLikelyKatnissUiPrompt(candidate)) return

        val inKaraoke = AppConfig.isKaraokeVoiceForwardEnabled(this) && isKaraokeUnderlying(config)
        val norm = VoiceCommandMatcher.normalizeKeepAccents(candidate)
        if (norm.isEmpty()) return

        if (norm == lastCandidateText) {
            // Nếu đang ở trong NT Karaoke và Katniss vừa chuyển sang trạng thái loading (đã chốt xong câu nói) -> tăng tốc ngay!
            if (inKaraoke && !karaokeAccelerated && pendingRunnable != null && isKatnissLoadingState(config)) {
                karaokeAccelerated = true
                pendingRunnable?.let { handler.removeCallbacks(it) }
                val fastRunnable = Runnable {
                    processSettledSpeech(candidate, config, inKaraoke)
                }
                pendingRunnable = fastRunnable
                handler.postDelayed(fastRunnable, 110L)
            }
            return
        }

        lastCandidateText = norm
        lastHeardText = candidate
        karaokeAccelerated = false

        // Nếu đã khớp ngay 1 lệnh tường minh (vd: VTV1, HTV7, mở tivi...) -> cắt nhanh để chặn Katniss trước khi hỏi server!
        val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
        val disabledRules = AppConfig.getDisabledVoiceRules(this)
        val quickMatch = VoiceCommandMatcher.match(candidate, config, disabledGroups, disabledRules)
        val delayMs = when {
            quickMatch != null && !quickMatch.displayTitle.startsWith("Mở kênh ") ->
                config.settleDelayMs.coerceAtMost(260L)
            inKaraoke -> {
                if (isKatnissLoadingState(config)) {
                    karaokeAccelerated = true
                    110L
                } else {
                    520L
                }
            }
            else ->
                config.settleDelayMs.coerceAtLeast(420L)
        }

        pendingRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            processSettledSpeech(candidate, config, inKaraoke)
        }
        pendingRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun processSettledSpeech(
        spokenText: String,
        config: VoiceBridgeConfig,
        inKaraokeHint: Boolean
    ) {
        val now = System.currentTimeMillis()
        val norm = VoiceCommandMatcher.normalizeKeepAccents(spokenText)
        if (now - lastTriggeredTimeMs < config.cooldownMs && norm == lastTriggeredNormalized) {
            return
        }

        val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
        val disabledRules = AppConfig.getDisabledVoiceRules(this)
        var matched = VoiceCommandMatcher.match(spokenText, config, disabledGroups, disabledRules)
        var isKaraokeForward = false

        if (matched == null &&
            AppConfig.isKaraokeVoiceForwardEnabled(this) &&
            (inKaraokeHint || isKaraokeUnderlying(config)) &&
            spokenText.trim().length >= 2
        ) {
            val cleanQuery = spokenText.trim()
            val karaokeRule = VoiceCommandRule(
                name = "Tìm bài: $cleanQuery",
                keywords = emptyList(),
                action = "karaoke_search",
                packageName = AppConfig.PACKAGE_NT_KARAOKE,
                intentAction = AppConfig.ACTION_KARAOKE_VOICE_QUERY,
                query = cleanQuery,
                closeKatniss = true
            )
            matched = MatchedVoiceAction(
                displayTitle = "NT Karaoke: $cleanQuery",
                rule = karaokeRule,
                resolvedQuery = cleanQuery
            )
            isKaraokeForward = true
        }

        if (matched == null) return

        lastTriggeredTimeMs = now
        lastTriggeredNormalized = norm
        lastCandidateText = ""
        karaokeAccelerated = false
        lastDispatchedWasKaraoke = isKaraokeForward

        if (matched.rule.closeKatniss) {
            // Kích hoạt cửa sổ dọn dẹp overlay Katniss 3.5 giây (dập tắt bảng phản hồi trễ của Katniss)
            suppressKatnissUntilMs = now + 3500L
            lastSuppressDismissMs = now
            suppressDismissCount = 0

            // 1. Giật AudioFocus tạm 900ms để ngắt ngay giọng đọc TTS của Katniss
            muteKatnissTtsBriefly()

            // 2. Hủy ngay phiên Katniss đang focus (trước khi mở app đích)
            dismissKatnissOverlay(sendBack = isKatnissFocusedWindow(config))

            // 3. Nếu sau 80ms Katniss vẫn còn focus -> bấm BACK thêm 1 nhịp trước khi mở app/kênh đích
            handler.postDelayed({
                if (isKatnissFocusedWindow(config)) {
                    dismissKatnissOverlay(sendBack = true)
                }
            }, 80L)

            // 4. Mở app / chuyển kênh / tìm bài Karaoke đích ngay sau 140ms
            val finalMatch = matched
            handler.postDelayed({
                val (_, summary) = VoiceActionExecutor.execute(this, finalMatch)
                lastActionSummary = "${finalMatch.displayTitle} ($summary)"
                lastActionTimestamp = System.currentTimeMillis()
            }, 140L)

            // 5. Hậu kiểm sau 500ms & 1200ms: chỉ gửi BACK nếu Katniss thật sự đang cướp focus
            schedulePostCleanupCheck(config, 500L)
            schedulePostCleanupCheck(config, 1200L)
        } else {
            val (_, summary) = VoiceActionExecutor.execute(this, matched)
            lastActionSummary = "${matched.displayTitle} ($summary)"
            lastActionTimestamp = System.currentTimeMillis()
        }
    }

    private fun seedCurrentForegroundApp() {
        val config = VoiceConfigRepository.getCurrentConfig(this)
        try {
            val active = rootInActiveWindow
            if (active != null) {
                val p = active.packageName?.toString()
                @Suppress("DEPRECATION")
                active.recycle()
                if (!p.isNullOrBlank() && isTrackableAppPackage(p, config)) {
                    lastForegroundAppPackage = p
                    return
                }
            }
            val winList = windows ?: return
            for (win in winList.sortedByDescending { it.layer }) {
                if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val r = win.root ?: continue
                val p = r.packageName?.toString()
                @Suppress("DEPRECATION")
                r.recycle()
                if (!p.isNullOrBlank() && isTrackableAppPackage(p, config)) {
                    lastForegroundAppPackage = p
                    return
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun isTrackableAppPackage(pkg: String, config: VoiceBridgeConfig): Boolean {
        if (pkg in config.katnissPackages) return false
        if (pkg == "com.android.systemui" || pkg == "android") return false
        if (pkg.contains("inputmethod", ignoreCase = true) || pkg.contains("latinime", ignoreCase = true)) return false
        return true
    }

    private fun trackForegroundApp(event: AccessibilityEvent, pkg: String, config: VoiceBridgeConfig) {
        if (!isTrackableAppPackage(pkg, config)) return
        val cls = event.className?.toString().orEmpty()
        if (cls.contains("Toast", ignoreCase = true)) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastForegroundAppPackage = pkg
        } else if (lastForegroundAppPackage.isEmpty() && event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            lastForegroundAppPackage = pkg
        }
    }

    private fun isKaraokeUnderlying(config: VoiceBridgeConfig): Boolean {
        try {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                val sorted = winList.sortedByDescending { it.layer }
                for (win in sorted) {
                    if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val root = win.root ?: continue
                    val pkg = root.packageName?.toString()
                    @Suppress("DEPRECATION")
                    root.recycle()
                    if (pkg.isNullOrBlank()) continue
                    if (pkg in config.katnissPackages || pkg == "com.android.systemui" || pkg == "android") {
                        continue
                    }
                    return pkg == AppConfig.PACKAGE_NT_KARAOKE
                }
            }
        } catch (_: Exception) {
        }
        return lastForegroundAppPackage == AppConfig.PACKAGE_NT_KARAOKE
    }

    private fun findKatnissRoot(config: VoiceBridgeConfig): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null) {
            val activePkg = active.packageName?.toString()
            if (activePkg != null && activePkg in config.katnissPackages) {
                return active
            }
            @Suppress("DEPRECATION")
            active.recycle()
        }
        return try {
            val winList = windows ?: return null
            val sorted = winList.sortedByDescending { it.layer }
            for (win in sorted) {
                val r = win.root ?: continue
                val p = r.packageName?.toString()
                if (p != null && p in config.katnissPackages) {
                    return r
                }
                @Suppress("DEPRECATION")
                r.recycle()
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun isKatnissLoadingState(config: VoiceBridgeConfig): Boolean {
        val root = findKatnissRoot(config) ?: return false
        return try {
            val loadingIds = listOf(
                "com.google.android.katniss:id/on_search_loading",
                "com.google.android.katniss:id/on_search_loading_spinner",
                "com.google.android.katniss:id/transcription_waiting_for_results",
                "com.google.android.katniss:id/text_response_content"
            )
            var found = false
            for (id in loadingIds) {
                val nodes = try {
                    root.findAccessibilityNodeInfosByViewId(id)
                } catch (_: Exception) {
                    null
                }
                if (!nodes.isNullOrEmpty()) {
                    for (n in nodes) {
                        if (n.isVisibleToUser) found = true
                        @Suppress("DEPRECATION")
                        n.recycle()
                    }
                    if (found) break
                }
            }
            found
        } catch (_: Exception) {
            false
        } finally {
            @Suppress("DEPRECATION")
            root.recycle()
        }
    }

    private fun bringKaraokeBackToFront() {
        try {
            val intent = Intent().apply {
                setClassName(AppConfig.PACKAGE_NT_KARAOKE, "com.ntaudio.ntkaraoke.ui.MainActivity")
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun schedulePostCleanupCheck(config: VoiceBridgeConfig, delayMs: Long) {
        handler.postDelayed({
            val katnissFocused = isKatnissFocusedWindow(config)
            if (katnissFocused || isKatnissOverlayActive(config)) {
                dismissKatnissOverlay(sendBack = katnissFocused)
            }
        }, delayMs)
    }

    private fun isKatnissFocusedWindow(config: VoiceBridgeConfig): Boolean {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            val rootPkg = activeRoot.packageName?.toString()
            @Suppress("DEPRECATION")
            activeRoot.recycle()
            if (rootPkg != null && rootPkg in config.katnissPackages) {
                return true
            }
        }
        return try {
            val winList = windows ?: return false
            for (win in winList) {
                if (!win.isFocused) continue
                val r = win.root ?: continue
                val p = r.packageName?.toString()
                @Suppress("DEPRECATION")
                r.recycle()
                if (p != null && p in config.katnissPackages) {
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun isKatnissOverlayActive(config: VoiceBridgeConfig): Boolean {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            val rootPkg = activeRoot.packageName?.toString()
            @Suppress("DEPRECATION")
            activeRoot.recycle()
            if (rootPkg != null && rootPkg in config.katnissPackages) {
                return true
            }
        }
        return try {
            val winList = windows ?: return false
            for (win in winList) {
                val r = win.root ?: continue
                val p = r.packageName?.toString()
                @Suppress("DEPRECATION")
                r.recycle()
                if (p != null && p in config.katnissPackages) {
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun dismissKatnissOverlay(sendBack: Boolean) {
        if (sendBack) {
            try {
                performGlobalAction(GLOBAL_ACTION_BACK)
            } catch (_: Exception) {
            }
        }
        try {
            @Suppress("DEPRECATION")
            sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))
        } catch (_: Exception) {
        }
    }

    private fun muteKatnissTtsBriefly() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            abandonTransientAudioFocus()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { }
                .build()
            activeAudioFocusRequest = req
            am.requestAudioFocus(req)
            handler.postDelayed({ abandonTransientAudioFocus() }, 900L)
        } catch (_: Exception) {
        }
    }

    private fun abandonTransientAudioFocus() {
        try {
            val req = activeAudioFocusRequest ?: return
            activeAudioFocusRequest = null
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
    }

    private val katnissSpokenViewIds = listOf(
        "com.google.android.katniss:id/user_query",
        "com.google.android.katniss:id/spoken_text",
        "com.google.android.katniss:id/lb_search_text_editor",
        "com.google.android.katniss:id/search_src_text",
        "com.google.android.katniss:id/search_box",
        "com.google.android.katniss:id/remote_input_text",
        "com.google.android.googlequicksearchbox:id/user_query",
        "com.google.android.googlequicksearchbox:id/spoken_text",
        "com.google.android.googlequicksearchbox:id/search_box",
        "com.google.android.googlequicksearchbox:id/search_src_text"
    )

    private fun extractBestKatnissText(event: AccessibilityEvent, config: VoiceBridgeConfig): String? {
        val spokenFromQueryView = ArrayList<String>()

        // 0. Kiểm tra trực tiếp event.source nếu chính node phát sự kiện là ô user_query / spoken_text
        val src = event.source
        if (src != null) {
            try {
                val srcId = src.viewIdResourceName
                if (srcId != null && srcId in katnissSpokenViewIds) {
                    val t = src.text?.toString()?.trim().orEmpty()
                    if (t.length in 2..90 && !VoiceCommandMatcher.isLikelyKatnissUiPrompt(t)) {
                        spokenFromQueryView.add(t)
                    }
                }
            } finally {
                @Suppress("DEPRECATION")
                src.recycle()
            }
        }

        val root = findKatnissRoot(config)
        if (root != null) {
            try {
                // 1. Ưu tiên tuyệt đối: chỉ đọc đúng ô câu nói của người dùng (tránh đọc nhầm thẻ kết quả YouTube/FAPtv)
                for (viewId in katnissSpokenViewIds) {
                    val nodes = try {
                        root.findAccessibilityNodeInfosByViewId(viewId)
                    } catch (_: Exception) {
                        null
                    }
                    if (!nodes.isNullOrEmpty()) {
                        for (n in nodes) {
                            try {
                                val t = n.text?.toString()?.trim().orEmpty()
                                if (t.length in 2..90 && !VoiceCommandMatcher.isLikelyKatnissUiPrompt(t)) {
                                    if (!spokenFromQueryView.contains(t)) {
                                        spokenFromQueryView.add(t)
                                    }
                                }
                            } finally {
                                @Suppress("DEPRECATION")
                                n.recycle()
                            }
                        }
                    }
                }

                if (spokenFromQueryView.isNotEmpty()) {
                    val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
                    val disabledRules = AppConfig.getDisabledVoiceRules(this)
                    for (text in spokenFromQueryView) {
                        if (VoiceCommandMatcher.match(text, config, disabledGroups, disabledRules) != null) {
                            return text
                        }
                    }
                    return spokenFromQueryView.firstOrNull()
                }

                // 2. Dự phòng cho bản Katniss khác không dùng viewId chuẩn:
                // chỉ quét phần header, BỎ QUA danh sách thẻ kết quả (RecyclerView / GridView / suggestions)
                val collected = ArrayList<String>()
                if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
                    event.text?.forEach { cs ->
                        val s = cs?.toString()?.trim().orEmpty()
                        if (s.length in 2..90 && !VoiceCommandMatcher.isLikelyKatnissUiPrompt(s)) {
                            collected.add(s)
                        }
                    }
                }
                collectNonResultNodeTexts(root, collected, depth = 0)
                if (collected.isEmpty()) return null

                val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
                val disabledRules = AppConfig.getDisabledVoiceRules(this)
                for (text in collected) {
                    if (VoiceCommandMatcher.match(text, config, disabledGroups, disabledRules) != null) {
                        return text
                    }
                }
                return collected.firstOrNull()
            } finally {
                @Suppress("DEPRECATION")
                root.recycle()
            }
        }

        return spokenFromQueryView.firstOrNull()
    }

    private fun collectNonResultNodeTexts(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (depth > 6 || out.size >= 8) return
        val cls = node.className?.toString().orEmpty()
        val viewId = node.viewIdResourceName.orEmpty()
        if (cls.contains("RecyclerView", ignoreCase = true) ||
            cls.contains("GridView", ignoreCase = true) ||
            cls.contains("ListView", ignoreCase = true) ||
            viewId.contains("result", ignoreCase = true) ||
            viewId.contains("suggestion", ignoreCase = true) ||
            viewId.contains("card", ignoreCase = true) ||
            viewId.contains("carousel", ignoreCase = true)
        ) {
            return
        }

        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrEmpty() && txt.length in 2..90 && !VoiceCommandMatcher.isLikelyKatnissUiPrompt(txt)) {
            if (!out.contains(txt)) {
                out.add(txt)
            }
        }
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            try {
                collectNonResultNodeTexts(child, out, depth + 1)
            } finally {
                @Suppress("DEPRECATION")
                child.recycle()
            }
        }
    }
}
