package com.turbosqueeze.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

data class BatchSettings(
    val enableCompression: Boolean,
    val codecChoice: Int,
    val audioChoice: Int,
    val outChoice: Int,
    val bitrateAuto: Boolean,
    val customMbps: Float,
    val mode: Int,
    val targetMb: Float,
    val qualityIdx: Int,
    val resIdx: Int,
    val fpsIdx: Int
)

enum class BatchJobState { READY, WAITING, RUNNING, PAUSED, FINALIZING, DONE, FAILED, CANCELED }

class BatchJob(
    val id: Long,
    val uri: Uri,
    val name: String,
    val inSize: Long,
    val probe: MediaProbe?,
    settings: BatchSettings
) {
    var mode by mutableIntStateOf(settings.mode)
    var targetMb by mutableFloatStateOf(
        TargetBitrate.defaultTarget(inSize)
            .coerceIn(TargetBitrate.sizeBounds(inSize).first, TargetBitrate.sizeBounds(inSize).second) / 1_000_000f
    )
    var qualityIdx by mutableIntStateOf(settings.qualityIdx)
    var resIdx by mutableIntStateOf(settings.resIdx)
    var fpsIdx by mutableIntStateOf(settings.fpsIdx)

    var state by mutableStateOf(BatchJobState.READY)
    var progress by mutableIntStateOf(0)
    var written by mutableLongStateOf(0L)
    var eta by mutableIntStateOf(-1)
    var elapsed by mutableIntStateOf(0)
    var error by mutableStateOf<String?>(null)
    var savedToGallery by mutableStateOf(false)
    var output by mutableStateOf<File?>(null)
    var baseName: String = "video"

    var task: Compressor.Task? = null

    val durationMs: Long get() = probe?.durationMs ?: 0L
    val targetBytes: Long
        get() = (targetMb * 1_000_000f).toLong()
            .coerceIn(TargetBitrate.sizeBounds(inSize).first, TargetBitrate.sizeBounds(inSize).second)
}

class BatchManager(
    private val ctx: Context,
    private val scope: CoroutineScope
) {
    val jobs = mutableStateListOf<BatchJob>()

    var loading by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var maxParallel by mutableIntStateOf(2)
        private set
    var runningCount by mutableIntStateOf(0)
        private set
    var waitingCount by mutableIntStateOf(0)
        private set

    private val active = LinkedHashMap<Long, Compressor.Task>()
    private val waiting = ArrayDeque<Long>()
    private var nextId = 1L
    private var notifJob: Job? = null
    private var pumping = false
    private var holdAll = false

    val isBusy: Boolean get() = active.isNotEmpty() || waiting.isNotEmpty()

    private val outDir: File
        get() = (ctx.getExternalFilesDir(null) ?: ctx.filesDir)
            .let { File(it, "TurboSqueeze").apply { mkdirs() } }

    val totalBytes: Long get() = jobs.sumOf { it.inSize }
    val doneCount: Int get() = jobs.count { it.state == BatchJobState.DONE }

    fun overallProgress(): Int {
        if (jobs.isEmpty()) return 0
        return (jobs.sumOf { it.progress } / jobs.size).coerceIn(0, 100)
    }

    fun has(uri: Uri): Boolean = jobs.any { it.uri.toString() == uri.toString() }

    fun addUris(uris: List<Uri>, settings: BatchSettings) {
        if (isBusy) return
        error = null
        val fresh = uris.filter { !has(it) }
        if (fresh.isEmpty()) return
        loading += fresh.size
        fresh.forEach { uri ->
            scope.launch {
                try {
                    try {
                        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) {}
                    val (name, size) = withContext(Dispatchers.IO) { readMeta(uri) }
                    val probe = withContext(Dispatchers.IO) {
                        try { MediaInfo.probe(ctx, uri, name, size) } catch (_: Exception) { null }
                    }
                    withContext(Dispatchers.Main) {
                        add(uri, name ?: "video", size, probe, settings)
                        loading = (loading - 1).coerceAtLeast(0)
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { loading = (loading - 1).coerceAtLeast(0) }
                }
            }
        }
    }

    private fun add(uri: Uri, name: String, size: Long, probe: MediaProbe?, settings: BatchSettings) {
        if (has(uri)) return
        if (jobs.size >= 50) return
        val job = BatchJob(nextId++, uri, name, size, probe, settings)
        job.baseName = uniqueBase(name)
        jobs.add(job)
    }

    fun applyAll(settings: BatchSettings) {
        if (isBusy) return
        jobs.forEach { job ->
            job.mode = settings.mode
            job.qualityIdx = settings.qualityIdx
            job.resIdx = settings.resIdx
            job.fpsIdx = settings.fpsIdx
            val bounds = TargetBitrate.sizeBounds(job.inSize)
            job.targetMb = (settings.targetMb * 1_000_000f).toLong()
                .coerceIn(bounds.first, bounds.second) / 1_000_000f
        }
    }

    fun startAll(settings: BatchSettings) {
        if (isBusy) return
        error = null
        holdAll = false
        if (jobs.isEmpty()) return
        if (!settings.enableCompression) {
            error = "Batch compression needs the Compression switch ON."
            return
        }

        val codecPref = when (settings.codecChoice) {
            1 -> Compressor.CodecPref.HEVC
            2 -> Compressor.CodecPref.AVC
            else -> Compressor.CodecPref.AUTO
        }
        maxParallel = Compressor.maxConcurrentEncoders(codecPref)
            .coerceIn(1, maxOf(1, min(4, jobs.size)))

        active.clear()
        waiting.clear()
        jobs.forEach { job ->
            val old = job.task
            if (old != null && old.state != Compressor.TaskState.DONE) old.cancel()
            job.task = null
            job.error = null
            job.output = null
            job.savedToGallery = false
            job.progress = 0
            job.written = 0L
            job.eta = -1
            job.elapsed = 0
        }
        jobs.forEach { job ->
            val task = buildTask(job, settings)
            if (task == null) {
                job.state = BatchJobState.FAILED
                job.error = "Cannot read this file"
            } else {
                job.task = task
                job.state = BatchJobState.WAITING
                waiting.add(job.id)
            }
        }
        if (waiting.isEmpty()) {
            error = "None of the selected files could be prepared."
            return
        }
        CompressService.start(ctx)
        startNotif()
        updateCounts()
        pump()
    }

    fun pause(job: BatchJob) {
        val task = job.task ?: return
        if (task.state != Compressor.TaskState.RUNNING) return
        task.stop()
        active.remove(job.id)
        syncJob(job, task)
        updateCounts()
        pump()
    }

    fun resume(job: BatchJob) {
        holdAll = false
        val task = job.task ?: return
        if (task.state != Compressor.TaskState.PAUSED && task.state != Compressor.TaskState.FAILED) {
            if (job.state == BatchJobState.WAITING) {
                waiting.remove(job.id)
                active[job.id] = task
                CompressService.start(ctx)
                startNotif()
                task.start()
                updateCounts()
            }
            return
        }
        CompressService.start(ctx)
        startNotif()
        active[job.id] = task
        task.resume()
        updateCounts()
        pump()
    }

    fun cancel(job: BatchJob) {
        waiting.remove(job.id)
        active.remove(job.id)
        job.task?.cancel()
        job.state = BatchJobState.CANCELED
        job.output = null
        job.error = null
        job.progress = 0
        job.written = 0L
        job.eta = -1
        updateCounts()
        pump()
    }

    fun remove(job: BatchJob) {
        waiting.remove(job.id)
        active.remove(job.id)
        if (job.state != BatchJobState.DONE) {
            job.task?.cancel()
        }
        jobs.remove(job)
        updateCounts()
        pump()
    }

    fun clear() {
        jobs.forEach { if (it.state != BatchJobState.DONE) it.task?.cancel() }
        jobs.clear()
        active.clear()
        waiting.clear()
        updateCounts()
    }

    fun pauseAll() {
        holdAll = true
        active.values.toList().forEach { task ->
            if (task.state == Compressor.TaskState.RUNNING) task.stop()
        }
        jobs.forEach { job -> job.task?.let { syncJob(job, it) } }
        updateCounts()
    }

    fun resumeAll() {
        holdAll = false
        val paused = jobs.filter {
            it.task?.state == Compressor.TaskState.PAUSED || it.task?.state == Compressor.TaskState.FAILED
        }
        if (paused.isEmpty()) {
            pump()
            return
        }
        CompressService.start(ctx)
        startNotif()
        paused.forEach { job ->
            val task = job.task ?: return@forEach
            active[job.id] = task
            task.resume()
        }
        updateCounts()
        pump()
    }

    fun cancelAll() {
        holdAll = false
        waiting.clear()
        jobs.forEach { job ->
            if (job.state != BatchJobState.DONE && job.state != BatchJobState.FINALIZING) {
                active.remove(job.id)
                job.task?.cancel()
                job.task = null
                job.state = BatchJobState.CANCELED
                job.output = null
                job.error = null
                job.progress = 0
            }
        }
        updateCounts()
    }

    private fun pump() {
        if (pumping) return
        if (holdAll) { updateCounts(); return }
        pumping = true
        try {
            while (active.size < maxParallel && waiting.isNotEmpty()) {
                val id = waiting.removeFirst()
                val job = jobs.firstOrNull { it.id == id } ?: continue
                val task = job.task ?: continue
                active[id] = task
                job.state = BatchJobState.RUNNING
                task.start()
            }
        } finally {
            pumping = false
            updateCounts()
        }
    }

    private fun buildTask(job: BatchJob, settings: BatchSettings): Compressor.Task? {
        val p = job.probe ?: return null
        if (p.durationMs <= 0) return null
        val outDims = Resolutions.fit(
            p.width, p.height,
            Resolutions.all[job.resIdx.coerceIn(0, Resolutions.all.lastIndex)].longer
        )
        val fpsOptions = listOf(0, 60, 30, 24)
        val fpsCap = fpsOptions[job.fpsIdx.coerceIn(0, 3)]

        val muted = settings.audioChoice == 4
        val keepAudio = settings.audioChoice == 0
        val audioKbps = when (settings.audioChoice) { 1 -> 192; 2 -> 128; 3 -> 96; else -> 128 }
        val audioOutBps = when {
            muted -> 0
            keepAudio -> p.audioBitrate.takeIf { it > 0 } ?: 128_000
            else -> audioKbps * 1000
        }
        val inputTotalBps = if (job.inSize > 0) ((job.inSize * 8 * 1000) / p.durationMs).toInt() else 0
        val inputVideoBps = p.videoBitrate
        val byFile = if (inputTotalBps > 0) (inputTotalBps * 0.90).toInt() - audioOutBps else 0
        val byTrack = if (inputVideoBps > 200_000) (inputVideoBps * 0.92).toInt() else 0
        val maxVideoBps = when {
            byFile > 0 && byTrack > 0 -> min(byFile, byTrack)
            byFile > 0 -> byFile
            else -> byTrack
        }.coerceAtLeast(0)

        val sourceFps = p.frameRate.roundToInt().takeIf { it in 1..240 } ?: 0
        val fpsForCalc = when {
            fpsCap > 0 -> fpsCap
            sourceFps > 0 -> sourceFps
            else -> 30
        }
        val q = Qualities.all[job.qualityIdx.coerceIn(0, Qualities.all.lastIndex)]
        val byBpp = Qualities.bitrate(outDims.first, outDims.second, fpsForCalc, q.bpp)
        val qualityBps = if (inputVideoBps > 200_000) min((inputVideoBps * q.ratio).toInt(), byBpp) else byBpp
        val targetPlan = TargetBitrate.plan(
            job.targetBytes, p.durationMs, outDims.first, outDims.second, false, audioOutBps
        )
        val manualBps = if (settings.bitrateAuto) {
            if (inputVideoBps > 200_000) (inputVideoBps * 0.85).toInt()
            else Qualities.bitrate(outDims.first, outDims.second, fpsForCalc, 0.06)
        } else {
            (settings.customMbps * 1_000_000f).roundToInt()
        }
        val requested = when (job.mode) {
            0 -> targetPlan.videoBitrate
            1 -> qualityBps
            else -> manualBps
        }
        val videoBps = if (requested <= 0) 0 else if (maxVideoBps > 0) min(requested, maxVideoBps) else requested
        if (videoBps <= 0) return null
        val estBytes = (((videoBps.toLong() + audioOutBps) * p.durationMs / 8000.0) /
                TargetBitrate.CONTAINER_OVERHEAD).toLong()

        val codecPref = when (settings.codecChoice) {
            1 -> Compressor.CodecPref.HEVC
            2 -> Compressor.CodecPref.AVC
            else -> Compressor.CodecPref.AUTO
        }
        val ow = outDims.first.takeIf { it > 0 } ?: p.width
        val oh = outDims.second.takeIf { it > 0 } ?: p.height
        val outExt = resolveExt(p.container, settings.outChoice)
        val encodeJob = Compressor.EncodeJob(
            videoBitrate = videoBps,
            audioBitrate = audioOutBps,
            codecPref = codecPref,
            outWidth = ow,
            outHeight = oh,
            applyResize = ow != p.width || oh != p.height,
            frameRate = fpsCap,
            removeAudio = muted,
            keepAudioOriginal = keepAudio,
            expectedBytes = estBytes,
            durationMs = p.durationMs,
            outExt = outExt
        )
        return Compressor.Task(
            ctx = ctx,
            uri = job.uri,
            job = encodeJob,
            outDir = outDir,
            baseName = job.baseName,
            scope = scope,
            onTick = { task ->
                syncJob(job, task)
                updateNotif()
            },
            onStateChanged = { task ->
                syncJob(job, task)
                when (task.state) {
                    Compressor.TaskState.PAUSED,
                    Compressor.TaskState.DONE,
                    Compressor.TaskState.FAILED,
                    Compressor.TaskState.CANCELED -> {
                        active.remove(job.id)
                        pump()
                    }
                    Compressor.TaskState.RUNNING -> {
                        active[job.id] = task
                    }
                    else -> {}
                }
                updateCounts()
            }
        )
    }

    private fun syncJob(job: BatchJob, task: Compressor.Task) {
        job.progress = task.progress
        job.written = task.writtenBytes
        job.eta = task.etaSec
        job.elapsed = task.elapsedSec
        job.error = task.error
        job.savedToGallery = task.savedToGallery
        job.state = when (task.state) {
            Compressor.TaskState.IDLE -> BatchJobState.READY
            Compressor.TaskState.RUNNING -> BatchJobState.RUNNING
            Compressor.TaskState.PAUSED -> BatchJobState.PAUSED
            Compressor.TaskState.FINALIZING -> BatchJobState.FINALIZING
            Compressor.TaskState.DONE -> BatchJobState.DONE
            Compressor.TaskState.FAILED -> BatchJobState.FAILED
            Compressor.TaskState.CANCELED -> BatchJobState.CANCELED
        }
        if (task.state == Compressor.TaskState.DONE) {
            job.output = task.finalFile
        }
    }

    private fun updateCounts() {
        runningCount = active.values.count { t ->
            t.state == Compressor.TaskState.RUNNING || t.state == Compressor.TaskState.FINALIZING
        }
        waitingCount = waiting.size
        if (!isBusy) {
            notifJob?.cancel()
            notifJob = null
            CompressService.stop(ctx)
        }
    }

    private fun startNotif() {
        if (notifJob?.isActive == true) return
        notifJob = scope.launch {
            while (isActive) {
                updateNotif()
                if (!isBusy) break
                delay(1000)
            }
        }
    }

    private fun updateNotif() {
        try {
            CompressService.update(
                ctx,
                overallProgress(),
                "Batch • ${doneCount}/${jobs.size} done • $runningCount encoding • $waitingCount waiting"
            )
        } catch (_: Exception) {}
    }

    private fun uniqueBase(name: String): String {
        val clean = name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .take(50).ifBlank { "video" }
        var candidate = clean
        var n = 2
        while (jobs.any { it.baseName == candidate }) {
            candidate = "${clean}_$n"
            n++
        }
        return candidate
    }

    private fun readMeta(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = 0L
        try {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni)
                    if (si >= 0) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {}
        if (name.isNullOrBlank()) name = uri.lastPathSegment?.substringAfterLast('/')
        return name to size
    }

    private fun resolveExt(inContainer: String?, choice: Int): String {
        return when (choice) {
            1 -> "mp4"
            2 -> "ts"
            else -> when (inContainer) {
                "ts" -> "ts"
                else -> "mp4"
            }
        }
    }
}
