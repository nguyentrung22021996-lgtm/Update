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
import com.ntaudio.updater.AppConfig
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
    }

    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var pendingRunnable: Runnable? = null
    private var lastCandidateText: String = ""
    private var lastEventTimeMs: Long = 0L
    private var lastTriggeredTimeMs: Long = 0L
    private var lastTriggeredNormalized: String = ""

    // Cửa sổ dọn dẹp overlay phản hồi trễ của Katniss ("Không tìm thấy kênh"...) sau khi đã thực thi lệnh
    private var suppressKatnissUntilMs: Long = 0L
    private var lastSuppressDismissMs: Long = 0L
    private var suppressDismissCount: Int = 0
    private var activeAudioFocusRequest: AudioFocusRequest? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        isServiceConnected = true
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
        if (!config.enabled || pkg !in config.katnissPackages) return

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

        // Phiên giọng nói mới sau hơn 2.5 giây -> reset lastCandidateText để nói lại cùng 1 kênh vẫn ăn
        if (now - lastEventTimeMs > 2500L) {
            lastCandidateText = ""
        }
        lastEventTimeMs = now

        val candidate = extractBestKatnissText(event, config) ?: return
        if (VoiceCommandMatcher.isLikelyKatnissUiPrompt(candidate)) return

        val norm = VoiceCommandMatcher.normalizeKeepAccents(candidate)
        if (norm.isEmpty() || norm == lastCandidateText) return
        lastCandidateText = norm
        lastHeardText = candidate

        // Nếu đã khớp ngay 1 lệnh tường minh (vd: VTV1, HTV7, mở tivi...) -> cắt nhanh để chặn Katniss trước khi hỏi server!
        val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
        val disabledRules = AppConfig.getDisabledVoiceRules(this)
        val quickMatch = VoiceCommandMatcher.match(candidate, config, disabledGroups, disabledRules)
        val delayMs = when {
            quickMatch != null && !quickMatch.displayTitle.startsWith("Mở kênh ") ->
                config.settleDelayMs.coerceAtMost(260L)
            else ->
                config.settleDelayMs.coerceAtLeast(420L)
        }

        pendingRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            processSettledSpeech(candidate, config)
        }
        pendingRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun processSettledSpeech(spokenText: String, config: VoiceBridgeConfig) {
        val now = System.currentTimeMillis()
        val norm = VoiceCommandMatcher.normalizeKeepAccents(spokenText)
        if (now - lastTriggeredTimeMs < config.cooldownMs && norm == lastTriggeredNormalized) {
            return
        }

        val disabledGroups = AppConfig.getDisabledVoiceGroups(this)
        val disabledRules = AppConfig.getDisabledVoiceRules(this)
        val matched = VoiceCommandMatcher.match(spokenText, config, disabledGroups, disabledRules) ?: return
        lastTriggeredTimeMs = now
        lastTriggeredNormalized = norm
        lastCandidateText = ""

        if (matched.rule.closeKatniss) {
            // Kích hoạt cửa sổ dọn dẹp overlay Katniss 3.5 giây (dập tắt bảng "Không tìm thấy kênh" nếu Google trả về trễ)
            suppressKatnissUntilMs = now + 3500L
            lastSuppressDismissMs = now
            suppressDismissCount = 0

            // 1. Giật AudioFocus tạm 900ms để ngắt ngay giọng đọc TTS "Không tìm thấy kênh" của Katniss
            muteKatnissTtsBriefly()

            // 2. Hủy ngay phiên Katniss đang focus (trước khi mở app đích)
            dismissKatnissOverlay(sendBack = isKatnissFocusedWindow(config))

            // 3. Nếu sau 80ms Katniss vẫn còn focus -> bấm BACK thêm 1 nhịp trước khi mở app/kênh đích
            handler.postDelayed({
                if (isKatnissFocusedWindow(config)) {
                    dismissKatnissOverlay(sendBack = true)
                }
            }, 80L)

            // 4. Mở app / chuyển kênh đích ngay sau 140ms
            handler.postDelayed({
                val (_, summary) = VoiceActionExecutor.execute(this, matched)
                lastActionSummary = "${matched.displayTitle} ($summary)"
                lastActionTimestamp = System.currentTimeMillis()
            }, 140L)

            // 5. Hậu kiểm sau 500ms & 1200ms: chỉ gửi BACK nếu Katniss thật sự đang cướp focus (không bao giờ bấm BACK nhầm vào TVPlus!)
            schedulePostCleanupCheck(config, 500L)
            schedulePostCleanupCheck(config, 1200L)
        } else {
            val (_, summary) = VoiceActionExecutor.execute(this, matched)
            lastActionSummary = "${matched.displayTitle} ($summary)"
            lastActionTimestamp = System.currentTimeMillis()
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
        val root = rootInActiveWindow
        val spokenFromQueryView = ArrayList<String>()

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

        return null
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
