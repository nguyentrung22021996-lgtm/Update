package com.ntaudio.updater.core

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest

data class DownloadProgress(
    val percent: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long
)

object ApkDownloader {

    private val unsafeFileChars = Regex("[^a-zA-Z0-9._-]")

    fun getApkCacheDir(context: Context): File {
        val dir = File(context.cacheDir, "apks")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getCacheSizeBytes(context: Context): Long {
        val dir = getApkCacheDir(context)
        return dir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun clearAllCachedApks(context: Context): Int {
        val dir = getApkCacheDir(context)
        var count = 0
        dir.listFiles()?.forEach { file ->
            if (file.delete()) count++
        }
        return count
    }

    suspend fun downloadApk(
        context: Context,
        url: String,
        safeFileName: String,
        expectedSha256: String = "",
        onProgress: (DownloadProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val cacheDir = getApkCacheDir(context)
        val cleanName = safeFileName.replace(unsafeFileChars, "_")
        val partFile = File(cacheDir, "$cleanName.part")
        val finalFile = File(cacheDir, "$cleanName.apk")

        if (partFile.exists()) partFile.delete()
        if (finalFile.exists()) finalFile.delete()

        var conn: HttpURLConnection? = null
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
        }

        try {
            val activeConn = SimpleHttpClient.openConnection(
                rawUrl = url,
                method = "GET",
                noCache = false,
                readTimeoutMs = 45_000
            )
            conn = activeConn

            val code = activeConn.responseCode
            if (code !in 200..299) {
                throw IOException("Lỗi tải file (HTTP $code)")
            }

            val totalBytes = activeConn.contentLengthLong
            if (totalBytes > 0L) {
                val avail = StatFs(cacheDir.path).availableBytes
                val minNeeded = totalBytes + (20L * 1024L * 1024L)
                if (avail < minNeeded) {
                    throw IOException("Bộ nhớ trống không đủ để tải file APK này")
                }
            }

            val digest = if (expectedSha256.isNotBlank()) MessageDigest.getInstance("SHA-256") else null
            val buffer = ByteArray(64 * 1024)
            var downloaded = 0L
            val startTime = System.currentTimeMillis()
            var lastReportTime = 0L
            val header = ByteArray(4)
            var headerFilled = 0

            activeConn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break

                        if (headerFilled < 4) {
                            val toCopy = minOf(4 - headerFilled, read)
                            System.arraycopy(buffer, 0, header, headerFilled, toCopy)
                            headerFilled += toCopy
                        }

                        output.write(buffer, 0, read)
                        digest?.update(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastReportTime >= 200L || (totalBytes > 0L && downloaded >= totalBytes)) {
                            lastReportTime = now
                            val elapsedSec = ((now - startTime).coerceAtLeast(1L)) / 1000.0
                            val speed = (downloaded / elapsedSec).toLong()
                            val pct = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            } else {
                                0
                            }
                            onProgress(DownloadProgress(pct, downloaded, totalBytes, speed))
                        }
                    }
                    output.flush()
                }
            }

            val isValidZipHeader = headerFilled == 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
            if (!isValidZipHeader) {
                partFile.delete()
                throw IOException("File tải về không phải APK hợp lệ (kiểm tra lại link tải)")
            }

            if (digest != null) {
                val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualHash.equals(expectedSha256, ignoreCase = true)) {
                    partFile.delete()
                    throw IOException("File tải về sai mã kiểm tra SHA-256")
                }
            }

            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            finalFile
        } catch (e: CancellationException) {
            partFile.delete()
            throw e
        } catch (e: Exception) {
            partFile.delete()
            throw e
        } finally {
            cancelHandle?.dispose()
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }
}
