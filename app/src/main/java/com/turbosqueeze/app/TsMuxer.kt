package com.turbosqueeze.app

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.content.Context
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.min

/**
 * Minimal MPEG-TS muxer for H.264 (AVC) / H.265 (HEVC) video + AAC audio.
 * Pure Java, no FFmpeg. Used for .ts output in both instant-remux and
 * post-encode (MP4 -> TS) paths.
 *
 * PIDs: PAT=0x0000, PMT=0x0100, VIDEO=0x0101, AUDIO=0x0102.
 */
object TsMuxer {

    private const val TS_PKT = 188
    private const val PID_PMT = 0x100
    private const val PID_VIDEO = 0x101
    private const val PID_AUDIO = 0x102
    private const val STREAM_VIDEO_H264 = 0x1B
    private const val STREAM_VIDEO_H265 = 0x24
    private const val STREAM_AUDIO_AAC = 0x0F

    fun isHevc(mime: String?): Boolean = mime?.contains("hevc", true) == true || mime?.contains("h265", true) == true

    suspend fun mp4ToTs(
        ctx: Context,
        inUri: Uri,
        outPath: String,
        onProgress: (Int) -> Unit = {}
    ) {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, inUri, null)

        var vTrack = -1
        var aTrack = -1
        var vFormat: MediaFormat? = null
        var aFormat: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/") && vTrack < 0) {
                // Only AVC/HEVC supported for TS
                if (mime == "video/avc" || mime == "video/hevc") {
                    vTrack = i; vFormat = f
                }
            } else if (mime.startsWith("audio/") && aTrack < 0) {
                if (mime == "audio/mp4a-latm") {
                    aTrack = i; aFormat = f
                }
            }
        }
        if (vTrack < 0 && aTrack < 0) {
            ex.release()
            throw IllegalArgumentException("No AVC/HEVC video or AAC audio found for TS mux")
        }

        val hevc = isHevc(vFormat?.getString(MediaFormat.KEY_MIME))
        val videoStreamType = if (hevc) STREAM_VIDEO_H265 else STREAM_VIDEO_H264

        // Extract codec init data
        val vCsd0 = vFormat?.getCsd(0)
        val vCsd1 = vFormat?.getCsd(1)
        val annexBHeaders: List<ByteArray> = if (vTrack >= 0) {
            if (hevc) {
                // vCsd0 is hvcC box (may include 22-byte header before arrays? we parse robustly)
                parseHvcc(vCsd0)
            } else {
                val out = mutableListOf<ByteArray>()
                if (vCsd0 != null) out.add(vCsd0)
                if (vCsd1 != null) out.add(vCsd1)
                out
            }
        } else emptyList()

        val asc = aFormat?.getCsd(0) // AudioSpecificConfig
        val (aProfile, aSampleRate, aChannels) = parseAsc(asc, aFormat)

        val out = BufferedOutputStream(FileOutputStream(outPath), 256 * 1024)
        val writer = TsWriter(out)
        writer.writePat()
        writer.writePmt(videoStreamType)

        // Select tracks
        if (vTrack >= 0) ex.selectTrack(vTrack)
        if (aTrack >= 0) ex.selectTrack(aTrack)

        val buf = ByteBuffer.allocate(4 * 1024 * 1024)
        val tmpAnnexB = mutableListOf<ByteArray>()

        // Duration for progress
        var maxTs = 1L
        try {
            val f = if (vTrack >= 0) vFormat!! else aFormat!!
            if (f.containsKey(MediaFormat.KEY_DURATION)) maxTs = f.getLong(MediaFormat.KEY_DURATION)
        } catch (_: Exception) {}

        // Interleave by presentation time: read all samples with track index, push in read order
        // (extractor already returns them in decode order; DTS=PTS approach keeps A/V in sync well enough)
        var lastPct = -1
        var firstVideo = true
        while (true) {
            val track = ex.sampleTrackIndex
            if (track < 0) break
            val size = ex.readSampleData(buf, 0)
            if (size < 0) break
            val ptsUs = ex.sampleTime
            val flags = ex.sampleFlags
            val data = ByteArray(size)
            buf.position(0)
            buf.get(data, 0, size)
            buf.clear()

            if (track == vTrack) {
                val isKey = (flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                if (isKey || firstVideo) {
                    writer.writePat()
                    writer.writePmt(videoStreamType)
                    firstVideo = false
                }
                // Convert length-prefixed NALs -> Annex-B, prepend headers on keyframes
                tmpAnnexB.clear()
                if (isKey) tmpAnnexB.addAll(annexBHeaders)
                annexBConvert(data, tmpAnnexB)
                val pes = buildVideoPes(tmpAnnexB, ptsUs, ptsUs, isKey)
                writer.writePes(PID_VIDEO, pes, ptsUs, isRandomAccess = isKey, isVideo = true)
            } else if (track == aTrack) {
                val adts = aacToAdts(data, aProfile, aSampleRate, aChannels)
                val pes = buildAudioPes(adts, ptsUs)
                writer.writePes(PID_AUDIO, pes, ptsUs, isRandomAccess = false, isVideo = false)
            }
            ex.advance()
            if (maxTs > 0) {
                val pct = ((ptsUs * 100) / maxTs).toInt().coerceIn(0, 100)
                if (pct != lastPct) { lastPct = pct; onProgress(pct) }
            }
        }
        out.flush()
        out.close()
        ex.release()
        onProgress(100)
    }

    // ---------- NAL / AAC helpers ----------

    private fun MediaFormat.getCsd(i: Int): ByteArray? {
        return try {
            val b = getByteBuffer("csd-$i") ?: return null
            val dup = b.duplicate()
            val arr = ByteArray(dup.remaining())
            dup.get(arr)
            arr
        } catch (_: Exception) { null }
    }

    /** avcC csd entries are already raw SPS/PPS NALs; hvcC needs array parsing. */
    private fun parseHvcc(hvcc: ByteArray?): List<ByteArray> {
        if (hvcc == null || hvcc.size < 23) return emptyList()
        try {
            // hvcc layout: [0]=ver(1) [1..12]=profile stuff [13]=... [14..15]=min_spatial [16]=numOfArrays? No:
            // Actually: bytes 0..21 fixed (22 bytes), byte 22 = numOfArrays.
            var pos = 22
            if (pos >= hvcc.size) return emptyList()
            val numArrays = hvcc[pos].toInt() and 0xFF
            pos++
            val out = mutableListOf<ByteArray>()
            repeat(numArrays) {
                if (pos >= hvcc.size) return@repeat
                pos++ // array_completeness + NAL_unit_type (keep all types: VPS/SPS/PPS)
                if (pos + 1 >= hvcc.size) return@repeat
                val numNalus = ((hvcc[pos].toInt() and 0xFF) shl 8) or (hvcc[pos + 1].toInt() and 0xFF)
                pos += 2
                repeat(numNalus) {
                    if (pos + 1 >= hvcc.size) return@repeat
                    val len = ((hvcc[pos].toInt() and 0xFF) shl 8) or (hvcc[pos + 1].toInt() and 0xFF)
                    pos += 2
                    if (pos + len > hvcc.size) return@repeat
                    out.add(hvcc.copyOfRange(pos, pos + len))
                    pos += len
                }
            }
            return out
        } catch (_: Exception) {
            return emptyList()
        }
    }

    private fun annexBConvert(mp4Sample: ByteArray, out: MutableList<ByteArray>) {
        var pos = 0
        while (pos + 4 <= mp4Sample.size) {
            val len = ((mp4Sample[pos].toInt() and 0xFF) shl 24) or
                    ((mp4Sample[pos + 1].toInt() and 0xFF) shl 16) or
                    ((mp4Sample[pos + 2].toInt() and 0xFF) shl 8) or
                    (mp4Sample[pos + 3].toInt() and 0xFF)
            pos += 4
            if (len <= 0 || pos + len > mp4Sample.size) break
            // Prepend start code by wrapping: store with 4-byte start code prefix
            val nal = ByteArray(len + 4)
            nal[0] = 0; nal[1] = 0; nal[2] = 0; nal[3] = 1
            System.arraycopy(mp4Sample, pos, nal, 4, len)
            out.add(nal)
            pos += len
        }
        // Fallback: if no length-prefix detected (already Annex-B?), keep raw
        if (out.isEmpty() && mp4Sample.isNotEmpty()) out.add(mp4Sample)
    }

    private fun parseAsc(asc: ByteArray?, f: MediaFormat?): Triple<Int, Int, Int> {
        var profile = 2 // AAC-LC
        var sr = 44100
        var ch = 2
        try {
            if (asc != null && asc.size >= 2) {
                profile = ((asc[0].toInt() and 0xF8) shr 3)
                val srIdx = ((asc[0].toInt() and 0x07) shl 1) or ((asc[1].toInt() and 0x80) shr 7)
                val srs = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
                if (srIdx in srs.indices) sr = srs[srIdx]
                ch = (asc[1].toInt() and 0x78) shr 3
                if (ch == 0 && f != null) {
                    try { ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } catch (_: Exception) { ch = 2 }
                }
            } else if (f != null) {
                try { sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE) } catch (_: Exception) {}
                try { ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return Triple(profile, sr, ch)
    }

    private fun aacToAdts(raw: ByteArray, profile: Int, sampleRate: Int, channels: Int): ByteArray {
        val srIdx = when (sampleRate) {
            96000 -> 0; 88200 -> 1; 64000 -> 2; 48000 -> 3; 44100 -> 4; 32000 -> 5
            24000 -> 6; 22050 -> 7; 16000 -> 8; 12000 -> 9; 11025 -> 10; 8000 -> 11; 7350 -> 12
            else -> 4
        }
        val frameLen = raw.size + 7
        val out = ByteArray(frameLen)
        out[0] = 0xFF.toByte()
        out[1] = 0xF1.toByte() // MPEG-4, no CRC
        out[2] = (((profile - 1) shl 6) or (srIdx shl 2) or ((channels shr 2) and 0x1)).toByte()
        out[3] = (((channels and 0x3) shl 6) or ((frameLen shr 11) and 0x3)).toByte()
        out[4] = ((frameLen shr 3) and 0xFF).toByte()
        out[5] = (((frameLen and 0x7) shl 5) or 0x1F).toByte()
        out[6] = 0xFC.toByte()
        System.arraycopy(raw, 0, out, 7, raw.size)
        return out
    }

    private fun buildVideoPes(nals: List<ByteArray>, ptsUs: Long, dtsUs: Long, isKey: Boolean): ByteArray {
        val total = nals.sumOf { it.size }
        // PES header with PTS only (14 bytes) + data
        val pes = ByteArray(14 + total)
        pes[0] = 0; pes[1] = 0; pes[2] = 1
        pes[3] = 0xE0.toByte()
        pes[4] = 0; pes[5] = 0 // unbounded
        pes[6] = 0x80.toByte() // flags1
        pes[7] = 0x80.toByte() // PTS only
        pes[8] = 5 // header len
        writePts(pes, 9, ptsUs)
        var p = 14
        for (n in nals) {
            System.arraycopy(n, 0, pes, p, n.size)
            p += n.size
        }
        return pes
    }

    private fun buildAudioPes(adtsFrame: ByteArray, ptsUs: Long): ByteArray {
        val pes = ByteArray(14 + adtsFrame.size)
        pes[0] = 0; pes[1] = 0; pes[2] = 1
        pes[3] = 0xC0.toByte()
        val len = (adtsFrame.size + 8).coerceAtMost(65535)
        pes[4] = ((len shr 8) and 0xFF).toByte()
        pes[5] = (len and 0xFF).toByte()
        pes[6] = 0x80.toByte()
        pes[7] = 0x80.toByte()
        pes[8] = 5
        writePts(pes, 9, ptsUs)
        System.arraycopy(adtsFrame, 0, pes, 14, adtsFrame.size)
        return pes
    }

    private fun writePts(arr: ByteArray, off: Int, ptsUs: Long) {
        var pts = (ptsUs * 90L) / 1000L // 90kHz
        pts = pts and 0x1FFFFFFFFL
        arr[off] = (((pts shr 29) and 0x0E) or 0x21).toByte()
        arr[off + 1] = ((pts shr 22) and 0xFF).toByte()
        arr[off + 2] = (((pts shr 14) and 0xFE) or 0x01).toByte()
        arr[off + 3] = ((pts shr 7) and 0xFF).toByte()
        arr[off + 4] = (((pts shl 1) and 0xFE) or 0x01).toByte()
    }

    // ---------- TS packet writer ----------

    private class TsWriter(val out: BufferedOutputStream) {
        private val cc = HashMap<Int, Int>()
        private var patCc = 0
        private var pmtCc = 0

        fun writePat() {
            // PAT section (12 bytes + 4 CRC)
            val section = ByteArray(16)
            section[0] = 0x00 // table_id
            section[1] = 0xB0.toByte() // section_syntax + reserved + len high
            section[2] = 13 // section_length (bytes after this field: 5 header + 4 program + 4 CRC)
            section[3] = 0x00; section[4] = 0x01 // transport_stream_id
            section[5] = 0xC1.toByte() // version + current
            section[6] = 0x00; section[7] = 0x00 // section numbers
            section[8] = 0x00; section[9] = 0x01 // program 1
            section[10] = (0xE0 or ((PID_PMT shr 8) and 0x1F)).toByte()
            section[11] = (PID_PMT and 0xFF).toByte()
            val crc = crc32(section, 0, 12)
            section[12] = ((crc shr 24) and 0xFF).toByte()
            section[13] = ((crc shr 16) and 0xFF).toByte()
            section[14] = ((crc shr 8) and 0xFF).toByte()
            section[15] = (crc and 0xFF).toByte()
            // TS packet with pointer_field=0
            val payload = ByteArray(1 + section.size)
            payload[0] = 0
            System.arraycopy(section, 0, payload, 1, section.size)
            writePacket(0x0000, payload, true, patCc++ and 0x0F, null, false)
        }

        fun writePmt(videoType: Int) {
            // PMT: program 1, PCR PID = video
            // section len = 9 header + streams + 4 CRC
            val streams = mutableListOf<ByteArray>()
            // video
            streams.add(byteArrayOf(videoType.toByte(), ((0xE0 or ((PID_VIDEO shr 8) and 0x1F)) and 0xFF).toByte(), (PID_VIDEO and 0xFF).toByte(), 0x00, 0x00))
            // audio (AAC)
            streams.add(byteArrayOf(STREAM_AUDIO_AAC.toByte(), ((0xE0 or ((PID_AUDIO shr 8) and 0x1F)) and 0xFF).toByte(), (PID_AUDIO and 0xFF).toByte(), 0x00, 0x00))
            val streamBytes = streams.sumOf { it.size }
            val sectionLen = 9 + streamBytes + 4
            val section = ByteArray(3 + sectionLen)
            section[0] = 0x02 // table_id PMT
            section[1] = (0xB0 or ((sectionLen shr 8) and 0x0F)).toByte()
            section[2] = (sectionLen and 0xFF).toByte()
            section[3] = 0x00; section[4] = 0x01 // program
            section[5] = 0xC1.toByte()
            section[6] = 0x00; section[7] = 0x00
            section[8] = (0xE0 or ((PID_VIDEO shr 8) and 0x1F)).toByte() // PCR PID
            section[9] = (PID_VIDEO and 0xFF).toByte()
            section[10] = 0xF0.toByte(); section[11] = 0x00 // prog info len 0
            var p = 12
            for (s in streams) {
                System.arraycopy(s, 0, section, p, s.size)
                p += s.size
            }
            val crc = crc32(section, 0, p)
            section[p] = ((crc shr 24) and 0xFF).toByte()
            section[p + 1] = ((crc shr 16) and 0xFF).toByte()
            section[p + 2] = ((crc shr 8) and 0xFF).toByte()
            section[p + 3] = (crc and 0xFF).toByte()
            val payload = ByteArray(1 + section.size)
            payload[0] = 0
            System.arraycopy(section, 0, payload, 1, section.size)
            writePacket(PID_PMT, payload, true, pmtCc++ and 0x0F, null, false)
        }

        fun writePes(pid: Int, pes: ByteArray, ptsUs: Long, isRandomAccess: Boolean, isVideo: Boolean) {
            var off = 0
            var first = true
            val pcr = (ptsUs * 27_000L) // 27MHz
            while (off < pes.size) {
                val room = TS_PKT - 4
                var adaptLen = 0
                var useAdapt = false
                var usePcr = false
                if (first && isVideo) {
                    // adaptation with PCR (7 bytes: flags + PCR 6) + stuffing to keep simple
                    useAdapt = true
                    usePcr = true
                    adaptLen = 7
                } else if (first && isRandomAccess) {
                    useAdapt = true
                    adaptLen = 1
                }
                val headerLen = 4 + (if (useAdapt) 1 + adaptLen else 0)
                val chunk = min(pes.size - off, TS_PKT - headerLen)
                val pkt = ByteArray(TS_PKT)
                pkt[0] = 0x47
                pkt[1] = ((if (first) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
                pkt[2] = (pid and 0xFF).toByte()
                val ccVal = (cc[pid] ?: 0) and 0x0F
                cc[pid] = (ccVal + 1) and 0x0F
                var adaptControl = 0x10 // payload only
                if (useAdapt) adaptControl = 0x30 // adaptation + payload
                pkt[3] = (adaptControl or ccVal).toByte()
                var p = 4
                if (useAdapt) {
                    pkt[p++] = adaptLen.toByte()
                    if (usePcr) {
                        var flags = 0x10 // PCR_flag
                        if (isRandomAccess) flags = flags or 0x40
                        pkt[p++] = flags.toByte()
                        val pcrBase = pcr / 300L
                        val pcrExt = pcr % 300L
                        pkt[p++] = ((pcrBase shr 25) and 0xFF).toByte()
                        pkt[p++] = ((pcrBase shr 17) and 0xFF).toByte()
                        pkt[p++] = ((pcrBase shr 9) and 0xFF).toByte()
                        pkt[p++] = ((pcrBase shr 1) and 0xFF).toByte()
                        pkt[p++] = (((pcrBase and 1) shl 7) or 0x7E or ((pcrExt shr 8) and 0x01)).toByte()
                        pkt[p++] = (pcrExt and 0xFF).toByte()
                    } else {
                        var flags = 0x00
                        if (isRandomAccess) flags = flags or 0x40
                        pkt[p++] = flags.toByte()
                    }
                }
                System.arraycopy(pes, off, pkt, p, chunk)
                p += chunk
                // stuffing
                while (p < TS_PKT) pkt[p++] = 0xFF.toByte()
                out.write(pkt)
                off += chunk
                first = false
            }
        }

        private fun writePacket(pid: Int, payload: ByteArray, start: Boolean, ccVal: Int, pcr: Long?, randomAccess: Boolean) {
            var off = 0
            var first = true
            while (off < payload.size) {
                val pkt = ByteArray(TS_PKT)
                pkt[0] = 0x47
                pkt[1] = ((if (first && start) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
                pkt[2] = (pid and 0xFF).toByte()
                pkt[3] = (0x10 or (ccVal and 0x0F)).toByte()
                val chunk = min(payload.size - off, TS_PKT - 4)
                System.arraycopy(payload, off, pkt, 4, chunk)
                var p = 4 + chunk
                while (p < TS_PKT) pkt[p++] = 0xFF.toByte()
                out.write(pkt)
                off += chunk
                first = false
                // continuation packets (shouldn't happen for PAT/PMT, single packet)
                if (off < payload.size) {
                    // simplified: bump cc (rare)
                }
            }
        }
    }

    private val CRC_TABLE: IntArray = IntArray(256).also { t ->
        for (i in 0 until 256) {
            var c = i shl 24
            repeat(8) {
                c = if ((c and 0x80000000.toInt()) != 0) ((c shl 1) xor 0x04C11DB7) else (c shl 1)
            }
            t[i] = c
        }
    }

    private fun crc32(data: ByteArray, off: Int, len: Int): Long {
        var crc = 0xFFFFFFFF.toInt()
        for (i in off until off + len) {
            val idx = ((crc ushr 24) xor (data[i].toInt() and 0xFF)) and 0xFF
            crc = (crc shl 8) xor CRC_TABLE[idx]
        }
        return (crc.toLong() and 0xFFFFFFFFL)
    }
}
