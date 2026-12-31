package com.ntaudio.updater.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lightweight zero-dependency HTTP client backed by Android 9+'s built-in
 * BoringSSL/OkHttp platform stack. Handles cross-protocol redirects (needed for GitHub Releases).
 */
object SimpleHttpClient {

    private const val USER_AGENT = "NTaudio-Updater/1.0"
    private const val MAX_REDIRECTS = 8
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 45_000

    fun openConnection(
        rawUrl: String,
        method: String = "GET",
        noCache: Boolean = false,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
        accept: String? = null
    ): HttpURLConnection {
        var currentUrl = rawUrl.trim()
        if (!currentUrl.startsWith("http://", ignoreCase = true) &&
            !currentUrl.startsWith("https://", ignoreCase = true)
        ) {
            throw IOException("URL phải bắt đầu bằng http:// hoặc https://")
        }

        for (hop in 0..MAX_REDIRECTS) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", USER_AGENT)
                if (!accept.isNullOrBlank()) {
                    setRequestProperty("Accept", accept)
                }
                if (noCache) {
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("Pragma", "no-cache")
                }
            }

            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                    code == HttpURLConnection.HTTP_MOVED_TEMP ||
                    code == HttpURLConnection.HTTP_SEE_OTHER ||
                    code == 307 ||
                    code == 308
                ) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) {
                        throw IOException("Chuyển hướng HTTP $code thiếu địa chỉ đích")
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                return conn
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
        }
        throw IOException("Quá nhiều lần chuyển hướng HTTP")
    }
}
