package com.turbosqueeze.app

import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

object TargetBitrate {
    const val CONTAINER_OVERHEAD = 0.98 // 2% for moov overhead
    const val AUDIO_BITRATE_DEFAULT = 128_000

    data class Plan(
        val totalBitrate: Int,
        val videoBitrate: Int,
        val audioBitrate: Int,
        val outWidth: Int,
        val outHeight: Int,
        val warnLowBitrate: Boolean
    )

    fun plan(
        targetBytes: Long,
        durationMs: Long,
        inW: Int,
        inH: Int,
        smart1440p: Boolean,
        audioBitrate: Int = AUDIO_BITRATE_DEFAULT
    ): Plan {
        val durSec = (durationMs.coerceAtLeast(1000) / 1000.0)
        val total = ((targetBytes * 8.0 * CONTAINER_OVERHEAD) / durSec).roundToInt().coerceAtLeast(300_000)
        var ow = inW
        var oh = inH
        if (smart1440p && inW > 0 && inH > 0) {
            val longer = maxOf(inW, inH)
            if (longer > 2560) {
                val scale = 2560.0 / longer
                ow = ((inW * scale).roundToInt() / 2) * 2
                oh = ((inH * scale).roundToInt() / 2) * 2
            }
        }
        val vb = (total - audioBitrate).coerceAtLeast(400_000)
        var warn = false
        if (ow > 0 && oh > 0) {
            val bpp = vb / (ow * oh * 30.0)
            if (bpp < 0.03) warn = true
        }
        return Plan(total, vb, audioBitrate, ow, oh, warn)
    }

    /**
     * Adaptive target-size bounds derived from the input file.
     * The upper bound is 95% of the source: compression must never produce a
     * larger file, not even when the slider is dragged all the way up.
     */
    fun sizeBounds(inputBytes: Long): Pair<Long, Long> {
        if (inputBytes <= 100_000) return 1_000_000L to 4_000_000_000L
        val min = maxOf(500_000L, (inputBytes * 0.03).toLong())
        val max = maxOf(min + 1L, (inputBytes * 0.95).toLong())
        return min to max
    }

    fun defaultTarget(inputBytes: Long): Long {
        if (inputBytes <= 100_000) return 50_000_000L
        return (inputBytes * 0.5).toLong().coerceAtLeast(1_000_000L)
    }

    fun formatGB(bytes: Long): String {
        val gb = bytes / 1_000_000_000.0
        return String.format(Locale.US, "%.1f GB", gb)
    }

    /** Short adaptive size: "15.5 MB" or "2.35 GB". */
    fun formatSizeShort(bytes: Long): String {
        if (bytes <= 0) return "—"
        return if (bytes >= 1_000_000_000L) String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
        else String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    }

    fun formatSizeMb(bytes: Long): String = formatSizeShort(bytes)

    fun formatBitrate(bps: Int): String {
        return if (bps >= 1_000_000) String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0)
        else String.format(Locale.US, "%d kbps", bps / 1000)
    }
}

object Resolutions {
    data class Preset(val label: String, val longer: Int)
    val all = listOf(
        Preset("Original", 0),
        Preset("4K • 2160p", 3840),
        Preset("2K • 1440p", 2560),
        Preset("1080p", 1920),
        Preset("720p", 1280),
        Preset("480p", 854),
        Preset("360p", 640)
    )

    /** Fit inside the preset's longer side, keep aspect, never upscale, even dimensions. */
    fun fit(inW: Int, inH: Int, longer: Int): Pair<Int, Int> {
        if (longer <= 0 || inW <= 0 || inH <= 0) return inW to inH
        val cur = maxOf(inW, inH)
        if (cur <= longer) return inW to inH
        val s = longer.toDouble() / cur
        val ow = ((inW * s).roundToInt() / 2) * 2
        val oh = ((inH * s).roundToInt() / 2) * 2
        return ow.coerceAtLeast(2) to oh.coerceAtLeast(2)
    }
}

object Qualities {
    /**
     * Quality presets are now fractions of the source video bitrate, so a preset
     * can never ask the encoder for more bits than the original already uses.
     * [bpp] is only the fallback when the source bitrate cannot be read.
     */
    data class Q(val label: String, val ratio: Double, val bpp: Double, val desc: String)

    val all = listOf(
        Q("Ultra", 0.88, 0.100, "Near-transparent • still smaller than the source"),
        Q("High", 0.65, 0.075, "Great quality, noticeably smaller"),
        Q("Balanced", 0.45, 0.055, "Good quality, much smaller"),
        Q("Compact", 0.30, 0.038, "Small file, some softening"),
        Q("Tiny", 0.18, 0.026, "Smallest file, visible artifacts")
    )

    fun bitrate(w: Int, h: Int, fps: Int, bpp: Double): Int {
        val f = if (fps > 0) fps else 30
        if (w <= 0 || h <= 0) return 4_000_000
        return (w.toLong() * h * f * bpp).toInt().coerceAtLeast(200_000)
    }
}
