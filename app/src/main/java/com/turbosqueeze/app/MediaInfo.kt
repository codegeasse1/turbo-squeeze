package com.turbosqueeze.app

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri

data class MediaProbe(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val videoMime: String?,
    val audioMime: String?,
    val videoBitrate: Int,
    val audioBitrate: Int,
    val frameRate: Float,
    val rotation: Int,
    val container: String
)

object MediaInfo {
    fun containerOf(name: String?): String {
        if (name == null) return "mp4"
        val l = name.lowercase()
        return when {
            l.endsWith(".ts") || l.endsWith(".m2ts") || l.endsWith(".mts") -> "ts"
            l.endsWith(".mkv") -> "mkv"
            l.endsWith(".webm") -> "webm"
            l.endsWith(".mov") -> "mov"
            l.endsWith(".3gp") -> "3gp"
            else -> "mp4"
        }
    }

    /**
     * Probes duration, dimensions, frame rate and PER-TRACK bitrates.
     *
     * The old code used MediaMetadataRetriever.METADATA_KEY_BITRATE, which is the
     * whole-file bitrate (video + audio + container). Feeding that value back into
     * the encoder made the output LARGER than the source. Here the video track's
     * own bitrate is preferred and, when the container does not expose one, it is
     * estimated from the real file size minus the audio track.
     */
    fun probe(ctx: Context, uri: Uri, displayName: String?, fileSize: Long = 0L): MediaProbe {
        var durationMs = 0L
        var w = 0
        var h = 0
        var rot = 0

        try {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, uri)
                durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        } catch (_: Exception) {}

        var vMime: String? = null
        var aMime: String? = null
        var vBitrate = 0
        var aBitrate = 0
        var fps = 0f
        var vDurationUs = 0L

        try {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(ctx, uri, null)
                for (i in 0 until ex.trackCount) {
                    val f = ex.getTrackFormat(i)
                    val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") && vMime == null) {
                        vMime = mime
                        if (w <= 0) w = f.intOr(MediaFormat.KEY_WIDTH, 0)
                        if (h <= 0) h = f.intOr(MediaFormat.KEY_HEIGHT, 0)
                        vDurationUs = f.longOr(MediaFormat.KEY_DURATION, 0L)
                        vBitrate = f.intOr(MediaFormat.KEY_BIT_RATE, 0)
                        fps = f.floatOr(MediaFormat.KEY_FRAME_RATE, 0f)
                        rot = f.intOr("rotation-degrees", rot)
                    } else if (mime.startsWith("audio/") && aMime == null) {
                        aMime = mime
                        aBitrate = f.intOr(MediaFormat.KEY_BIT_RATE, 0)
                    }
                }
            } finally {
                try { ex.release() } catch (_: Exception) {}
            }
        } catch (_: Exception) {}

        if (durationMs <= 0 && vDurationUs > 0) durationMs = vDurationUs / 1000L

        val durSec = durationMs / 1000.0
        if (vBitrate <= 0 && durSec > 0.5 && fileSize > 0) {
            val totalBps = (fileSize * 8.0 / durSec).toInt()
            vBitrate = (totalBps - aBitrate).coerceAtLeast(0)
        }
        if (aBitrate <= 0 && aMime != null) aBitrate = TargetBitrate.AUDIO_BITRATE_DEFAULT

        if ((rot == 90 || rot == 270) && w > 0 && h > 0) {
            val t = w; w = h; h = t
        }

        return MediaProbe(
            durationMs = durationMs,
            width = w,
            height = h,
            videoMime = vMime,
            audioMime = aMime,
            videoBitrate = vBitrate,
            audioBitrate = aBitrate,
            frameRate = fps,
            rotation = rot,
            container = containerOf(displayName)
        )
    }

    private fun MediaFormat.intOr(key: String, def: Int): Int =
        try { getInteger(key) } catch (_: Exception) { def }

    private fun MediaFormat.longOr(key: String, def: Long): Long =
        try { getLong(key) } catch (_: Exception) { def }

    private fun MediaFormat.floatOr(key: String, def: Float): Float {
        try { return getFloat(key) } catch (_: Exception) {}
        try { return getInteger(key).toFloat() } catch (_: Exception) {}
        return def
    }
}
