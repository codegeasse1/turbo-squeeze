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

## Screenshots

| Hero — pick a video | Target size | Quality presets |
|---|---|---|
| ![](docs/screenshots/01-hero.jpg) | ![](docs/screenshots/02-target-size.jpg) | ![](docs/screenshots/03-quality.jpg) |

| Manual bitrate | Picture (resolution / fps / codec) | Audio + output |
|---|---|---|
| ![](docs/screenshots/04-bitrate.jpg) | ![](docs/screenshots/05-picture.jpg) | ![](docs/screenshots/06-audio-output.jpg) |

## Features

- Pick any video (MP4, TS/MTS/M2TS, MKV, WEBM, MOV, 3GP)
- **Premium glass UI** with a real video thumbnail, compact one-line filename and metadata chips
- **3 methods:** Target size (adaptive to YOUR file — 15 MB video offers ~1–15 MB, 8 GB video up to 95% of the source) / Quality presets (Ultra→Tiny, each a fraction of the source bitrate) / Manual bitrate (0.2–100 Mbps + live estimate)
- **Never bigger:** a hard bitrate ceiling of 90% of the source file's real bitrate. Ultra, 50%, manual, any combination — the output always shrinks
- **Resolution:** Original, 4K, 2K, 1080p, 720p, 480p, 360p — aspect kept, never upscaled
- **Frame rate cap:** Original / 60 / 30 / 24 fps
- **Codec:** Auto (AVC — fastest) / HEVC H.265 (smaller, 2–3× slower) / AVC H.264 (max compatibility)
- **Audio:** Keep original (passthrough) / 192 / 128 / 96 kbps / Mute
- **Output format:** Same as input / MP4 / TS. Any-to-any via fast remux.
- **Compression ON/OFF:** OFF = instant conversion, same size, no quality loss.
- Live progress: percent, elapsed, ETA, MB written and MB/s (progress is polled on the main looper, so it actually moves)
- Live summary: bitrate, output dims, estimated size, shrink %, low-bitrate warnings
- Foreground-service + wakelock + progress notification (survives 30-min jobs)
- Open / Share result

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
