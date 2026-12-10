# ADR-005: Regular-Session 2.5x Cinema Slow-Mo & GPU Video Pipeline

- **Status:** Accepted
- **Affected Components:** `CameraController.kt`, `GlCameraRenderer.kt`, `VideoRecorder.kt`, `CubeLut.kt`, `ColorLook.kt`, `tools/generate_luts.py`

## Context

Potret grades every video frame on the GPU (`Camera2 → SurfaceTexture → OpenGL ES 3.0 → MediaCodec`). On Android Camera2, `SESSION_HIGH_SPEED` (`CameraConstrainedHighSpeedCaptureSession`) prohibits fixed `[120, 120]` ranges on a preview-only `SurfaceTexture` and throttles `SurfaceTexture` preview output to 30fps anyway, causing HAL freezes when attempting 120fps slow-mo through the OpenGL pipeline.

## Decision

1. **2.5x Cinema Slow-Mo on `SESSION_REGULAR`:** Capture at hardware-verified `1080p @ [60, 60]` fps via `SESSION_REGULAR`, stretch active EGL presentation timestamps by `2.5x`, and encode at `24fps` container playback rate. This keeps live LUTs, all three rear lenses, Pause/Resume, AE/AF Lock, and Live Snapshots working with zero HAL freezes.
2. **GPU FBO Live Video Snapshots:** Render live photo-in-video snapshots via an on-demand RGBA8 FBO on the main 8-bit EGLContext so snapshots work identically across SDR, HLG10, Open-Gate 4:3, Dual-View, and Slow-Mo without binding a JPEG `ImageReader` to video sessions.
3. **True Landscape vs Portrait Encoding:** Rotate GL coordinates (`270°` grip → `+90°` CCW, `90°` grip → `-90°` CW) and encode native landscape/portrait dimensions with `orientationHint = 0` when HEVC supports portrait sizes.
4. **Unified 3D LUT & Color Grading Math:** Generate `17x17x17` Rec.709 `.cube` LUTs (~135 KB each) in R-fastest order matching OpenGL `GL_TEXTURE_3D` (`(b * N * N + g * N + r) * 3`), and mirror the exact same look/style math in `PhotoColorGrader` for 1:1 CPU/GPU parity.
5. **Defensive Recording Cleanup & Audio Fallback:** Delete pending MediaStore MP4 entries on stop if zero video frames were muxed, and fall back to `AudioSource.CAMCORDER` stereo if an OEM rejects `UNPROCESSED` or `VOICE_RECOGNITION`.

## Consequences

- Every video feature composes cleanly with zero mode-specific crashes or frozen viewfinders.
- True 120fps/240fps capture would require a separate raw-bypass `MediaCodec` pipeline without GPU LUT grading.
