# ADR-008: Share-Sheet Inbound Social Export

- **Status:** Accepted
- **Affected Components:** `app/src/main/java/com/potret/app/ui/ImportShareScreen.kt`, `app/src/main/java/com/potret/app/MainActivity.kt`, `app/src/main/AndroidManifest.xml`

## Context

Potret's Social Share transcoder (1080p Rec.709 H.264 + HLG→SDR tone-map for video, micro-sharpened sRGB for photos) was gated on footage shot in potret: the Gallery overlay loads MediaStore rows filtered to `%Potret%`, so videos captured by the native Xiaomi camera or other apps could not use the pipeline. The goal: any video on the phone can be prepped for Instagram through potret via the system share sheet.

## Decision

1. **Reuse the exporter as-is:** `SocialExporter.export()` already reads its source through `MediaExtractor.setDataSource(context, uri, …)` / `MediaMetadataRetriever.setDataSource(context, uri)` — arbitrary readable content URIs work without any pipeline change. No copy-in step, no new transcode profile.
2. **Transient share-target screen, not a gallery extension:** an incoming `ACTION_SEND` renders `ImportShareScreen` in place of `CameraScreen` and the permission gate. Extending the Gallery loader was rejected because external videos are invisible to its owner-attribution/relative-path query, and booting the full camera pipeline (sensors, controller, hardware probe) for a share flow would be wasteful and slow. The activity `finish()`es when the flow completes or is dismissed, returning to the calling app.
3. **No copy-in for durability:** `ACTION_SEND` grants one-shot read permission to the receiver; the export runs immediately inside the launched screen's coroutine, within the lifetime of that grant. Deferring or persisting the URI (`takePersistableUriPermission`) is not applicable to SEND grants, so the screen deliberately blocks until export succeeds or fails.
4. **Camera lifecycle guard:** `onResume`/`onPause` short-circuit when an inbound share is active, so the lazy `CameraViewModel`/`CameraController` are never constructed in share mode.
5. **Single `ACTION_SEND` only:** `ACTION_SEND_MULTIPLE` is out of scope; the presets are per-item and the multiplex UI would double the surface for little use.
6. **Mime routing:** `video/*` → video presets (`VIDEO_SOCIAL_1080P`, `VIDEO_DOCUMENT`); anything not `image/*` (including generic `*/*`) is treated as video since video prep is the primary use case; `image/*` → photo presets.

## Consequences

- Gallery → Share → Potret now shows a dedicated "SOCIAL SHARE IN" screen with the same preset rows, progress, and system-chooser handoff as the in-app Gallery flow — potret becomes the universal Instagram-prep step for any app's media on the device.
- Normal launcher opens are unchanged: `extractSharedMedia` returns null and the original camera path runs.
