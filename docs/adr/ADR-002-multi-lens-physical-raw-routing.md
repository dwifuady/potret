# ADR-002: Explicit Physical Lens Routing for Multi-Cam RAW_SENSOR

- **Status:** Accepted
- **Affected Component:** `app/src/main/java/com/potret/app/camera/CameraController.kt`

## Context

Xiaomi 15 exposes its triple rear camera (`14mm` ID `3`, `23mm` ID `2`, `59mm` ID `4`) behind logical back camera ID `0`. On Android Camera2, requesting `RAW_SENSOR` on a logical multi-camera without explicit physical routing locks the HAL to the primary physical sensor regardless of `CONTROL_ZOOM_RATIO`.

## Decision

1. In `FILM RAW` mode (`PHOTO` and `PORTRAIT`), map the requested zoom ratio to the corresponding physical camera ID (`3`, `2`, or `4`) and call `OutputConfiguration.setPhysicalCameraId(physId)` on both the preview and `RAW_SENSOR` outputs.
2. When zooming across physical lens thresholds in `FILM RAW` mode, rebuild the capture session on the target physical sensor and scale `CONTROL_ZOOM_RATIO` relative to that sensor's native zoom stop.
3. Read `result.physicalCameraTotalResults[physId]` and load `cameraManager.getCameraCharacteristics(physId)` so CFA layout, `BlackLevel`, and `FORWARD_MATRIX` match the exact physical sensor that captured the frame.
4. Guard `CameraCaptureSession.StateCallback` callbacks with a monotonic `sessionGeneration` counter so stale `onConfigured` / `onConfigureFailed` callbacks from superseded sessions are ignored.
5. Share the same Camera2 capture session configuration between `PHOTO` and `PORTRAIT` (avoiding session teardown on mode switch) and smoothly default rear `PORTRAIT` shots to `2.6x` (`59mm` telephoto).

## Consequences

- Multi-lens `FILM RAW` works across 0.6x, 1x, 2.6x, and 5x with physically accurate color matrices and zero cross-lens metadata mismatches.
- Crossing a lens boundary in `FILM RAW` incurs a brief session rebuild, whereas standard JPEG mode glides seamlessly on logical ID `0`.
