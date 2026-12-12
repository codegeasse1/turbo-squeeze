package com.turbosqueeze.app

import android.content.Context
import android.media.MediaCodecInfo
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hardware-only compression path. Never touches FFmpeg / software codecs.
 * Surface input + MediaCodec hardware AVC/HEVC via Media3 Transformer.
 */
object Compressor {

    enum class CodecPref { AUTO, HEVC, AVC }

    data class EncodeJob(
        val videoBitrate: Int,
        val audioBitrate: Int,
        val codecPref: CodecPref,
        val outWidth: Int,
        val outHeight: Int,
        val applyResize: Boolean,
        val frameRate: Int = 0, // 0 = keep original, else max fps cap
        val removeAudio: Boolean = false,
        val keepAudioOriginal: Boolean = false,
        /** Expected output bytes, used only to estimate progress if the codec API is silent. */
        val expectedBytes: Long = 0L
    )

    @OptIn(UnstableApi::class)
    suspend fun compress(
        ctx: Context,
        inUri: Uri,
        outMp4Path: String,
        job: EncodeJob,
        onProgress: (pct: Int, writtenBytes: Long) -> Unit
    ) = withContext(Dispatchers.Main) {
        val videoMime = when (job.codecPref) {
            CodecPref.HEVC -> MimeTypes.VIDEO_H265
            CodecPref.AVC -> MimeTypes.VIDEO_H264
            // AUTO = fastest. Hardware AVC encoders are typically 2-3x faster than
            // hardware HEVC on mid-range phones. Users can still pick HEVC explicitly.
            CodecPref.AUTO -> MimeTypes.VIDEO_H264
        }

        val encBuilder = DefaultEncoderFactory.Builder(ctx)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(job.videoBitrate)
                    .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    .build()
            )
            .setEnableFallback(false) // fail loudly instead of silently going software
        if (!job.removeAudio && !job.keepAudioOriginal) {
            encBuilder.setRequestedAudioEncoderSettings(
                AudioEncoderSettings.Builder()
                    .setBitrate(job.audioBitrate)
                    .build()
            )
        }
        val encoderFactory = encBuilder.build()

        val effects = if (job.applyResize && job.outWidth > 0 && job.outHeight > 0) {
            Effects(
                emptyList(),
                listOf(Presentation.createForWidthAndHeight(job.outWidth, job.outHeight, Presentation.LAYOUT_SCALE_TO_FIT))
            )
        } else {
            Effects.EMPTY
        }

        val eBuilder = EditedMediaItem.Builder(MediaItem.fromUri(inUri))
            .setEffects(effects)
        if (job.removeAudio) eBuilder.setRemoveAudio(true)
        if (job.frameRate > 0) eBuilder.setFrameRate(job.frameRate)
        val edited = eBuilder.build()

        val done = CompletableDeferred<Unit>()
        var jobError: Throwable? = null

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (!done.isCompleted) done.complete(Unit)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                if (!done.isCompleted) done.completeExceptionally(exportException)
            }
        }

        val tBuilder = Transformer.Builder(ctx)
            .setVideoMimeType(videoMime)
            .setEncoderFactory(encoderFactory)
        if (!job.removeAudio && !job.keepAudioOriginal) {
            tBuilder.setAudioMimeType(MimeTypes.AUDIO_AAC)
        }
        val transformer = tBuilder
            .addListener(listener)
            .build()

        File(outMp4Path).parentFile?.mkdirs()
        try { File(outMp4Path).delete() } catch (_: Exception) {}

        transformer.start(edited, outMp4Path)

        // IMPORTANT: Transformer.getProgress() must be called on the same thread
        // the Transformer was created on (the app main looper). Polling it from
        // Dispatchers.Default threw silently before, which is why the old UI sat
        // at "Working... 0%" and only jumped to done at the end.
        val holder = ProgressHolder()
        var lastPct = 0
        val poll = launch(Dispatchers.Main) {
            while (isActive) {
                var pct = 0
                try {
                    transformer.getProgress(holder)
                    pct = holder.progress.coerceIn(0, 100)
                } catch (_: Throwable) {}

                val written = try { File(outMp4Path).length() } catch (_: Exception) { 0L }
                if (pct <= 0 && job.expectedBytes > 0 && written > 0) {
                    pct = ((written * 100) / job.expectedBytes).toInt().coerceIn(0, 99)
                }
                if (pct < lastPct) pct = lastPct
                lastPct = pct
                onProgress(pct, written)

                if (done.isCompleted) break
                delay(250)
            }
        }

        try {
            done.await()
        } catch (e: CancellationException) {
            try { transformer.cancel() } catch (_: Exception) {}
            throw e
        } catch (e: Throwable) {
            jobError = e
        } finally {
            poll.cancel()
        }
        jobError?.let { throw it }
        onProgress(100, try { File(outMp4Path).length() } catch (_: Exception) { 0L })
    }

    fun deviceSupportsHevc(): Boolean {
        return try {
            val infos = android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).codecInfos
            infos.any { it.isEncoder && it.supportedTypes.contains("video/hevc") }
        } catch (_: Exception) {
            false
        }
    }
}
