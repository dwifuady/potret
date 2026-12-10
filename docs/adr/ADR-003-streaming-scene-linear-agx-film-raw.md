# ADR-003: Two-Pass Streaming Scene-Linear AgX Film RAW Engine

- **Status:** Accepted
- **Affected Component:** `app/src/main/java/com/potret/app/raw/FilmRawProcessor.kt`

## Context

Naive full-frame planar float RGB buffers for 12.5MP–50MP `RAW_SENSOR` frames consume ~380+ MB of Java heap on Android, causing `OutOfMemoryError` crashes. Additionally, standard CGI AgX tone mapping spans 16.5 EV (resulting in flat, milky shadows on phone sensors), and applying a second sRGB gamma pass after AgX causes double-gamma washout.

## Decision

1. **Two-pass streaming architecture (~30 MB peak Java heap):**
   - **Pass 1 (1/4-res pre-pass, ~3 MB):** Computes white-balance fallback, honors `CONTROL_POST_RAW_SENSITIVITY_BOOST` (1x–8x indoor ISP gain), measures 1st-percentile optical black-floor haze for gentle pedestal subtraction, anchors scene midtones around 16% linear grey, and builds a 2-tier scene-linear red-orange halation map using a high highlight threshold so bright skies do not fog.
   - **Pass 2 (64-row strip streaming):** Uses a rolling 5-row Bayer cache for Malvar-Heutler-Cutler 5x5 demosaicing directly into a single output `Bitmap`, preserving Bayer 2x2 phase by snapping digital-zoom crop offsets to even pixel boundaries.
2. **Photographic 11-EV AgX Film Print Curve:**
   - Calibrated to real camera dynamic range (`-6.2 EV` to `+4.8 EV` around 0.18 middle grey → `-8.674` to `+2.326`, span `11.0 EV`) with Kodak 2383 print contrast and density-aware 35mm grain.
   - Because the AgX sigmoid already outputs display-encoded sRGB, no additional `linearToSrgb()` pass is applied afterward.

## Consequences

- Peak memory stays under ~30 MB on stock Android without OOMs, while delivering grounded blacks, natural highlight roll-off, and optical halation.
