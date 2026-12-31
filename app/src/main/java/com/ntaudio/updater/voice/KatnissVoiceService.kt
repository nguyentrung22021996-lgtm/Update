package com.ntaudio.updater.voice

import android.accessibilityservice.AccessibilityService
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
    private var lastTriggeredTimeMs: Long = 0L
    private var lastTriggeredNormalized: String = ""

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

        val candidate = extractBestKatnissText(event) ?: return
        if (VoiceCommandMatcher.isLikelyKatnissUiPrompt(candidate)) return

        val norm = VoiceCommandMatcher.normalizeKeepAccents(candidate)
        if (norm.isEmpty() || norm == lastCandidateText) return
        lastCandidateText = norm
        lastHeardText = candidate

        pendingRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            processSettledSpeech(candidate, config)
        }
        pendingRunnable = runnable
        handler.postDelayed(runnable, config.settleDelayMs)
    }

    private fun processSettledSpeech(spokenText: String, config: VoiceBridgeConfig) {
        val now = System.currentTimeMillis()
        val norm = VoiceCommandMatcher.normalizeKeepAccents(spokenText)
        if (now - lastTriggeredTimeMs < config.cooldownMs && norm == lastTriggeredNormalized) {
            return
        }

        val matched = VoiceCommandMatcher.match(spokenText, config) ?: return
        lastTriggeredTimeMs = now
        lastTriggeredNormalized = norm

        if (matched.rule.closeKatniss) {
            try {
                performGlobalAction(GLOBAL_ACTION_BACK)
            } catch (_: Exception) {
            }
            handler.postDelayed({
                val (_, summary) = VoiceActionExecutor.execute(this, matched)
                lastActionSummary = "${matched.displayTitle} ($summary)"
                lastActionTimestamp = System.currentTimeMillis()
            }, 130L)
        } else {
            val (_, summary) = VoiceActionExecutor.execute(this, matched)
            lastActionSummary = "${matched.displayTitle} ($summary)"
            lastActionTimestamp = System.currentTimeMillis()
        }
    }

    private fun extractBestKatnissText(event: AccessibilityEvent): String? {
        val collected = ArrayList<String>()

        event.text?.forEach { cs ->
            val s = cs?.toString()?.trim().orEmpty()
            if (s.length in 2..90 && !VoiceCommandMatcher.isLikelyKatnissUiPrompt(s)) {
                collected.add(s)
            }
        }

        val root = rootInActiveWindow
        if (root != null) {
            try {
                collectNodeTexts(root, collected, depth = 0)
            } finally {
                @Suppress("DEPRECATION")
                root.recycle()
            }
        }

        if (collected.isEmpty()) return null
        // Ưu tiên chuỗi khớp lệnh trực tiếp nếu có, nếu không lấy chuỗi cuối/dài hợp lý nhất
        val config = VoiceConfigRepository.getCurrentConfig(this)
        for (text in collected) {
            if (VoiceCommandMatcher.match(text, config) != null) {
                return text
            }
        }
        return collected.lastOrNull()
    }

    private fun collectNodeTexts(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
        if (depth > 8 || out.size >= 24) return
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
                collectNodeTexts(child, out, depth + 1)
            } finally {
                @Suppress("DEPRECATION")
                child.recycle()
            }
        }
    }
}
