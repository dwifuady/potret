# ADR-006: Composition Coach Face Priority, Saliency & Hysteresis

- **Status:** Accepted
- **Affected Components:** `app/src/main/java/com/potret/app/coach/SmartFrameAnalyzer.kt`, `app/src/main/java/com/potret/app/coach/LevelSensor.kt`

## Context

Live composition guidance must feel calm and unobtrusive (Leica/Apple style) rather than jittering across background clutter or fighting user framing.

## Decision

1. **Hardware Face Priority:** Use zero-cost Camera2 `STATISTICS_FACE_DETECT_MODE_SIMPLE` as primary input, guiding detected eye-lines toward the upper horizontal third (`y = 0.33`) and yielding GPU saliency for `600ms` after the last face frame.
2. **64x48 GPU Saliency Fallback:** When no face is present, read a 64x48 RGBA GPU frame (~5.5fps), flip OpenGL's bottom-up Y to top-down viewfinder coordinates, ignore the outer 12% border to prevent bezels/edges from hijacking the centroid, apply a gentle center bias, and stay silent on low-contrast blank walls.
3. **Target Hysteresis:** Lock onto the nearest Rule-of-Thirds intersection and switch only when another candidate is meaningfully closer so the target ring never oscillates.
4. **Horizon & Flat-Lay Level Sensor:** Filter accelerometer/gravity tilt smoothly; switch to dual flat-lay crosshairs when pointing straight down (`|nz| > 0.87`, ~30° from vertical), and snap gold within ±1.4° of dead straight.

## Consequences

- Guidance stays steady, battery-cheap, and automatically hides during video recording.
