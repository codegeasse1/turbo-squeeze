package com.turbosqueeze.app

import android.content.Intent
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0B0E14)) {
                    App()
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun App() {
        val scope = rememberCoroutineScope()
        var inUri by remember { mutableStateOf<Uri?>(null) }
        var displayName by remember { mutableStateOf<String?>(null) }
        var inSize by remember { mutableStateOf(0L) }
        var probe by remember { mutableStateOf<MediaProbe?>(null) }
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
        var galleryNote by remember { mutableStateOf<String?>(null) }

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
        var err by remember { mutableStateOf<String?>(null) }

        val fpsOptions = listOf(0, 60, 30, 24)
        val fpsLabels = listOf("Original", "60 fps", "30 fps", "24 fps")

        val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                inUri = uri
                outFile = null
                err = null
                progress = 0
                scope.launch(Dispatchers.IO) {
                    probing = true
                    var name: String? = null
                    var sz = 0L
                    try {
                        contentResolver.query(uri, null, null, null, null)?.use { c ->
                            if (c.moveToFirst()) {
                                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                val si = c.getColumnIndex(OpenableColumns.SIZE)
                                if (ni >= 0) name = c.getString(ni)
                                if (si >= 0) sz = c.getLong(si)
                            }
                        }
                    } catch (_: Exception) {}
                    val p = try {
                        MediaInfo.probe(this@MainActivity, uri, name)
                    } catch (_: Exception) { null }
                    withContext(Dispatchers.Main) {
                        displayName = name ?: "video"
                        inSize = sz
                        probe = p
                        probing = false
                        // Adaptive default target = 50% of input
                        val bounds = TargetBitrate.sizeBounds(sz)
                        val def = TargetBitrate.defaultTarget(sz)
                        targetMB = (def / 1_000_000f).coerceIn(
                            bounds.first / 1_000_000f, bounds.second / 1_000_000f
                        )
                        // Sensible default bitrate for manual mode = input's own bitrate
                        val durS = if (p != null && p.durationMs > 0) p.durationMs / 1000.0 else 0.0
                        val probeB = p?.videoBitrate ?: 0
                        val estB = if (probeB > 200_000) probeB
                        else if (durS > 0 && sz > 0) ((sz * 8 / durS) * 0.92).toInt() else 0
                        if (estB > 0) {
                            customMbps = (estB / 1_000_000f).coerceIn(0.2f, 100f)
                        } else {
                            val longer = maxOf(p?.width ?: 0, p?.height ?: 0)
                            customMbps = when {
                                longer >= 3000 -> 20f
                                longer >= 1900 -> 10f
                                longer >= 1200 -> 6f
                                longer >= 800 -> 3f
                                else -> 1.5f
                            }
                        }
                        bitrateAuto = true
                        galleryNote = null
                        status = if (p != null && p.durationMs > 0) "Ready — ${fmtDur(p.durationMs)} • ${p.width}x${p.height}"
                        else "Ready — tap Compress."
                    }
                }
            }
        }

        val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 33) {
                try { notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS) } catch (_: Exception) {}
            }
            intent?.data?.let { uri ->
                if (intent?.action == Intent.ACTION_VIEW) inUri = uri
            }
        }

        // ---- derived settings ----
        val p = probe
        val bounds = TargetBitrate.sizeBounds(inSize)
        val minMBf = bounds.first / 1_000_000f
        val maxMBf = (bounds.second / 1_000_000f).coerceAtLeast(minMBf + 0.5f)
        val outDims: Pair<Int, Int> = remember(p, resIdx) {
            Resolutions.fit(p?.width ?: 0, p?.height ?: 0, Resolutions.all[resIdx.coerceIn(0, Resolutions.all.size - 1)].longer)
        }
        val fpsCap = fpsOptions[fpsIdx.coerceIn(0, 3)]
        val audioKbps = when (audioChoice) { 1 -> 192; 2 -> 128; 3 -> 96; else -> 128 }
        val muted = audioChoice == 4
        val keepAudio = audioChoice == 0
        val selAudioBps = if (muted) 0 else audioKbps * 1000
        // Input's own video bitrate: probed value if sane, else estimated from size/duration.
        val inputVideoBps: Int = remember(p, inSize) {
            val durSec = if (p != null && p.durationMs > 0) p.durationMs / 1000.0 else 0.0
            val probeB = p?.videoBitrate ?: 0
            if (probeB > 200_000) probeB
            else if (durSec > 0 && inSize > 0) ((inSize * 8 / durSec) * 0.92).toInt()
            else 0
        }

        // size-mode plan
        val sizePlan: TargetBitrate.Plan? = remember(p, targetMB, enableCompression, selAudioBps) {
            if (!enableCompression || p == null || p.durationMs <= 0) null
            else TargetBitrate.plan(
                (targetMB * 1_000_000).toLong(), p.durationMs,
                outDims.first, outDims.second, false, selAudioBps
            )
        }
        // quality-mode bitrate
        val qualityBps: Int = remember(outDims, fpsCap, qualityIdx) {
            val q = Qualities.all[qualityIdx.coerceIn(0, Qualities.all.size - 1)]
            Qualities.bitrate(outDims.first, outDims.second, if (fpsCap > 0) fpsCap else 30, q.bpp)
        }
        val effVideoBps: Int = when {
            !enableCompression -> 0
            mode == 0 -> sizePlan?.videoBitrate ?: 0
            mode == 1 -> qualityBps
            else -> if (bitrateAuto && inputVideoBps > 0) inputVideoBps else (customMbps * 1_000_000).roundToInt()
        }
        val estBytes: Long = remember(effVideoBps, selAudioBps, p) {
            if (!enableCompression || p == null || p.durationMs <= 0 || effVideoBps <= 0) 0L
            else (((effVideoBps + selAudioBps).toLong() * p.durationMs / 1000) / 8 / TargetBitrate.CONTAINER_OVERHEAD).toLong()
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(listOf(Color(0xFF6C4CF1), Color(0xFF00D4FF))),
                        RoundedCornerShape(16.dp)
                    )
                    .padding(18.dp)
            ) {
                Column {
                    Text("⚡ TURBO SQUEEZE", color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp)
                    Text(
                        "Hardware compressor — no FFmpeg slowdown. Phone silicon does the work.",
                        color = Color.White.copy(alpha = 0.9f), fontSize = 13.sp
                    )
                }
            }

            // ---------- 1. INPUT ----------
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1 • INPUT VIDEO", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { pickLauncher.launch(arrayOf("*/*")) }, enabled = !busy) {
                            Text("Pick video")
                        }
                        Spacer(Modifier.width(10.dp))
                        if (probing) CircularProgressIndicator(modifier = Modifier.padding(4.dp))
                        else Text(
                            displayName ?: "No file selected",
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                        )
                    }
                    p?.let {
                        Text(
                            "Container: ${it.container} • Codec: ${it.videoMime ?: "?"} • ${it.width}x${it.height} • ${fmtDur(it.durationMs)}",
                            color = Color(0xFFB9C0D0), fontSize = 12.sp
                        )
                    }
                    if (inSize > 0) {
                        Text(
                            "Size: ${TargetBitrate.formatSizeShort(inSize)}",
                            color = Color(0xFFB9C0D0), fontSize = 12.sp
                        )
                    }
                }
            }

            // ---------- 2. COMPRESSION ----------
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("2 • COMPRESSION", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                            Text(
                                if (enableCompression) "ON — hardware re-encode"
                                else "OFF — instant conversion, same size, no quality loss",
                                color = Color(0xFFB9C0D0), fontSize = 12.sp
                            )
                        }
                        Switch(checked = enableCompression, onCheckedChange = { enableCompression = it }, enabled = !busy)
                    }

                    if (enableCompression) {
                        // Mode
                        Text("METHOD", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = mode == 0, onClick = { mode = 0 }, enabled = !busy, label = { Text("🎯 Target size") })
                            FilterChip(selected = mode == 1, onClick = { mode = 1 }, enabled = !busy, label = { Text("✨ Quality") })
                            FilterChip(selected = mode == 2, onClick = { mode = 2 }, enabled = !busy, label = { Text("🎛 Bitrate") })
                        }

                        // ---- Target size mode (adaptive) ----
                        if (mode == 0) {
                            if (inSize <= 0 || p == null || (p?.durationMs ?: 0) <= 0) {
                                Text(
                                    "📥 Pick a video above — the size slider appears here and adapts to YOUR file (a 15 MB file gets an MB range, an 8 GB or 100 GB file gets a GB range). No fixed caps.",
                                    color = Color(0xFFB9C0D0), fontSize = 12.sp
                                )
                            } else {
                            val rangeOk = maxMBf > minMBf
                            Text(
                                "TARGET SIZE  (file is ${TargetBitrate.formatSizeShort(inSize)})",
                                fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7)
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val step = maxOf(1f, (maxMBf - minMBf) / 50f)
                                OutlinedButton(
                                    onClick = { targetMB = (targetMB - step).coerceIn(minMBf, maxMBf) },
                                    enabled = !busy && rangeOk
                                ) { Text("−") }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    TargetBitrate.formatSizeShort((targetMB * 1_000_000).toLong()),
                                    fontSize = 24.sp, fontWeight = FontWeight.Black, color = Color.White,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = { targetMB = (targetMB + step).coerceIn(minMBf, maxMBf) },
                                    enabled = !busy && rangeOk
                                ) { Text("+") }
                            }
                            if (rangeOk) {
                                Slider(
                                    value = targetMB.coerceIn(minMBf, maxMBf),
                                    onValueChange = { targetMB = it },
                                    valueRange = minMBf..maxMBf,
                                    enabled = !busy
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(0.25f, 0.5f, 0.75f).forEach { frac ->
                                        val mb = (inSize / 1_000_000f * frac).coerceIn(minMBf, maxMBf)
                                        FilterChip(
                                            modifier = Modifier.weight(1f),
                                            selected = false,
                                            onClick = { targetMB = mb },
                                            enabled = !busy && inSize > 0,
                                            label = {
                                                Text(
                                                    "${(frac * 100).roundToInt()}% • ${TargetBitrate.formatSizeShort((mb * 1_000_000).toLong())}",
                                                    maxLines = 1, softWrap = false, fontSize = 12.sp
                                                )
                                            }
                                        )
                                    }
                                }
                            }
                            sizePlan?.let {
                                Text(
                                    "→ video ${TargetBitrate.formatBitrate(it.videoBitrate)} + audio ${if (muted) "muted" else TargetBitrate.formatBitrate(it.audioBitrate)}",
                                    color = Color(0xFF7EF0C1), fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                                )
                                if (it.warnLowBitrate) {
                                    Text("⚠ Very low bitrate for ${outDims.first}x${outDims.second} — pick HEVC or a lower resolution.", color = Color(0xFFFFC857), fontSize = 12.sp)
                                }
                                if (inSize > 0) {
                                    val tb = (targetMB * 1_000_000).toLong()
                                    if (tb >= inSize) {
                                        Text("⚠ Target is bigger than the input — output won't shrink. Untick compression for an instant convert instead.", color = Color(0xFFFFC857), fontSize = 12.sp)
                                    } else {
                                        Text("Shrinks to ~${(tb * 100 / inSize).coerceAtMost(100)}% of original.", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                                    }
                                }
                            }
                            } // end video-present
                        }

                        // ---- Quality mode ----
                        if (mode == 1) {
                            Text("QUALITY PRESET", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Qualities.all.forEachIndexed { i, q ->
                                    FilterChip(
                                        selected = qualityIdx == i,
                                        onClick = { qualityIdx = i },
                                        enabled = !busy,
                                        label = { Text(q.label) }
                                    )
                                }
                            }
                            val q = Qualities.all[qualityIdx.coerceIn(0, Qualities.all.size - 1)]
                            Text(q.desc, color = Color(0xFFB9C0D0), fontSize = 12.sp)
                            Text(
                                "→ video ${TargetBitrate.formatBitrate(qualityBps)}" +
                                        if (estBytes > 0) " • est. ${TargetBitrate.formatSizeShort(estBytes)}" else "",
                                color = Color(0xFF7EF0C1), fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                            )
                        }

                        // ---- Manual bitrate mode ----
                        if (mode == 2) {
                            Text("VIDEO BITRATE", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                            Text(
                                "Bitrate = how much data the video uses every second. Higher bitrate = sharper picture but a bigger file. Lower = smaller file but softer. If unsure, keep AUTO — it uses your input video's own bitrate.",
                                color = Color(0xFFB9C0D0), fontSize = 12.sp
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = bitrateAuto,
                                    onClick = { bitrateAuto = true },
                                    enabled = !busy,
                                    label = {
                                        Text(
                                            if (inputVideoBps > 0) "Auto ≈ ${TargetBitrate.formatBitrate(inputVideoBps)} (same as input)" else "Auto (same as input)",
                                            maxLines = 1, softWrap = false, fontSize = 12.sp
                                        )
                                    }
                                )
                                FilterChip(
                                    selected = !bitrateAuto,
                                    onClick = { bitrateAuto = false },
                                    enabled = !busy,
                                    label = { Text("Manual", maxLines = 1, softWrap = false, fontSize = 12.sp) }
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(
                                    onClick = { customMbps = (customMbps - 0.5f).coerceIn(0.2f, 100f); bitrateAuto = false },
                                    enabled = !busy && !bitrateAuto
                                ) { Text("−") }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (bitrateAuto && inputVideoBps > 0) TargetBitrate.formatBitrate(inputVideoBps)
                                    else if (customMbps >= 10) "${customMbps.roundToInt()} Mbps" else String.format("%.1f Mbps", customMbps),
                                    fontSize = 24.sp, fontWeight = FontWeight.Black, color = Color.White,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = { customMbps = (customMbps + 0.5f).coerceIn(0.2f, 100f); bitrateAuto = false },
                                    enabled = !busy && !bitrateAuto
                                ) { Text("+") }
                            }
                            Slider(
                                value = if (bitrateAuto && inputVideoBps > 0) (inputVideoBps / 1_000_000f).coerceIn(0.2f, 100f) else customMbps,
                                onValueChange = { customMbps = it; bitrateAuto = false },
                                valueRange = 0.2f..100f,
                                enabled = !busy && !bitrateAuto
                            )
                            if (estBytes > 0) {
                                Text("Est. output ≈ ${TargetBitrate.formatSizeShort(estBytes)}", color = Color(0xFF7EF0C1), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // ---------- 3. PICTURE ----------
            if (enableCompression) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("3 • PICTURE", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                        Text("Resolution (output: ${outDims.first}x${outDims.second})", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Resolutions.all.forEachIndexed { i, r ->
                                FilterChip(
                                    selected = resIdx == i,
                                    onClick = { resIdx = i },
                                    enabled = !busy,
                                    label = { Text(r.label) }
                                )
                            }
                        }
                        Text("Frame rate", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            fpsLabels.forEachIndexed { i, l ->
                                FilterChip(selected = fpsIdx == i, onClick = { fpsIdx = i }, enabled = !busy, label = { Text(l) })
                            }
                        }
                        Text("Video codec", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = codecChoice == 0, onClick = { codecChoice = 0 }, enabled = !busy, label = { Text("Auto") })
                            FilterChip(selected = codecChoice == 1, onClick = { codecChoice = 1 }, enabled = !busy, label = { Text("HEVC ★ small") })
                            FilterChip(selected = codecChoice == 2, onClick = { codecChoice = 2 }, enabled = !busy, label = { Text("AVC • compatible") })
                        }
                    }
                }

                // ---------- 4. AUDIO ----------
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("4 • AUDIO", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = audioChoice == 0, onClick = { audioChoice = 0 }, enabled = !busy, label = { Text("Keep original") })
                            FilterChip(selected = audioChoice == 1, onClick = { audioChoice = 1 }, enabled = !busy, label = { Text("192 kbps") })
                            FilterChip(selected = audioChoice == 2, onClick = { audioChoice = 2 }, enabled = !busy, label = { Text("128 kbps") })
                            FilterChip(selected = audioChoice == 3, onClick = { audioChoice = 3 }, enabled = !busy, label = { Text("96 kbps") })
                            FilterChip(selected = audioChoice == 4, onClick = { audioChoice = 4 }, enabled = !busy, label = { Text("🔇 Mute") })
                        }
                    }
                }
            }

            // ---------- 5. OUTPUT ----------
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (enableCompression) "5 • OUTPUT" else "3 • OUTPUT",
                        fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                    Text("Format", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = outChoice == 0, onClick = { outChoice = 0 }, enabled = !busy, label = { Text("Same as input") })
                        FilterChip(selected = outChoice == 1, onClick = { outChoice = 1 }, enabled = !busy, label = { Text("MP4") })
                        FilterChip(selected = outChoice == 2, onClick = { outChoice = 2 }, enabled = !busy, label = { Text("TS") })
                    }
                    if (!enableCompression) {
                        Text("Compression OFF → instant remux/copy. Size stays the same, container changes.", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                    }
                }
            }

            if (busy) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Working… $progress%", color = Color.White, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = progress / 100f, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text(status, color = Color(0xFFB9C0D0), fontSize = 12.sp)
                    }
                }
            } else {
                err?.let {
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF3A1D1D))) {
                        Text(it, color = Color(0xFFFFB4B4), modifier = Modifier.padding(12.dp), fontSize = 12.sp)
                    }
                }
                outFile?.let { f ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF123324))) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("✅ Done: ${f.name} • ${TargetBitrate.formatSizeShort(f.length())}", color = Color(0xFF7EF0C1), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            galleryNote?.let {
                                Text("📁 Saved to Movies/TurboSqueeze (gallery) ✓", color = Color(0xFF7EF0C1), fontSize = 12.sp)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { openFile(f) }) { Text("Open") }
                                OutlinedButton(onClick = { shareFile(f) }) { Text("Share") }
                            }
                        }
                    }
                }
            }

            val startLabel = when {
                !enableCompression -> "⚡ INSTANT CONVERT"
                mode == 0 -> "⚡ COMPRESS TO ${TargetBitrate.formatSizeShort((targetMB * 1_000_000).toLong())}"
                mode == 1 -> "⚡ COMPRESS • ${Qualities.all[qualityIdx.coerceIn(0, 4)].label.uppercase()} ${Resolutions.all[resIdx.coerceIn(0, 6)].label}"
                else -> {
                    val db = if (bitrateAuto && inputVideoBps > 0) inputVideoBps / 1_000_000f else customMbps
                    "⚡ COMPRESS • ${if (db >= 10) "${db.roundToInt()} Mbps" else String.format("%.1f Mbps", db)}"
                }
            }
            Button(
                onClick = {
                    val uri = inUri ?: return@Button
                    scope.launch {
                        busy = true
                        err = null
                        outFile = null
                        galleryNote = null
                        progress = 0
                        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        CompressService.start(this@MainActivity)
                        val t0 = System.currentTimeMillis()
                        try {
                            val pp = probe
                            val outExt = resolveExt(pp?.container, outChoice)
                            val outDir = File(getExternalFilesDir(null), "TurboSqueeze").apply { mkdirs() }
                            val base = (displayName?.substringBeforeLast('.') ?: "video")
                                .replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60)
                            val finalFile = File(outDir, "${base}_squeezed.$outExt")
                            if (finalFile.exists()) finalFile.delete()

                            if (!enableCompression) {
                                status = "Instant remux/copy…"
                                val inCont = pp?.container ?: "mp4"
                                if (inCont == outExt) {
                                    withContext(Dispatchers.IO) {
                                        FastRemuxer.copyRaw(this@MainActivity, uri, finalFile.absolutePath) {
                                            progress = it
                                            CompressService.update(this@MainActivity, it, "Copying… $it%")
                                        }
                                    }
                                } else if (outExt == "ts") {
                                    withContext(Dispatchers.IO) {
                                        TsMuxer.mp4ToTs(this@MainActivity, uri, finalFile.absolutePath) {
                                            progress = it
                                            CompressService.update(this@MainActivity, it, "Remuxing to TS… $it%")
                                        }
                                    }
                                } else {
                                    withContext(Dispatchers.IO) {
                                        FastRemuxer.remuxCopy(this@MainActivity, uri, finalFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4) {
                                            progress = it
                                            CompressService.update(this@MainActivity, it, "Remuxing… $it%")
                                        }
                                    }
                                }
                            } else {
                                val src = pp ?: throw IllegalArgumentException("Video info not loaded yet")
                                if (src.durationMs <= 0) throw IllegalArgumentException("Could not read duration")
                                val vb = effVideoBps.takeIf { it > 0 }
                                    ?: throw IllegalArgumentException("Bitrate not computed — pick a video first")
                                val ow = outDims.first.takeIf { it > 0 } ?: src.width
                                val oh = outDims.second.takeIf { it > 0 } ?: src.height
                                val applyResize = ow != src.width || oh != src.height
                                val codecPref = when (codecChoice) {
                                    1 -> Compressor.CodecPref.HEVC
                                    2 -> Compressor.CodecPref.AVC
                                    else -> Compressor.CodecPref.AUTO
                                }
                                val tmpMp4 = File(cacheDir, "ts_tmp_${System.currentTimeMillis()}.mp4")
                                status = "Hardware encoding ${TargetBitrate.formatBitrate(vb)} • ${ow}x${oh}…"
                                Compressor.compress(
                                    this@MainActivity, uri, tmpMp4.absolutePath,
                                    Compressor.EncodeJob(
                                        vb, selAudioBps, codecPref, ow, oh, applyResize,
                                        frameRate = fpsCap, removeAudio = muted, keepAudioOriginal = keepAudio
                                    )
                                ) { pct, _ ->
                                    progress = if (outExt == "ts") (pct * 85 / 100) else pct
                                    val el = (System.currentTimeMillis() - t0) / 1000
                                    status = "Encoding… $pct% • ${el}s elapsed"
                                    CompressService.update(this@MainActivity, progress, status)
                                }
                                if (outExt == "ts") {
                                    status = "Muxing to TS…"
                                    withContext(Dispatchers.IO) {
                                        TsMuxer.mp4ToTs(this@MainActivity, Uri.fromFile(tmpMp4), finalFile.absolutePath) {
                                            progress = 85 + it * 15 / 100
                                            CompressService.update(this@MainActivity, progress, "Muxing TS… $it%")
                                        }
                                    }
                                    try { tmpMp4.delete() } catch (_: Exception) {}
                                } else {
                                    withContext(Dispatchers.IO) {
                                        if (!tmpMp4.renameTo(finalFile)) {
                                            tmpMp4.copyTo(finalFile, overwrite = true)
                                            tmpMp4.delete()
                                        }
                                    }
                                }
                            }
                            val secs = (System.currentTimeMillis() - t0) / 1000
                            val mime = if (outExt == "ts") "video/mp2t" else "video/mp4"
                            val gal = saveToPublicGallery(finalFile, mime)
                            galleryNote = gal
                            status = if (gal != null) "Finished in ${secs}s • Saved to Movies/TurboSqueeze ✓"
                            else "Finished in ${secs}s (gallery save failed — file is still in app storage)"
                            progress = 100
                            outFile = finalFile
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            err = "Failed: ${(e.message ?: e.toString()).take(600)}\nTip: try AVC instead of HEVC, or a lower resolution."
                            status = "Idle"
                        } finally {
                            busy = false
                            try { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
                            CompressService.stop(this@MainActivity)
                        }
                    }
                },
                enabled = !busy && inUri != null && !probing,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6C4CF1))
            ) {
                Text(startLabel, fontWeight = FontWeight.Black)
            }
            Text(status, color = Color(0xFF8B93A7), fontSize = 12.sp)
            Spacer(Modifier.height(24.dp))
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
        return String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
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
                    f.inputStream().use { inp -> inp.copyTo(out) }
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
        } catch (_: Exception) { null }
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
