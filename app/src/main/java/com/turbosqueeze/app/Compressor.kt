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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
        val keepAudioOriginal: Boolean = false
    )

    @OptIn(UnstableApi::class)
    suspend fun compress(
        ctx: Context,
        inUri: Uri,
        outMp4Path: String,
        job: EncodeJob,
        onProgress: (pct: Int, fps: Float) -> Unit
    ) = withContext(Dispatchers.Main) {
        val videoMime = when (job.codecPref) {
            CodecPref.HEVC -> MimeTypes.VIDEO_H265
            CodecPref.AVC -> MimeTypes.VIDEO_H264
            CodecPref.AUTO -> if (deviceSupportsHevc()) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        }

        val encBuilder = DefaultEncoderFactory.Builder(ctx)
            .setRequestedVideoEncoderSettings(
                androidx.media3.transformer.VideoEncoderSettings.Builder()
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
        // remove stale output
        try { File(outMp4Path).delete() } catch (_: Exception) {}

        transformer.start(edited, outMp4Path)

        val holder = ProgressHolder()
        val poll: kotlinx.coroutines.Job = launch(Dispatchers.Default) {
            var lastT = System.currentTimeMillis()
            var lastP = 0
            while (isActive) {
                try {
                    transformer.getProgress(holder)
                    val p = holder.progress
                    val now = System.currentTimeMillis()
                    // crude fps estimate not available from API; report -1 and let UI show % + MB
                    withContext(Dispatchers.Main) { onProgress(p, -1f) }
                    if (p >= 100) break
                } catch (_: Exception) {}
                delay(300)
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
        onProgress(100, -1f)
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
