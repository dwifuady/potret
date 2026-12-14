# Potret

A Leica-inspired, minimal Android camera app built for **stock Xiaomi 15 (`dada`, Snapdragon 8 Elite, HyperOS, Camera2 `LEVEL_3`)**.

Designed around a matte obsidian viewfinder, progressive disclosure, and direct Camera2 + OpenGL ES 3.0 control over Xiaomi 15's triple rear lenses (`14mm` / `23mm` / `59mm`) and front camera.

## Features (`v0.9.0`)

### Photo & Film RAW
- **4-Frame Burst RAW (`HDR+`) + GPU Scene-Linear `FILM RAW` Engine**: Captures a 4-frame `RAW_SENSOR` burst directly on the active physical lens (`0.6x` 14mm, `1x` 23mm, `2.6x` 59mm, `5x`), selects the sharpest reference frame, aligns tiles in Bayer-phase-preserving even steps with ghost-free robust outlier rejection, and develops the merged linear Bayer buffer via an OpenGL ES 3.0 tile-streamed GPU shader on Adreno 830 (with optional **Spectra Ideal RAW** ISP pre-clean, 2-tier halation, 11-EV AgX film print curve, and density-aware 35mm grain).
- **Hardware HDR (`Spectra ISP`)**: Automatically unlocks Xiaomi/Qualcomm session HDR (`SHDR` + `AutoHDR` + `DCG` for standard photos, `EnableVideoHDR` for video) when supported by the HAL.
- **Live GPU Color Looks & `.cube` 3D LUTs**: OpenGL ES 3.0 grading at 60fps with 6 curated looks (**Authentic**, **Cine Grade**, **Vibrant**, **Natural**, **Monochrom**, **Flat Log**), a 2D **Tone & Warmth** touch pad, 5 bundled starter `.cube` LUTs (Kodak Portra 400, Fuji Classic Chrome, Vivo ZEISS Cine, Leica M Street, Tokyo Night Neon), and custom `.cube` LUT import.
- **Optical Portrait Mode & Offline Depth Studio**: Portrait mode (`35mm` / `59mm` / `75mm`, `f/1.4–f/4.0`) and post-shot refocusing powered by **Depth Anything V2 Small (INT8 ONNX, ~25 MB on-demand)**, a 640px edge-aware Guided Filter, and halo-free linear-light 28-tap circular disc bokeh.
- **Full EXIF, Instant LRU Gallery & Social Share**: Swipeable photo/video review overlay with 32 MB LRU pre-caching, EXIF telemetry, Depth Studio entry, and **Social Share** (1080px micro-sharpened sRGB for Instagram/TikTok, 2048px WhatsApp HD, 1080p Rec.709 H.264 GPU video transcoder with HLG→SDR tone-mapping, and 0%-loss Document sharing) — also reachable from the **system share sheet**, so videos captured by any camera app can be prepped for Instagram through potret.

### Cinema Video Suite
- **Formats**: `4K 30`, `4K 60`, **`4:3 Open Gate`** (`2880×2160` / `3840×2880` with WYSIWYG `3:4` viewfinder), `1080p 60`, `1080p 24 Cine`, and **`Slow-Mo 2.5×`** (`60fps → 24fps` with full LUTs, all lenses, pause/resume, and snapshots).
- **10-Bit `HLG10` & `Xiaomi Log` Video + Live Monitoring LUT**: Dedicated shared 10-bit `RGB10_A2` EGLContext (`BT.2020` + `HLG`, HEVC Main10) plus native `xiaomi.pro.video.log.enabled` 10-bit Log recording that previews your active Leica Look / `.cube` LUT on screen while writing clean flat Log to disk (`POTRET_*_LOG10.mp4`).
- **Dual-View Vlog (`PiP` & `Split`)**: Simultaneous Rear + Front Camera2 concurrent streaming (`["0", "1"]`) with live LUT grading and tap-to-swap PiP.
- **Recording Controls**: Seamless lip-synced **Pause / Resume**, **Live Snapshot While Recording** (full graded GPU still without stopping video), and **Long-Press `AE/AF LOCK`**.
- **Cinema Motion, Framing & Audio**: Stabilization (`Smooth` EIS / **`Horizon Lock`** hardware EISv2/v3 / `Optical` OIS / `Off`), `2.39:1` Widescreen Guides or baked Cinema Bars, `180°` Cinema Shutter with Auto-ISO blowout protection, live stereo RMS audio level meter, and Mic modes (`Standard`, `Voice`, `Raw Mic`, `Muted`).

### Composition & Optics
- **Curved Zoom Wheel**: Log-space damped transitions across `0.6x · 1x · 2.6x · 5x`, pinch zoom, and tap-active-pill / drag tactile zoom arc.
- **Composition Coach**: Horizon & top-down flat-lay level sensor, Smart Frame subject target ring (Camera2 face eye-line priority + 64×48 saliency fallback), rule-of-thirds grid, and a 4-card Quick Framing Guide.
- **Hardware Diagnostics**: Built-in Xiaomi 15 Camera2 + Camera Extensions capability probe with one-tap JSON export (reports whether the OEM `NIGHT`/`HDR`/`BOKEH` extension path is exposed — the gating signal for third-party apps like Instagram).
- **In-App Auto-Updates**: Quietly checks GitHub Releases (`dwifuady/potret`) for newer versions and downloads/installs signed APKs directly inside Settings → App Updates.

## Build, Release & Sideload

Requires JDK 17 and Android SDK (`compileSdk = 35`, `minSdk = 33`, `arm64-v8a`).

```powershell
.\gradlew.bat assembleRelease
```

Output APK: `app\build\outputs\apk\release\app-release.apk`

Tagging a commit (`git tag v0.7.1 && git push origin v0.7.1`) or triggering **Build & Publish Release APK** in GitHub Actions automatically runs `checkNoComments`, signs `Potret-<tag>.apk`, and publishes a GitHub Release that installed copies pick up via in-app auto-update.

## Architecture & Code Hygiene
- **ADRs**: Non-obvious engineering decisions live in [`docs/adr/`](./docs/adr/README.md).
- **Hardware Probe**: Reference Xiaomi 15 (`dada`) Camera2 dump in [`docs/xiaomi15_dada_hardware.json`](./docs/xiaomi15_dada_hardware.json).
- **No-Comments Ratchet Lint**: Enforced via `.\gradlew.bat checkNoComments` (backed by [`config/comment-ratchet.json`](./config/comment-ratchet.json)) and repeatable with the repository skill at [`.agents/skills/delete-comment/SKILL.md`](./.agents/skills/delete-comment/SKILL.md).
