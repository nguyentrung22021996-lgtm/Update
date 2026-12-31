package com.ntaudio.updater.voice

import com.ntaudio.updater.AppConfig
import java.text.Normalizer
import java.util.Locale

data class MatchedVoiceAction(
    val displayTitle: String,
    val rule: VoiceCommandRule,
    val resolvedQuery: String = rule.query
)

object VoiceCommandMatcher {

    fun getGroupKey(rule: VoiceCommandRule): String {
        return when {
            rule.packageName.isNotBlank() -> rule.packageName
            rule.action == "system" -> AppConfig.GROUP_SYSTEM
            else -> "custom:${rule.action}"
        }
    }

    fun getRuleId(rule: VoiceCommandRule): String =
        "${rule.action}|${rule.packageName}|${rule.name}"

    private val spaceRegex = Regex("\\s+")
    private val punctRegex = Regex("[.,!?;:\"'()\\[\\]{}…·•]+")
    private val accentRegex = Regex("\\p{InCombiningDiacriticalMarks}+")

    private val katnissUiNoise = setOf(
        "đang nghe",
        "dang nghe",
        "listening",
        "speak now",
        "try saying",
        "thử nói",
        "thu noi",
        "hãy thử nói",
        "hay thu noi",
        "nói để tìm kiếm",
        "noi de tim kiem",
        "bạn có thể nói gì",
        "ban co the noi gi",
        "trợ lý google",
        "tro ly google",
        "google assistant",
        "tìm kiếm",
        "tim kiem",
        "search"
    )

    fun normalizeKeepAccents(raw: String): String {
        val cleaned = punctRegex.replace(raw.lowercase(Locale.ROOT), " ")
        return spaceRegex.replace(cleaned, " ").trim()
    }

    fun stripVietnameseAccents(raw: String): String {
        val normalized = Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        val noMarks = accentRegex.replace(normalized, "")
            .replace('đ', 'd')
        val cleaned = punctRegex.replace(noMarks, " ")
        return spaceRegex.replace(cleaned, " ").trim()
    }

    fun isLikelyKatnissUiPrompt(rawText: String): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.length < 2 || trimmed.length > 90) return true
        val norm = normalizeKeepAccents(trimmed)
        if (norm.isEmpty()) return true
        if (norm in katnissUiNoise) return true
        if (norm.startsWith("thử nói ") ||
            norm.startsWith("hãy thử nói ") ||
            norm.startsWith("try saying ") ||
            norm.contains("không tìm thấy kênh") ||
            norm.contains("khong tim thay kenh") ||
            norm.contains("rất tiếc") ||
            norm.contains("sorry")
        ) {
            return true
        }
        return false
    }

    fun match(
        rawSpokenText: String,
        config: VoiceBridgeConfig,
        disabledGroups: Set<String> = emptySet(),
        disabledRules: Set<String> = emptySet()
    ): MatchedVoiceAction? {
        if (!config.enabled) return null
        if (isLikelyKatnissUiPrompt(rawSpokenText)) return null

        val spokenKeep = normalizeKeepAccents(rawSpokenText)
        val spokenAscii = stripVietnameseAccents(rawSpokenText)

        // 1. Ưu tiên kiểm tra danh sách commands tường minh (ưu tiên từ khóa dài nhất để VTV10 khớp trước VTV1)
        var bestRule: VoiceCommandRule? = null
        var bestScore = -1

        for (rule in config.commands) {
            if (getGroupKey(rule) in disabledGroups) continue
            if (getRuleId(rule) in disabledRules) continue

            for (kw in rule.keywords) {
                val kwKeep = normalizeKeepAccents(kw)
                val kwAscii = stripVietnameseAccents(kw)
                if (kwKeep.isEmpty()) continue

                val matched = when (rule.matchMode) {
                    "exact" -> spokenKeep == kwKeep || spokenAscii == kwAscii
                    "starts_with" -> spokenKeep.startsWith(kwKeep) || spokenAscii.startsWith(kwAscii)
                    "regex" -> try {
                        Regex(kw, RegexOption.IGNORE_CASE).containsMatchIn(spokenKeep)
                    } catch (_: Exception) {
                        false
                    }
                    else -> containsTokenOrPhrase(spokenKeep, kwKeep) || containsTokenOrPhrase(spokenAscii, kwAscii)
                }

                if (matched && kwKeep.length > bestScore) {
                    bestScore = kwKeep.length
                    bestRule = rule
                }
            }
        }

        if (bestRule != null) {
            return MatchedVoiceAction(
                displayTitle = bestRule.name,
                rule = bestRule,
                resolvedQuery = bestRule.query.ifBlank { rawSpokenText.trim() }
            )
        }

        // 2. Luật gọi kênh động: "mở kênh <tên kênh bất kỳ>" -> gửi thẳng sang app TV đích
        val chRule = config.channelRule
        if (chRule.enabled &&
            chRule.targetPackage.isNotBlank() &&
            AppConfig.RULE_CHANNEL_DYNAMIC !in disabledRules &&
            chRule.targetPackage !in disabledGroups
        ) {
            val sortedPrefixes = chRule.prefixes.sortedByDescending { it.length }
            for (prefix in sortedPrefixes) {
                val pKeep = normalizeKeepAccents(prefix)
                val pAscii = stripVietnameseAccents(prefix)
                if (pKeep.isEmpty()) continue

                val extracted = when {
                    spokenKeep.startsWith("$pKeep ") -> spokenKeep.removePrefix("$pKeep ").trim()
                    spokenAscii.startsWith("$pAscii ") -> spokenAscii.removePrefix("$pAscii ").trim()
                    else -> null
                }

                if (!extracted.isNullOrBlank()) {
                    val channelName = normalizeChannelName(extracted, chRule.aliases)
                    if (channelName.isNotBlank()) {
                        val dynamicRule = VoiceCommandRule(
                            name = "Kênh $channelName",
                            keywords = listOf(prefix),
                            matchMode = "starts_with",
                            action = chRule.action,
                            packageName = chRule.targetPackage,
                            query = channelName,
                            closeKatniss = true
                        )
                        return MatchedVoiceAction(
                            displayTitle = "Mở kênh $channelName",
                            rule = dynamicRule,
                            resolvedQuery = channelName
                        )
                    }
                }
            }
        }

        return null
    }

    private fun containsTokenOrPhrase(haystack: String, needle: String): Boolean {
        val idx = haystack.indexOf(needle)
        if (idx < 0) return false
        val startOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val endIdx = idx + needle.length
        val endOk = endIdx == haystack.length || !haystack[endIdx].isLetterOrDigit()
        return startOk && endOk
    }

    private fun normalizeChannelName(rawChannel: String, aliases: Map<String, String>): String {
        var text = normalizeKeepAccents(rawChannel)
        var textAscii = stripVietnameseAccents(rawChannel)

        for ((from, to) in aliases) {
            val fKeep = normalizeKeepAccents(from)
            val fAscii = stripVietnameseAccents(from)
            if (fKeep.isNotEmpty() && text.contains(fKeep)) {
                text = text.replace(fKeep, to)
                textAscii = stripVietnameseAccents(text)
            } else if (fAscii.isNotEmpty() && textAscii.contains(fAscii)) {
                text = textAscii.replace(fAscii, to)
                textAscii = text
            }
        }

        // Gộp "vtv 1" -> "VTV1", "htv 7" -> "HTV7", "thvl 1" -> "THVL1", "vtc 1" -> "VTC1"
        val compact = Regex("\\b(vtv|htv|htvc|thvl|vtc|sctv|vtvcab|k\\+|hanoi)\\s+(\\d+)\\b", RegexOption.IGNORE_CASE)
            .replace(text) { m -> "${m.groupValues[1].uppercase(Locale.ROOT)}${m.groupValues[2]}" }

        return compact.trim()
    }
}
