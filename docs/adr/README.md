# Architecture Decision Records (ADRs)

Non-obvious engineering decisions migrated out of inline code comments into durable documentation.

| ID | Title | Status | Affected Files |
| :--- | :--- | :--- | :--- |
| [ADR-001](./ADR-001-dual-egl-context-10bit-hlg10.md) | Dual Shared EGLContext for 10-Bit HLG10 Video | Accepted | `GlCameraRenderer.kt` |
| [ADR-002](./ADR-002-multi-lens-physical-raw-routing.md) | Explicit Physical Lens Routing for Multi-Cam RAW_SENSOR | Accepted | `CameraController.kt` |
| [ADR-003](./ADR-003-streaming-scene-linear-agx-film-raw.md) | Two-Pass Streaming Scene-Linear AgX Film RAW Engine | Accepted | `FilmRawProcessor.kt` |
| [ADR-004](./ADR-004-optical-portrait-guided-depth-and-bokeh.md) | Edge-Aware Guided Depth & Linear-Light Circular Disc Bokeh | Accepted | `DepthEngine.kt` |
| [ADR-005](./ADR-005-cinema-slow-mo-and-gpu-video-pipeline.md) | Regular-Session 2.5x Cinema Slow-Mo & GPU Video Pipeline | Accepted | `CameraController.kt`, `GlCameraRenderer.kt`, `VideoRecorder.kt`, `CubeLut.kt`, `ColorLook.kt` |
| [ADR-006](./ADR-006-composition-coach-saliency-and-hysteresis.md) | Composition Coach Face Priority, Saliency & Hysteresis | Accepted | `SmartFrameAnalyzer.kt`, `LevelSensor.kt` |
| [ADR-007](./ADR-007-camera-extension-probe.md) | Camera Extensions Capability Probe (Night Mode Path) | Accepted | `CameraExtensionProbe.kt`, `CameraHardwareProbe.kt`, `CameraScreen.kt` |
| [ADR-008](./ADR-008-share-sheet-inbound-social-export.md) | Share-Sheet Inbound Social Export | Accepted | `ImportShareScreen.kt`, `MainActivity.kt`, `AndroidManifest.xml` |
