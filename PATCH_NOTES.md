# TurboSqueeze 2.1.0 — Batch + real Pause/Resume

Apply these files over the root of your existing repo (overwrite the same paths).
No other project files changed.

## New
- `app/src/main/java/com/turbosqueeze/app/BatchManager.kt` — batch queue, per-file settings, per-file state.
- `app/src/main/java/com/turbosqueeze/app/GallerySaver.kt` — shared gallery save.
- `app/src/main/java/com/turbosqueeze/app/Compressor.kt` — rewritten with real pause/resume using Media3's
  `Transformer.resume(...)` (resumes a cancelled MP4 from the last sync sample) and numbered part files.

## Changed
- `MainActivity.kt` — Single/Batch switch, multi-select, per-video cards, per-video Stop/Resume/Cancel,
  single-mode Stop/Resume/Cancel, × realtime readout, v2.1.0 badge.
- `CompressService.kt` — 6-hour wakelock for long batches.
- `MediaInfo.kt` — KEY_BIT_RATE fix kept.
- `app/build.gradle.kts` — versionCode 4, versionName 2.1.0.
- `.github/workflows/android.yml` — v2.1.0 release + concurrency so rapid pushes cannot publish half-built APKs.

## How batch works
1. Tap **Batch**.
2. **Select videos** (multi-select).
3. Each row: **Customize** (method, target/quality, resolution, fps). **Apply settings to all** for the same profile.
4. **START BATCH**.
5. Each row has **Stop** (keeps partial file), **Resume** (continues from the last keyframe), **Cancel** (deletes partials).
   Single mode has the same Stop/Resume/Cancel.
6. Completed rows show Open/Share and the gallery save state.

## Hardware truth
Android exposes a limited number of hardware encoders (usually 1–2, rarely 3–4).
The app starts as many as the device reports and shows the rest as **Waiting for a hardware encoder**.
They start automatically the instant a slot frees. No app can run 6 hardware encoders on a phone
that has 2; forcing it would fall back to software and take 10–20× longer.

## Resume truth
Pause is implemented as: cancel the export, keep the MP4 part, then Media3 resumes from the last
sync sample into a new part. A resumed export cannot report Media3 percentage progress, so the app
uses the output file size for the progress bar. TS output is still built after the MP4 is complete.
Resume needs the source MP4 chain; if Media3 cannot resume it, the task falls back to a full export.

## Build / install
- Push all files **in one commit** (the concurrency rule stops intermediate releases).
- Build `assembleRelease`; install `TurboSqueeze-arm64-v2.1.0.apk`.
- Uninstall the old app first so you cannot mix builds.
- The new app shows **v2.1.0** in the hero. If you still see the old UI, you installed the old APK.
