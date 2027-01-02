package com.ntaudio.updater.audio

import android.content.Context
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build

/**
 * Bộ tăng Gain âm thanh toàn hệ thống (Bluetooth A2DP, AUX, HDMI, USB Audio)
 * sử dụng DynamicsProcessing (Input Gain + Soft Limiter chống rè/vỡ tiếng) gắn vào
 * Global Audio Session (sessionId = 0), có dự phòng LoudnessEnhancer.
 */
object AudioBoostManager {

    private const val PREF_NAME = "ntaudio_audio_boost_prefs"
    private const val KEY_GAIN_DB = "boost_gain_db"
    const val DEFAULT_GAIN_DB = 6

    val PRESET_DB_VALUES = intArrayOf(0, 3, 6, 9, 12)

    private val lock = Any()
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    @Volatile
    var activeEngineName: String = "Tắt"
        private set

    @Volatile
    var lastError: String = ""
        private set

    fun getGainDb(context: Context): Int =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_GAIN_DB, DEFAULT_GAIN_DB)
            .coerceIn(0, 15)

    fun setGainDb(context: Context, gainDb: Int): Pair<Boolean, String> {
        val clamped = gainDb.coerceIn(0, 15)
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_GAIN_DB, clamped)
            .apply()
        return apply(context)
    }

    fun getGainLabel(gainDb: Int): String = when {
        gainDb <= 0 -> "Tắt (0 dB)"
        gainDb == 3 -> "+3 dB (Nhẹ, cực sạch)"
        gainDb == 6 -> "+6 dB (Khuyên dùng)"
        gainDb == 9 -> "+9 dB (Lớn)"
        gainDb >= 12 -> "+${gainDb} dB (Rất lớn)"
        else -> "+${gainDb} dB"
    }

    fun apply(context: Context): Pair<Boolean, String> = synchronized(lock) {
        val gainDb = getGainDb(context)
        if (gainDb <= 0) {
            releaseLocked()
            activeEngineName = "Tắt (0 dB)"
            lastError = ""
            return true to "Đã TẮT tăng Gain âm thanh (0 dB)"
        }

        // Thử DynamicsProcessing trước (có Limiter nén đỉnh -1 dB chống rè/clipping chuẩn phòng thu)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val dp = dynamicsProcessing ?: createDynamicsProcessing()
                if (dp != null) {
                    loudnessEnhancer?.let {
                        try { it.enabled = false; it.release() } catch (_: Exception) {}
                        loudnessEnhancer = null
                    }
                    dp.setInputGainAllChannelsTo(gainDb.toFloat())
                    val limiter = DynamicsProcessing.Limiter(
                        true,   // inUse
                        true,   // enabled
                        0,      // linkGroup
                        1.0f,   // attackTime ms
                        60.0f,  // releaseTime ms
                        10.0f,  // ratio 10:1 (soft-wall limiter)
                        -1.0f,  // threshold -1.0 dBFS (chặn vỡ tiếng)
                        0.0f    // postGain
                    )
                    dp.setLimiterAllChannelsTo(limiter)
                    dp.enabled = true
                    dynamicsProcessing = dp
                    activeEngineName = "DynamicsProcessing +${gainDb}dB (Limiter)"
                    lastError = ""
                    return true to "Đã bật tăng Gain +${gainDb} dB (DynamicsProcessing + Limiter chống rè)"
                }
            } catch (e: Exception) {
                lastError = "DP: ${e.message}"
                try { dynamicsProcessing?.release() } catch (_: Exception) {}
                dynamicsProcessing = null
            }
        }

        // Dự phòng: LoudnessEnhancer (cũng có bộ nén mềm tích hợp sẵn trong AOSP)
        try {
            val le = loudnessEnhancer ?: LoudnessEnhancer(0)
            le.setTargetGain(gainDb * 100) // millibels
            le.enabled = true
            loudnessEnhancer = le
            activeEngineName = "LoudnessEnhancer +${gainDb}dB"
            lastError = ""
            return true to "Đã bật tăng Gain +${gainDb} dB (LoudnessEnhancer)"
        } catch (e: Exception) {
            lastError = "LE: ${e.message}"
            activeEngineName = "Lỗi (${e.message})"
            return false to "Không thể bật tăng Gain DSP trên thiết bị này: ${e.message}"
        }
    }

    fun release() = synchronized(lock) {
        releaseLocked()
        activeEngineName = "Đã dừng"
    }

    private fun releaseLocked() {
        dynamicsProcessing?.let {
            try { it.enabled = false } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        dynamicsProcessing = null

        loudnessEnhancer?.let {
            try { it.enabled = false } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        loudnessEnhancer = null
    }

    private fun createDynamicsProcessing(): DynamicsProcessing? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val cfg = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,     // channelCount = 2 (Stereo Left + Right, áp dụng đều cả 2 loa)
            false, 0, // preEq
            false, 0, // mbc
            false, 0, // postEq
            true   // limiterInUse
        ).build()
        return DynamicsProcessing(0, 0, cfg)
    }
}
