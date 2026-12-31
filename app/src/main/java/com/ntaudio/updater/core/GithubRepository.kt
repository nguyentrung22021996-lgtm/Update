package com.ntaudio.updater.core

import com.ntaudio.updater.model.RemoteAppItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class CatalogResult(
    val announcement: String,
    val apps: List<RemoteAppItem>
)

object GithubRepository {

    private val githubBlobRegex =
        Regex("^https?://github\\.com/([^/]+)/([^/]+)/blob/(.+)$", RegexOption.IGNORE_CASE)

    private val githubRawRegex =
        Regex("^https?://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/(.+?)(?:\\?.*)?$", RegexOption.IGNORE_CASE)

    fun normalizeCatalogUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val match = githubBlobRegex.matchEntire(trimmed)
        return if (match != null) {
            val (owner, repo, branchAndPath) = match.destructured
            "https://raw.githubusercontent.com/$owner/$repo/$branchAndPath"
        } else {
            trimmed
        }
    }

    private fun tryBuildGithubApiRawUrl(rawUrl: String): String? {
        val m = githubRawRegex.matchEntire(rawUrl) ?: return null
        val (owner, repo, branch, path) = m.destructured
        return "https://api.github.com/repos/$owner/$repo/contents/$path?ref=$branch&t=${System.currentTimeMillis()}"
    }

    suspend fun fetchRawText(baseUrl: String): String = withContext(Dispatchers.IO) {
        val normalized = normalizeCatalogUrl(baseUrl)

        // Ưu tiên GitHub Contents API (raw + cache buster &t=) để lấy dữ liệu mới ngay tức thì (né cache 5 phút của Fastly CDN)
        val apiUrl = tryBuildGithubApiRawUrl(normalized)
        if (apiUrl != null) {
            try {
                val apiConn = SimpleHttpClient.openConnection(
                    rawUrl = apiUrl,
                    method = "GET",
                    noCache = true,
                    readTimeoutMs = 15_000,
                    accept = "application/vnd.github.raw"
                )
                try {
                    if (apiConn.responseCode in 200..299) {
                        val apiBody = apiConn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
                        if (apiBody.isNotEmpty()) {
                            return@withContext apiBody
                        }
                    }
                } finally {
                    apiConn.disconnect()
                }
            } catch (_: Exception) {
                // Nếu chạm rate-limit API hoặc lỗi mạng tạm thời, tự động dự phòng sang raw.githubusercontent.com
            }
        }

        val separator = if (normalized.contains("?")) "&" else "?"
        val noCacheUrl = "${normalized}${separator}t=${System.currentTimeMillis()}"

        val conn = SimpleHttpClient.openConnection(
            rawUrl = noCacheUrl,
            method = "GET",
            noCache = true,
            readTimeoutMs = 25_000
        )
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("GitHub trả về mã lỗi HTTP $code")
            }
            val bodyStr = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
            if (bodyStr.isEmpty()) {
                throw IOException("Nội dung JSON trống")
            }
            bodyStr
        } finally {
            conn.disconnect()
        }
    }

    suspend fun fetchCatalog(baseUrl: String): CatalogResult = withContext(Dispatchers.IO) {
        parseCatalogJson(fetchRawText(baseUrl))
    }

    private fun parseCatalogJson(raw: String): CatalogResult {
        val announcement: String
        val array: JSONArray
        if (raw.startsWith("[")) {
            announcement = ""
            array = JSONArray(raw)
        } else {
            val root = JSONObject(raw)
            announcement = root.optString("announcement", "")
            array = root.optJSONArray("apps") ?: JSONArray()
        }

        val items = ArrayList<RemoteAppItem>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val pkg = obj.optString("packageName", "").trim()
            val url = obj.optString("apkUrl", "").trim()
            if (pkg.isEmpty() || url.isEmpty()) continue

            items.add(
                RemoteAppItem(
                    name = obj.optString("name", pkg).trim(),
                    packageName = pkg,
                    versionCode = obj.optLong("versionCode", 1L),
                    versionName = obj.optString("versionName", "1.0").trim(),
                    apkUrl = url,
                    description = obj.optString("description", "").trim(),
                    sha256 = obj.optString("sha256", "").trim().lowercase(),
                    autoInstall = obj.optBoolean("autoInstall", true)
                )
            )
        }
        return CatalogResult(announcement = announcement, apps = items)
    }

    suspend fun pingGithub(): String = withContext(Dispatchers.IO) {
        val endpoints = arrayOf(
            "GitHub Raw" to "https://raw.githubusercontent.com",
            "GitHub Web" to "https://github.com"
        )
        val sb = StringBuilder()
        for ((label, url) in endpoints) {
            val start = System.currentTimeMillis()
            try {
                val conn = SimpleHttpClient.openConnection(
                    rawUrl = url,
                    method = "HEAD",
                    noCache = true,
                    readTimeoutMs = 10_000
                )
                try {
                    val code = conn.responseCode
                    val ms = System.currentTimeMillis() - start
                    sb.append("$label: OK ($ms ms, HTTP $code)  |  ")
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                sb.append("$label: LỖI (${e.message})  |  ")
            }
        }
        sb.toString().trimEnd(' ', '|')
    }
}
