package com.potret.app.hardware

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.DynamicRangeProfiles
import android.os.Build
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.hypot
import kotlin.math.roundToInt

@Serializable
enum class LensRole {
    ULTRAWIDE,
    MAIN,
    TELEPHOTO,
    FRONT
}

@Serializable
data class LensPreset(
    val label: String,
    val focalMm: Int,
    val zoomRatio: Float,
    val physicalCameraId: String? = null
)

@Serializable
data class CameraSpec(
    val id: String,
    val facing: String,
    val isPhysicalOnly: Boolean,
    val hardwareLevel: String,
    val physicalIds: List<String>,
    val focalLengthsMm: List<Float>,
    val apertures: List<Float> = emptyList(),
    val equiv35mm: Int?,
    val lensRole: LensRole = LensRole.MAIN,
    val minZoomRatio: Float,
    val maxZoomRatio: Float,
    val dynamicRangeProfiles: List<String>,
    val colorSpaceProfiles: List<String>,
    val supportsRaw: Boolean,
    val supports10Bit: Boolean,
    val maxJpegSize: String?,
    val maxVideoSize: String?,
    val fpsRanges: List<String>,
    val highSpeed120Sizes: List<String> = emptyList(),
    val stabilizationModes: List<String> = emptyList(),
    val extensionModes: List<String> = emptyList(),
    val sensorOrientation: Int
)

@Serializable
data class HardwareProbeReport(
    val manufacturer: String,
    val model: String,
    val device: String,
    val androidVersion: String,
    val apiLevel: Int,
    val logicalBackCameraId: String,
    val frontCameraId: String?,
    val concurrentCameraSets: List<List<String>>,
    val rearZoomRange: String,
    val supportsRearUltrawideInLogical: Boolean,
    val supportsRear10BitHlg: Boolean,
    val supportsConcurrentDualView: Boolean = false,
    val supportsSlowMo120: Boolean = false,
    val slowMo120BestSize: String? = null,
    val vendorCapabilities: VendorCapabilities = VendorCapabilities(),
    val supportsRearCameraExtensions: Boolean = false,
    val supportsRearNightExtension: Boolean = false,
    val rearNightExtensionMaxJpeg: String? = null,
    val cameras: List<CameraSpec>,
    val recommendedLensPresets: List<LensPreset>
)

object CameraHardwareProbe {

    private val prettyJson = Json { prettyPrint = true }

    fun probe(cameraManager: CameraManager): HardwareProbeReport {
        val logicalIds = cameraManager.cameraIdList.toList()
        val seenIds = linkedSetOf<String>()
        val specs = mutableListOf<CameraSpec>()

        var backId = logicalIds.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: logicalIds.firstOrNull() ?: "0"

        val frontId = logicalIds.firstOrNull { id ->
            cameraManager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        }

        val physicalToInspect = linkedSetOf<String>()
        val extensionCapsById = logicalIds.associateWith { id ->
            CameraExtensionProbe.probe(cameraManager, id)
        }
        for (id in logicalIds) {
            seenIds.add(id)
            val chars = cameraManager.getCameraCharacteristics(id)
            val spec = buildSpec(id, chars, isPhysicalOnly = false, extensionModes = extensionCapsById[id]?.modes ?: emptyList())
            specs.add(spec)
            physicalToInspect.addAll(spec.physicalIds)
        }

        for (physId in physicalToInspect) {
            if (physId !in seenIds) {
                runCatching {
                    val chars = cameraManager.getCameraCharacteristics(physId)
                    specs.add(buildSpec(physId, chars, isPhysicalOnly = true, extensionModes = emptyList()))
                    seenIds.add(physId)
                }
            }
        }

        val concurrentSets = runCatching {
            cameraManager.concurrentCameraIds.map { set -> set.sorted() }
        }.getOrDefault(emptyList())

        val backSpec = specs.firstOrNull { it.id == backId }
        val backChars = runCatching { cameraManager.getCameraCharacteristics(backId) }.getOrNull()
        val vendorCaps = XiaomiVendorTags.probeCapabilities(backChars)
        val backExt = extensionCapsById[backId] ?: ExtensionCapabilities()
        val minZoom = backSpec?.minZoomRatio ?: 1.0f
        val maxZoom = backSpec?.maxZoomRatio ?: 10.0f
        val supportsHlg = backSpec?.dynamicRangeProfiles?.contains("HLG10") == true
        val supportsDualView = frontId != null && concurrentSets.any { set ->
            backId in set && frontId in set
        }
        val slowMoSizes = backSpec?.highSpeed120Sizes ?: emptyList()
        val bestSlowMoSize = slowMoSizes.firstOrNull { it == "1920x1080" }
            ?: slowMoSizes.firstOrNull { it == "1280x720" }
            ?: slowMoSizes.firstOrNull()

        val presets = buildLensPresets(backSpec, specs)

        return HardwareProbeReport(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            device = Build.DEVICE,
            androidVersion = Build.VERSION.RELEASE,
            apiLevel = Build.VERSION.SDK_INT,
            logicalBackCameraId = backId,
            frontCameraId = frontId,
            concurrentCameraSets = concurrentSets,
            rearZoomRange = "${"%.2f".format(minZoom)}x .. ${"%.1f".format(maxZoom)}x",
            supportsRearUltrawideInLogical = minZoom < 0.95f,
            supportsRear10BitHlg = supportsHlg,
            supportsConcurrentDualView = supportsDualView,
            supportsSlowMo120 = bestSlowMoSize != null,
            slowMo120BestSize = bestSlowMoSize,
            vendorCapabilities = vendorCaps,
            supportsRearCameraExtensions = backExt.supported,
            supportsRearNightExtension = backExt.nightAvailable,
            rearNightExtensionMaxJpeg = backExt.nightJpegMaxSize,
            cameras = specs,
            recommendedLensPresets = presets
        )
    }

    fun toJson(report: HardwareProbeReport): String = prettyJson.encodeToString(report)

    private fun buildSpec(
        id: String,
        chars: CameraCharacteristics,
        isPhysicalOnly: Boolean,
        extensionModes: List<String>
    ): CameraSpec {
        val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
            CameraCharacteristics.LENS_FACING_BACK -> "BACK"
            CameraCharacteristics.LENS_FACING_FRONT -> "FRONT"
            CameraCharacteristics.LENS_FACING_EXTERNAL -> "EXTERNAL"
            else -> "UNKNOWN"
        }

        val level = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "UNKNOWN"
        }

        val physicalIds = chars.physicalCameraIds.sorted()
        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.toList()
            ?: emptyList()
        val apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            ?.toList()
            ?: emptyList()

        val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val equiv35mm = if (sensorSize != null && focalLengths.isNotEmpty() && sensorSize.width > 0f && sensorSize.height > 0f) {
            val diag = hypot(sensorSize.width.toDouble(), sensorSize.height.toDouble())
            ((focalLengths.first() * 43.2666) / diag).roundToInt()
        } else {
            null
        }
        val lensRole = when {
            facing == "FRONT" -> LensRole.FRONT
            (equiv35mm ?: 24) < 19 -> LensRole.ULTRAWIDE
            (equiv35mm ?: 24) >= 45 -> LensRole.TELEPHOTO
            else -> LensRole.MAIN
        }

        val zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        val minZoom = zoomRange?.lower ?: 1.0f
        val maxZoom = zoomRange?.upper ?: 1.0f

        val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet() ?: emptySet()
        val supportsRaw = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps
        val supports10Bit = CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT in caps

        val drProfiles = mutableListOf<String>()
        chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles?.forEach { profile ->
            val name = when (profile) {
                DynamicRangeProfiles.STANDARD -> "STANDARD"
                DynamicRangeProfiles.HLG10 -> "HLG10"
                DynamicRangeProfiles.HDR10 -> "HDR10"
                DynamicRangeProfiles.HDR10_PLUS -> "HDR10_PLUS"
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF -> "DOLBY_VISION_10B_REF"
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF_PO -> "DOLBY_VISION_10B_REF_PO"
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM -> "DOLBY_VISION_10B_OEM"
                DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM_PO -> "DOLBY_VISION_10B_OEM_PO"
                DynamicRangeProfiles.DOLBY_VISION_8B_HDR_REF -> "DOLBY_VISION_8B_REF"
                DynamicRangeProfiles.DOLBY_VISION_8B_HDR_OEM -> "DOLBY_VISION_8B_OEM"
                else -> "PROFILE_$profile"
            }
            drProfiles.add(name)
        }

        val csProfiles = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                val colorProfiles = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_COLOR_SPACE_PROFILES)
                colorProfiles?.getSupportedColorSpacesForDynamicRange(
                    ImageFormat.PRIVATE,
                    DynamicRangeProfiles.STANDARD
                )?.forEach { cs -> csProfiles.add(cs.name) }
            }
        }

        val configMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val maxJpeg = configMap?.getOutputSizes(ImageFormat.JPEG)
            ?.maxByOrNull { it.width * it.height }
            ?.let { "${it.width}x${it.height}" }

        val maxVideo = configMap?.getOutputSizes(android.media.MediaRecorder::class.java)
            ?.maxByOrNull { it.width * it.height }
            ?.let { "${it.width}x${it.height}" }

        val fps = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { "[${it.lower},${it.upper}]" }
            ?: emptyList()

        val hs120Sizes = runCatching {
            configMap?.highSpeedVideoSizes
                ?.filter { sz ->
                    val ranges = runCatching { configMap.getHighSpeedVideoFpsRangesFor(sz) }.getOrNull()
                    ranges?.any { it.upper >= 120 } == true
                }
                ?.sortedByDescending { it.width * it.height }
                ?.map { "${it.width}x${it.height}" }
                ?: emptyList()
        }.getOrDefault(emptyList())

        val stabModes = mutableListOf<String>()
        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        if (oisModes?.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON) == true) {
            stabModes.add("Optical")
        }
        val eisModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        if (eisModes?.contains(CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) == true) {
            stabModes.add("PreviewEIS")
        }
        if (eisModes?.contains(CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true) {
            stabModes.add("VideoEIS")
        }

        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        return CameraSpec(
            id = id,
            facing = facing,
            isPhysicalOnly = isPhysicalOnly,
            hardwareLevel = level,
            physicalIds = physicalIds,
            focalLengthsMm = focalLengths,
            apertures = apertures,
            equiv35mm = equiv35mm,
            lensRole = lensRole,
            minZoomRatio = minZoom,
            maxZoomRatio = maxZoom,
            dynamicRangeProfiles = drProfiles,
            colorSpaceProfiles = csProfiles,
            supportsRaw = supportsRaw,
            supports10Bit = supports10Bit,
            maxJpegSize = maxJpeg,
            maxVideoSize = maxVideo,
            fpsRanges = fps,
            highSpeed120Sizes = hs120Sizes,
            stabilizationModes = stabModes,
            extensionModes = extensionModes,
            sensorOrientation = sensorOrientation
        )
    }

    private fun buildLensPresets(backSpec: CameraSpec?, allSpecs: List<CameraSpec>): List<LensPreset> {
        val minZoom = backSpec?.minZoomRatio ?: 1.0f
        val maxZoom = backSpec?.maxZoomRatio ?: 10.0f
        val physMain = allSpecs.firstOrNull { it.isPhysicalOnly && it.facing == "BACK" && it.lensRole == LensRole.MAIN }
        val baseFocal = physMain?.equiv35mm ?: backSpec?.equiv35mm ?: 23

        val list = mutableListOf<LensPreset>()
        if (minZoom <= 0.7f) {
            val uwSpec = allSpecs.firstOrNull { it.isPhysicalOnly && it.facing == "BACK" && it.lensRole == LensRole.ULTRAWIDE }
            val uwZoom = minZoom.coerceAtLeast(0.6f)
            val uwFocal = uwSpec?.equiv35mm ?: (baseFocal * uwZoom).roundToInt()
            list.add(LensPreset(label = "0.6x", focalMm = uwFocal, zoomRatio = uwZoom, physicalCameraId = uwSpec?.id))
        }
        list.add(LensPreset(label = "1x", focalMm = baseFocal, zoomRatio = 1.0f, physicalCameraId = physMain?.id))

        val teleSpec = allSpecs.firstOrNull { it.isPhysicalOnly && it.facing == "BACK" && it.lensRole == LensRole.TELEPHOTO }
        val teleMm = teleSpec?.equiv35mm ?: (baseFocal * 2.6f).roundToInt()
        val teleRatio = ((teleMm.toFloat() / baseFocal.toFloat()) * 10f).roundToInt() / 10f
        val clampedTele = teleRatio.coerceIn(2.0f, 3.2f)

        if (maxZoom >= clampedTele) {
            list.add(LensPreset(label = "${clampedTele}x", focalMm = teleMm, zoomRatio = clampedTele, physicalCameraId = teleSpec?.id))
        } else if (maxZoom >= 2.0f) {
            list.add(LensPreset(label = "2x", focalMm = baseFocal * 2, zoomRatio = 2.0f))
        }

        if (maxZoom >= 5.0f) {
            list.add(LensPreset(label = "5x", focalMm = baseFocal * 5, zoomRatio = 5.0f, physicalCameraId = teleSpec?.id))
        }

        return list
    }
}
