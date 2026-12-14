# ADR-007: Camera Extensions Capability Probe

- **Status:** Accepted
- **Affected Components:** `app/src/main/java/com/potret/app/hardware/CameraExtensionProbe.kt`, `app/src/main/java/com/potret/app/hardware/CameraHardwareProbe.kt`, `app/src/main/java/com/potret/app/ui/CameraScreen.kt`

## Context

Instagram's in-app camera quality gap against iOS is driven by the OEM **Camera Extensions API** (`CameraExtensionCharacteristics` / `CameraExtensionSession`): Instagram enables its native low-light "Night Mode" only on devices it whitelists (Pixel 6+, Galaxy S24 Ultra, Flip6/Fold6), and any community patch (e.g. a Morphe device-spoof patch) only works if the Xiaomi 15 HAL actually implements the extension service for third-party apps. Static `CameraCharacteristics` does not expose extension support, and the committed reference dump (`docs/xiaomi15_dada_hardware.json`) predates this probe, so nothing in the codebase could answer "does `dada` expose NIGHT/HDR/BOKEH extensions?".

## Decision

1. **Separate probe object:** `CameraExtensionProbe` mirrors `XiaomiVendorTags`: one `@Serializable` result (`ExtensionCapabilities`) plus an `object` with a single `probe(cameraManager, cameraId)` entry point, so the surface stays testable and the probe file count stays minimal.
2. **Logical cameras only:** `CameraManager.getCameraExtensionCharacteristics(id)` is queried only for logical camera IDs from `cameraIdList`; physical sub-cameras report empty mode lists since the service does not expose them per physical ID.
3. **Defensive reads:** every extension call is wrapped in `runCatching` like the rest of the hardware probe, so a HAL that throws on unsupported IDs degrades to an empty report instead of crashing controller construction (the probe runs eagerly in `CameraController`).
4. **NIGHT as first-class signal:** beyond the generic mode list, the probe derives `nightAvailable` from `EXTENSION_NIGHT` membership in `getSupportedExtensions()` (the same public surface CameraX `ExtensionsManager.isExtensionAvailable` checks on API 33–35, since `isExtensionSupported` only exists in newer SDKs) and reports the max JPEG still size supported by the NIGHT extension — the exact numbers that decide whether an Instagram device-spoof patch would produce usable full-resolution Night Mode captures.
5. **Additive JSON schema:** new `HardwareProbeReport`/`CameraSpec` fields are defaulted (`emptyList()`/`false`/`null`) so the existing `docs/xiaomi15_dada_hardware.json` stays decodable and no call sites change.

## Consequences

- The Settings → Hardware Diagnostics sheet shows "Camera Extensions" (mode list) and "Night Mode Extension" (UNLOCKED + max JPEG size), and the one-tap JSON export carries per-camera `extensionModes`.
- If `dada` reports no extensions, the Instagram patch path is known to be dead on this device before any patching effort is spent; if NIGHT appears, the spoof patch becomes the cheapest viable route.
