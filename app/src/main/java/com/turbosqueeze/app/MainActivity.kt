@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.turbosqueeze.app

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMuxer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val Bg = Color(0xFF070A11)
private val Surface1 = Color(0xFF0F1420)
private val Surface2 = Color(0xFF141B29)
private val ChipBg = Color(0xFF151C2A)
private val Stroke = Color(0xFF212B3D)
private val TextPrimary = Color(0xFFF2F6FF)
private val TextSecondary = Color(0xFFA7B3CA)
private val TextMuted = Color(0xFF6E7C96)
private val Accent = Color(0xFF7C5CFF)
private val AccentDeep = Color(0xFF5B3FE0)
private val Accent2 = Color(0xFF22D3EE)
private val Mint = Color(0xFF3BE8B0)
private val Amber = Color(0xFFFFBE55)
private val Danger = Color(0xFFFF6B81)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    onPrimary = Color.White,
                    secondary = Accent2,
                    background = Bg,
                    surface = Surface1,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
                    App()
                }
            }
        }
    }

    @Composable
    fun App() {
        val scope = rememberCoroutineScope()
        val scroll = rememberScrollState()

        var inUri by remember { mutableStateOf<Uri?>(null) }
        var displayName by remember { mutableStateOf<String?>(null) }
        var inSize by remember { mutableStateOf(0L) }
        var probe by remember { mutableStateOf<MediaProbe?>(null) }
        var thumb by remember { mutableStateOf<Bitmap?>(null) }
        var probing by remember { mutableStateOf(false) }

        // Compression master switch
        var enableCompression by remember { mutableStateOf(true) }
        // Mode: 0 = target size, 1 = quality preset, 2 = manual bitrate
        var mode by remember { mutableIntStateOf(0) }

        // Target-size state (MB, adaptive to input)
        var targetMB by remember { mutableFloatStateOf(50f) }
        // Quality preset index
        var qualityIdx by remember { mutableIntStateOf(2) }
        // Manual bitrate (Mbps)
        var customMbps by remember { mutableFloatStateOf(8f) }
        var bitrateAuto by remember { mutableStateOf(true) }

        // Picture
        var resIdx by remember { mutableIntStateOf(0) }
        var fpsIdx by remember { mutableIntStateOf(0) } // 0 orig, 1:60, 2:30, 3:24
        var codecChoice by remember { mutableIntStateOf(0) } // 0 auto, 1 hevc, 2 avc
        // Audio: 0 original, 1:192k, 2:128k, 3:96k, 4:mute
        var audioChoice by remember { mutableIntStateOf(0) }
        // Output: 0 same, 1 mp4, 2 ts
        var outChoice by remember { mutableIntStateOf(0) }

        var busy by remember { mutableStateOf(false) }
        var progress by remember { mutableIntStateOf(0) }
        var status by remember { mutableStateOf("Pick a video to begin.") }
        var outFile by remember { mutableStateOf<File?>(null) }
        var galleryNote by remember { mutableStateOf<String?>(null) }
        var err by remember { mutableStateOf<String?>(null) }
        var elapsedSec by remember { mutableIntStateOf(0) }
        var etaSec by remember { mutableIntStateOf(-1) }
        var writtenBytes by remember { mutableStateOf(0L) }
        var runJob by remember { mutableStateOf<Job?>(null) }

        // Batch / pause-resume state
        var singleTask by remember { mutableStateOf<Compressor.Task?>(null) }
        var singleLabel by remember { mutableStateOf("") }
        var batchMode by remember { mutableStateOf(false) }
        var expandedJobId by remember { mutableStateOf<Long?>(null) }
        val batch = remember { BatchManager(this@MainActivity, scope) }

        fun currentSettings() = BatchSettings(
            enableCompression = enableCompression,
            codecChoice = codecChoice,
            audioChoice = audioChoice,
            outChoice = outChoice,
            bitrateAuto = bitrateAuto,
            customMbps = customMbps,
            mode = mode,
            targetMb = targetMB,
            qualityIdx = qualityIdx,
            resIdx = resIdx,
            fpsIdx = fpsIdx
        )

        val fpsOptions = listOf(0, 60, 30, 24)
        val fpsLabels = listOf("Original", "60 fps", "30 fps", "24 fps")

        fun handleUri(uri: Uri) {
            inUri = uri
            outFile = null
            err = null
            singleTask?.takeIf { it.state != Compressor.TaskState.DONE }?.cancel()
            singleTask = null
            galleryNote = null
            progress = 0
            writtenBytes = 0L
            elapsedSec = 0
            etaSec = -1
            thumb = null
            probe = null
            displayName = null
            inSize = 0L
            runJob?.cancel()
            runJob = null

            scope.launch {
                probing = true
                status = "Reading video…"
                try {
                    try {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) {}

                    val (name, sz) = withContext(Dispatchers.IO) { readMeta(uri) }
                    val p = withContext(Dispatchers.IO) {
                        try { MediaInfo.probe(this@MainActivity, uri, name, sz) } catch (_: Exception) { null }
                    }
                    val bmp = withContext(Dispatchers.IO) { loadThumbnail(uri) }

                    displayName = name ?: "video"
                    inSize = sz
                    probe = p
                    thumb = bmp

                    val bounds = TargetBitrate.sizeBounds(sz)
                    targetMB = (TargetBitrate.defaultTarget(sz) / 1_000_000f)
                        .coerceIn(bounds.first / 1_000_000f, bounds.second / 1_000_000f)

                    val estB = p?.videoBitrate ?: 0
                    customMbps = if (estB > 200_000) {
                        (estB * 0.85f / 1_000_000f).coerceIn(0.2f, 100f)
                    } else {
                        val longer = maxOf(p?.width ?: 0, p?.height ?: 0)
                        when {
                            longer >= 3000 -> 20f
                            longer >= 1900 -> 10f
                            longer >= 1200 -> 6f
                            longer >= 800 -> 3f
                            else -> 1.5f
                        }
                    }
                    bitrateAuto = true
                    status = if (p != null && p.durationMs > 0) {
                        "Ready — ${fmtDur(p.durationMs)} • ${p.width}×${p.height}"
                    } else {
                        "Ready — tap Compress."
                    }
                } finally {
                    probing = false
                }
            }
        }

        val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) handleUri(uri)
        }
        val batchPickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) batch.addUris(uris, currentSettings())
        }
        val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 33) {
                try { notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS) } catch (_: Exception) {}
            }
            val data = intent?.data
            if (intent?.action == Intent.ACTION_VIEW && data != null) handleUri(data)
        }

        // ---- derived settings ----
        val p = probe
        val durationMs = p?.durationMs ?: 0L
        val fpsCap = fpsOptions[fpsIdx.coerceIn(0, 3)]
        val audioKbps = when (audioChoice) { 1 -> 192; 2 -> 128; 3 -> 96; else -> 128 }
        val muted = audioChoice == 4
        val keepAudio = audioChoice == 0
        val audioOutBps = when {
            muted -> 0
            keepAudio -> p?.audioBitrate?.takeIf { it > 0 } ?: 128_000
            else -> audioKbps * 1000
        }

        val bounds = remember(inSize) { TargetBitrate.sizeBounds(inSize) }
        val minMBf = bounds.first / 1_000_000f
        val maxMBf = (bounds.second / 1_000_000f).coerceAtLeast(minMBf + 0.5f)
        val targetBytes = (targetMB * 1_000_000f).toLong().coerceIn(bounds.first, bounds.second)

        val outDims = remember(p, resIdx) {
            Resolutions.fit(
                p?.width ?: 0,
                p?.height ?: 0,
                Resolutions.all[resIdx.coerceIn(0, Resolutions.all.lastIndex)].longer
            )
        }
        val sourceFps = p?.frameRate?.roundToInt()?.takeIf { it in 1..240 } ?: 0
        val fpsForCalc = when {
            fpsCap > 0 -> fpsCap
            sourceFps > 0 -> sourceFps
            else -> 30
        }

        val inputVideoBps = p?.videoBitrate ?: 0
        val inputTotalBps = if (durationMs > 0 && inSize > 0) ((inSize * 8 * 1000) / durationMs).toInt() else 0

        // A hard ceiling so no combination of settings can grow the file.
        val maxVideoBps = remember(inputTotalBps, inputVideoBps, audioOutBps) {
            val byFile = if (inputTotalBps > 0) (inputTotalBps * 0.90).toInt() - audioOutBps else 0
            val byTrack = if (inputVideoBps > 200_000) (inputVideoBps * 0.92).toInt() else 0
            when {
                byFile > 0 && byTrack > 0 -> min(byFile, byTrack)
                byFile > 0 -> byFile
                else -> byTrack
            }.coerceAtLeast(0)
        }

        val qualityBps = remember(inputVideoBps, outDims, fpsForCalc, qualityIdx) {
            val q = Qualities.all[qualityIdx.coerceIn(0, Qualities.all.lastIndex)]
            val byBpp = Qualities.bitrate(outDims.first, outDims.second, fpsForCalc, q.bpp)
            if (inputVideoBps > 200_000) min((inputVideoBps * q.ratio).toInt(), byBpp) else byBpp
        }

        val manualBps = if (bitrateAuto) {
            if (inputVideoBps > 200_000) (inputVideoBps * 0.85).toInt()
            else Qualities.bitrate(outDims.first, outDims.second, fpsForCalc, 0.06)
        } else {
            (customMbps * 1_000_000f).roundToInt()
        }

        val sizePlan = remember(durationMs, targetBytes, outDims, audioOutBps, enableCompression) {
            if (!enableCompression || durationMs <= 0) null
            else TargetBitrate.plan(targetBytes, durationMs, outDims.first, outDims.second, false, audioOutBps)
        }

        val requestedVideoBps = when {
            !enableCompression -> 0
            mode == 0 -> sizePlan?.videoBitrate ?: 0
            mode == 1 -> qualityBps
            else -> manualBps
        }
        val effVideoBps = if (requestedVideoBps <= 0) 0
            else if (maxVideoBps > 0) min(requestedVideoBps, maxVideoBps)
            else requestedVideoBps
        val cappedToSource = requestedVideoBps > 0 && maxVideoBps > 0 && requestedVideoBps > maxVideoBps

        val estBytes = remember(effVideoBps, audioOutBps, durationMs, enableCompression) {
            if (!enableCompression || effVideoBps <= 0 || durationMs <= 0) 0L
            else (((effVideoBps.toLong() + audioOutBps) * durationMs / 8000.0) / TargetBitrate.CONTAINER_OVERHEAD).toLong()
        }
        val estPct = if (inSize > 0 && estBytes > 0) (estBytes * 100 / inSize).toInt() else -1

        val quality = Qualities.all[qualityIdx.coerceIn(0, Qualities.all.lastIndex)]
        val startLabel = when {
            !enableCompression -> "⚡  INSTANT CONVERT"
            mode == 0 -> "⚡  COMPRESS TO ${TargetBitrate.formatSizeShort(targetBytes)}"
            mode == 1 -> "⚡  COMPRESS • ${quality.label.uppercase()}"
            else -> "⚡  COMPRESS • ${TargetBitrate.formatBitrate(effVideoBps)}"
        }
        val st = singleTask?.state
        val singleHoldsControls = st == Compressor.TaskState.RUNNING ||
                st == Compressor.TaskState.PAUSED ||
                st == Compressor.TaskState.FAILED ||
                st == Compressor.TaskState.FINALIZING
        val singleActive = singleHoldsControls
        val batchPaused = batch.jobs.any { it.state == BatchJobState.PAUSED }
        val batchBusy = batch.isBusy || batchPaused
        val controlsEnabled = !busy && !singleHoldsControls && !(batchMode && batchBusy) && !probing
        val canStart = !busy && !singleHoldsControls && inUri != null && !probing && !batchMode
        val modeToggleEnabled = !busy && !singleHoldsControls && !batchBusy && !probing

        fun startInstant(uri: Uri, pp: MediaProbe) {
            singleTask = null
            runJob?.cancel()
            runJob = scope.launch {
                busy = true
                err = null
                outFile = null
                galleryNote = null
                progress = 0
                elapsedSec = 0
                etaSec = -1
                window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                CompressService.start(this@MainActivity)

                val t0 = System.currentTimeMillis()
                var lastNotif = 0L
                var shownPct = 0

                fun publish(pct: Int, label: String) {
                    val now = System.currentTimeMillis()
                    val el = ((now - t0) / 1000L).toInt().coerceAtLeast(0)
                    val clamped = maxOf(pct.coerceIn(0, 100), shownPct)
                    shownPct = clamped
                    progress = clamped
                    elapsedSec = el
                    etaSec = when {
                        clamped >= 100 -> 0
                        clamped >= 3 && el >= 2 -> ((el.toLong() * (100 - clamped)) / clamped).toInt()
                        else -> -1
                    }
                    status = label
                    if (now - lastNotif >= 900 || clamped >= 100) {
                        lastNotif = now
                        CompressService.update(this@MainActivity, clamped, label)
                    }
                }

                try {
                    val outExt = resolveExt(pp.container, outChoice)
                    val outDir = (getExternalFilesDir(null) ?: filesDir)
                        .let { File(it, "TurboSqueeze").apply { mkdirs() } }
                    val base = (displayName?.substringBeforeLast('.') ?: "video")
                        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
                        .take(60)
                        .ifBlank { "video" }
                    val finalFile = File(outDir, "${base}_squeezed.$outExt")
                    if (finalFile.exists()) finalFile.delete()

                    publish(1, "Starting conversion…")
                    val inCont = pp.container
                    if (inCont == outExt) {
                        withContext(Dispatchers.IO) {
                            FastRemuxer.copyRaw(this@MainActivity, uri, finalFile.absolutePath) { pct ->
                                runOnUiThread { publish(pct * 97 / 100, "Copying stream…") }
                            }
                        }
                    } else if (outExt == "ts") {
                        withContext(Dispatchers.IO) {
                            TsMuxer.mp4ToTs(this@MainActivity, uri, finalFile.absolutePath) { pct ->
                                runOnUiThread { publish(pct * 97 / 100, "Remuxing to TS…") }
                            }
                        }
                    } else {
                        withContext(Dispatchers.IO) {
                            FastRemuxer.remuxCopy(
                                this@MainActivity, uri, finalFile.absolutePath,
                                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                            ) { pct ->
                                runOnUiThread { publish(pct * 97 / 100, "Remuxing…") }
                            }
                        }
                    }

                    val secs = ((System.currentTimeMillis() - t0) / 1000L).toInt()
                    val mime = if (outExt == "ts") "video/mp2t" else "video/mp4"
                    publish(98, "Saving to Movies/TurboSqueeze…")
                    val gal = withContext(Dispatchers.IO) { saveToPublicGallery(finalFile, mime) }
                    galleryNote = gal
                    status = if (gal != null) {
                        "Done in ${fmtElapsed(secs)} • saved to Movies/TurboSqueeze"
                    } else {
                        "Done in ${fmtElapsed(secs)} • saved in app storage"
                    }
                    publish(100, status)
                    outFile = finalFile
                } catch (e: CancellationException) {
                    status = "Cancelled"
                    throw e
                } catch (e: Exception) {
                    err = "Failed: ${(e.message ?: e.toString()).take(600)}"
                    status = "Idle"
                } finally {
                    busy = false
                    runJob = null
                    try { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
                    CompressService.stop(this@MainActivity)
                }
            }
        }

        fun startCompression() {
            val uri = inUri ?: return
            val pp = probe ?: return

            if (!enableCompression) {
                startInstant(uri, pp)
                return
            }
            outFile = null
            galleryNote = null
            if (pp.durationMs <= 0) {
                err = "Could not read duration"
                return
            }
            val vb = effVideoBps
            if (vb <= 0) {
                err = "Bitrate not computed — pick a video first"
                return
            }
            val ow = outDims.first.takeIf { it > 0 } ?: pp.width
            val oh = outDims.second.takeIf { it > 0 } ?: pp.height
            val applyResize = ow != pp.width || oh != pp.height
            val codecPref = when (codecChoice) {
                1 -> Compressor.CodecPref.HEVC
                2 -> Compressor.CodecPref.AVC
                else -> Compressor.CodecPref.AUTO
            }
            val codecName = when (codecPref) {
                Compressor.CodecPref.HEVC -> "HEVC"
                Compressor.CodecPref.AVC -> "AVC"
                else -> "AVC • fast"
            }
            val outExt = resolveExt(pp.container, outChoice)
            val outDir = (getExternalFilesDir(null) ?: filesDir)
                .let { File(it, "TurboSqueeze").apply { mkdirs() } }
            val base = (displayName?.substringBeforeLast('.') ?: "video")
                .replace(Regex("[^A-Za-z0-9._-]+"), "_")
                .take(60)
                .ifBlank { "video" }

            val encodeJob = Compressor.EncodeJob(
                videoBitrate = vb,
                audioBitrate = audioOutBps,
                codecPref = codecPref,
                outWidth = ow,
                outHeight = oh,
                applyResize = applyResize,
                frameRate = fpsCap,
                removeAudio = muted,
                keepAudioOriginal = keepAudio,
                expectedBytes = estBytes,
                durationMs = pp.durationMs,
                outExt = outExt
            )

            val old = singleTask
            if (old != null && old.state != Compressor.TaskState.DONE &&
                old.state != Compressor.TaskState.FINALIZING
            ) {
                old.cancel()
            }

            err = null
            singleLabel = "$codecName • ${TargetBitrate.formatBitrate(vb)} • ${ow}×${oh}"
            status = singleLabel
            val task = Compressor.Task(
                ctx = this@MainActivity,
                uri = uri,
                job = encodeJob,
                outDir = outDir,
                baseName = base,
                scope = scope,
                onTick = { t ->
                    CompressService.update(this@MainActivity, t.progress, status)
                },
                onStateChanged = { t ->
                    when (t.state) {
                        Compressor.TaskState.PAUSED -> {
                            status = "Paused at ${t.progress}%"
                            try { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
                            CompressService.stop(this@MainActivity)
                        }
                        Compressor.TaskState.DONE -> {
                            status = "Finished • ${TargetBitrate.formatSizeShort(t.finalFile.length())}"
                            try { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
                            CompressService.stop(this@MainActivity)
                        }
                        Compressor.TaskState.FAILED -> {
                            status = "Failed"
                            try { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
                            CompressService.stop(this@MainActivity)
                        }
                        Compressor.TaskState.CANCELED -> {
                            status = "Cancelled"
                            singleTask = null
                            try { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
                            CompressService.stop(this@MainActivity)
                        }
                        else -> {}
                    }
                }
            )
            singleTask = task
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            CompressService.start(this@MainActivity)
            task.start()
        }

        Box(Modifier.fillMaxSize().background(Bg)) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {

                // ================= SCROLLING CONTENT =================
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scroll)
                        .padding(horizontal = 18.dp)
                        .padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {

                    // ---------- HERO ----------
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(Color(0xFF8B5CF6), Color(0xFF4F7CFF), Color(0xFF22D3EE))
                                )
                            )
                    ) {
                        Text(
                            "⚡",
                            fontSize = 120.sp,
                            modifier = Modifier.align(Alignment.CenterEnd).alpha(0.16f)
                        )
                        Column(Modifier.padding(20.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.18f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("⚡", fontSize = 22.sp)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(
                                        "TURBO SQUEEZE",
                                        color = Color.White,
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.Black,
                                        letterSpacing = 1.5.sp
                                    )
                                    Text(
                                        "Hardware video compressor",
                                        color = Color.White.copy(alpha = 0.85f),
                                        fontSize = 12.sp
                                    )
                                }
                                Spacer(Modifier.weight(1f))
                                Box(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(Color.White.copy(alpha = 0.20f))
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        "v2.1.0",
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(
                                "Shrink big videos in a fraction of the time — your phone's silicon does the work.",
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                HeroBadge("HARDWARE")
                                HeroBadge("NO FFMPEG")
                                HeroBadge("FAST")
                            }
                        }
                    }

                    // ---------- MODE ----------
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SelectChip(
                            label = "Single video",
                            selected = !batchMode,
                            modifier = Modifier.weight(1f),
                            enabled = modeToggleEnabled
                        ) { batchMode = false }
                        SelectChip(
                            label = "Batch • ${batch.jobs.size}",
                            selected = batchMode,
                            modifier = Modifier.weight(1f),
                            enabled = modeToggleEnabled
                        ) { batchMode = true }
                    }

                    // ---------- 1. INPUT ----------
                    if (!batchMode) {
                    SectionCard {
                        SectionHeader(
                            "01",
                            "Input video",
                            if (p != null) "${p.container.uppercase()} • ${codecName(p.videoMime)}"
                            else "Pick a clip from your gallery"
                        )

                        if (inUri == null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(148.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color(0xFF161D2C), Color(0xFF0C111B))
                                        )
                                    )
                                    .border(1.dp, Stroke, RoundedCornerShape(18.dp))
                                    .clickable(enabled = controlsEnabled && !probing) { pickLauncher.launch(arrayOf("video/*")) },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("🎬", fontSize = 34.sp)
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        "Tap to pick a video",
                                        color = TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text("MP4 · MKV · MOV · TS · WEBM", color = TextMuted, fontSize = 11.sp)
                                }
                            }
                        } else {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color(0xFF0A0F18))
                            ) {
                                thumb?.let { bmp ->
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Video thumbnail",
                                        modifier = Modifier.matchParentSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                }
                                if (thumb == null) {
                                    Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
                                        Text("🎬", fontSize = 40.sp)
                                    }
                                }
                                Box(
                                    Modifier
                                        .matchParentSize()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color.Transparent, Color(0xD9070A11))
                                            )
                                        )
                                )
                                if (probing) {
                                    Box(
                                        Modifier.matchParentSize().background(Color(0x88000000)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(color = Accent2, strokeWidth = 3.dp)
                                    }
                                }
                                if (p != null) {
                                    Text(
                                        p.container.uppercase(),
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(10.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0x99000000))
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                Row(
                                    Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Bottom
                                ) {
                                    Text(
                                        "SOURCE",
                                        color = Color.White.copy(alpha = 0.85f),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.2.sp
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (durationMs > 0) OverlayPill(fmtDur(durationMs))
                                        if ((p?.width ?: 0) > 0) OverlayPill("${p?.width}×${p?.height}")
                                    }
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        displayName ?: "Selected video",
                                        color = TextPrimary,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (inSize > 0) MetaPill(TargetBitrate.formatSizeShort(inSize))
                                        if (durationMs > 0) MetaPill(fmtDur(durationMs))
                                        if (inputVideoBps > 0) MetaPill(TargetBitrate.formatBitrate(inputVideoBps))
                                        if (sourceFps > 0) MetaPill("$sourceFps fps")
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                SelectChip(
                                    label = "Change",
                                    selected = false,
                                    enabled = controlsEnabled && !probing
                                ) { pickLauncher.launch(arrayOf("video/*")) }
                            }
                        }
                    }
                    } else {
                        SectionCard {
                            SectionHeader(
                                "01",
                                "Batch videos",
                                if (batch.jobs.isEmpty()) "Select any number of videos"
                                else "${batch.jobs.size} videos • ${TargetBitrate.formatSizeShort(batch.totalBytes)}"
                            )

                            if (batch.jobs.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(148.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color(0xFF161D2C), Color(0xFF0C111B))
                                            )
                                        )
                                        .border(1.dp, Stroke, RoundedCornerShape(18.dp))
                                        .clickable(enabled = controlsEnabled) {
                                            batchPickLauncher.launch(arrayOf("video/*"))
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("🎬", fontSize = 34.sp)
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            "Select videos",
                                            color = TextPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            "Pick any number — they all start together",
                                            color = TextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            } else {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SelectChip("➕  Add videos", false, enabled = controlsEnabled) {
                                        batchPickLauncher.launch(arrayOf("video/*"))
                                    }
                                    SelectChip("Apply settings to all", false, enabled = controlsEnabled) {
                                        batch.applyAll(currentSettings())
                                    }
                                    SelectChip("Clear", false, enabled = controlsEnabled) {
                                        expandedJobId = null
                                        batch.clear()
                                    }
                                }
                                if (batch.loading > 0) {
                                    Text(
                                        "Reading ${batch.loading} video(s)…",
                                        color = Accent2,
                                        fontSize = 12.sp
                                    )
                                }
                                batch.jobs.forEach { job ->
                                    BatchItemCard(
                                        job = job,
                                        expanded = expandedJobId == job.id,
                                        onToggle = {
                                            expandedJobId = if (expandedJobId == job.id) null else job.id
                                        },
                                        onRemove = { batch.remove(job) },
                                        onStop = { batch.pause(job) },
                                        onResume = { batch.resume(job) },
                                        onCancel = { batch.cancel(job) },
                                        onOpen = { f -> openFile(f) },
                                        onShare = { f -> shareFile(f) }
                                    )
                                }
                            }
                            batch.error?.let {
                                Text(it, color = Danger, fontSize = 12.sp)
                            }
                            if (batch.jobs.size > 1) {
                                Text(
                                    "Phone encoder limit: up to ${batch.maxParallel} at once. " +
                                            "The rest start automatically when a slot frees.",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    // ---------- 2. COMPRESSION ----------
                    SectionCard {
                        SectionHeader(
                            "02",
                            "Compression",
                            if (enableCompression) "Hardware re-encode" else "Instant rewrap • same size"
                        ) {
                            Switch(
                                checked = enableCompression,
                                onCheckedChange = { enableCompression = it },
                                enabled = controlsEnabled,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Bg,
                                    checkedTrackColor = Mint,
                                    uncheckedThumbColor = TextMuted,
                                    uncheckedTrackColor = ChipBg
                                )
                            )
                        }

                        if (enableCompression) {
                            FieldLabel("METHOD")
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SelectChip("🎯  Target size", mode == 0, enabled = controlsEnabled) { mode = 0 }
                                SelectChip("✨  Quality", mode == 1, enabled = controlsEnabled) { mode = 1 }
                                SelectChip("🎛  Bitrate", mode == 2, enabled = controlsEnabled) { mode = 2 }
                            }

                            // ---- Target size mode ----
                            if (mode == 0) {
                                if (inSize <= 0 || p == null || durationMs <= 0) {
                                    Text(
                                        "Pick a video above — the size slider adapts to your file.",
                                        color = TextSecondary,
                                        fontSize = 12.sp
                                    )
                                } else {
                                    val step = maxOf(1f, (maxMBf - minMBf) / 50f)
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        IconCircleButton("−", enabled = controlsEnabled) {
                                            targetMB = (targetMB - step).coerceIn(minMBf, maxMBf)
                                        }
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                TargetBitrate.formatSizeShort(targetBytes),
                                                color = TextPrimary,
                                                fontSize = 32.sp,
                                                fontWeight = FontWeight.Black
                                            )
                                            Text("target size", color = TextMuted, fontSize = 11.sp)
                                        }
                                        IconCircleButton("+", enabled = controlsEnabled) {
                                            targetMB = (targetMB + step).coerceIn(minMBf, maxMBf)
                                        }
                                    }
                                    Slider(
                                        value = targetMB.coerceIn(minMBf, maxMBf),
                                        onValueChange = { targetMB = it },
                                        valueRange = minMBf..maxMBf,
                                        enabled = controlsEnabled,
                                        colors = SliderDefaults.colors(
                                            thumbColor = Accent2,
                                            activeTrackColor = Accent,
                                            inactiveTrackColor = Color(0xFF1C2434)
                                        )
                                    )
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        listOf(0.25f, 0.50f, 0.75f).forEach { frac ->
                                            val mb = (inSize / 1_000_000f * frac).coerceIn(minMBf, maxMBf)
                                            QuickSizeChip(
                                                percent = "${(frac * 100).roundToInt()}%",
                                                size = TargetBitrate.formatSizeShort((mb * 1_000_000).toLong()),
                                                modifier = Modifier.weight(1f),
                                                enabled = controlsEnabled
                                            ) { targetMB = mb }
                                        }
                                    }
                                    val audioLabel = if (muted) "muted" else if (keepAudio) "original" else "$audioKbps kbps"
                                    Text(
                                        "→ video ${TargetBitrate.formatBitrate(effVideoBps)}  •  audio $audioLabel",
                                        color = Mint,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (estPct in 0..100) {
                                        Text(
                                            "Est. output ${TargetBitrate.formatSizeShort(estBytes)}  •  ${estPct}% of source",
                                            color = TextSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                    if (cappedToSource) {
                                        Text(
                                            "🔒 Capped at ${TargetBitrate.formatBitrate(effVideoBps)} so the output can never grow past the source.",
                                            color = Amber,
                                            fontSize = 11.sp
                                        )
                                    }
                                    if (effVideoBps < 1_500_000 && (outDims.first * outDims.second) > 1_000_000) {
                                        Text(
                                            "⚠ Very low bitrate for ${outDims.first}×${outDims.second} — pick HEVC or a lower resolution.",
                                            color = Amber,
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }

                            // ---- Quality mode ----
                            if (mode == 1) {
                                FieldLabel("QUALITY PRESET")
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Qualities.all.forEachIndexed { i, q ->
                                        SelectChip(q.label, qualityIdx == i, enabled = controlsEnabled) { qualityIdx = i }
                                    }
                                }
                                Text(quality.desc, color = TextSecondary, fontSize = 12.sp)
                                val qualitySummary = buildString {
                                    append("→ video ${TargetBitrate.formatBitrate(effVideoBps)}")
                                    if (estBytes > 0) append("  •  est. ${TargetBitrate.formatSizeShort(estBytes)}")
                                }
                                Text(
                                    qualitySummary,
                                    color = Mint,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (estPct in 0..100) {
                                    Text(
                                        "${estPct}% of source • the preset is a fraction of the source bitrate, so it always shrinks.",
                                        color = TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                                if (cappedToSource) {
                                    Text(
                                        "🔒 Capped at ${TargetBitrate.formatBitrate(effVideoBps)} to stay below the source size.",
                                        color = Amber,
                                        fontSize = 11.sp
                                    )
                                }
                            }

                            // ---- Manual bitrate mode ----
                            if (mode == 2) {
                                FieldLabel("VIDEO BITRATE")
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SelectChip("AUTO • smart", bitrateAuto, enabled = controlsEnabled) { bitrateAuto = true }
                                    SelectChip("MANUAL", !bitrateAuto, enabled = controlsEnabled) { bitrateAuto = false }
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    IconCircleButton("−", enabled = controlsEnabled && !bitrateAuto) {
                                        customMbps = (customMbps - 0.5f).coerceIn(0.2f, 100f)
                                        bitrateAuto = false
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            if (bitrateAuto) TargetBitrate.formatBitrate(manualBps)
                                            else String.format(Locale.US, "%.1f Mbps", customMbps),
                                            color = TextPrimary,
                                            fontSize = 28.sp,
                                            fontWeight = FontWeight.Black
                                        )
                                        Text(
                                            if (bitrateAuto) "85% of source • auto" else "manual bitrate",
                                            color = TextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                    IconCircleButton("+", enabled = controlsEnabled && !bitrateAuto) {
                                        customMbps = (customMbps + 0.5f).coerceIn(0.2f, 100f)
                                        bitrateAuto = false
                                    }
                                }
                                Slider(
                                    value = if (bitrateAuto) (manualBps / 1_000_000f).coerceIn(0.2f, 100f) else customMbps,
                                    onValueChange = { customMbps = it; bitrateAuto = false },
                                    valueRange = 0.2f..100f,
                                    enabled = controlsEnabled,
                                    colors = SliderDefaults.colors(
                                        thumbColor = Accent2,
                                        activeTrackColor = Accent,
                                        inactiveTrackColor = Color(0xFF1C2434)
                                    )
                                )
                                Text(
                                    "Bitrate = data used every second. Higher = sharper but bigger. AUTO keeps ~85% of the source, so the file always shrinks.",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                                if (estBytes > 0) {
                                    Text(
                                        "Est. output ${TargetBitrate.formatSizeShort(estBytes)}  •  ${estPct}% of source",
                                        color = Mint,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (cappedToSource) {
                                    Text(
                                        "🔒 Capped at ${TargetBitrate.formatBitrate(effVideoBps)} so the file never grows.",
                                        color = Amber,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }

                    // ---------- 3. PICTURE ----------
                    if (enableCompression) {
                        SectionCard {
                            SectionHeader(
                                "03",
                                "Picture",
                                if (outDims.first > 0) "Output ${outDims.first}×${outDims.second}" else "Choose output size"
                            )
                            FieldLabel("RESOLUTION")
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Resolutions.all.forEachIndexed { i, r ->
                                    SelectChip(r.label, resIdx == i, enabled = controlsEnabled) { resIdx = i }
                                }
                            }
                            FieldLabel("FRAME RATE")
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                fpsLabels.forEachIndexed { i, l ->
                                    SelectChip(l, fpsIdx == i, enabled = controlsEnabled) { fpsIdx = i }
                                }
                            }
                            Text(
                                "30 fps caps a 60 fps source — roughly 2× faster encoding.",
                                color = TextMuted,
                                fontSize = 11.sp
                            )
                            FieldLabel("VIDEO CODEC")
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SelectChip("Auto • fastest", codecChoice == 0, enabled = controlsEnabled) { codecChoice = 0 }
                                SelectChip("HEVC • smaller", codecChoice == 1, enabled = controlsEnabled) { codecChoice = 1 }
                                SelectChip("AVC • compatible", codecChoice == 2, enabled = controlsEnabled) { codecChoice = 2 }
                            }
                            Text(
                                "Auto uses AVC, the fastest hardware encoder. HEVC makes smaller files at the same bitrate but encodes 2–3× slower.",
                                color = TextMuted,
                                fontSize = 11.sp
                            )
                        }

                        // ---------- 4. AUDIO ----------
                        SectionCard {
                            SectionHeader("04", "Audio", "Passthrough or re-encode")
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SelectChip("Keep original", audioChoice == 0, enabled = controlsEnabled) { audioChoice = 0 }
                                SelectChip("192 kbps", audioChoice == 1, enabled = controlsEnabled) { audioChoice = 1 }
                                SelectChip("128 kbps", audioChoice == 2, enabled = controlsEnabled) { audioChoice = 2 }
                                SelectChip("96 kbps", audioChoice == 3, enabled = controlsEnabled) { audioChoice = 3 }
                                SelectChip("🔇 Mute", audioChoice == 4, enabled = controlsEnabled) { audioChoice = 4 }
                            }
                        }
                    }

                    // ---------- 5. OUTPUT ----------
                    SectionCard {
                        SectionHeader(
                            if (enableCompression) "05" else "03",
                            "Output",
                            "Container format"
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SelectChip("Same as input", outChoice == 0, enabled = controlsEnabled) { outChoice = 0 }
                            SelectChip("MP4", outChoice == 1, enabled = controlsEnabled) { outChoice = 1 }
                            SelectChip("TS", outChoice == 2, enabled = controlsEnabled) { outChoice = 2 }
                        }
                        if (!enableCompression) {
                            Text(
                                "Compression is OFF → instant stream copy. Size stays the same; only the container changes.",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }

                    // ---------- RESULT / ERROR ----------
                    val taskError = singleTask?.takeIf { it.state == Compressor.TaskState.FAILED }?.error
                    (taskError ?: err)?.let { msg ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            color = Color(0xFF2A1218),
                            border = BorderStroke(1.dp, Danger.copy(alpha = 0.4f))
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Something went wrong", color = Danger, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(msg, color = Color(0xFFFFC9D1), fontSize = 12.sp)
                            }
                        }
                    }

                    val doneTask = singleTask?.takeIf { it.state == Compressor.TaskState.DONE }
                    val doneFile = doneTask?.finalFile ?: outFile
                    doneFile?.let { f ->
                        val outLen = f.length()
                        val ratio = if (inSize > 0 && outLen > 0) (outLen * 100 / inSize).toInt() else -1
                        SectionCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("✅", fontSize = 26.sp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Compression complete",
                                        color = TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp
                                    )
                                    Text(
                                        f.name,
                                        color = TextMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StatBox("BEFORE", TargetBitrate.formatSizeShort(inSize), Modifier.weight(1f))
                                StatBox("AFTER", TargetBitrate.formatSizeShort(outLen), Modifier.weight(1f))
                                StatBox(
                                    "SAVED",
                                    if (ratio in 0..100) "${100 - ratio}%" else "—",
                                    Modifier.weight(1f),
                                    highlight = true
                                )
                            }
                            val savedToGallery = doneTask?.savedToGallery ?: (galleryNote != null)
                            if (savedToGallery) {
                                Text(
                                    "📁 Saved to Movies/TurboSqueeze",
                                    color = Mint,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SelectChip("Open", selected = true) { openFile(f) }
                                SelectChip("Share", selected = false) { shareFile(f) }
                            }
                        }
                    }

                    Spacer(Modifier.height(28.dp))
                }

                // ================= BOTTOM BAR =================
                Column(Modifier.fillMaxWidth()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        Color.Transparent,
                                        Accent.copy(alpha = 0.7f),
                                        Accent2.copy(alpha = 0.7f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )
                    Column(
                        Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when {
                            batchMode -> {
                                val batchActive = batch.isBusy ||
                                        batch.jobs.any { it.state == BatchJobState.PAUSED }
                                if (batchActive) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(22.dp),
                                        color = Surface1,
                                        border = BorderStroke(1.dp, Accent.copy(alpha = 0.35f))
                                    ) {
                                        Column(
                                            Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        "BATCH",
                                                        color = Accent2,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        letterSpacing = 1.5.sp
                                                    )
                                                    Text(
                                                        "${batch.doneCount} of ${batch.jobs.size} done",
                                                        color = TextPrimary,
                                                        fontSize = 22.sp,
                                                        fontWeight = FontWeight.Black
                                                    )
                                                }
                                                Column(horizontalAlignment = Alignment.End) {
                                                    Text(
                                                        "${batch.runningCount} encoding",
                                                        color = Mint,
                                                        fontSize = 11.sp
                                                    )
                                                    Text(
                                                        "${batch.waitingCount} waiting",
                                                        color = TextMuted,
                                                        fontSize = 11.sp
                                                    )
                                                }
                                            }
                                            LinearProgressIndicator(
                                                progress = batch.overallProgress() / 100f,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(8.dp)
                                                    .clip(RoundedCornerShape(4.dp)),
                                                color = Mint,
                                                trackColor = Color(0xFF1C2434)
                                            )
                                            Text(
                                                "Up to ${batch.maxParallel} at once • phone encoder limit",
                                                color = TextMuted,
                                                fontSize = 10.sp
                                            )
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "You can leave the app.",
                                                    color = TextMuted,
                                                    fontSize = 10.sp
                                                )
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    if (batch.jobs.any {
                                                            it.state == BatchJobState.PAUSED ||
                                                                    (it.state == BatchJobState.FAILED && it.task != null)
                                                        }
                                                    ) {
                                                        Text(
                                                            "Resume all",
                                                            color = Mint,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(10.dp))
                                                                .clickable { batch.resumeAll() }
                                                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                    Text(
                                                        "Stop all",
                                                        color = Amber,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .clickable { batch.pauseAll() }
                                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                                    )
                                                    Text(
                                                        "Cancel all",
                                                        color = Danger,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .clickable { batch.cancelAll() }
                                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    val batchCanStart = batch.jobs.isNotEmpty() &&
                                            !batch.isBusy && !batchPaused && batch.loading == 0 &&
                                            enableCompression && !busy && !singleHoldsControls
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(58.dp)
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(
                                                if (batchCanStart) Brush.horizontalGradient(
                                                    listOf(Color(0xFF8B5CF6), Color(0xFF3B82F6), Color(0xFF22D3EE))
                                                ) else SolidColor(Color(0xFF1A2131))
                                            )
                                            .clickable(enabled = batchCanStart) {
                                                status = "Batch started."
                                                batch.startAll(currentSettings())
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            if (batch.jobs.isEmpty()) "SELECT VIDEOS ABOVE"
                                            else "⚡  START BATCH • ${batch.jobs.size} VIDEOS",
                                            color = if (batchCanStart) Color.White else TextMuted,
                                            fontWeight = FontWeight.Black,
                                            fontSize = 15.sp,
                                            letterSpacing = 0.5.sp
                                        )
                                    }
                                    Text(
                                        if (!enableCompression) "Turn Compression ON for batch."
                                        else "Each video keeps its own target/quality. Codec, audio and output are shared.",
                                        color = TextMuted,
                                        fontSize = 11.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            singleActive -> {
                                val t = singleTask
                                if (t != null) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(22.dp),
                                        color = Surface1,
                                        border = BorderStroke(1.dp, Accent.copy(alpha = 0.35f))
                                    ) {
                                        Column(
                                            Modifier.padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        when (t.state) {
                                                            Compressor.TaskState.PAUSED -> "PAUSED"
                                                            Compressor.TaskState.FINALIZING -> "SAVING"
                                                            Compressor.TaskState.FAILED -> "FAILED"
                                                            else -> "WORKING"
                                                        },
                                                        color = when (t.state) {
                                                            Compressor.TaskState.FAILED -> Danger
                                                            Compressor.TaskState.PAUSED -> Amber
                                                            else -> Accent2
                                                        },
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        letterSpacing = 1.5.sp
                                                    )
                                                    Row(verticalAlignment = Alignment.Bottom) {
                                                        Text(
                                                            "${t.progress}",
                                                            color = TextPrimary,
                                                            fontSize = 30.sp,
                                                            fontWeight = FontWeight.Black
                                                        )
                                                        Text(
                                                            "%",
                                                            color = TextSecondary,
                                                            fontSize = 14.sp,
                                                            modifier = Modifier.padding(bottom = 5.dp)
                                                        )
                                                    }
                                                }
                                                Column(horizontalAlignment = Alignment.End) {
                                                    Text(
                                                        "${fmtElapsed(t.elapsedSec)} elapsed",
                                                        color = TextSecondary,
                                                        fontSize = 11.sp
                                                    )
                                                    Text(
                                                        when {
                                                            t.state == Compressor.TaskState.PAUSED -> "paused — resume to continue"
                                                            t.state == Compressor.TaskState.FINALIZING -> "saving to gallery…"
                                                            t.state == Compressor.TaskState.FAILED -> "tap Resume to retry"
                                                            t.resumed -> "resumed"
                                                            t.etaSec > 0 -> "~${fmtElapsed(t.etaSec)} left"
                                                            t.progress >= 2 -> "estimating…"
                                                            else -> ""
                                                        },
                                                        color = TextMuted,
                                                        fontSize = 11.sp
                                                    )
                                                }
                                            }
                                            LinearProgressIndicator(
                                                progress = t.progress / 100f,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(8.dp)
                                                    .clip(RoundedCornerShape(4.dp)),
                                                color = Mint,
                                                trackColor = Color(0xFF1C2434)
                                            )
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    status,
                                                    color = TextSecondary,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.weight(1f),
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (t.writtenBytes > 0) {
                                                    Spacer(Modifier.width(8.dp))
                                                    val realtime = if (t.elapsedSec > 0 && t.progress > 0 && t.job.durationMs > 0) {
                                                        (t.job.durationMs * t.progress / 100.0 / 1000.0) / t.elapsedSec
                                                    } else 0.0
                                                    val realtimeText = if (realtime > 0) " • " + String.format(
                                                        Locale.US, "%.1f× realtime", realtime
                                                    ) else ""
                                                    Text(
                                                        TargetBitrate.formatSizeShort(t.writtenBytes) + realtimeText,
                                                        color = Mint,
                                                        fontSize = 11.sp,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    if (t.state == Compressor.TaskState.PAUSED)
                                                        "Partial file kept — Resume continues."
                                                    else "Partial file is kept if you stop.",
                                                    color = TextMuted,
                                                    fontSize = 10.sp
                                                )
                                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    if (t.state == Compressor.TaskState.PAUSED ||
                                                        t.state == Compressor.TaskState.FAILED
                                                    ) {
                                                        Text(
                                                            "Resume",
                                                            color = Mint,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(10.dp))
                                                                .clickable {
                                                                    CompressService.start(this@MainActivity)
                                                                    try {
                                                                        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                                                    } catch (_: Exception) {}
                                                                    status = singleLabel
                                                                    t.resume()
                                                                }
                                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                    if (t.state == Compressor.TaskState.RUNNING) {
                                                        Text(
                                                            "Stop",
                                                            color = Amber,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(10.dp))
                                                                .clickable { t.stop() }
                                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                    if (t.state != Compressor.TaskState.FINALIZING) {
                                                        Text(
                                                            "Cancel",
                                                            color = Danger,
                                                            fontSize = 12.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(10.dp))
                                                                .clickable { t.cancel() }
                                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            busy -> {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(22.dp),
                                    color = Surface1,
                                    border = BorderStroke(1.dp, Accent.copy(alpha = 0.35f))
                                ) {
                                    Column(
                                        Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    "CONVERTING",
                                                    color = Accent2,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    letterSpacing = 1.5.sp
                                                )
                                                Text(
                                                    "$progress%",
                                                    color = TextPrimary,
                                                    fontSize = 28.sp,
                                                    fontWeight = FontWeight.Black
                                                )
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    "${fmtElapsed(elapsedSec)} elapsed",
                                                    color = TextSecondary,
                                                    fontSize = 11.sp
                                                )
                                                Text(
                                                    if (etaSec > 0) "~${fmtElapsed(etaSec)} left" else "estimating…",
                                                    color = TextMuted,
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }
                                        LinearProgressIndicator(
                                            progress = progress / 100f,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(8.dp)
                                                .clip(RoundedCornerShape(4.dp)),
                                            color = Mint,
                                            trackColor = Color(0xFF1C2434)
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                status,
                                                color = TextSecondary,
                                                fontSize = 11.sp,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                "Cancel",
                                                color = Danger,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable { runJob?.cancel() }
                                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            else -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(58.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(
                                            if (canStart) Brush.horizontalGradient(
                                                listOf(Color(0xFF8B5CF6), Color(0xFF3B82F6), Color(0xFF22D3EE))
                                            ) else SolidColor(Color(0xFF1A2131))
                                        )
                                        .clickable(enabled = canStart) { startCompression() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        startLabel,
                                        color = if (canStart) Color.White else TextMuted,
                                        fontWeight = FontWeight.Black,
                                        fontSize = 15.sp,
                                        letterSpacing = 0.5.sp
                                    )
                                }
                                Text(
                                    status,
                                    color = TextMuted,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun codecName(mime: String?): String = when {
        mime == null -> "video"
        mime.contains("hevc", true) || mime.contains("h265", true) -> "HEVC"
        mime.contains("avc", true) || mime.contains("h264", true) -> "AVC"
        mime.contains("av01", true) -> "AV1"
        mime.contains("vp9", true) -> "VP9"
        mime.contains("vp8", true) -> "VP8"
        else -> mime.substringAfter('/').uppercase()
    }

    private fun readMeta(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = 0L
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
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

    private fun loadThumbnail(uri: Uri): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(this, uri)
            val bmp = if (Build.VERSION.SDK_INT >= 27) {
                mmr.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 405)
            } else {
                mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
            if (bmp != null && bmp.width > 720) {
                val h = max(1, (720f * bmp.height / bmp.width).roundToInt())
                Bitmap.createScaledBitmap(bmp, 720, h, true)
            } else {
                bmp
            }
        } catch (_: Exception) {
            null
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun resolveExt(inContainer: String?, choice: Int): String {
        return when (choice) {
            1 -> "mp4"
            2 -> "ts"
            else -> when (inContainer) {
                "ts" -> "ts"
                "mp4", "mov" -> "mp4"
                else -> "mp4"
            }
        }
    }

    private fun fmtDur(ms: Long): String {
        if (ms <= 0) return "?"
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }

    private fun fmtElapsed(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    private fun saveToPublicGallery(f: File, mime: String): String? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Movies/TurboSqueeze")
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val coll = android.provider.MediaStore.Video.Media
                    .getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = contentResolver.insert(coll, values) ?: return null
                contentResolver.openOutputStream(uri)?.use { out ->
                    f.inputStream().use { inp ->
                        val buf = ByteArray(1024 * 1024)
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                val done = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                }
                contentResolver.update(uri, done, null, null)
                uri.toString()
            } else {
                @Suppress("DEPRECATION")
                val movies = android.os.Environment
                    .getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES)
                val dir = File(movies, "TurboSqueeze").apply { mkdirs() }
                val dest = File(dir, f.name)
                f.copyTo(dest, overwrite = true)
                sendBroadcast(Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(dest)))
                dest.absolutePath
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun openFile(f: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", f)
            val i = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, if (f.extension == "ts") "video/mp2t" else "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, "Open video"))
        } catch (e: Exception) {
            shareFile(f)
        }
    }

    private fun shareFile(f: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", f)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(i, "Share video"))
        } catch (_: Exception) {}
    }
}

// ==================== UI BUILDING BLOCKS ====================

@Composable
private fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = Surface1,
        border = BorderStroke(1.dp, Stroke),
        contentColor = TextPrimary
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
private fun SectionHeader(
    index: String,
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Text(index, color = Accent2, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title.uppercase(),
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                letterSpacing = 1.2.sp
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(
        text,
        color = TextMuted,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp
    )
}

@Composable
private fun SelectChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val bg: Brush = if (selected) {
        Brush.linearGradient(listOf(Accent, AccentDeep))
    } else {
        SolidColor(ChipBg)
    }
    val fg = when {
        !enabled -> TextMuted.copy(alpha = 0.45f)
        selected -> Color.White
        else -> TextSecondary
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, if (selected) Color.Transparent else Stroke, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun QuickSizeChip(
    percent: String,
    size: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(ChipBg)
            .border(1.dp, Stroke, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(percent, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(size, color = TextMuted, fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun IconCircleButton(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(ChipBg)
            .border(1.dp, Stroke, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (enabled) TextPrimary else TextMuted.copy(alpha = 0.4f),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun HeroBadge(text: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
    }
}

@Composable
private fun MetaPill(text: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Surface2)
            .border(1.dp, Stroke, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text, color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun OverlayPill(text: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xB3000000))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun StatBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    highlight: Boolean = false
) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(ChipBg)
            .border(1.dp, Stroke, RoundedCornerShape(14.dp))
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = TextMuted, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            color = if (highlight) Mint else TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

// ==================== BATCH ITEM CARD ====================

@Composable
private fun BatchItemCard(
    job: BatchJob,
    expanded: Boolean,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
    onStop: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (File) -> Unit,
    onShare: (File) -> Unit
) {
    val editable = job.state == BatchJobState.READY ||
            job.state == BatchJobState.FAILED ||
            job.state == BatchJobState.CANCELED
    val quality = Qualities.all[job.qualityIdx.coerceIn(0, Qualities.all.lastIndex)]
    val resLabel = Resolutions.all[job.resIdx.coerceIn(0, Resolutions.all.lastIndex)].label
    val fpsLabel = listOf("Original", "60 fps", "30 fps", "24 fps")[job.fpsIdx.coerceIn(0, 3)]
    val baseSummary = when (job.mode) {
        1 -> "Quality ${quality.label}"
        2 -> "Batch bitrate"
        else -> "Target ${TargetBitrate.formatSizeShort(job.targetBytes)}"
    }
    val summary = "$baseSummary • $resLabel • $fpsLabel"

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Surface2,
        border = BorderStroke(1.dp, Stroke)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🎬", fontSize = 22.sp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        job.name,
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${TargetBitrate.formatSizeShort(job.inSize)} • ${fmtDurCard(job.durationMs)}",
                        color = TextMuted,
                        fontSize = 10.sp
                    )
                }
                val stateText = when (job.state) {
                    BatchJobState.DONE -> "✅"
                    BatchJobState.FAILED -> "⚠️"
                    BatchJobState.CANCELED -> "Canceled"
                    BatchJobState.WAITING -> "Waiting"
                    BatchJobState.RUNNING -> "Encoding"
                    BatchJobState.PAUSED -> "Paused"
                    BatchJobState.FINALIZING -> "Saving"
                    BatchJobState.READY -> "Ready"
                }
                Text(
                    stateText,
                    color = when (job.state) {
                        BatchJobState.DONE -> Mint
                        BatchJobState.FAILED -> Danger
                        BatchJobState.PAUSED -> Amber
                        BatchJobState.RUNNING -> Accent2
                        else -> TextMuted
                    },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                if (job.state != BatchJobState.RUNNING && job.state != BatchJobState.FINALIZING) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "✕",
                        color = TextMuted,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onRemove() }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            if (editable) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        summary,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    SelectChip("Customize", expanded, enabled = true) { onToggle() }
                }
                if (expanded) {
                    FieldLabel("METHOD")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SelectChip("Target size", job.mode == 0) { job.mode = 0 }
                        SelectChip("Quality", job.mode == 1) { job.mode = 1 }
                        SelectChip("Bitrate", job.mode == 2) { job.mode = 2 }
                    }
                    if (job.mode == 0) {
                        val bounds = TargetBitrate.sizeBounds(job.inSize)
                        val minMb = bounds.first / 1_000_000f
                        val maxMb = (bounds.second / 1_000_000f).coerceAtLeast(minMb + 0.5f)
                        val step = maxOf(1f, (maxMb - minMb) / 50f)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            IconCircleButton("−") {
                                job.targetMb = (job.targetMb - step).coerceIn(minMb, maxMb)
                            }
                            Text(
                                TargetBitrate.formatSizeShort(job.targetBytes),
                                color = TextPrimary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Black
                            )
                            IconCircleButton("+") {
                                job.targetMb = (job.targetMb + step).coerceIn(minMb, maxMb)
                            }
                        }
                        Slider(
                            value = job.targetMb.coerceIn(minMb, maxMb),
                            onValueChange = { job.targetMb = it },
                            valueRange = minMb..maxMb,
                            colors = SliderDefaults.colors(
                                thumbColor = Accent2,
                                activeTrackColor = Accent,
                                inactiveTrackColor = Color(0xFF1C2434)
                            )
                        )
                    }
                    if (job.mode == 1) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Qualities.all.forEachIndexed { i, q ->
                                SelectChip(q.label, job.qualityIdx == i) { job.qualityIdx = i }
                            }
                        }
                    }
                    if (job.mode == 2) {
                        Text(
                            "Uses the batch Bitrate setting above (Auto or Manual).",
                            color = TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    FieldLabel("RESOLUTION")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Resolutions.all.forEachIndexed { i, r ->
                            SelectChip(r.label, job.resIdx == i) { job.resIdx = i }
                        }
                    }
                    FieldLabel("FRAME RATE")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("Original", "60 fps", "30 fps", "24 fps").forEachIndexed { i, l ->
                            SelectChip(l, job.fpsIdx == i) { job.fpsIdx = i }
                        }
                    }
                }
            }

            when (job.state) {
                BatchJobState.WAITING -> {
                    Text(
                        "Waiting for a hardware encoder — starts automatically.",
                        color = Amber,
                        fontSize = 11.sp
                    )
                }
                BatchJobState.RUNNING -> {
                    LinearProgressIndicator(
                        progress = job.progress / 100f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = Mint,
                        trackColor = Color(0xFF1C2434)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${job.progress}% • ${TargetBitrate.formatSizeShort(job.written)}",
                            color = TextSecondary,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "Stop",
                            color = Amber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onStop() }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                        Text(
                            "Cancel",
                            color = Danger,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onCancel() }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                BatchJobState.PAUSED -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Paused at ${job.progress}% • partial file kept",
                            color = Amber,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "Resume",
                            color = Mint,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onResume() }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                        Text(
                            "Cancel",
                            color = Danger,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onCancel() }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
                BatchJobState.FINALIZING -> {
                    Text("Saving to Movies/TurboSqueeze…", color = Accent2, fontSize = 11.sp)
                }
                BatchJobState.DONE -> {
                    val out = job.output
                    val galleryText = if (job.savedToGallery) " • saved to gallery" else ""
                    Text(
                        "Done • ${TargetBitrate.formatSizeShort(out?.length() ?: 0L)}$galleryText",
                        color = Mint,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (out != null) {
                            SelectChip("Open", true) { onOpen(out) }
                            SelectChip("Share", false) { onShare(out) }
                        }
                    }
                }
                BatchJobState.FAILED -> {
                    Text(
                        job.error ?: "Failed",
                        color = Danger,
                        fontSize = 11.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (job.task != null) {
                            SelectChip("Resume", true) { onResume() }
                        }
                        SelectChip("Cancel", false) { onCancel() }
                    }
                }
                BatchJobState.CANCELED -> {
                    Text("Canceled — partial files deleted.", color = TextMuted, fontSize = 11.sp)
                    SelectChip("Remove", false) { onRemove() }
                }
                else -> {}
            }
        }
    }
}

private fun fmtDurCard(ms: Long): String {
    if (ms <= 0) return "?"
    val s = ms / 1000
    return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
}
