package com.turbosqueeze.app

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hardware-only compression with real pause/resume.
 *
 * Media3 Transformer cannot be paused directly, but it can resume a cancelled MP4
 * export from the last sync sample. A Task therefore writes numbered part files:
 *
 *   start  -> .name_p0.mp4
 *   stop   -> cancel(), keep p0
 *   resume -> resume(composition, p1, p0)  // p0 is remuxed, remaining video encoded
 *   stop   -> keep p1
 *   resume -> resume(composition, p2, p1)
 *
 * The final part is renamed to the output file (and remuxed to TS if requested).
 */
@OptIn(UnstableApi::class)
object Compressor {

    enum class CodecPref { AUTO, HEVC, AVC }

    enum class TaskState { IDLE, RUNNING, PAUSED, FINALIZING, DONE, FAILED, CANCELED }

    data class EncodeJob(
        val videoBitrate: Int,
        val audioBitrate: Int,
        val codecPref: CodecPref,
        val outWidth: Int,
        val outHeight: Int,
        val applyResize: Boolean,
        val frameRate: Int = 0,
        val removeAudio: Boolean = false,
        val keepAudioOriginal: Boolean = false,
        val expectedBytes: Long = 0L,
        val durationMs: Long = 0L,
        val outExt: String = "mp4"
    )

    @OptIn(UnstableApi::class)
    class Task(
        private val ctx: Context,
        val uri: Uri,
        val job: EncodeJob,
        private val outDir: File,
        private val baseName: String,
        private val scope: CoroutineScope,
        private val onTick: (Task) -> Unit = {},
        private val onStateChanged: (Task) -> Unit = {}
    ) {
        val finalFile: File = File(outDir, "${baseName}_squeezed.${job.outExt}")

        var state by mutableStateOf(TaskState.IDLE)
            private set
        var progress by mutableIntStateOf(0)
            private set
        var writtenBytes by mutableStateOf(0L)
            private set
        var etaSec by mutableIntStateOf(-1)
            private set
        var elapsedSec by mutableIntStateOf(0)
            private set
        var error by mutableStateOf<String?>(null)
            private set
        var savedToGallery by mutableStateOf(false)
            private set
        var resumed by mutableStateOf(false)
            private set

        private var composition: Composition? = null
        private var transformer: Transformer? = null
        private var pollJob: Job? = null
        private var currentPart: File? = null
        private var resumeSource: File? = null
        private val parts = ArrayList<File>()
        private var partIndex = 0
        private var startedAt = 0L
        private var lastPct = 0
        private var finishedCallbackSent = false

        fun start() {
            if (state == TaskState.RUNNING || state == TaskState.FINALIZING) return
            error = null
            savedToGallery = false
            resumed = false
            progress = 0
            writtenBytes = 0L
            etaSec = -1
            lastPct = 0
            finishedCallbackSent = false
            partIndex = 0
            currentPart = null
            resumeSource = null
            parts.forEach { try { it.delete() } catch (_: Exception) {} }
            parts.clear()
            try { if (finalFile.exists()) finalFile.delete() } catch (_: Exception) {}
            try {
                composition = buildComposition()
            } catch (e: Exception) {
                fail(e)
                return
            }
            state = TaskState.RUNNING
            startedAt = System.currentTimeMillis()
            elapsedSec = 0
            launchPart(null)
            notifyState()
        }

        /** Stop but keep the partial file so [resume] can continue. */
        fun stop() {
            if (state != TaskState.RUNNING) return
            state = TaskState.PAUSED
            etaSec = -1
            pollJob?.cancel()
            pollJob = null
            try { transformer?.cancel() } catch (_: Exception) {}
            transformer = null
            notifyState()
        }

        /** Continue from the last sync sample kept by [stop]. */
        fun resume() {
            if (state != TaskState.PAUSED && state != TaskState.FAILED) return
            if (composition == null) {
                start()
                return
            }
            val from = currentPart?.takeIf { it.exists() && it.length() > 0L }
            if (from == null) {
                start()
                return
            }
            error = null
            finishedCallbackSent = false
            state = TaskState.RUNNING
            resumed = true
            startedAt = System.currentTimeMillis()
            elapsedSec = 0
            etaSec = -1
            launchPart(from)
            notifyState()
        }

        /** Abort and delete every partial file. */
        fun cancel() {
            if (state == TaskState.FINALIZING) return
            finishedCallbackSent = false
            state = TaskState.CANCELED
            pollJob?.cancel()
            pollJob = null
            try { transformer?.cancel() } catch (_: Exception) {}
            transformer = null
            currentPart = null
            parts.forEach { try { it.delete() } catch (_: Exception) {} }
            parts.clear()
            try { if (finalFile.exists()) finalFile.delete() } catch (_: Exception) {}
            progress = 0
            writtenBytes = 0L
            etaSec = -1
            error = null
            notifyFinished()
        }

        private fun launchPart(from: File?) {
            val part = File(outDir, ".${baseName}_p${partIndex++}.mp4")
            try { if (part.exists()) part.delete() } catch (_: Exception) {}
            parts.add(part)
            currentPart = part
            resumeSource = from
            val t = try {
                buildTransformer()
            } catch (e: Exception) {
                fail(e)
                return
            }
            transformer = t
            try {
                val comp = composition ?: throw IllegalStateException("Composition missing")
                if (from != null) {
                    t.resume(comp, part.absolutePath, from.absolutePath)
                } else {
                    t.start(comp, part.absolutePath)
                }
                startPolling()
            } catch (e: Exception) {
                try { part.delete() } catch (_: Exception) {}
                parts.remove(part)
                if (from != null) {
                    // Resume can only work for a compatible MP4 chain. Fall back to a full export.
                    resumeSource = null
                    currentPart = null
                    launchPart(null)
                } else {
                    fail(e)
                }
            }
        }

        private fun startPolling() {
            pollJob?.cancel()
            pollJob = scope.launch(Dispatchers.Main) {
                val holder = ProgressHolder()
                var tick = 0
                while (isActive && state == TaskState.RUNNING) {
                    var transformerPct = 0
                    try {
                        transformer?.getProgress(holder)
                        transformerPct = holder.progress.coerceIn(0, 100)
                    } catch (_: Throwable) {}

                    val written = try { currentPart?.length() ?: 0L } catch (_: Exception) { 0L }
                    var pct = transformerPct
                    if (pct <= 0 && job.expectedBytes > 0 && written > 0) {
                        pct = ((written * 100) / job.expectedBytes).toInt().coerceIn(0, 99)
                    }
                    if (pct > 99) pct = 99
                    if (pct < lastPct) pct = lastPct
                    lastPct = pct
                    progress = pct
                    writtenBytes = written
                    elapsedSec = ((System.currentTimeMillis() - startedAt) / 1000L).toInt()
                    etaSec = if (!resumed && pct in 3..99 && elapsedSec >= 2) {
                        ((elapsedSec.toLong() * (100 - pct)) / pct).toInt()
                    } else -1
                    if (tick++ % 4 == 0) {
                        try { onTick(this@Task) } catch (_: Exception) {}
                    }
                    delay(250)
                }
            }
        }

        private fun finishPart(part: File) {
            if (pollJob != null) {
                pollJob?.cancel()
                pollJob = null
            }
            progress = 99
            state = TaskState.FINALIZING
            notifyState()
            scope.launch {
                var ok = true
                var message = "Could not write the output file"
                try {
                    withContext(Dispatchers.IO) {
                        if (job.outExt == "ts") {
                            TsMuxer.mp4ToTs(ctx, Uri.fromFile(part), finalFile.absolutePath)
                            try { part.delete() } catch (_: Exception) {}
                        } else {
                            if (!part.renameTo(finalFile)) {
                                part.copyTo(finalFile, overwrite = true)
                                try { part.delete() } catch (_: Exception) {}
                            }
                            Unit
                        }
                    }
                } catch (e: Exception) {
                    ok = false
                    message = e.message ?: message
                }
                if (ok) {
                    val mime = if (job.outExt == "ts") "video/mp2t" else "video/mp4"
                    val saved = try {
                        withContext(Dispatchers.IO) { GallerySaver.save(ctx, finalFile, mime) }
                    } catch (_: Exception) { null }
                    savedToGallery = saved != null
                    parts.forEach { p -> try { if (p != finalFile) p.delete() } catch (_: Exception) {} }
                    parts.clear()
                    writtenBytes = try { finalFile.length() } catch (_: Exception) { 0L }
                    progress = 100
                    etaSec = 0
                    state = TaskState.DONE
                    notifyFinished()
                } else {
                    state = TaskState.FAILED
                    error = message
                    etaSec = -1
                    notifyFinished()
                }
                transformer = null
            }
        }

        private fun fail(e: Throwable) {
            pollJob?.cancel()
            pollJob = null
            transformer = null
            if (resumeSource != null && currentPart != resumeSource) {
                try { currentPart?.delete() } catch (_: Exception) {}
                parts.remove(currentPart)
                currentPart = resumeSource
            }
            resumeSource = null
            state = TaskState.FAILED
            error = (e.message ?: e.toString()).take(600)
            etaSec = -1
            progress = progress.coerceIn(0, 99)
            notifyFinished()
        }

        private fun notifyState() {
            try { onStateChanged(this) } catch (_: Exception) {}
        }

        private fun notifyFinished() {
            if (finishedCallbackSent) return
            finishedCallbackSent = true
            notifyState()
        }

        private fun buildComposition(): Composition {
            val effects = if (job.applyResize && job.outWidth > 0 && job.outHeight > 0) {
                Effects(
                    emptyList(),
                    listOf(Presentation.createForWidthAndHeight(job.outWidth, job.outHeight, Presentation.LAYOUT_SCALE_TO_FIT))
                )
            } else {
                Effects.EMPTY
            }
            val editedBuilder = EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(effects)
            if (job.removeAudio) editedBuilder.setRemoveAudio(true)
            if (job.frameRate > 0) editedBuilder.setFrameRate(job.frameRate)
            val edited = editedBuilder.build()
            val sequence = EditedMediaItemSequence.Builder(edited).build()
            return Composition.Builder(sequence).build()
        }

        private fun buildTransformer(): Transformer {
            val videoMime = when (job.codecPref) {
                CodecPref.HEVC -> MimeTypes.VIDEO_H265
                CodecPref.AVC -> MimeTypes.VIDEO_H264
                CodecPref.AUTO -> MimeTypes.VIDEO_H264
            }
            val encBuilder = DefaultEncoderFactory.Builder(ctx)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder()
                        .setBitrate(job.videoBitrate)
                        .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                        .build()
                )
                .setEnableFallback(false)
            if (!job.removeAudio && !job.keepAudioOriginal) {
                encBuilder.setRequestedAudioEncoderSettings(
                    AudioEncoderSettings.Builder().setBitrate(job.audioBitrate).build()
                )
            }
            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (state == TaskState.RUNNING) {
                        val part = currentPart
                        if (part != null && part.exists()) finishPart(part) else fail(IllegalStateException("Output missing"))
                    }
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    if (state == TaskState.RUNNING) fail(exportException)
                }
            }
            val builder = Transformer.Builder(ctx)
                .setVideoMimeType(videoMime)
                .setEncoderFactory(encBuilder.build())
                .addListener(listener)
            if (!job.removeAudio && !job.keepAudioOriginal) {
                builder.setAudioMimeType(MimeTypes.AUDIO_AAC)
            }
            return builder.build()
        }
    }

    /** Encoder instances the device exposes for AVC/HEVC. Usually 1-2. */
    fun maxConcurrentEncoders(codecPref: CodecPref): Int {
        val mime = if (codecPref == CodecPref.HEVC) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        if (android.os.Build.VERSION.SDK_INT < 29) return 2
        return try {
            val info = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                .firstOrNull { it.isEncoder && it.supportedTypes.contains(mime) }
            val caps = info?.getCapabilitiesForType(mime)
            caps?.maxSupportedInstances?.coerceIn(1, 4) ?: 2
        } catch (_: Exception) {
            2
        }
    }
}
