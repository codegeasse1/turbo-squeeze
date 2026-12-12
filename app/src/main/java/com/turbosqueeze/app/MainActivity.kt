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

    @Composable
    fun App() {
        val scope = rememberCoroutineScope()
        var inUri by remember { mutableStateOf<Uri?>(null) }
        var displayName by remember { mutableStateOf<String?>(null) }
        var inSize by remember { mutableStateOf(0L) }
        var probe by remember { mutableStateOf<MediaProbe?>(null) }
        var probing by remember { mutableStateOf(false) }

        var enableCompression by remember { mutableStateOf(true) }
        var targetGB by remember { mutableFloatStateOf(2.0f) }
        var outChoice by remember { mutableIntStateOf(0) } // 0 same, 1 mp4, 2 ts
        var codecChoice by remember { mutableIntStateOf(0) } // 0 auto, 1 hevc, 2 avc
        var smart1440 by remember { mutableStateOf(true) }

        var busy by remember { mutableStateOf(false) }
        var progress by remember { mutableIntStateOf(0) }
        var status by remember { mutableStateOf("Pick a video to begin.") }
        var outFile by remember { mutableStateOf<File?>(null) }
        var err by remember { mutableStateOf<String?>(null) }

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
                    } catch (e: Exception) { null }
                    withContext(Dispatchers.Main) {
                        displayName = name ?: "video"
                        inSize = sz
                        probe = p
                        probing = false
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
            // handle VIEW intent
            intent?.data?.let { uri ->
                if (intent?.action == Intent.ACTION_VIEW) {
                    inUri = uri
                }
            }
        }

        val plan = remember(probe, targetGB, enableCompression, smart1440) {
            val p = probe
            if (!enableCompression || p == null || p.durationMs <= 0) null
            else TargetBitrate.plan(
                (targetGB * 1_000_000_000L).toLong(), p.durationMs,
                p.width, p.height, smart1440
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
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
                    val p = probe
                    if (p != null) {
                        Text(
                            "Container: ${p.container} • Codec: ${p.videoMime ?: "?"} • ${p.width}x${p.height} • ${fmtDur(p.durationMs)}",
                            color = Color(0xFFB9C0D0), fontSize = 12.sp
                        )
                    }
                    if (inSize > 0) {
                        Text(
                            "Size: ${fmtBytes(inSize)} (${String.format("%.2f GB", inSize / 1e9)})",
                            color = Color(0xFFB9C0D0), fontSize = 12.sp
                        )
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("2 • ENABLE COMPRESSION", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                            Text(
                                if (enableCompression) "ON — re-encode to hit target size (hardware, fast)"
                                else "OFF — instant conversion only, same size, no quality loss",
                                color = Color(0xFFB9C0D0), fontSize = 12.sp
                            )
                        }
                        Switch(checked = enableCompression, onCheckedChange = { enableCompression = it }, enabled = !busy)
                    }

                    if (enableCompression) {
                        Text("TARGET SIZE", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = { targetGB = ((targetGB * 10).roundToInt() - 1).coerceAtLeast(3) / 10f }, enabled = !busy) {
                                Text("− 0.1")
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                String.format("%.1f GB", targetGB),
                                fontSize = 24.sp, fontWeight = FontWeight.Black, color = Color.White,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = { targetGB = ((targetGB * 10).roundToInt() + 1).coerceAtMost(40) / 10f }, enabled = !busy) {
                                Text("+ 0.1")
                            }
                        }
                        Slider(
                            value = targetGB,
                            onValueChange = { targetGB = ((it * 10).roundToInt()) / 10f },
                            valueRange = 0.3f..4.0f,
                            steps = 36,
                            enabled = !busy
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1.0f, 1.5f, 2.0f).forEach { q ->
                                FilterChip(
                                    selected = targetGB == q,
                                    onClick = { targetGB = q },
                                    enabled = !busy,
                                    label = { Text("${String.format("%.1f", q)} GB") }
                                )
                            }
                        }
                        plan?.let {
                            Text(
                                "→ video ${TargetBitrate.formatBitrate(it.videoBitrate)} + audio ${TargetBitrate.formatBitrate(it.audioBitrate)}" +
                                        (if (it.applyResizeSafe()) " • out ${it.outWidth}x${it.outHeight}" else " • keep resolution"),
                                color = Color(0xFF7EF0C1), fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                            )
                            if (it.warnLowBitrate) {
                                Text(
                                    "⚠ Very low bitrate for this resolution — prefer HEVC or Smart 1440p.",
                                    color = Color(0xFFFFC857), fontSize = 12.sp
                                )
                            }
                            val p2 = probe
                            if (p2 != null && p2.durationMs > 0 && inSize > 0) {
                                val targetBytes = (targetGB * 1e9).toLong()
                                val pct = (targetBytes * 100 / inSize).coerceAtMost(100)
                                Text("Shrinks to ~$pct% of original.", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF151B26))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("3 • OUTPUT", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF8B93A7))
                    Text("Format", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = outChoice == 0, onClick = { outChoice = 0 }, enabled = !busy, label = { Text("Same as input") })
                        FilterChip(selected = outChoice == 1, onClick = { outChoice = 1 }, enabled = !busy, label = { Text("MP4") })
                        FilterChip(selected = outChoice == 2, onClick = { outChoice = 2 }, enabled = !busy, label = { Text("TS") })
                    }
                    if (enableCompression) {
                        Text("Video codec", color = Color(0xFFB9C0D0), fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = codecChoice == 0, onClick = { codecChoice = 0 }, enabled = !busy, label = { Text("Auto") })
                            FilterChip(selected = codecChoice == 1, onClick = { codecChoice = 1 }, enabled = !busy, label = { Text("HEVC ★") })
                            FilterChip(selected = codecChoice == 2, onClick = { codecChoice = 2 }, enabled = !busy, label = { Text("AVC") })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = smart1440, onCheckedChange = { smart1440 = it }, enabled = !busy)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("Smart 1440p turbo", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text("Downscales only 4K → 1440p. 2–3x faster, same phone-screen quality.", color = Color(0xFFB9C0D0), fontSize = 11.sp)
                            }
                        }
                    } else {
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
                            Text("✅ Done: ${f.name} • ${fmtBytes(f.length())}", color = Color(0xFF7EF0C1), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { openFile(f) }) { Text("Open") }
                                OutlinedButton(onClick = { shareFile(f) }) { Text("Share") }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = {
                    val uri = inUri ?: return@Button
                    scope.launch {
                        busy = true
                        err = null
                        outFile = null
                        progress = 0
                        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        CompressService.start(this@MainActivity)
                        val t0 = System.currentTimeMillis()
                        try {
                            val p = probe
                            val outExt = resolveExt(p?.container, outChoice)
                            val outDir = File(getExternalFilesDir(null), "TurboSqueeze").apply { mkdirs() }
                            val base = (displayName?.substringBeforeLast('.') ?: "video")
                                .replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60)
                            val finalFile = File(outDir, "${base}_squeezed.$outExt")
                            if (finalFile.exists()) finalFile.delete()

                            if (!enableCompression) {
                                status = "Instant remux/copy…"
                                val inCont = p?.container ?: "mp4"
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
                                    val fmt = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                                    withContext(Dispatchers.IO) {
                                        FastRemuxer.remuxCopy(this@MainActivity, uri, finalFile.absolutePath, fmt) {
                                            progress = it
                                            CompressService.update(this@MainActivity, it, "Remuxing… $it%")
                                        }
                                    }
                                }
                            } else {
                                val pp = p ?: throw IllegalArgumentException("Video info not loaded yet")
                                if (pp.durationMs <= 0) throw IllegalArgumentException("Could not read duration")
                                val pl = TargetBitrate.plan(
                                    (targetGB * 1_000_000_000L).toLong(), pp.durationMs,
                                    pp.width, pp.height, smart1440
                                )
                                val applyResize = smart1440 && pl.outWidth > 0 && (pl.outWidth != pp.width || pl.outHeight != pp.height)
                                val codecPref = when (codecChoice) {
                                    1 -> Compressor.CodecPref.HEVC
                                    2 -> Compressor.CodecPref.AVC
                                    else -> Compressor.CodecPref.AUTO
                                }
                                val tmpMp4 = File(cacheDir, "ts_tmp_${System.currentTimeMillis()}.mp4")
                                status = "Hardware encoding ${TargetBitrate.formatBitrate(pl.videoBitrate)}…"
                                Compressor.compress(
                                    this@MainActivity, uri, tmpMp4.absolutePath,
                                    Compressor.EncodeJob(pl.videoBitrate, pl.audioBitrate, codecPref, pl.outWidth, pl.outHeight, applyResize)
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
                            status = "Finished in ${secs}s"
                            progress = 100
                            outFile = finalFile
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            err = "Failed: ${(e.message ?: e.toString()).take(600)}\nTip: try AVC instead of HEVC, or enable Smart 1440p."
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
                Text(if (enableCompression) "⚡ COMPRESS TO ${String.format("%.1f GB", targetGB)}" else "⚡ INSTANT CONVERT", fontWeight = FontWeight.Black)
            }
            Text(status, color = Color(0xFF8B93A7), fontSize = 12.sp)
            Spacer(Modifier.height(24.dp))
        }
    }

    private fun TargetBitrate.Plan.applyResizeSafe(): Boolean {
        return outWidth > 0 && outHeight > 0
    }

    private fun resolveExt(inContainer: String?, choice: Int): String {
        return when (choice) {
            1 -> "mp4"
            2 -> "ts"
            else -> when (inContainer) {
                "ts" -> "ts"
                "mp4", "mov" -> "mp4"
                else -> "mp4" // mkv/webm/3gp + compression or remux targets MP4 (supported mux)
            }
        }
    }

    private fun fmtBytes(b: Long): String {
        if (b <= 0) return "—"
        val gb = b / 1e9
        if (gb >= 1) return String.format("%.2f GB", gb)
        val mb = b / 1e6
        if (mb >= 1) return String.format("%.1f MB", mb)
        return "${b / 1024} KB"
    }

    private fun fmtDur(ms: Long): String {
        if (ms <= 0) return "?"
        val s = ms / 1000
        return String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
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
