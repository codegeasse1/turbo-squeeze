package com.turbosqueeze.app

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri

data class VideoTrackInfo(
    val mime: String,
    val width: Int,
    val height: Int,
    val bitrate: Int,
    val frameRate: Float,
    val durationUs: Long
)

data class AudioTrackInfo(
    val mime: String,
    val bitrate: Int,
    val sampleRate: Int,
    val channels: Int
)

data class MediaProbe(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val videoMime: String?,
    val audioMime: String?,
    val videoBitrate: Int,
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

    fun probe(ctx: Context, uri: Uri, displayName: String?): MediaProbe {
        val mmr = MediaMetadataRetriever()
        var durationMs = 0L
        var w = 0
        var h = 0
        var rot = 0
        var vBitrate = 0
        try {
            mmr.setDataSource(ctx, uri)
            durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            vBitrate = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
        // Refine with extractor (more reliable for ts/mkv)
        var vMime: String? = null
        var aMime: String? = null
        try {
            val ex = MediaExtractor()
            ex.setDataSource(ctx, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && vMime == null) {
                    vMime = mime
                    if (w == 0) w = f.getInteger(MediaFormat.KEY_WIDTH, 0)
                    if (h == 0) h = f.getInteger(MediaFormat.KEY_HEIGHT, 0)
                }
                if (mime.startsWith("audio/") && aMime == null) aMime = mime
            }
            ex.release()
        } catch (_: Exception) {}
        if ((rot == 90 || rot == 270) && w > 0 && h > 0) {
            val t = w; w = h; h = t
        }
        return MediaProbe(durationMs, w, h, vMime, aMime, vBitrate, rot, containerOf(displayName))
    }

    private fun MediaFormat.getInteger(key: String, def: Int): Int {
        return try { getInteger(key) } catch (_: Exception) { def }
    }
}
