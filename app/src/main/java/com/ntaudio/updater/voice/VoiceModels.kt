package com.ntaudio.updater.voice

import android.content.Context
import com.ntaudio.updater.AppConfig
import com.ntaudio.updater.core.GithubRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class VoiceCommandRule(
    val name: String,
    val keywords: List<String>,
    val matchMode: String = "contains", // contains, exact, starts_with, regex
    val action: String = "open_app",    // open_app, media_search, deep_link, intent, broadcast, system
    val packageName: String = "",
    val activityName: String = "",
    val intentAction: String = "",
    val uri: String = "",
    val query: String = "",
    val systemCommand: String = "",
    val extras: Map<String, String> = emptyMap(),
    val closeKatniss: Boolean = true
)

data class ChannelRuleConfig(
    val enabled: Boolean = true,
    val prefixes: List<String> = listOf("mở kênh", "xem kênh", "chuyển kênh", "bật kênh", "kênh"),
    val targetPackage: String = "com.apptv.tvplus",
    val action: String = "media_search",
    val aliases: Map<String, String> = emptyMap()
)

data class VoiceBridgeConfig(
    val enabled: Boolean = true,
    val katnissPackages: Set<String> = setOf(
        "com.google.android.katniss",
        "com.google.android.googlequicksearchbox"
    ),
    val settleDelayMs: Long = 650L,
    val cooldownMs: Long = 2200L,
    val commands: List<VoiceCommandRule> = emptyList(),
    val channelRule: ChannelRuleConfig = ChannelRuleConfig()
)

object VoiceConfigRepository {

    private const val CACHE_FILE = "voice_rules_cache.json"

    @Volatile
    private var cachedConfig: VoiceBridgeConfig? = null

    fun getCurrentConfig(context: Context): VoiceBridgeConfig {
        cachedConfig?.let { return it }
        val loaded = loadFromDisk(context) ?: defaultBuiltInConfig()
        cachedConfig = loaded
        return loaded
    }

    suspend fun syncFromGithub(context: Context, customUrl: String? = null): VoiceBridgeConfig =
        withContext(Dispatchers.IO) {
            val url = customUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: AppConfig.getVoiceJsonUrl(context)
            val rawJson = GithubRepository.fetchRawText(url)
            val parsed = parseConfig(rawJson)
            saveToDisk(context, rawJson)
            cachedConfig = parsed
            parsed
        }

    fun saveRawAndReload(context: Context, rawJson: String): VoiceBridgeConfig {
        val parsed = parseConfig(rawJson)
        saveToDisk(context, rawJson)
        cachedConfig = parsed
        return parsed
    }

    private fun loadFromDisk(context: Context): VoiceBridgeConfig? {
        return try {
            val file = File(context.filesDir, CACHE_FILE)
            if (!file.exists()) return null
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return null
            parseConfig(raw)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveToDisk(context: Context, rawJson: String) {
        try {
            File(context.filesDir, CACHE_FILE).writeText(rawJson, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun parseConfig(rawJson: String): VoiceBridgeConfig {
        val root = JSONObject(rawJson)
        val enabled = root.optBoolean("enabled", true)
        val settleDelay = root.optLong("settleDelayMs", 260L).coerceIn(150L, 2500L)
        val cooldown = root.optLong("cooldownMs", 2000L).coerceIn(800L, 8000L)

        val pkgArr = root.optJSONArray("katnissPackages")
        val katnissPkgs = if (pkgArr != null && pkgArr.length() > 0) {
            buildSet {
                for (i in 0 until pkgArr.length()) {
                    val v = pkgArr.optString(i, "").trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        } else {
            setOf("com.google.android.katniss", "com.google.android.googlequicksearchbox")
        }

        val cmdArr = root.optJSONArray("commands") ?: JSONArray()
        val commands = ArrayList<VoiceCommandRule>(cmdArr.length())
        for (i in 0 until cmdArr.length()) {
            val obj = cmdArr.optJSONObject(i) ?: continue
            val kwArr = obj.optJSONArray("keywords") ?: continue
            val keywords = ArrayList<String>(kwArr.length())
            for (j in 0 until kwArr.length()) {
                val kw = kwArr.optString(j, "").trim()
                if (kw.isNotEmpty()) keywords.add(kw)
            }
            if (keywords.isEmpty()) continue

            val extrasMap = LinkedHashMap<String, String>()
            val extrasObj = obj.optJSONObject("extras")
            if (extrasObj != null) {
                val keys = extrasObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    extrasMap[k] = extrasObj.optString(k, "")
                }
            }

            commands.add(
                VoiceCommandRule(
                    name = obj.optString("name", keywords.first()).trim(),
                    keywords = keywords,
                    matchMode = obj.optString("matchMode", "contains").trim().lowercase(),
                    action = obj.optString("action", "open_app").trim().lowercase(),
                    packageName = obj.optString("packageName", "").trim(),
                    activityName = obj.optString("activityName", "").trim(),
                    intentAction = obj.optString("intentAction", "").trim(),
                    uri = obj.optString("uri", "").trim(),
                    query = obj.optString("query", "").trim(),
                    systemCommand = obj.optString("systemCommand", "").trim().lowercase(),
                    extras = extrasMap,
                    closeKatniss = obj.optBoolean("closeKatniss", true)
                )
            )
        }

        val chObj = root.optJSONObject("channelRule")
        val channelRule = if (chObj != null) {
            val prefArr = chObj.optJSONArray("prefixes")
            val prefixes = if (prefArr != null && prefArr.length() > 0) {
                List(prefArr.length()) { prefArr.optString(it, "").trim() }.filter { it.isNotEmpty() }
            } else {
                listOf("mở kênh", "xem kênh", "chuyển kênh", "bật kênh", "kênh")
            }
            val aliases = LinkedHashMap<String, String>()
            val aliasObj = chObj.optJSONObject("aliases")
            if (aliasObj != null) {
                val keys = aliasObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    aliases[k.trim().lowercase()] = aliasObj.optString(k, "").trim()
                }
            }
            ChannelRuleConfig(
                enabled = chObj.optBoolean("enabled", true),
                prefixes = prefixes,
                targetPackage = chObj.optString("targetPackage", "com.apptv.tvplus").trim(),
                action = chObj.optString("action", "media_search").trim().lowercase(),
                aliases = aliases
            )
        } else {
            ChannelRuleConfig()
        }

        return VoiceBridgeConfig(
            enabled = enabled,
            katnissPackages = katnissPkgs,
            settleDelayMs = settleDelay,
            cooldownMs = cooldown,
            commands = commands,
            channelRule = channelRule
        )
    }

    fun defaultBuiltInConfig(): VoiceBridgeConfig {
        return VoiceBridgeConfig(
            enabled = true,
            commands = listOf(
                VoiceCommandRule(
                    name = "Mở TVPlus",
                    keywords = listOf("mở tivi", "xem tivi", "mở tvplus", "mở tv plus", "xem truyền hình"),
                    matchMode = "contains",
                    action = "open_app",
                    packageName = "com.apptv.tvplus"
                ),
                VoiceCommandRule(
                    name = "Mở Youtube TV",
                    keywords = listOf("mở youtube", "bật youtube", "mở tizen"),
                    matchMode = "exact",
                    action = "open_app",
                    packageName = "com.google.android.youtube.tv"
                ),
                VoiceCommandRule(
                    name = "Mở NTaudio Update",
                    keywords = listOf("mở cập nhật", "mở update", "kho ứng dụng"),
                    matchMode = "contains",
                    action = "open_app",
                    packageName = "com.ntaudio.updater"
                )
            ),
            channelRule = ChannelRuleConfig(
                enabled = true,
                targetPackage = "com.apptv.tvplus",
                aliases = mapOf(
                    "vê tê vê" to "vtv",
                    "vĩnh long" to "thvl",
                    "hồ chí minh" to "htv",
                    "hà nội" to "hanoi",
                    "đồng tháp" to "thdt"
                )
            )
        )
    }
}
