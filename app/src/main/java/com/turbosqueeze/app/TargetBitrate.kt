package com.turbosqueeze.app

import kotlin.math.roundToInt

object TargetBitrate {
    const val CONTAINER_OVERHEAD = 0.98 // 2% for moov/moov overhead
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
        // Warn if < ~0.07 bpp for 30fps content (blocky risk)
        var warn = false
        if (ow > 0 && oh > 0) {
            val bpp = vb / (ow * oh * 30.0)
            if (bpp < 0.03) warn = true
        }
        return Plan(total, vb, audioBitrate, ow, oh, warn)
    }

    fun formatGB(bytes: Long): String {
        val gb = bytes / 1_000_000_000.0
        return String.format("%.1f GB", gb)
    }

    fun formatBitrate(bps: Int): String {
        return if (bps >= 1_000_000) String.format("%.2f Mbps", bps / 1_000_000.0)
        else String.format("%d kbps", bps / 1000)
    }
}
