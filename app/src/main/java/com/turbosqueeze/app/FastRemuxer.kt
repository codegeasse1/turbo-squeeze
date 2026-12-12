package com.turbosqueeze.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.nio.ByteBuffer

/**
 * Instant conversion: demux -> remux with NO decode/encode.
 * Speed = storage speed only. Output size ~= input size.
 * Supports MP4 and WEBM output via platform MediaMuxer.
 * For .ts output see TsMuxer.
 */
object FastRemuxer {

    data class Progress(val trackSamples: Int, val percent: Int)

    suspend fun remuxCopy(
        ctx: Context,
        inUri: Uri,
        outPath: String,
        outputFormat: Int, // MediaMuxer.OutputFormat
        onProgress: (Int) -> Unit = {}
    ) {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, inUri, null)

        // Estimate total for progress via cached file size is done by caller; here use sample count.
        val muxer = MediaMuxer(outPath, outputFormat)
        val trackMap = HashMap<Int, Int>()
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            // MediaMuxer (mp4) can't take VP9/Opus in some OS versions; let it throw with clear msg.
            try {
                val outIdx = muxer.addTrack(f)
                trackMap[i] = outIdx
            } catch (e: Exception) {
                // Skip unsupported track rather than failing whole file (e.g. subtitles)
                continue
            }
        }
        if (trackMap.isEmpty()) {
            ex.release()
            muxer.release()
            throw IllegalArgumentException("No compatible tracks found (mime unsupported for this container)")
        }
        muxer.start()

        val buf = ByteBuffer.allocate(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        // Rough progress: seek to end to get max timestamp
        var maxTs = 1L
        try {
            // sample flags loop needs duration; use track format duration if present
            val vf = ex.getTrackFormat(0)
            if (vf.containsKey(MediaFormat.KEY_DURATION)) {
                maxTs = vf.getLong(MediaFormat.KEY_DURATION)
            }
        } catch (_: Exception) {}

        // Select all mapped tracks
        for (i in trackMap.keys) ex.selectTrack(i)

        var lastPct = -1
        while (true) {
            val track = ex.sampleTrackIndex
            if (track < 0) break
            val outTrack = trackMap[track]
            if (outTrack == null) { ex.advance(); continue }
            info.offset = 0
            info.size = ex.readSampleData(buf, 0)
            if (info.size < 0) break
            info.presentationTimeUs = ex.sampleTime
            info.flags = ex.sampleFlags
            muxer.writeSampleData(outTrack, buf, info)
            ex.advance()
            if (maxTs > 0) {
                val pct = ((info.presentationTimeUs * 100) / maxTs).toInt().coerceIn(0, 100)
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress(pct)
                }
            }
        }
        onProgress(100)
        try { muxer.stop() } catch (_: Exception) {}
        muxer.release()
        ex.release()
    }

    /** Byte-copy when container is unchanged — the true "instant same size" path. */
    fun copyRaw(ctx: Context, inUri: Uri, outPath: String, onProgress: (Int) -> Unit = {}) {
        ctx.contentResolver.openInputStream(inUri)!!.use { inp ->
            java.io.File(outPath).outputStream().use { out ->
                val b = ByteArray(1024 * 1024)
                var total = 0L
                // try to get size for progress
                var size = -1L
                try {
                    ctx.contentResolver.query(inUri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        if (c.moveToFirst() && idx >= 0) size = c.getLong(idx)
                    }
                } catch (_: Exception) {}
                while (true) {
                    val n = inp.read(b)
                    if (n < 0) break
                    out.write(b, 0, n)
                    total += n
                    if (size > 0) onProgress(((total * 100) / size).toInt().coerceIn(0, 100))
                }
                onProgress(100)
            }
        }
    }
}
