# ADR-001: Dual Shared EGLContext for 10-Bit HLG10 Video

- **Status:** Accepted
- **Affected Component:** `app/src/main/java/com/potret/app/gl/GlCameraRenderer.kt`

## Context

On Android / Adreno 830 (Xiaomi 15), the live viewfinder `SurfaceView` uses an 8-bit `RGBA8` EGLConfig, while 10-bit `HLG10` `MediaCodec` input surfaces require an `RGB10_A2` EGLConfig (`EGL_GL_COLORSPACE_BT2020_HLG_EXT`). Calling `eglMakeCurrent` with a 10-bit window surface against an 8-bit `EGLContext` fails with `EGL_BAD_MATCH`, producing empty 0-frame MP4 files.

## Decision

1. Probe an `RGB10_A2` recordable EGLConfig during `initEgl()` and create a **second shared `EGLContext`** (`eglContext10Bit`) sharing textures with the primary 8-bit `eglContext`.
2. Compile a dedicated shader program (`encoder10BitProgram`) bound to `eglContext10Bit` so both contexts sample the exact same camera OES texture and 3D `.cube` LUT texture without re-uploading.
3. Restore the main 8-bit preview context after each encoded frame swap.

## Consequences

- True 10-bit `RGB10_A2` + `BT.2020 HLG` video recording works reliably at 4K 30/60fps with live color grading and `.cube` LUTs.
- Both EGL contexts and shader programs must be cleanly destroyed during `release()`.
