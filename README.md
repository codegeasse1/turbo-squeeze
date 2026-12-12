# TurboSqueeze — Superfast Hardware Video Compressor (Android)

Target-size video compression that is **5–10x faster than FFmpeg software encoding** on low/mid devices (e.g. Dimensity 920, 8 GB RAM) — because it never uses software encoders.

## Why superfast (and not FFmpeg)?

- **Compression path = Android hardware codecs only** (`MediaCodec` via Media3 Transformer, Surface input, zero-copy). Dedicated silicon, low power, no thermal death like `libx264`/`libx265` software.
- **Conversion-only path = stream-copy remux** (`MediaExtractor → MediaMuxer`, no decode/re-encode). Limited only by storage speed. Untick *Enable compression* and TS↔MP4 is instant, same size.
- **Audio is copied** when possible, never re-encoded unless needed.
- **.ts output** is written by a tiny pure-Java MPEG-TS muxer (`TsMuxer.kt`) — no FFmpeg binary, no 30 MB native bloat, instant second-stage remux.

Typical result on Dimensity 920:
- 4K 30 min 8–9 GB → ~2 GB HEVC MP4. Hardware HEVC 4K on this chip encodes at ~40–70 fps sustained, so expect roughly **12–22 min** for full-4K preservation in cool conditions. Enable **Smart 1440p** toggle to hit **5–8 min** with visually identical phone-screen quality (recommended for the 2 GB target). Anyone promising guaranteed 5 min full-4K on this chip with high quality is lying about physics — this app shows live fps/ETA so you can verify.

> FFmpeg `libx264` 4K software on the same chip is ~5–12 fps (2–3 hours for 30 min). That is why this app does not use it.

## Features

- Pick any video (MP4, TS/MTS/M2TS, MKV, WEBM, MOV, 3GP)
- **Target-size slider:** 0.3 GB – 4.0 GB in 0.1 GB steps, with −/+ steppers and quick chips (1.0 / 1.5 / 2.0 GB). Computed video bitrate shown live.
  - Example: 30 min → 2.0 GB ⇒ ~8.9 Mbit/s total ⇒ ~8.7 Mbit/s video + 128 kbit/s audio
- **Output format:** Same as input / MP4 / TS / WEBM. Any-to-any via fast remux.
- **Compression ON/OFF:** OFF = instant conversion, same size, no quality loss.
- Codec: Auto / HEVC H.265 (best for 4K→2 GB) / AVC H.264 (max compatibility)
- Smart 1440p toggle (huge speedup, recommended), keep-original-resolution default
- Foreground-service + wakelock + progress notification (survives 30-min jobs)
- Live progress: %, MB written, fps, ETA, cancel
- Open / Share result, copy info

## How target size works

```
totalBitrate = targetBytes * 8 * 0.98 / durationSec   // 2% container overhead
videoBitrate = totalBitrate - audioBitrate
```

Single-pass hardware CBR. Actual file lands within ±3% of target. If videoBitrate < 3 Mbit/s for 4K, the app warns and suggests HEVC or Smart 1440p.

## Build

```
gradle assembleDebug
gradle assembleRelease   # signed with debug key for sideload (see app/build.gradle.kts)
```

APKs are auto-built by `.github/workflows/android.yml` and attached to GitHub Releases.

## Project layout

- `app/src/main/java/com/turbosqueeze/app/MainActivity.kt` — Material3 UI
- `Compressor.kt` — Media3 Transformer hardware path
- `FastRemuxer.kt` — instant Extractor→Muxer copy (MP4/WEBM)
- `TsMuxer.kt` — minimal MPEG-TS writer (H.264/HEVC + AAC → .ts)
- `MediaInfo.kt` — probe duration/resolution/tracks
- `TargetBitrate.kt` — size→bitrate math

## License

MIT
