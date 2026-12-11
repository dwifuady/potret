package com.potret.app.camera

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.MultiResolutionImageReader
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.MultiResolutionStreamInfo
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.animation.PathInterpolator
import androidx.exifinterface.media.ExifInterface
import com.potret.app.color.ColorLook
import com.potret.app.color.CubeLut
import com.potret.app.color.PhotoColorGrader
import com.potret.app.color.StyleAdjustment
import com.potret.app.depth.DepthEngine
import com.potret.app.gl.GlCameraRenderer
import com.potret.app.gl.ViewfinderGeometry
import com.potret.app.hardware.CameraHardwareProbe
import com.potret.app.hardware.CameraSpec
import com.potret.app.hardware.HardwareProbeReport
import com.potret.app.hardware.LensRole
import com.potret.app.hardware.VendorTagBinder
import com.potret.app.hardware.XiaomiVendorTags
import com.potret.app.raw.BurstRawFrameInput
import com.potret.app.raw.BurstRawMerger
import com.potret.app.raw.FilmRawProcessor
import com.potret.app.raw.FilmRawSettings
import com.potret.app.video.AudioMicMode
import com.potret.app.video.CinemaFrameMode
import com.potret.app.video.DualViewLayout
import com.potret.app.video.VideoQuality
import com.potret.app.video.VideoRecorder
import com.potret.app.video.VideoStabilizationMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

enum class CaptureMode { PHOTO, PORTRAIT, VIDEO }

enum class PortraitAperture(val fStop: Float, val label: String) {
    F1_4(1.4f, "f/1.4"),
    F2_0(2.0f, "f/2.0"),
    F2_8(2.8f, "f/2.8"),
    F4_0(4.0f, "f/4.0")
}

enum class FlashMode(val label: String) {
    AUTO("Auto"),
    ON("On"),
    OFF("Off")
}

data class CameraRuntimeInfo(
    val zoomRatio: Float = 1.0f,
    val minZoom: Float = 0.6f,
    val maxZoom: Float = 10.0f,
    val activePhysicalId: String? = null,
    val equivFocalMm: Int = 23,
    val isFrontCamera: Boolean = false,
    val isRecording: Boolean = false,
    val isRecordingPaused: Boolean = false,
    val is10BitHlgActive: Boolean = false,
    val isXiaomiLogActive: Boolean = false,
    val isHorizonLockActive: Boolean = false,
    val isHardwareHdrActive: Boolean = false,
    val isIdealRawActive: Boolean = false,
    val isFilmRawActive: Boolean = false,
    val isDevelopingFilmRaw: Boolean = false,
    val developingLabel: String? = null,
    val isAeAfLocked: Boolean = false,
    val isCinemaShutterLocked: Boolean = false,
    val isDualViewActive: Boolean = false,
    val isDualViewSwapped: Boolean = false,
    val activeSlowMoFactor: Float = 1f,
    val deviceRotationDegrees: Int = 0,
    val evIndex: Int = 0,
    val evRange: IntRange = -12..12
)

private data class CaptureExifSnapshot(
    val aperture: Float?,
    val exposureTimeNs: Long?,
    val iso: Int?,
    val focalLengthMm: Float?,
    val equiv35mm: Int,
    val zoomRatio: Float,
    val evStops: Float,
    val activePhysicalId: String?
)

private data class PendingRawFrame(
    val rawShorts: ShortArray,
    val width: Int,
    val height: Int,
    val rowStrideShorts: Int,
    val timestampNs: Long,
    val rotationDegrees: Int,
    val zoomRatio: Float,
    val activePhysicalId: String?,
    val isFront: Boolean,
    val look: ColorLook,
    val style: StyleAdjustment,
    val customLut: CubeLut?,
    val lutStrength: Float,
    val rawSettings: FilmRawSettings,
    val isIdealRaw: Boolean = false
)

private class PendingRawBurst(
    val expectedCount: Int,
    val pairs: MutableList<Pair<PendingRawFrame, TotalCaptureResult?>> = mutableListOf()
)

class CameraController(
    private val context: Context,
    private val depthEngine: DepthEngine,
    private val onRuntimeUpdate: (CameraRuntimeInfo) -> Unit,
    private val onPhotoSaved: (Uri) -> Unit,
    private val onVideoSaved: (Uri) -> Unit,
    private val onAudioLevels: (Float, Float) -> Unit,
    private val onFaceEyeDetected: (Float, Float) -> Unit,
    private val onError: (String) -> Unit
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val cameraThread = HandlerThread("PotretCamera2").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val hardwareReport: HardwareProbeReport = CameraHardwareProbe.probe(cameraManager)
    private val videoRecorder = VideoRecorder(context)

    val renderer = GlCameraRenderer { st ->
        previewSurfaceTexture = st
        openCameraIfReady()
    }

    private var previewSurfaceTexture: SurfaceTexture? = null
    private var previewInputSurface: Surface? = null
    private var previewInputSurfaceOwner: SurfaceTexture? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var rawImageReader: ImageReader? = null
    private var multiResRawReader: MultiResolutionImageReader? = null
    private val physicalRawReaders = LinkedHashMap<String, ImageReader>()
    private var currentCharacteristics: CameraCharacteristics? = null
    private var vendorTagBinder: VendorTagBinder = VendorTagBinder(null)

    private var secondarySurfaceTexture: SurfaceTexture? = null
    private var secondaryPreviewSurface: Surface? = null
    private var secondaryCameraDevice: CameraDevice? = null
    private var secondaryCaptureSession: CameraCaptureSession? = null
    private var isOpeningSecondaryCamera = false
    private var secondarySessionGen = 0L

    private var currentMode: CaptureMode = CaptureMode.PHOTO
    @Volatile private var currentVideoQuality: VideoQuality = VideoQuality.UHD_30
    @Volatile private var currentVideoStabilization: VideoStabilizationMode = VideoStabilizationMode.SMOOTH
    @Volatile private var currentCinemaFrameMode: CinemaFrameMode = CinemaFrameMode.OFF
    @Volatile private var currentDualViewLayout: DualViewLayout = DualViewLayout.OFF
    @Volatile private var currentAudioMicMode: AudioMicMode = AudioMicMode.STANDARD
    @Volatile private var enableCinemaShutter: Boolean = false
    private var currentFlash: FlashMode = FlashMode.OFF
    private var currentLook: ColorLook = ColorLook.AUTHENTIC
    private var currentStyle: StyleAdjustment = StyleAdjustment()
    private var currentCustomLut: CubeLut? = null
    private var currentLutStrength: Float = 0.85f
    private var enable10BitHlgVideo: Boolean = false
    private var enableXiaomiLogVideo: Boolean = false
    private var enableLogMonitorLut: Boolean = true
    private var enableHardwareHdr: Boolean = false
    private var enableBurstRaw: Boolean = true
    private var enableIdealRaw: Boolean = false
    private var enableFilmRawPhoto: Boolean = false
    private var filmRawSettings: FilmRawSettings = FilmRawSettings()
    private var portraitAperture: PortraitAperture = PortraitAperture.F2_0
    @Volatile private var lastTapFocusPoint: Pair<Float, Float>? = null
    @Volatile private var lastTapFocusTimeMs: Long = 0L
    @Volatile private var developingLabel: String? = null
    private var isSessionUsingHlg10: Boolean = false
    private var isSessionUsingXiaomiLog: Boolean = false
    private var isSessionUsingHorizonLock: Boolean = false
    private var isSessionUsingHardwareHdr: Boolean = false
    private var isSessionUsingIdealRaw: Boolean = false
    private var isSessionUsingFilmRaw: Boolean = false
    private var boundFilmRawPhysicalId: String? = null
    private var preferredFilmRawRouting: FilmRawRoutingMode = FilmRawRoutingMode.MULTI_RES
    private var activeFilmRawRouting: FilmRawRoutingMode = FilmRawRoutingMode.SINGLE_PHYSICAL
    private var useFrontCamera = false

    @Volatile private var isAeAfLocked = false
    private var lockedFocusRegions: Array<MeteringRectangle>? = null
    @Volatile private var isCinemaShutterLocked = false
    private var cinemaManualIso: Int = 200
    private var cinemaOverBrightStrikes = 0
    @Volatile private var dualViewSwapped = false
    @Volatile private var activeSlowMoFactor = 1f
    private var activeRecordingWidth = 1080
    private var activeRecordingHeight = 1920
    private var activeRecordingRotationDeg = 0f

    private val cameraSpecById: Map<String, CameraSpec> = hardwareReport.cameras.associateBy { it.id }
    private val uwPhysicalId: String? = hardwareReport.cameras
        .firstOrNull { it.isPhysicalOnly && it.facing == "BACK" && it.lensRole == LensRole.ULTRAWIDE }?.id
    private val mainPhysicalId: String? = hardwareReport.cameras
        .firstOrNull { it.isPhysicalOnly && it.facing == "BACK" && it.lensRole == LensRole.MAIN }?.id
    private val telePhysicalId: String? = hardwareReport.cameras
        .firstOrNull { it.isPhysicalOnly && it.facing == "BACK" && it.lensRole == LensRole.TELEPHOTO }?.id
    private val rearBaseFocalMm: Int = hardwareReport.cameras
        .firstOrNull { it.id == mainPhysicalId }?.equiv35mm
        ?: hardwareReport.cameras.firstOrNull { it.id == hardwareReport.logicalBackCameraId }?.equiv35mm
        ?: 23
    private val frontBaseFocalMm: Int = hardwareReport.cameras
        .firstOrNull { it.id == hardwareReport.frontCameraId }?.equiv35mm
        ?: 21

    @Volatile private var currentZoom = 1.0f
    @Volatile private var minZoom = 0.6f
    @Volatile private var maxZoom = 10.0f
    @Volatile private var evIndex = 0
    @Volatile private var evMin = -12
    @Volatile private var evMax = 12
    @Volatile private var activePhysicalId: String? = null
    @Volatile private var isRecording = false
    @Volatile private var isRecordingPaused = false
    @Volatile private var isActive = false
    @Volatile private var isDevelopingRaw = false
    @Volatile private var deviceRotationDegrees = 0
    private var isOpeningCamera = false

    @Volatile private var lastAperture: Float? = null
    @Volatile private var lastExposureTimeNs: Long? = null
    @Volatile private var lastIso: Int? = null
    @Volatile private var lastFocalLengthMm: Float? = null
    @Volatile private var pendingCaptureSnapshot: CaptureExifSnapshot? = null

    private val pendingRawFrames = LinkedHashMap<Long, PendingRawFrame>()
    private val pendingRawResults = LinkedHashMap<Long, TotalCaptureResult>()
    private val pendingRawFrameInsertedAtMs = LinkedHashMap<Long, Long>()
    private var rawSweepRunnable: Runnable? = null
    private var activeRawBurst: PendingRawBurst? = null
    private var rawBurstTimeoutRunnable: Runnable? = null

    private var lastZoomDispatchMs = 0L
    private var lastRuntimeEmitMs = 0L
    private var zoomAnimator: ValueAnimator? = null
    private var sessionGeneration = 0L
    private var consecutiveCameraErrors = 0
    private var pendingReopenSessionRunnable: Runnable? = null
    private var pendingReopenCameraRunnable: Runnable? = null
    private val deferredCloseReaders = mutableListOf<ImageReader>()
    private val deferredCloseMultiResReaders = mutableListOf<MultiResolutionImageReader>()
    private val deferredReleaseSurfaces = mutableListOf<Surface>()

    private val orientationListener = object : OrientationEventListener(context) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return
            val next = quantizeOrientation(orientation, deviceRotationDegrees)
            if (next != deviceRotationDegrees) {
                deviceRotationDegrees = next
                renderer.setPreviewDeviceRotation(next)
                emitRuntimeInfo()
            }
        }
    }

    init {
        renderer.onLumaSample = { avgLuma ->
            cameraHandler.post { handleCinemaShutterLuma(avgLuma) }
        }
    }

    fun applyInitialPreferences(
        look: ColorLook,
        flash: FlashMode,
        videoQuality: VideoQuality,
        enable10BitHlg: Boolean,
        enableFilmRaw: Boolean,
        rawSettings: FilmRawSettings,
        stabilization: VideoStabilizationMode = VideoStabilizationMode.SMOOTH,
        cinemaFrame: CinemaFrameMode = CinemaFrameMode.OFF,
        cinemaShutter: Boolean = false,
        micMode: AudioMicMode = AudioMicMode.STANDARD,
        enableXiaomiLog: Boolean = false,
        enableLogMonitorLut: Boolean = true,
        enableHardwareHdr: Boolean = false,
        enableBurstRaw: Boolean = true,
        enableIdealRaw: Boolean = false
    ) {
        currentLook = look
        currentCustomLut = null
        renderer.setCustomLut(null)
        renderer.setLook(look)
        currentFlash = flash
        filmRawSettings = rawSettings
        val stabChanged = currentVideoStabilization != stabilization
        currentVideoStabilization = stabilization
        currentCinemaFrameMode = cinemaFrame
        enableCinemaShutter = cinemaShutter
        currentAudioMicMode = micMode
        this.enableLogMonitorLut = enableLogMonitorLut
        this.enableBurstRaw = enableBurstRaw
        renderer.setCinemaFrameMode(if (currentMode == CaptureMode.VIDEO) cinemaFrame else CinemaFrameMode.OFF)

        val needsSessionRebuild =
            (currentMode == CaptureMode.VIDEO && (
                currentVideoQuality != videoQuality ||
                enable10BitHlgVideo != enable10BitHlg ||
                enableXiaomiLogVideo != enableXiaomiLog ||
                this.enableHardwareHdr != enableHardwareHdr ||
                stabChanged
            )) ||
            (isPhotoLikeMode() && (
                enableFilmRawPhoto != enableFilmRaw ||
                this.enableHardwareHdr != enableHardwareHdr ||
                this.enableIdealRaw != enableIdealRaw
            ))

        currentVideoQuality = videoQuality
        enable10BitHlgVideo = enable10BitHlg
        enableXiaomiLogVideo = enableXiaomiLog
        this.enableHardwareHdr = enableHardwareHdr
        this.enableIdealRaw = enableIdealRaw
        enableFilmRawPhoto = enableFilmRaw
        renderer.setLogMonitoringState(isSessionUsingXiaomiLog, enableLogMonitorLut)
        updateCinemaLumaMeteringFlag()

        if (needsSessionRebuild && captureSession != null) {
            reopenSession()
        } else {
            cameraHandler.post { updateRepeatingRequest() }
        }
    }

    fun setLook(look: ColorLook) {
        currentLook = look
        currentCustomLut = null
        renderer.setCustomLut(null)
        renderer.setLook(look)
    }

    fun setCustomLut(lut: CubeLut?, strength: Float = 0.85f) {
        currentCustomLut = lut
        currentLutStrength = strength
        renderer.setCustomLut(lut, strength)
    }

    fun setStyleAdjustment(style: StyleAdjustment) {
        currentStyle = style
        renderer.setStyleAdjustment(style)
    }

    fun setFilmRawSettings(settings: FilmRawSettings) {
        filmRawSettings = settings
    }

    fun setPortraitAperture(aperture: PortraitAperture) {
        portraitAperture = aperture
    }

    private fun isPhotoLikeMode(): Boolean =
        currentMode == CaptureMode.PHOTO || currentMode == CaptureMode.PORTRAIT

    fun setFlashMode(mode: FlashMode) {
        currentFlash = mode
        cameraHandler.post { updateRepeatingRequest() }
    }

    fun setMode(mode: CaptureMode) {
        if (currentMode == mode || isRecording) return
        val wasPhotoLike = isPhotoLikeMode()
        currentMode = mode
        val nowPhotoLike = isPhotoLikeMode()
        isAeAfLocked = false
        lockedFocusRegions = null
        isCinemaShutterLocked = false
        renderer.setCinemaFrameMode(if (mode == CaptureMode.VIDEO) currentCinemaFrameMode else CinemaFrameMode.OFF)
        if (mode != CaptureMode.VIDEO && currentDualViewLayout != DualViewLayout.OFF) {
            renderer.setDualViewState(DualViewLayout.OFF, false)
            cameraHandler.post { closeSecondaryCameraInternal() }
        } else if (mode == CaptureMode.VIDEO && currentDualViewLayout != DualViewLayout.OFF) {
            renderer.setDualViewState(currentDualViewLayout, dualViewSwapped)
        }
        updateCinemaLumaMeteringFlag()
        if (wasPhotoLike && nowPhotoLike) {
            if (mode == CaptureMode.PORTRAIT && !useFrontCamera) {
                animateZoomTo(2.6f)
            }
            emitRuntimeInfo()
        } else {
            reopenSession()
        }
    }

    fun setVideoQuality(quality: VideoQuality) {
        if (currentVideoQuality == quality || isRecording) return
        currentVideoQuality = quality
        isCinemaShutterLocked = false
        if (quality.isSlowMo && currentDualViewLayout != DualViewLayout.OFF) {
            currentDualViewLayout = DualViewLayout.OFF
            dualViewSwapped = false
            renderer.setDualViewState(DualViewLayout.OFF, false)
            cameraHandler.post { closeSecondaryCameraInternal() }
        }
        updateCinemaLumaMeteringFlag()
        if (currentMode == CaptureMode.VIDEO) {
            reopenSession()
        }
    }

    fun setVideoStabilization(mode: VideoStabilizationMode) {
        val prev = currentVideoStabilization
        currentVideoStabilization = mode
        if (currentMode == CaptureMode.VIDEO) {
            if (prev == VideoStabilizationMode.HORIZON_LOCK || mode == VideoStabilizationMode.HORIZON_LOCK) {
                reopenSession()
            } else {
                cameraHandler.post { updateRepeatingRequest() }
            }
        }
    }

    fun setCinemaFrameMode(mode: CinemaFrameMode) {
        currentCinemaFrameMode = mode
        renderer.setCinemaFrameMode(if (currentMode == CaptureMode.VIDEO) mode else CinemaFrameMode.OFF)
    }

    fun setEnableCinemaShutter(enabled: Boolean) {
        enableCinemaShutter = enabled
        if (!enabled) {
            isCinemaShutterLocked = false
            cinemaOverBrightStrikes = 0
            emitRuntimeInfo()
            cameraHandler.post { updateRepeatingRequest() }
        }
        updateCinemaLumaMeteringFlag()
    }

    fun setAudioMicMode(mode: AudioMicMode) {
        currentAudioMicMode = mode
    }

    fun setDualViewLayout(layout: DualViewLayout) {
        if (isRecording) return
        if (layout != DualViewLayout.OFF && !hardwareReport.supportsConcurrentDualView) {
            onError("Dual-View not supported on this device")
            return
        }
        val wasActive = currentDualViewLayout != DualViewLayout.OFF
        val nowActive = layout != DualViewLayout.OFF
        currentDualViewLayout = layout
        if (!nowActive) {
            dualViewSwapped = false
        }
        renderer.setDualViewState(if (currentMode == CaptureMode.VIDEO) layout else DualViewLayout.OFF, dualViewSwapped)
        isCinemaShutterLocked = false
        updateCinemaLumaMeteringFlag()

        if (currentMode != CaptureMode.VIDEO) {
            emitRuntimeInfo()
            return
        }

        if (nowActive) {
            if (currentVideoQuality.isSlowMo) {
                currentVideoQuality = VideoQuality.UHD_30
            }
            if (useFrontCamera) {
                useFrontCamera = false
                currentZoom = 1.0f
                evIndex = 0
                reopenCamera()
                return
            }
            if (!wasActive) {
                reopenSession()
            } else {
                emitRuntimeInfo()
            }
        } else if (wasActive) {
            cameraHandler.post { closeSecondaryCameraInternal() }
            reopenSession()
        } else {
            emitRuntimeInfo()
        }
    }

    fun toggleDualViewSwap() {
        if (currentDualViewLayout == DualViewLayout.OFF) return
        dualViewSwapped = !dualViewSwapped
        renderer.setDualViewState(currentDualViewLayout, dualViewSwapped)
        emitRuntimeInfo()
    }

    fun setEnable10BitHlg(enabled: Boolean) {
        if (enable10BitHlgVideo == enabled || isRecording) return
        enable10BitHlgVideo = enabled
        if (currentMode == CaptureMode.VIDEO) {
            reopenSession()
        }
    }

    fun setEnableFilmRaw(enabled: Boolean) {
        if (enableFilmRawPhoto == enabled || isRecording) return
        enableFilmRawPhoto = enabled
        if (isPhotoLikeMode()) {
            reopenSession()
        }
    }

    fun setEnableXiaomiLog(enabled: Boolean) {
        if (enableXiaomiLogVideo == enabled || isRecording) return
        enableXiaomiLogVideo = enabled
        if (currentMode == CaptureMode.VIDEO) {
            reopenSession()
        }
    }

    fun setEnableLogMonitorLut(enabled: Boolean) {
        enableLogMonitorLut = enabled
        renderer.setLogMonitoringState(isSessionUsingXiaomiLog, enabled)
    }

    fun setEnableHardwareHdr(enabled: Boolean) {
        if (enableHardwareHdr == enabled || isRecording) return
        enableHardwareHdr = enabled
        reopenSession()
    }

    fun setEnableBurstRaw(enabled: Boolean) {
        enableBurstRaw = enabled
    }

    fun setEnableIdealRaw(enabled: Boolean) {
        if (enableIdealRaw == enabled || isRecording) return
        enableIdealRaw = enabled
        if (isPhotoLikeMode() && enableFilmRawPhoto) {
            reopenSession()
        }
    }

    fun toggleFrontBack() {
        if (isRecording) return
        if (currentMode == CaptureMode.VIDEO && currentDualViewLayout != DualViewLayout.OFF) {
            toggleDualViewSwap()
            return
        }
        if (hardwareReport.frontCameraId == null) return
        useFrontCamera = !useFrontCamera
        currentZoom = 1.0f
        evIndex = 0
        isAeAfLocked = false
        lockedFocusRegions = null
        isCinemaShutterLocked = false
        renderer.setActiveLensRole(if (useFrontCamera) LensRole.FRONT else LensRole.MAIN)
        reopenCamera()
    }

    fun start() {
        isActive = true
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
        updateCinemaLumaMeteringFlag()
        openCameraIfReady()
    }

    fun stop() {
        isActive = false
        renderer.enableLumaMetering = false
        orientationListener.disable()
        if (isRecording) {
            stopVideoRecording()
        }
        mainHandler.post { zoomAnimator?.cancel() }
        cameraHandler.post { closeCameraInternal() }
    }

    fun release() {
        stop()
        renderer.release()
        cameraThread.quitSafely()
    }

    private fun desiredPhysicalIdForZoom(zoom: Float): String? {
        if (useFrontCamera) return null
        return when {
            zoom < 0.92f && uwPhysicalId != null -> uwPhysicalId
            zoom >= 2.45f && telePhysicalId != null -> telePhysicalId
            else -> mainPhysicalId
        }
    }

    private fun nativeZoomForPhysicalId(physId: String?): Float = when (physId) {
        uwPhysicalId -> 0.6f
        telePhysicalId -> 2.6f
        else -> 1.0f
    }

    private fun effectiveCamera2ZoomRatio(logicalZoom: Float): Float {
        if (!isSessionUsingFilmRaw || boundFilmRawPhysicalId == null) {
            return logicalZoom.coerceIn(minZoom, maxZoom)
        }
        val nativeZoom = nativeZoomForPhysicalId(boundFilmRawPhysicalId)
        return (logicalZoom / nativeZoom).coerceIn(1.0f, 10.0f)
    }

    fun animateZoomTo(targetRatio: Float) {
        val clamped = targetRatio.coerceIn(minZoom, maxZoom)
        if (isSessionUsingFilmRaw && !useFrontCamera && boundFilmRawPhysicalId != null) {
            val targetPhys = desiredPhysicalIdForZoom(clamped)
            if (targetPhys != null && targetPhys != boundFilmRawPhysicalId) {
                val fromZoom = currentZoom
                mainHandler.post { zoomAnimator?.cancel() }
                currentZoom = clamped
                emitRuntimeInfo()
                renderer.beginLensTransition(fromZoom = fromZoom, toZoom = clamped)
                reopenSession(immediate = true)
                return
            }
        }
        mainHandler.post {
            zoomAnimator?.cancel()
            val start = currentZoom.coerceAtLeast(0.1f)
            if (abs(start - clamped) < 0.005f) {
                setZoomImmediate(clamped, force = true)
                return@post
            }
            val startLog = ln(start)
            val endLog = ln(clamped)
            val logDist = abs(endLog - startLog)
            val durationMs = (240f + logDist * 75f).toLong().coerceIn(240L, 360L)
            renderer.setZoomAnimating(true)

            zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = PathInterpolator(0.20f, 0.90f, 0.25f, 1.0f)
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    val zoom = exp(startLog + (endLog - startLog) * t).coerceIn(minZoom, maxZoom)
                    val isEnd = anim.animatedFraction >= 0.999f
                    setZoomImmediate(zoom, force = isEnd)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        renderer.setZoomAnimating(false)
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        renderer.setZoomAnimating(false)
                    }
                })
                start()
            }
        }
    }

    fun setZoomImmediate(targetRatio: Float, force: Boolean = false) {
        val prevZoom = currentZoom
        val clamped = targetRatio.coerceIn(minZoom, maxZoom)
        currentZoom = clamped

        val now = SystemClock.uptimeMillis()
        if (force || now - lastRuntimeEmitMs >= 33L) {
            lastRuntimeEmitMs = now
            emitRuntimeInfo()
        }

        if (isSessionUsingFilmRaw && !useFrontCamera && boundFilmRawPhysicalId != null) {
            val targetPhys = desiredPhysicalIdForZoom(clamped)
            if (targetPhys != null && targetPhys != boundFilmRawPhysicalId) {
                emitRuntimeInfo()
                renderer.beginLensTransition(fromZoom = prevZoom, toZoom = clamped)
                reopenSession(immediate = false)
                return
            }
        }

        if (!force && now - lastZoomDispatchMs < 16L) return
        lastZoomDispatchMs = now

        cameraHandler.post { updateRepeatingRequest() }
    }

    fun setExposureCompensation(newEvIndex: Int) {
        evIndex = newEvIndex.coerceIn(evMin, evMax)
        emitRuntimeInfo()
        cameraHandler.post { updateRepeatingRequest() }
    }

    fun focusAt(normX: Float, normY: Float) {
        lastTapFocusPoint = normX to normY
        lastTapFocusTimeMs = SystemClock.uptimeMillis()
        val wasLocked = isAeAfLocked
        isAeAfLocked = false
        lockedFocusRegions = null
        if (wasLocked) emitRuntimeInfo()
        cameraHandler.post {
            val session = captureSession ?: return@post
            val device = cameraDevice ?: return@post
            val region = computeMeteringRegion(normX, normY) ?: return@post

            try {
                val triggerBuilder = buildBaseRequest(device) ?: return@post
                triggerBuilder.set(CaptureRequest.CONTROL_AF_REGIONS, region)
                triggerBuilder.set(CaptureRequest.CONTROL_AE_REGIONS, region)
                triggerBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                triggerBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                session.capture(triggerBuilder.build(), repeatingCallback, cameraHandler)

                val contBuilder = buildBaseRequest(device) ?: return@post
                contBuilder.set(CaptureRequest.CONTROL_AF_REGIONS, region)
                contBuilder.set(CaptureRequest.CONTROL_AE_REGIONS, region)
                session.setRepeatingRequest(contBuilder.build(), repeatingCallback, cameraHandler)
            } catch (e: Exception) {
                Log.w(TAG, "focusAt failed", e)
            }
        }
    }

    fun lockAeAfAt(normX: Float, normY: Float) {
        lastTapFocusPoint = normX to normY
        lastTapFocusTimeMs = SystemClock.uptimeMillis()
        isAeAfLocked = true
        emitRuntimeInfo()
        cameraHandler.post {
            val session = captureSession ?: return@post
            val device = cameraDevice ?: return@post
            val region = computeMeteringRegion(normX, normY)
            lockedFocusRegions = region
            try {
                val triggerBuilder = buildBaseRequest(device) ?: return@post
                if (region != null) {
                    triggerBuilder.set(CaptureRequest.CONTROL_AF_REGIONS, region)
                    triggerBuilder.set(CaptureRequest.CONTROL_AE_REGIONS, region)
                }
                triggerBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                triggerBuilder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                triggerBuilder.set(CaptureRequest.CONTROL_AE_LOCK, false)
                session.capture(triggerBuilder.build(), repeatingCallback, cameraHandler)
                updateRepeatingRequest()
            } catch (e: Exception) {
                Log.w(TAG, "lockAeAfAt failed", e)
            }
        }
    }

    fun unlockAeAf() {
        if (!isAeAfLocked) return
        isAeAfLocked = false
        lockedFocusRegions = null
        emitRuntimeInfo()
        cameraHandler.post { updateRepeatingRequest() }
    }

    private fun computeMeteringRegion(normX: Float, normY: Float): Array<MeteringRectangle>? {
        val chars = currentCharacteristics ?: return null
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val (sx, sy) = when (sensorOrient) {
            90 -> normY to (1f - normX)
            270 -> (1f - normY) to normX
            180 -> (1f - normX) to (1f - normY)
            else -> normX to normY
        }

        val cx = (sx * activeArray.width()).roundToInt().coerceIn(0, activeArray.width())
        val cy = (sy * activeArray.height()).roundToInt().coerceIn(0, activeArray.height())
        val halfW = (activeArray.width() * 0.08f).roundToInt()
        val halfH = (activeArray.height() * 0.08f).roundToInt()

        val rect = Rect(
            (cx - halfW).coerceAtLeast(0),
            (cy - halfH).coerceAtLeast(0),
            (cx + halfW).coerceAtMost(activeArray.width()),
            (cy + halfH).coerceAtMost(activeArray.height())
        )
        return arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
    }

    fun capturePhoto() {
        cameraHandler.post {
            val session = captureSession ?: return@post
            val device = cameraDevice ?: return@post
            val chars = currentCharacteristics ?: return@post

            val zoomSnapshot = currentZoom
            val baseMm = if (useFrontCamera) frontBaseFocalMm else rearBaseFocalMm
            val equivMm = (baseMm * zoomSnapshot).roundToInt().coerceAtLeast(12)
            val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val finalRotationDeg = if (useFrontCamera) {
                (sensorOrient - deviceRotationDegrees + 360) % 360
            } else {
                (sensorOrient + deviceRotationDegrees) % 360
            }

            pendingCaptureSnapshot = CaptureExifSnapshot(
                aperture = lastAperture ?: fallbackApertureForLens(activePhysicalId),
                exposureTimeNs = lastExposureTimeNs,
                iso = lastIso,
                focalLengthMm = lastFocalLengthMm ?: fallbackFocalForLens(activePhysicalId),
                equiv35mm = equivMm,
                zoomRatio = zoomSnapshot,
                evStops = evIndex / 6f,
                activePhysicalId = activePhysicalId
            )

            val targetRawSurface: Surface? = when {
                !isSessionUsingFilmRaw -> null
                activeFilmRawRouting == FilmRawRoutingMode.MULTI_RES -> multiResRawReader?.surface
                activeFilmRawRouting == FilmRawRoutingMode.MULTI_PHYSICAL -> {
                    val phys = activePhysicalId?.takeIf { physicalRawReaders.containsKey(it) }
                        ?: desiredPhysicalIdForZoom(zoomSnapshot)?.takeIf { physicalRawReaders.containsKey(it) }
                        ?: physicalRawReaders.keys.firstOrNull()
                    phys?.let { physicalRawReaders[it]?.surface }
                }
                else -> rawImageReader?.surface
            }

            if (isSessionUsingFilmRaw && targetRawSurface != null) {
                if (activeRawBurst != null) return@post
                try {
                    val wantBurst = enableBurstRaw && currentFlash != FlashMode.ON
                    val burstCount = when {
                        !wantBurst -> 1
                        (lastExposureTimeNs ?: 0L) > 125_000_000L -> 2
                        else -> 4
                    }
                    val requests = List(burstCount) {
                        device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(targetRawSurface)
                            previewInputSurface?.let { addTarget(it) }
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            set(CaptureRequest.CONTROL_ZOOM_RATIO, effectiveCamera2ZoomRatio(zoomSnapshot))
                            set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex)
                            set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                            set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                            runCatching { set(CaptureRequest.CONTROL_ENABLE_ZSL, false) }
                            applyFlashToBuilder(this, isStill = true)
                            applyVendorTagsToBuilder(this)
                        }.build()
                    }

                    val rawCallback = object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP)
                                ?: SystemClock.elapsedRealtimeNanos()
                            pendingRawResults[ts] = result
                            trimPendingRawQueues()
                            tryPairAndDispatchPendingRaw()
                        }
                    }

                    if (burstCount > 1) {
                        activeRawBurst = PendingRawBurst(expectedCount = burstCount)
                        isDevelopingRaw = true
                        developingLabel = "Capturing Burst (0/$burstCount)..."
                        emitRuntimeInfo()
                        val timeoutMs = if ((lastExposureTimeNs ?: 0L) > 125_000_000L) 5500L else 3200L
                        val timeoutTask = Runnable { finalizeActiveRawBurstIfReady(force = true) }
                        rawBurstTimeoutRunnable?.let { cameraHandler.removeCallbacks(it) }
                        rawBurstTimeoutRunnable = timeoutTask
                        cameraHandler.postDelayed(timeoutTask, timeoutMs)
                        session.captureBurst(requests, rawCallback, cameraHandler)
                    } else {
                        session.capture(requests.first(), rawCallback, cameraHandler)
                    }
                } catch (e: Exception) {
                    activeRawBurst = null
                    rawBurstTimeoutRunnable?.let { cameraHandler.removeCallbacks(it) }
                    rawBurstTimeoutRunnable = null
                    isDevelopingRaw = false
                    developingLabel = null
                    emitRuntimeInfo()
                    Log.e(TAG, "FILM RAW capture failed", e)
                    onError("Film RAW capture failed: ${e.message}")
                }
                return@post
            }

            val reader = imageReader ?: return@post
            try {
                val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                builder.addTarget(reader.surface)
                previewInputSurface?.let { builder.addTarget(it) }

                builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomSnapshot)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex)
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                builder.set(CaptureRequest.JPEG_QUALITY, 96.toByte())
                builder.set(CaptureRequest.JPEG_ORIENTATION, finalRotationDeg)
                runCatching { builder.set(CaptureRequest.CONTROL_ENABLE_ZSL, true) }

                applyFlashToBuilder(builder, isStill = true)
                applyVendorTagsToBuilder(builder)

                session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val phys = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID) ?: activePhysicalId
                        pendingCaptureSnapshot = CaptureExifSnapshot(
                            aperture = result.get(CaptureResult.LENS_APERTURE) ?: lastAperture ?: fallbackApertureForLens(phys),
                            exposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastExposureTimeNs,
                            iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: lastIso,
                            focalLengthMm = result.get(CaptureResult.LENS_FOCAL_LENGTH) ?: lastFocalLengthMm ?: fallbackFocalForLens(phys),
                            equiv35mm = equivMm,
                            zoomRatio = result.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: zoomSnapshot,
                            evStops = evIndex / 6f,
                            activePhysicalId = phys
                        )
                    }
                }, cameraHandler)
            } catch (e: Exception) {
                Log.e(TAG, "capturePhoto failed", e)
                onError("Photo capture failed: ${e.message}")
            }
        }
    }

    private fun trimPendingRawQueues() {
        while (pendingRawFrames.size > 10) {
            val oldest = pendingRawFrames.keys.first()
            pendingRawFrames.remove(oldest)
            pendingRawFrameInsertedAtMs.remove(oldest)
        }
        while (pendingRawResults.size > 12) {
            pendingRawResults.remove(pendingRawResults.keys.first())
        }
    }

    private fun tryPairAndDispatchPendingRaw() {
        val matchedPairs = mutableListOf<Pair<PendingRawFrame, TotalCaptureResult>>()
        val frameKeys = pendingRawFrames.keys.toList()
        for (frameTs in frameKeys) {
            val exactResult = pendingRawResults[frameTs]
            val matchedResultTs = if (exactResult != null) {
                frameTs
            } else {
                pendingRawResults.keys.minByOrNull { abs(it - frameTs) }
                    ?.takeIf { abs(it - frameTs) <= 5_000_000L }
            }
            if (matchedResultTs != null) {
                val frame = pendingRawFrames.remove(frameTs)
                pendingRawFrameInsertedAtMs.remove(frameTs)
                val res = pendingRawResults.remove(matchedResultTs)
                if (frame != null && res != null) {
                    matchedPairs.add(frame to res)
                }
            }
        }
        val burst = activeRawBurst
        if (burst != null) {
            for (pair in matchedPairs) {
                burst.pairs.add(pair)
            }
            if (burst.pairs.size >= burst.expectedCount) {
                finalizeActiveRawBurstIfReady(force = true)
            } else if (matchedPairs.isNotEmpty()) {
                developingLabel = "Capturing Burst (${burst.pairs.size}/${burst.expectedCount})..."
                emitRuntimeInfo()
            }
        } else {
            for ((frame, res) in matchedPairs) {
                dispatchRawBurstDevelopment(listOf(frame to res))
            }
        }
        scheduleRawOrphanSweep()
    }

    private fun finalizeActiveRawBurstIfReady(force: Boolean) {
        val burst = activeRawBurst ?: return
        if (!force && burst.pairs.size < burst.expectedCount) return
        rawBurstTimeoutRunnable?.let { cameraHandler.removeCallbacks(it) }
        rawBurstTimeoutRunnable = null
        activeRawBurst = null

        if (burst.pairs.size < burst.expectedCount && pendingRawFrames.isNotEmpty()) {
            val keys = pendingRawFrames.keys.toList()
            for (ts in keys) {
                if (burst.pairs.size >= burst.expectedCount) break
                val orphan = pendingRawFrames.remove(ts)
                pendingRawFrameInsertedAtMs.remove(ts)
                if (orphan != null) {
                    val closestKey = pendingRawResults.keys.minByOrNull { abs(it - ts) }
                    val fallbackRes = closestKey?.let { pendingRawResults.remove(it) }
                    burst.pairs.add(orphan to fallbackRes)
                }
            }
        }

        if (burst.pairs.isEmpty()) {
            isDevelopingRaw = false
            developingLabel = null
            emitRuntimeInfo()
            return
        }
        dispatchRawBurstDevelopment(burst.pairs.toList())
    }

    private fun scheduleRawOrphanSweep() {
        rawSweepRunnable?.let { cameraHandler.removeCallbacks(it) }
        if (pendingRawFrames.isEmpty()) {
            rawSweepRunnable = null
            return
        }
        val sweep = Runnable {
            if (activeRawBurst != null) {
                scheduleRawOrphanSweep()
                return@Runnable
            }
            val nowMs = SystemClock.uptimeMillis()
            val expired = pendingRawFrameInsertedAtMs.entries
                .filter { nowMs - it.value >= 3000L }
                .map { it.key }
            for (ts in expired) {
                val orphan = pendingRawFrames.remove(ts)
                pendingRawFrameInsertedAtMs.remove(ts)
                if (orphan != null) {
                    val closestKey = pendingRawResults.keys.minByOrNull { abs(it - ts) }
                    val fallbackRes = closestKey?.let { pendingRawResults.remove(it) }
                    dispatchRawBurstDevelopment(listOf(orphan to fallbackRes))
                }
            }
            scheduleRawOrphanSweep()
        }
        rawSweepRunnable = sweep
        cameraHandler.postDelayed(sweep, 3000L)
    }

    private fun dispatchRawBurstDevelopment(pairs: List<Pair<PendingRawFrame, TotalCaptureResult?>>) {
        if (pairs.isEmpty()) return
        val firstFrame = pairs.first().first
        val firstResult = pairs.first().second
        val physId = boundFilmRawPhysicalId
            ?: firstFrame.activePhysicalId
            ?: firstResult?.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        val activeChars = runCatching {
            if (!firstFrame.isFront && !physId.isNullOrBlank()) {
                cameraManager.getCameraCharacteristics(physId)
            } else {
                currentCharacteristics
            }
        }.getOrNull() ?: currentCharacteristics ?: return

        val isPortraitShot = currentMode == CaptureMode.PORTRAIT
        val fStopForPortrait = portraitAperture.fStop
        val tapFocus = if (SystemClock.uptimeMillis() - lastTapFocusTimeMs < 12_000L) lastTapFocusPoint else null
        val nativeZoom = nativeZoomForPhysicalId(physId)
        val isIdealRawShot = firstFrame.isIdealRaw

        isDevelopingRaw = true
        developingLabel = when {
            pairs.size > 1 -> "Merging ${pairs.size} RAW Frames..."
            isPortraitShot -> "Developing Portrait..."
            else -> "Developing Film RAW..."
        }
        emitRuntimeInfo()

        ioScope.launch {
            try {
                val whiteLevel = (activeChars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023)
                    .toFloat().coerceAtLeast(255f)
                val blackPattern = activeChars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
                val sensorBlackAvg = if (blackPattern != null) {
                    (blackPattern.getOffsetForIndex(0, 0) + blackPattern.getOffsetForIndex(1, 0) +
                        blackPattern.getOffsetForIndex(0, 1) + blackPattern.getOffsetForIndex(1, 1)) / 4f
                } else 64f
                val mergeBlack = if (isIdealRawShot) 0f else sensorBlackAvg

                val (mergedShorts, refIndex, framesUsed) = if (pairs.size > 1) {
                    val inputs = pairs.map { (f, r) ->
                        val eff = if (!physId.isNullOrBlank()) r?.physicalCameraTotalResults?.get(physId) ?: r else r
                        BurstRawFrameInput(
                            rawShorts = f.rawShorts,
                            width = f.width,
                            height = f.height,
                            rowStrideShorts = f.rowStrideShorts,
                            iso = eff?.get(CaptureResult.SENSOR_SENSITIVITY),
                            exposureNs = eff?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                        )
                    }
                    val mergeResult = BurstRawMerger.merge(
                        frames = inputs,
                        blackLevel = mergeBlack,
                        whiteLevel = whiteLevel
                    )
                    Triple(mergeResult.mergedShorts, mergeResult.referenceIndex, mergeResult.framesUsed)
                } else {
                    Triple(firstFrame.rawShorts, 0, 1)
                }

                val refPair = pairs[refIndex.coerceIn(0, pairs.lastIndex)]
                val refFrame = refPair.first
                val refResult = refPair.second
                val effectiveResult = if (!physId.isNullOrBlank()) {
                    refResult?.physicalCameraTotalResults?.get(physId) ?: refResult
                } else {
                    refResult
                }

                val baseMm = if (refFrame.isFront) frontBaseFocalMm else rearBaseFocalMm
                val equivMm = (baseMm * refFrame.zoomRatio).roundToInt().coerceAtLeast(12)
                val exifMeta = CaptureExifSnapshot(
                    aperture = effectiveResult?.get(CaptureResult.LENS_APERTURE) ?: lastAperture ?: fallbackApertureForLens(physId),
                    exposureTimeNs = effectiveResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastExposureTimeNs,
                    iso = effectiveResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: lastIso,
                    focalLengthMm = effectiveResult?.get(CaptureResult.LENS_FOCAL_LENGTH) ?: lastFocalLengthMm ?: fallbackFocalForLens(physId),
                    equiv35mm = equivMm,
                    zoomRatio = refFrame.zoomRatio,
                    evStops = evIndex / 6f,
                    activePhysicalId = physId
                )

                developingLabel = if (isPortraitShot) "Developing Portrait..." else "Developing Film RAW..."
                emitRuntimeInfo()

                var developed = FilmRawProcessor.developRaw(
                    rawShorts = mergedShorts,
                    rawWidth = refFrame.width,
                    rawHeight = refFrame.height,
                    rowStrideShorts = refFrame.rowStrideShorts,
                    chars = activeChars,
                    result = effectiveResult,
                    zoomRatio = refFrame.zoomRatio,
                    nativeZoom = nativeZoom,
                    rotationDegrees = refFrame.rotationDegrees,
                    mirrorHorizontal = refFrame.isFront,
                    settings = refFrame.rawSettings,
                    look = refFrame.look,
                    style = refFrame.style,
                    customLut = refFrame.customLut,
                    lutStrength = refFrame.lutStrength,
                    isIdealRaw = isIdealRawShot
                )

                var appliedPortraitFStop: Float? = null
                if (isPortraitShot && depthEngine.isModelReady()) {
                    val depthMap = depthEngine.estimateDepth(developed)
                    val (fx, fy) = tapFocus ?: depthMap.detectSubjectFocusPoint()
                    val bokehBitmap = depthEngine.renderDepthOfField(developed, depthMap, fx, fy, fStopForPortrait)
                    if (bokehBitmap !== developed) developed.recycle()
                    developed = bokehBitmap
                    appliedPortraitFStop = fStopForPortrait
                }

                val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val suffix = when {
                    appliedPortraitFStop != null -> "PORTRAIT_FILMRAW"
                    framesUsed > 1 -> "FILMRAW_HDR"
                    else -> "FILMRAW"
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "POTRET_${timestamp}_${suffix}.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Potret")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        developed.compress(Bitmap.CompressFormat.JPEG, 96, out)
                    }
                    val finalW = developed.width
                    val finalH = developed.height
                    developed.recycle()

                    val finalExifMeta = if (appliedPortraitFStop != null) {
                        exifMeta.copy(aperture = appliedPortraitFStop)
                    } else {
                        exifMeta
                    }
                    val burstTag = if (framesUsed > 1) "${framesUsed}× HDR+ • " else ""
                    val idealTag = if (isIdealRawShot) " • Ideal RAW" else ""
                    val lookLabel = if (appliedPortraitFStop != null) {
                        "Portrait f/${"%.1f".format(appliedPortraitFStop)} • ${burstTag}Film RAW$idealTag"
                    } else {
                        "${burstTag}Film RAW (AgX)$idealTag"
                    }
                    writeFullExif(
                        uri = uri,
                        srcExif = null,
                        meta = finalExifMeta,
                        lookName = lookLabel,
                        width = finalW,
                        height = finalH
                    )
                    val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                    context.contentResolver.update(uri, done, null, null)
                    onPhotoSaved(uri)
                } else {
                    developed.recycle()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Film RAW development failed", t)
                onError("Film RAW develop failed: ${t.message}")
            } finally {
                isDevelopingRaw = false
                developingLabel = null
                emitRuntimeInfo()
            }
        }
    }

    fun captureVideoSnapshot() {
        if (!isRecording) return
        val isDual = currentDualViewLayout != DualViewLayout.OFF
        val snapGeo = ViewfinderGeometry.uprightSnapshotGeometry(
            isOpenGate = currentVideoQuality.isOpenGate,
            isDualView = isDual,
            deviceRotationDeg = deviceRotationDegrees
        )

        val zoomSnapshot = currentZoom
        val baseMm = if (useFrontCamera) frontBaseFocalMm else rearBaseFocalMm
        val equivMm = (baseMm * zoomSnapshot).roundToInt().coerceAtLeast(12)
        val meta = CaptureExifSnapshot(
            aperture = lastAperture ?: fallbackApertureForLens(activePhysicalId),
            exposureTimeNs = lastExposureTimeNs,
            iso = lastIso,
            focalLengthMm = lastFocalLengthMm ?: fallbackFocalForLens(activePhysicalId),
            equiv35mm = equivMm,
            zoomRatio = zoomSnapshot,
            evStops = evIndex / 6f,
            activePhysicalId = activePhysicalId
        )
        val lookTitle = currentCustomLut?.name ?: currentLook.displayName

        renderer.captureSnapshot(snapGeo.width, snapGeo.height, snapGeo.rotationDeg) { bitmap ->
            if (bitmap == null) {
                onError("Snapshot failed")
                return@captureSnapshot
            }
            ioScope.launch {
                try {
                    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "POTRET_${timestamp}_SNAP.jpg")
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Potret")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                        }
                        val finalW = bitmap.width
                        val finalH = bitmap.height
                        bitmap.recycle()

                        writeFullExif(
                            uri = uri,
                            srcExif = null,
                            meta = meta,
                            lookName = "Video Snapshot • $lookTitle",
                            width = finalW,
                            height = finalH
                        )
                        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                        context.contentResolver.update(uri, done, null, null)
                        onPhotoSaved(uri)
                    } else {
                        bitmap.recycle()
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "captureVideoSnapshot save failed", t)
                    runCatching { bitmap.recycle() }
                    onError("Failed to save snapshot")
                }
            }
        }
    }

    fun startVideoRecording(includeAudio: Boolean) {
        if (isRecording) return
        cameraHandler.post {
            try {
                val isDual = currentDualViewLayout != DualViewLayout.OFF
                var useHlg = isSessionUsingHlg10 && renderer.supportsTrue10BitEgl() && !isDual && !currentVideoQuality.isSlowMo
                val slowFactor = if (currentVideoQuality.isSlowMo) activeSlowMoFactor else 1f
                val playbackFps = when {
                    currentVideoQuality.isSlowMo -> 24
                    isDual -> 30
                    else -> currentVideoQuality.fps
                }
                val overrideShort = if (isDual) 1080 else null
                val overrideLong = if (isDual) 1920 else null
                val fileTag = when {
                    isDual -> "DUAL"
                    isSessionUsingXiaomiLog -> "LOG10"
                    else -> null
                }

                var spec = videoRecorder.start(
                    quality = currentVideoQuality,
                    includeAudio = includeAudio,
                    micMode = currentAudioMicMode,
                    useHlg10 = useHlg,
                    deviceRotationDegrees = deviceRotationDegrees,
                    overrideShortEdge = overrideShort,
                    overrideLongEdge = overrideLong,
                    playbackFps = playbackFps,
                    fileTag = fileTag,
                    onAudioLevels = onAudioLevels
                )
                activeRecordingWidth = spec.width
                activeRecordingHeight = spec.height
                activeRecordingRotationDeg = spec.rotationDeg
                isRecording = true
                isRecordingPaused = false
                emitRuntimeInfo()
                var attached = renderer.startRecordingSurface(
                    encoderSurface = spec.surface,
                    width = spec.width,
                    height = spec.height,
                    rotationDeg = spec.rotationDeg,
                    prefer10Bit = useHlg,
                    slowMotionFactor = slowFactor,
                    onFrameEncoded = {}
                )
                if (!attached && useHlg) {
                    videoRecorder.stop()
                    useHlg = false
                    spec = videoRecorder.start(
                        quality = currentVideoQuality,
                        includeAudio = includeAudio,
                        micMode = currentAudioMicMode,
                        useHlg10 = false,
                        deviceRotationDegrees = deviceRotationDegrees,
                        overrideShortEdge = overrideShort,
                        overrideLongEdge = overrideLong,
                        playbackFps = playbackFps,
                        fileTag = fileTag,
                        onAudioLevels = onAudioLevels
                    )
                    activeRecordingWidth = spec.width
                    activeRecordingHeight = spec.height
                    activeRecordingRotationDeg = spec.rotationDeg
                    attached = renderer.startRecordingSurface(
                        encoderSurface = spec.surface,
                        width = spec.width,
                        height = spec.height,
                        rotationDeg = spec.rotationDeg,
                        prefer10Bit = false,
                        slowMotionFactor = slowFactor,
                        onFrameEncoded = {}
                    )
                }
                if (!attached) {
                    videoRecorder.stop()
                    isRecording = false
                    isRecordingPaused = false
                    emitRuntimeInfo()
                    onError("Could not bind GPU surface for video recording")
                    return@post
                }
                updateRepeatingRequest()
            } catch (e: Exception) {
                Log.e(TAG, "startVideoRecording failed", e)
                isRecording = false
                isRecordingPaused = false
                emitRuntimeInfo()
                onError("Video recording failed: ${e.message}")
            }
        }
    }

    fun togglePauseVideoRecording() {
        if (!isRecording) return
        val nextPaused = !isRecordingPaused
        isRecordingPaused = nextPaused
        renderer.setRecordingPaused(nextPaused)
        videoRecorder.setPaused(nextPaused)
        emitRuntimeInfo()
    }

    fun stopVideoRecording() {
        if (!isRecording) return
        cameraHandler.post {
            isRecordingPaused = false
            renderer.stopRecordingSurface()
            val uri = videoRecorder.stop()
            isRecording = false
            emitRuntimeInfo()
            updateRepeatingRequest()
            if (uri != null) {
                onVideoSaved(uri)
            } else {
                onError("Video encoder received no frames; try 8-bit mode")
            }
        }
    }

    private fun openCameraIfReady() {
        if (!isActive || previewSurfaceTexture == null) return
        cameraHandler.post {
            if (!isActive) return@post
            if (cameraDevice == null && !isOpeningCamera) {
                openCameraInternal()
            } else if (cameraDevice != null && captureSession == null) {
                createSessionInternal()
            }
        }
    }

    private fun reopenCamera() {
        cameraHandler.post {
            pendingReopenSessionRunnable?.let { cameraHandler.removeCallbacks(it) }
            pendingReopenSessionRunnable = null
            pendingReopenCameraRunnable?.let { cameraHandler.removeCallbacks(it) }
            closeCameraInternal()
            val task = Runnable {
                pendingReopenCameraRunnable = null
                if (isActive && previewSurfaceTexture != null && cameraDevice == null && !isOpeningCamera) {
                    openCameraInternal()
                }
            }
            pendingReopenCameraRunnable = task
            cameraHandler.postDelayed(task, 80L)
        }
    }

    private fun reopenSession(immediate: Boolean = false) {
        cameraHandler.post {
            pendingReopenSessionRunnable?.let { cameraHandler.removeCallbacks(it) }
            pendingReopenSessionRunnable = null
            if (immediate) {
                if (isActive && cameraDevice != null && previewSurfaceTexture != null) {
                    createSessionInternal()
                }
                return@post
            }
            val task = Runnable {
                pendingReopenSessionRunnable = null
                if (isActive && cameraDevice != null && previewSurfaceTexture != null) {
                    createSessionInternal()
                }
            }
            pendingReopenSessionRunnable = task
            cameraHandler.postDelayed(task, 35L)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal() {
        if (isOpeningCamera || cameraDevice != null) return
        isOpeningCamera = true

        val camId = if (useFrontCamera && hardwareReport.frontCameraId != null) {
            hardwareReport.frontCameraId
        } else {
            hardwareReport.logicalBackCameraId
        }

        try {
            val chars = cameraManager.getCameraCharacteristics(camId)
            currentCharacteristics = chars
            vendorTagBinder = VendorTagBinder(chars)

            val zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            minZoom = zoomRange?.lower ?: 1.0f
            maxZoom = (zoomRange?.upper ?: 10.0f).coerceAtMost(10.0f)
            currentZoom = currentZoom.coerceIn(minZoom, maxZoom)

            val aeRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            evMin = aeRange?.lower ?: -12
            evMax = aeRange?.upper ?: 12
            evIndex = evIndex.coerceIn(evMin, evMax)

            emitRuntimeInfo()

            cameraManager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    isOpeningCamera = false
                    if (!isActive) {
                        camera.close()
                        return
                    }
                    cameraDevice = camera
                    createSessionInternal()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    isOpeningCamera = false
                    runCatching { camera.close() }
                    if (cameraDevice === camera) {
                        cameraDevice = null
                        captureSession = null
                        flushDeferredResources()
                    }
                    if (isActive && consecutiveCameraErrors < 3) {
                        consecutiveCameraErrors++
                        scheduleCameraRecovery(260L)
                    }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    isOpeningCamera = false
                    runCatching { camera.close() }
                    if (cameraDevice === camera) {
                        cameraDevice = null
                        captureSession = null
                        flushDeferredResources()
                    }
                    Log.w(TAG, "Camera2 device error $error (attempt ${consecutiveCameraErrors + 1})")
                    if (isActive && consecutiveCameraErrors < 3) {
                        consecutiveCameraErrors++
                        scheduleCameraRecovery(260L)
                    } else if (isActive) {
                        onError("Camera2 error code: $error")
                    }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            isOpeningCamera = false
            Log.e(TAG, "openCameraInternal failed", e)
            if (isActive) {
                onError("Could not open camera: ${e.message}")
            }
        }
    }

    private fun scheduleCameraRecovery(delayMs: Long) {
        pendingReopenCameraRunnable?.let { cameraHandler.removeCallbacks(it) }
        val task = Runnable {
            pendingReopenCameraRunnable = null
            if (isActive && previewSurfaceTexture != null && cameraDevice == null && !isOpeningCamera) {
                openCameraInternal()
            }
        }
        pendingReopenCameraRunnable = task
        cameraHandler.postDelayed(task, delayMs)
    }

    private fun createSessionInternal() {
        val device = cameraDevice ?: return
        val chars = currentCharacteristics ?: return
        val st = previewSurfaceTexture ?: return

        prepareSessionSwitchInternal()
        val myGen = ++sessionGeneration

        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return
        val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val isDualVideo = currentMode == CaptureMode.VIDEO && currentDualViewLayout != DualViewLayout.OFF && hardwareReport.supportsConcurrentDualView && !useFrontCamera
        val wantSlowMo = currentMode == CaptureMode.VIDEO && currentVideoQuality.isSlowMo && !isDualVideo

        activeSlowMoFactor = if (wantSlowMo) 2.5f else 1f

        val previewSizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList() ?: emptyList()
        val chosenPreview = when {
            isDualVideo -> {
                previewSizes.firstOrNull { it.width == 1920 && it.height == 1080 }
                    ?: previewSizes.filter { abs(it.width.toFloat() / it.height - 16f / 9f) < 0.05f && it.width <= 1920 }
                        .maxByOrNull { it.width * it.height }
                    ?: Size(1280, 720)
            }
            currentMode == CaptureMode.VIDEO && currentVideoQuality.isOpenGate -> {
                previewSizes.filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.06f && it.width <= 3264 }
                    .maxByOrNull { it.width * it.height }
                    ?: previewSizes.filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.06f }
                        .maxByOrNull { it.width * it.height }
                    ?: Size(1920, 1440)
            }
            currentMode == CaptureMode.VIDEO -> {
                val desiredW = currentVideoQuality.longEdge
                val desiredH = currentVideoQuality.shortEdge
                previewSizes.firstOrNull { it.width == desiredW && it.height == desiredH }
                    ?: previewSizes.filter { abs(it.width.toFloat() / it.height - 16f / 9f) < 0.05f && it.width <= desiredW }
                        .maxByOrNull { it.width * it.height }
                    ?: Size(1920, 1080)
            }
            else -> {
                previewSizes.filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.05f && it.width <= 2560 }
                    .maxByOrNull { it.width * it.height }
                    ?: Size(1920, 1440)
            }
        }

        renderer.updateCameraGeometry(
            bufferWidth = chosenPreview.width,
            bufferHeight = chosenPreview.height,
            sensorOrientation = sensorOrient,
            isFront = useFrontCamera
        )
        st.setDefaultBufferSize(chosenPreview.width, chosenPreview.height)
        if (previewInputSurface == null || previewInputSurface?.isValid != true || previewInputSurfaceOwner !== st) {
            previewInputSurface?.let { deferredReleaseSurfaces.add(it) }
            previewInputSurface = Surface(st)
            previewInputSurfaceOwner = st
        }

        val supportsHlg = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
            ?.supportedProfiles
            ?.contains(DynamicRangeProfiles.HLG10) == true
        val vendorCaps = hardwareReport.vendorCapabilities
        val wantXiaomiLog = currentMode == CaptureMode.VIDEO &&
            enableXiaomiLogVideo &&
            vendorCaps.supportsXiaomiLog &&
            supportsHlg &&
            !isDualVideo &&
            !wantSlowMo &&
            !useFrontCamera
        val wantHlg10 = currentMode == CaptureMode.VIDEO &&
            (enable10BitHlgVideo || wantXiaomiLog) &&
            supportsHlg &&
            !isDualVideo &&
            !wantSlowMo
        isSessionUsingXiaomiLog = wantXiaomiLog
        isSessionUsingHlg10 = wantHlg10
        renderer.setLogMonitoringState(isXiaomiLog = wantXiaomiLog, enableMonitorLut = enableLogMonitorLut)

        val targetFilmRawPhys = if (isPhotoLikeMode() && enableFilmRawPhoto && !useFrontCamera) {
            desiredPhysicalIdForZoom(currentZoom)
        } else null
        val rearPhysIds = if (!useFrontCamera) {
            listOfNotNull(uwPhysicalId, mainPhysicalId, telePhysicalId).distinct()
        } else emptyList()
        val multiResRawInfos = if (
            isPhotoLikeMode() &&
            enableFilmRawPhoto &&
            !useFrontCamera &&
            preferredFilmRawRouting == FilmRawRoutingMode.MULTI_RES
        ) {
            selectMultiResRawStreams(chars)
        } else emptyList()
        val rawCharsForQuery = if (targetFilmRawPhys != null) {
            runCatching { cameraManager.getCameraCharacteristics(targetFilmRawPhys) }.getOrNull() ?: chars
        } else {
            chars
        }
        val rawMap = rawCharsForQuery.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: map
        val rawSizes = rawMap.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList() ?: emptyList()
        val wantFilmRaw = isPhotoLikeMode() && enableFilmRawPhoto && (rawSizes.isNotEmpty() || multiResRawInfos.isNotEmpty())
        val chosenRawRouting = when {
            !wantFilmRaw -> FilmRawRoutingMode.SINGLE_PHYSICAL
            useFrontCamera -> FilmRawRoutingMode.SINGLE_PHYSICAL
            preferredFilmRawRouting == FilmRawRoutingMode.MULTI_RES && multiResRawInfos.size >= 2 -> FilmRawRoutingMode.MULTI_RES
            preferredFilmRawRouting != FilmRawRoutingMode.SINGLE_PHYSICAL && rearPhysIds.size >= 2 -> FilmRawRoutingMode.MULTI_PHYSICAL
            else -> FilmRawRoutingMode.SINGLE_PHYSICAL
        }
        val wantHorizonLock = currentMode == CaptureMode.VIDEO &&
            currentVideoStabilization == VideoStabilizationMode.HORIZON_LOCK &&
            vendorCaps.supportsHorizonLock &&
            !isDualVideo &&
            !useFrontCamera
        val wantHwHdr = enableHardwareHdr &&
            !useFrontCamera &&
            currentMode == CaptureMode.VIDEO &&
            wantHlg10 &&
            !wantXiaomiLog &&
            !isDualVideo &&
            !wantSlowMo &&
            vendorCaps.supportsHardwareVideoHdr
        val wantIdealRaw = wantFilmRaw && enableIdealRaw && vendorCaps.supportsIdealRaw && !useFrontCamera

        isSessionUsingFilmRaw = wantFilmRaw
        activeFilmRawRouting = chosenRawRouting
        isSessionUsingHorizonLock = wantHorizonLock
        isSessionUsingHardwareHdr = wantHwHdr
        isSessionUsingIdealRaw = wantIdealRaw
        boundFilmRawPhysicalId = if (wantFilmRaw && chosenRawRouting == FilmRawRoutingMode.SINGLE_PHYSICAL) targetFilmRawPhys else null
        if (boundFilmRawPhysicalId != null) {
            activePhysicalId = boundFilmRawPhysicalId
            renderer.setActiveLensRole(lensRoleForPhysicalId(boundFilmRawPhysicalId))
        }
        emitRuntimeInfo()

        val previewConfig = OutputConfiguration(previewInputSurface!!).apply {
            if (wantHlg10) {
                dynamicRangeProfile = DynamicRangeProfiles.HLG10
            }
            if (wantFilmRaw && chosenRawRouting == FilmRawRoutingMode.SINGLE_PHYSICAL && targetFilmRawPhys != null) {
                setPhysicalCameraId(targetFilmRawPhys)
            }
        }

        val outputs = mutableListOf(previewConfig)

        if (wantFilmRaw) {
            var configuredMulti = false
            if (chosenRawRouting == FilmRawRoutingMode.MULTI_RES) {
                runCatching {
                    val mReader = MultiResolutionImageReader(multiResRawInfos, ImageFormat.RAW_SENSOR, 6)
                    mReader.setOnImageAvailableListener({ r ->
                        val streamPhysId = runCatching { mReader.getStreamInfoForImageReader(r).physicalCameraId }.getOrNull()
                        handleRawImageAvailable(r, sensorOrient, streamPhysId)
                    }, { runnable -> cameraHandler.post(runnable) })
                    val multiOutputs = OutputConfiguration.createInstancesForMultiResolutionOutput(mReader)
                    if (multiOutputs.isNotEmpty()) {
                        multiResRawReader = mReader
                        outputs.addAll(multiOutputs)
                        configuredMulti = true
                        Log.i(TAG, "Configuring Film RAW via MultiResolutionImageReader (${multiResRawInfos.size} lenses)")
                    } else {
                        runCatching { mReader.close() }
                    }
                }.onFailure { err ->
                    Log.w(TAG, "MultiResolutionImageReader init failed, falling back", err)
                }
            }

            if (!configuredMulti && chosenRawRouting != FilmRawRoutingMode.SINGLE_PHYSICAL && rearPhysIds.size >= 2) {
                val builtOutputs = mutableListOf<OutputConfiguration>()
                for (pid in rearPhysIds) {
                    val pChars = runCatching { cameraManager.getCameraCharacteristics(pid) }.getOrNull() ?: continue
                    val pMap = pChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
                    val pSizes = pMap.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList() ?: continue
                    val best = pSizes.filter { it.width <= 4200 }.maxByOrNull { it.width * it.height }
                        ?: pSizes.minByOrNull { it.width * it.height }
                        ?: continue
                    val pReader = ImageReader.newInstance(best.width, best.height, ImageFormat.RAW_SENSOR, 5)
                    pReader.setOnImageAvailableListener({ r ->
                        handleRawImageAvailable(r, sensorOrient, pid)
                    }, cameraHandler)
                    physicalRawReaders[pid] = pReader
                    builtOutputs.add(
                        OutputConfiguration(pReader.surface).apply {
                            setPhysicalCameraId(pid)
                        }
                    )
                }
                if (builtOutputs.size >= 2) {
                    activeFilmRawRouting = FilmRawRoutingMode.MULTI_PHYSICAL
                    outputs.addAll(builtOutputs)
                    configuredMulti = true
                    Log.i(TAG, "Configuring Film RAW via Multi-Physical RAW (${builtOutputs.size} lenses)")
                } else {
                    physicalRawReaders.values.forEach { runCatching { it.close() } }
                    physicalRawReaders.clear()
                }
            }

            if (!configuredMulti) {
                activeFilmRawRouting = FilmRawRoutingMode.SINGLE_PHYSICAL
                boundFilmRawPhysicalId = targetFilmRawPhys
                if (targetFilmRawPhys != null) {
                    activePhysicalId = targetFilmRawPhys
                    renderer.setActiveLensRole(lensRoleForPhysicalId(targetFilmRawPhys))
                    previewConfig.setPhysicalCameraId(targetFilmRawPhys)
                }
                val chosenRaw = rawSizes
                    .filter { it.width <= 4200 }
                    .maxByOrNull { it.width * it.height }
                    ?: rawSizes.minByOrNull { it.width * it.height }
                    ?: rawSizes.first()
                val rReader = ImageReader.newInstance(chosenRaw.width, chosenRaw.height, ImageFormat.RAW_SENSOR, 6)
                rReader.setOnImageAvailableListener({ r ->
                    handleRawImageAvailable(r, sensorOrient, targetFilmRawPhys)
                }, cameraHandler)
                rawImageReader = rReader
                val rawConfig = OutputConfiguration(rReader.surface).apply {
                    if (targetFilmRawPhys != null) {
                        setPhysicalCameraId(targetFilmRawPhys)
                    }
                }
                outputs.add(rawConfig)
                Log.i(TAG, "Configuring Film RAW via Single-Physical RAW (phys=$targetFilmRawPhys)")
            }
        } else if (!wantHlg10 && !isDualVideo && !wantSlowMo) {
            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)?.toList() ?: emptyList()
            val chosenJpeg = jpegSizes
                .filter { abs(it.width.toFloat() / it.height - 4f / 3f) < 0.08f }
                .maxByOrNull { it.width * it.height }
                ?: jpegSizes.maxByOrNull { it.width * it.height }
                ?: Size(4096, 3072)

            val reader = ImageReader.newInstance(chosenJpeg.width, chosenJpeg.height, ImageFormat.JPEG, 2)
            reader.setOnImageAvailableListener({ r ->
                val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                image.close()

                val lookSnapshot = currentLook
                val styleSnapshot = currentStyle
                val lutSnapshot = currentCustomLut
                val lutStrengthSnapshot = currentLutStrength
                val frontSnapshot = useFrontCamera
                val exifSnapshot = pendingCaptureSnapshot
                val isPortraitShot = currentMode == CaptureMode.PORTRAIT
                val portraitF = portraitAperture.fStop
                val tapFocus = if (SystemClock.uptimeMillis() - lastTapFocusTimeMs < 12_000L) lastTapFocusPoint else null
                ioScope.launch {
                    processAndSavePhoto(
                        rawJpeg = bytes,
                        look = lookSnapshot,
                        style = styleSnapshot,
                        customLut = lutSnapshot,
                        lutStrength = lutStrengthSnapshot,
                        isFront = frontSnapshot,
                        captureMeta = exifSnapshot,
                        isPortrait = isPortraitShot,
                        portraitFStop = portraitF,
                        tapFocusPoint = tapFocus
                    )
                }
            }, cameraHandler)
            imageReader = reader
            outputs.add(OutputConfiguration(reader.surface))
        }

        val sessionConfig = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            { runnable -> cameraHandler.post(runnable) },
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice == null || myGen != sessionGeneration) {
                        runCatching { session.close() }
                        return
                    }
                    consecutiveCameraErrors = 0
                    captureSession = session
                    flushDeferredResources()
                    updateRepeatingRequest()
                    renderer.notifyLensSessionReady()
                    if (isDualVideo) {
                        openSecondaryFrontCameraInternal()
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (cameraDevice == null || myGen != sessionGeneration) {
                        return
                    }
                    when {
                        wantXiaomiLog -> {
                            Log.w(TAG, "Xiaomi Log session configure failed; falling back")
                            enableXiaomiLogVideo = false
                            isSessionUsingXiaomiLog = false
                            renderer.setLogMonitoringState(false, enableLogMonitorLut)
                            onError("10-bit Xiaomi Log not accepted for this mode")
                            createSessionInternal()
                        }
                        wantFilmRaw && activeFilmRawRouting == FilmRawRoutingMode.MULTI_RES -> {
                            Log.w(TAG, "Multi-Res Film RAW rejected by HAL; falling back to Multi-Physical RAW")
                            preferredFilmRawRouting = FilmRawRoutingMode.MULTI_PHYSICAL
                            createSessionInternal()
                        }
                        wantFilmRaw && activeFilmRawRouting == FilmRawRoutingMode.MULTI_PHYSICAL -> {
                            Log.w(TAG, "Multi-Physical Film RAW rejected by HAL; falling back to Single-Physical RAW")
                            preferredFilmRawRouting = FilmRawRoutingMode.SINGLE_PHYSICAL
                            createSessionInternal()
                        }
                        wantIdealRaw -> {
                            Log.w(TAG, "Ideal RAW session configure failed; falling back to standard RAW")
                            enableIdealRaw = false
                            isSessionUsingIdealRaw = false
                            onError("Spectra Ideal RAW not accepted on this lens; using standard RAW")
                            createSessionInternal()
                        }
                        wantHorizonLock -> {
                            Log.w(TAG, "Horizon Lock session configure failed; falling back to Smooth")
                            currentVideoStabilization = VideoStabilizationMode.SMOOTH
                            isSessionUsingHorizonLock = false
                            onError("Hardware Horizon Lock not accepted; using Smooth EIS")
                            createSessionInternal()
                        }
                        wantHwHdr -> {
                            Log.w(TAG, "Hardware HDR session configure failed; falling back")
                            enableHardwareHdr = false
                            isSessionUsingHardwareHdr = false
                            onError("Hardware HDR not accepted for this mode")
                            createSessionInternal()
                        }
                        wantHlg10 -> {
                            Log.w(TAG, "HLG10 session configure failed; falling back to SDR")
                            enable10BitHlgVideo = false
                            isSessionUsingHlg10 = false
                            onError("10-bit HLG10 not accepted for this mode; using SDR")
                            createSessionInternal()
                        }
                        wantFilmRaw -> {
                            Log.w(TAG, "RAW_SENSOR session configure failed; falling back to Standard JPEG")
                            enableFilmRawPhoto = false
                            isSessionUsingFilmRaw = false
                            onError("Film RAW not accepted on this lens; using Standard mode")
                            createSessionInternal()
                        }
                        else -> {
                            flushDeferredResources()
                            renderer.cancelLensTransition()
                            onError("Failed to configure camera session")
                        }
                    }
                }
            }
        )

        if (wantXiaomiLog || wantHorizonLock || wantHwHdr || wantIdealRaw) {
            runCatching {
                val template = if (currentMode == CaptureMode.VIDEO) {
                    CameraDevice.TEMPLATE_RECORD
                } else {
                    CameraDevice.TEMPLATE_PREVIEW
                }
                val sessionParams = device.createCaptureRequest(template).apply {
                    set(CaptureRequest.CONTROL_ZOOM_RATIO, effectiveCamera2ZoomRatio(currentZoom))
                    if (currentMode == CaptureMode.VIDEO) {
                        val fpsRange = when {
                            isDualVideo -> Range(30, 30)
                            currentVideoQuality.isSlowMo -> Range(60, 60)
                            else -> Range(currentVideoQuality.fps, currentVideoQuality.fps)
                        }
                        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                        applyVideoStabilization(this, chars, disableEis = isDualVideo)
                    }
                    applyVendorTagsToBuilder(this)
                }.build()
                sessionConfig.sessionParameters = sessionParams
            }
        }

        try {
            device.createCaptureSession(sessionConfig)
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession failed", e)
            if (isActive && cameraDevice === device && e !is IllegalStateException) {
                val msg = e.message ?: ""
                if (!msg.contains("CAMERA_DISCONNECTED", ignoreCase = true)) {
                    onError("Session error: $msg")
                }
            }
        }
    }

    private fun buildBaseRequest(device: CameraDevice): CaptureRequest.Builder? {
        val surface = previewInputSurface ?: return null
        val template = if (currentMode == CaptureMode.VIDEO) {
            CameraDevice.TEMPLATE_RECORD
        } else {
            CameraDevice.TEMPLATE_PREVIEW
        }
        val chars = currentCharacteristics
        val isDualVideo = currentMode == CaptureMode.VIDEO && currentDualViewLayout != DualViewLayout.OFF
        return device.createCaptureRequest(template).apply {
            addTarget(surface)
            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            set(
                CaptureRequest.CONTROL_AF_MODE,
                when {
                    isAeAfLocked -> CaptureRequest.CONTROL_AF_MODE_AUTO
                    currentMode == CaptureMode.VIDEO -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    else -> CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                }
            )
            if (isAeAfLocked) {
                lockedFocusRegions?.let { reg ->
                    set(CaptureRequest.CONTROL_AF_REGIONS, reg)
                    set(CaptureRequest.CONTROL_AE_REGIONS, reg)
                }
            }
            set(CaptureRequest.CONTROL_ZOOM_RATIO, effectiveCamera2ZoomRatio(currentZoom))
            set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evIndex)
            if (currentMode != CaptureMode.VIDEO) {
                runCatching {
                    set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE)
                }
            }

            if (currentMode == CaptureMode.VIDEO) {
                val fpsRange = when {
                    isDualVideo -> Range(30, 30)
                    currentVideoQuality.isSlowMo -> Range(60, 60)
                    else -> Range(currentVideoQuality.fps, currentVideoQuality.fps)
                }
                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                applyVideoStabilization(this, chars, disableEis = isDualVideo)
            } else {
                bestPhotoPreviewFpsRange(chars)?.let { fpsRange ->
                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
                }
                set(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
            }

            applyFlashToBuilder(this, isStill = false)
            applyVendorTagsToBuilder(this)

            if (currentMode == CaptureMode.VIDEO && isCinemaShutterLocked && enableCinemaShutter && !currentVideoQuality.isSlowMo && !isDualVideo) {
                val fps = currentVideoQuality.fps.coerceIn(24, 60)
                val expRange = chars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                val isoRange = chars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                val targetExpNs = (1_000_000_000L / (fps * 2L)).let { raw ->
                    if (expRange != null) raw.coerceIn(expRange.lower, expRange.upper) else raw
                }
                val safeIso = if (isoRange != null) {
                    cinemaManualIso.coerceIn(isoRange.lower, isoRange.upper)
                } else {
                    cinemaManualIso.coerceIn(50, 6400)
                }
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, targetExpNs)
                set(CaptureRequest.SENSOR_SENSITIVITY, safeIso)
                set(CaptureRequest.SENSOR_FRAME_DURATION, 1_000_000_000L / fps)
                set(CaptureRequest.CONTROL_AWB_LOCK, isAeAfLocked)
            } else {
                set(CaptureRequest.CONTROL_AE_LOCK, isAeAfLocked)
                set(CaptureRequest.CONTROL_AWB_LOCK, isAeAfLocked)
            }
        }
    }

    private fun applyVideoStabilization(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics?,
        disableEis: Boolean
    ) {
        val eisModes = chars?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        val hasPreviewEis = eisModes?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) == true
        val hasVideoEis = eisModes?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true

        when {
            disableEis -> {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            }
            (currentVideoStabilization == VideoStabilizationMode.SMOOTH || currentVideoStabilization == VideoStabilizationMode.HORIZON_LOCK) && hasPreviewEis -> {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            }
            (currentVideoStabilization == VideoStabilizationMode.SMOOTH || currentVideoStabilization == VideoStabilizationMode.HORIZON_LOCK) && hasVideoEis -> {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            }
            currentVideoStabilization == VideoStabilizationMode.OFF -> {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            }
            else -> {
                builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                builder.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
            }
        }
    }

    private fun updateCinemaLumaMeteringFlag() {
        val eligible = currentMode == CaptureMode.VIDEO &&
            enableCinemaShutter &&
            !currentVideoQuality.isSlowMo &&
            currentDualViewLayout == DualViewLayout.OFF
        renderer.enableLumaMetering = eligible
    }

    private fun handleCinemaShutterLuma(avgLuma: Float) {
        if (currentMode != CaptureMode.VIDEO || !enableCinemaShutter || currentVideoQuality.isSlowMo || currentDualViewLayout != DualViewLayout.OFF) {
            if (isCinemaShutterLocked) {
                isCinemaShutterLocked = false
                emitRuntimeInfo()
                updateRepeatingRequest()
            }
            return
        }
        if (isAeAfLocked) return

        val chars = currentCharacteristics ?: return
        val isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return
        val minIso = isoRange.lower.coerceAtLeast(25)
        val maxIso = isoRange.upper.coerceAtMost(6400)
        val fps = currentVideoQuality.fps.coerceIn(24, 60)
        val targetExpNs = 1_000_000_000L / (fps * 2L)
        val targetLuma = (0.43f + (evIndex / 6f) * 0.085f).coerceIn(0.18f, 0.72f)

        if (!isCinemaShutterLocked) {
            val curExp = lastExposureTimeNs ?: return
            val curIso = lastIso ?: return
            val neededIso = ((curExp.toDouble() * curIso.toDouble()) / targetExpNs.toDouble()).roundToInt()
            if (neededIso >= (minIso * 1.15f).roundToInt()) {
                cinemaManualIso = neededIso.coerceIn(minIso, maxIso)
                cinemaOverBrightStrikes = 0
                isCinemaShutterLocked = true
                emitRuntimeInfo()
                updateRepeatingRequest()
            }
            return
        }

        val ratio = (targetLuma / avgLuma.coerceAtLeast(0.03f)).coerceIn(0.65f, 1.55f)
        val nextIso = (cinemaManualIso * (1f + (ratio - 1f) * 0.42f)).roundToInt()

        if (nextIso <= minIso && avgLuma > targetLuma + 0.22f) {
            cinemaOverBrightStrikes++
            if (cinemaOverBrightStrikes >= 3) {
                isCinemaShutterLocked = false
                cinemaOverBrightStrikes = 0
                emitRuntimeInfo()
                updateRepeatingRequest()
            }
            return
        }
        cinemaOverBrightStrikes = 0

        val clamped = nextIso.coerceIn(minIso, maxIso)
        if (abs(clamped - cinemaManualIso) >= maxOf(4, cinemaManualIso / 25)) {
            cinemaManualIso = clamped
            updateRepeatingRequest()
        }
    }

    private fun applyFlashToBuilder(builder: CaptureRequest.Builder, isStill: Boolean) {
        if (useFrontCamera) {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            return
        }
        if (currentMode == CaptureMode.VIDEO) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (currentFlash == FlashMode.ON && isRecording) {
                    CaptureRequest.FLASH_MODE_TORCH
                } else {
                    CaptureRequest.FLASH_MODE_OFF
                }
            )
            return
        }
        when (currentFlash) {
            FlashMode.AUTO -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH)
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            FlashMode.ON -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                builder.set(
                    CaptureRequest.FLASH_MODE,
                    if (isStill) CaptureRequest.FLASH_MODE_SINGLE else CaptureRequest.FLASH_MODE_OFF
                )
            }
            FlashMode.OFF -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
        }
    }

    private fun updateRepeatingRequest() {
        val session = captureSession ?: return
        val device = cameraDevice ?: return
        val builder = buildBaseRequest(device) ?: return
        try {
            session.setRepeatingRequest(builder.build(), repeatingCallback, cameraHandler)
        } catch (e: Exception) {
            Log.w(TAG, "updateRepeatingRequest failed", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSecondaryFrontCameraInternal() {
        val frontId = hardwareReport.frontCameraId ?: return
        if (!isActive || currentMode != CaptureMode.VIDEO || currentDualViewLayout == DualViewLayout.OFF) return
        if (secondaryCameraDevice != null || isOpeningSecondaryCamera) return

        val secSt = secondarySurfaceTexture
        if (secSt == null) {
            renderer.requestSecondarySurfaceTexture { st ->
                cameraHandler.post {
                    secondarySurfaceTexture = st
                    openSecondaryFrontCameraInternal()
                }
            }
            return
        }

        isOpeningSecondaryCamera = true
        try {
            val frontChars = cameraManager.getCameraCharacteristics(frontId)
            val frontMap = frontChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val frontOrient = frontChars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
            val frontSizes = frontMap?.getOutputSizes(SurfaceTexture::class.java)?.toList() ?: emptyList()
            val chosenFront = frontSizes.firstOrNull { it.width == 1280 && it.height == 720 }
                ?: frontSizes.filter { it.width <= 1440 && it.height <= 1080 }
                    .maxByOrNull { it.width * it.height }
                ?: Size(1280, 720)

            renderer.updateSecondaryCameraGeometry(
                bufferWidth = chosenFront.width,
                bufferHeight = chosenFront.height,
                sensorOrientation = frontOrient,
                isFront = true
            )
            secSt.setDefaultBufferSize(chosenFront.width, chosenFront.height)

            cameraManager.openCamera(frontId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    isOpeningSecondaryCamera = false
                    if (!isActive || currentMode != CaptureMode.VIDEO || currentDualViewLayout == DualViewLayout.OFF) {
                        camera.close()
                        return
                    }
                    secondaryCameraDevice = camera
                    createSecondarySessionInternal(camera, secSt)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    isOpeningSecondaryCamera = false
                    camera.close()
                    if (secondaryCameraDevice === camera) secondaryCameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    isOpeningSecondaryCamera = false
                    camera.close()
                    if (secondaryCameraDevice === camera) secondaryCameraDevice = null
                    Log.w(TAG, "Secondary front camera error: $error")
                    if (isActive && currentDualViewLayout != DualViewLayout.OFF) {
                        currentDualViewLayout = DualViewLayout.OFF
                        renderer.setDualViewState(DualViewLayout.OFF, false)
                        emitRuntimeInfo()
                        onError("Dual-View could not open front camera (code $error)")
                    }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            isOpeningSecondaryCamera = false
            Log.e(TAG, "openSecondaryFrontCameraInternal failed", e)
            currentDualViewLayout = DualViewLayout.OFF
            renderer.setDualViewState(DualViewLayout.OFF, false)
            emitRuntimeInfo()
            onError("Dual-View failed: ${e.message}")
        }
    }

    private fun createSecondarySessionInternal(device: CameraDevice, secSt: SurfaceTexture) {
        val myGen = ++secondarySessionGen
        runCatching { secondaryCaptureSession?.close() }
        secondaryCaptureSession = null
        runCatching { secondaryPreviewSurface?.release() }
        val surf = Surface(secSt)
        secondaryPreviewSurface = surf

        val cfg = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(surf)),
            { runnable -> cameraHandler.post(runnable) },
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (secondaryCameraDevice == null || myGen != secondarySessionGen) {
                        runCatching { session.close() }
                        return
                    }
                    secondaryCaptureSession = session
                    try {
                        val req = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(surf)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                        }.build()
                        session.setRepeatingRequest(req, null, cameraHandler)
                        emitRuntimeInfo()
                    } catch (e: Exception) {
                        Log.w(TAG, "Secondary repeating request failed", e)
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (myGen != secondarySessionGen) return
                    Log.w(TAG, "Secondary front camera session configure failed")
                    closeSecondaryCameraInternal()
                    currentDualViewLayout = DualViewLayout.OFF
                    renderer.setDualViewState(DualViewLayout.OFF, false)
                    emitRuntimeInfo()
                    onError("Dual-View stream not accepted by HAL")
                }
            }
        )
        runCatching { device.createCaptureSession(cfg) }.onFailure {
            Log.e(TAG, "Secondary createCaptureSession failed", it)
            closeSecondaryCameraInternal()
        }
    }

    private fun closeSecondaryCameraInternal() {
        secondarySessionGen++
        isOpeningSecondaryCamera = false
        renderer.clearSecondaryFrame()
        runCatching { secondaryCaptureSession?.close() }
        secondaryCaptureSession = null
        runCatching { secondaryCameraDevice?.close() }
        secondaryCameraDevice = null
        runCatching { secondaryPreviewSurface?.release() }
        secondaryPreviewSurface = null
    }

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            result.get(CaptureResult.LENS_APERTURE)?.let { lastAperture = it }
            result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastExposureTimeNs = it }
            result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
            result.get(CaptureResult.LENS_FOCAL_LENGTH)?.let { lastFocalLengthMm = it }

            val physId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
            if (physId != activePhysicalId) {
                activePhysicalId = physId
                renderer.setActiveLensRole(lensRoleForPhysicalId(physId))
                emitRuntimeInfo()
            }

            if (!isRecording && currentMode != CaptureMode.VIDEO) {
                val faces = result.get(CaptureResult.STATISTICS_FACES)
                val chars = currentCharacteristics
                if (faces != null && faces.isNotEmpty() && chars != null) {
                    val primary = faces.maxByOrNull { it.bounds.width() * it.bounds.height() }
                    val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                    if (primary != null && activeArray != null && activeArray.width() > 0 && activeArray.height() > 0) {
                        val b = primary.bounds
                        val sensorOrient = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                        val cx = b.exactCenterX() / activeArray.width().toFloat()
                        val cy = b.exactCenterY() / activeArray.height().toFloat()

                        var vx: Float
                        var vy: Float
                        when (sensorOrient) {
                            90 -> {
                                vx = 1f - cy
                                vy = cx
                            }
                            270 -> {
                                vx = cy
                                vy = 1f - cx
                            }
                            else -> {
                                vx = cx
                                vy = cy
                            }
                        }
                        if (useFrontCamera) vx = 1f - vx
                        val faceHeightFrac = (b.width().toFloat() / activeArray.width().toFloat()).coerceIn(0.05f, 0.5f)
                        vy = (vy - faceHeightFrac * 0.14f).coerceIn(0.06f, 0.94f)
                        onFaceEyeDetected(vx.coerceIn(0.06f, 0.94f), vy)
                    }
                }
            }
        }
    }

    private suspend fun processAndSavePhoto(
        rawJpeg: ByteArray,
        look: ColorLook,
        style: StyleAdjustment,
        customLut: CubeLut?,
        lutStrength: Float,
        isFront: Boolean,
        captureMeta: CaptureExifSnapshot?,
        isPortrait: Boolean = false,
        portraitFStop: Float = 2.0f,
        tapFocusPoint: Pair<Float, Float>? = null
    ) {
        if (isPortrait && depthEngine.isModelReady()) {
            isDevelopingRaw = true
            developingLabel = "Developing Portrait..."
            emitRuntimeInfo()
        }
        try {
            val srcExif = ExifInterface(ByteArrayInputStream(rawJpeg))
            val orientation = srcExif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )

            val decodeOpts = BitmapFactory.Options().apply {
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bitmap = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.size, decodeOpts) ?: return
            bitmap = applyExifTransform(bitmap, orientation, mirrorHorizontal = isFront)
            var graded = PhotoColorGrader.applyLook(bitmap, look, style, customLut, lutStrength)
            if (graded !== bitmap) {
                bitmap.recycle()
            }

            var appliedPortraitFStop: Float? = null
            if (isPortrait && depthEngine.isModelReady()) {
                val depthMap = depthEngine.estimateDepth(graded)
                val (fx, fy) = tapFocusPoint ?: depthMap.detectSubjectFocusPoint()
                val bokeh = depthEngine.renderDepthOfField(graded, depthMap, fx, fy, portraitFStop)
                if (bokeh !== graded) graded.recycle()
                graded = bokeh
                appliedPortraitFStop = portraitFStop
            }

            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val tag = if (appliedPortraitFStop != null) {
                "PORTRAIT"
            } else {
                customLut?.name?.replace(Regex("[^A-Za-z0-9]"), "")?.take(12) ?: look.id
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "POTRET_${timestamp}_${tag}.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Potret")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return

            context.contentResolver.openOutputStream(uri)?.use { out ->
                graded.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
            val finalW = graded.width
            val finalH = graded.height
            graded.recycle()

            val finalMeta = if (appliedPortraitFStop != null) {
                captureMeta?.copy(aperture = appliedPortraitFStop)
            } else {
                captureMeta
            }
            val lookTitle = if (appliedPortraitFStop != null) {
                "Portrait f/${"%.1f".format(appliedPortraitFStop)} • ${customLut?.name ?: look.displayName}"
            } else {
                customLut?.name ?: look.displayName
            }

            writeFullExif(
                uri = uri,
                srcExif = srcExif,
                meta = finalMeta,
                lookName = lookTitle,
                width = finalW,
                height = finalH
            )

            val done = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            context.contentResolver.update(uri, done, null, null)
            onPhotoSaved(uri)
        } catch (t: Throwable) {
            Log.e(TAG, "processAndSavePhoto failed", t)
            onError("Failed to save photo: ${t.message}")
        } finally {
            if (isDevelopingRaw && developingLabel == "Developing Portrait...") {
                isDevelopingRaw = false
                developingLabel = null
                emitRuntimeInfo()
            }
        }
    }

    private fun writeFullExif(
        uri: Uri,
        srcExif: ExifInterface?,
        meta: CaptureExifSnapshot?,
        lookName: String,
        width: Int,
        height: Int
    ) {
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val dst = ExifInterface(pfd.fileDescriptor)

                if (srcExif != null) {
                    for (tag in EXIF_TAGS_TO_COPY) {
                        val value = srcExif.getAttribute(tag)
                        if (!value.isNullOrBlank()) {
                            dst.setAttribute(tag, value)
                        }
                    }
                }

                if (dst.getAttribute(ExifInterface.TAG_MAKE).isNullOrBlank()) {
                    dst.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                }
                if (dst.getAttribute(ExifInterface.TAG_MODEL).isNullOrBlank()) {
                    dst.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                }
                dst.setAttribute(ExifInterface.TAG_SOFTWARE, "Potret • $lookName")
                dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                dst.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, width.toString())
                dst.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, height.toString())
                dst.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, width.toString())
                dst.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, height.toString())

                val nowExif = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
                if (dst.getAttribute(ExifInterface.TAG_DATETIME).isNullOrBlank()) {
                    dst.setAttribute(ExifInterface.TAG_DATETIME, nowExif)
                }
                if (dst.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).isNullOrBlank()) {
                    dst.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, nowExif)
                }
                if (dst.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED).isNullOrBlank()) {
                    dst.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, nowExif)
                }

                if (meta != null) {
                    if (dst.getAttribute(ExifInterface.TAG_F_NUMBER).isNullOrBlank() && meta.aperture != null) {
                        dst.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", meta.aperture))
                    }
                    if (dst.getAttribute(ExifInterface.TAG_EXPOSURE_TIME).isNullOrBlank() && meta.exposureTimeNs != null && meta.exposureTimeNs > 0L) {
                        val sec = meta.exposureTimeNs / 1_000_000_000.0
                        dst.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(Locale.US, "%.6f", sec))
                    }
                    if (dst.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY).isNullOrBlank() && meta.iso != null) {
                        dst.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, meta.iso.toString())
                    }
                    if (dst.getAttribute(ExifInterface.TAG_FOCAL_LENGTH).isNullOrBlank() && meta.focalLengthMm != null) {
                        val num = (meta.focalLengthMm * 100f).roundToInt()
                        dst.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "$num/100")
                    }
                    if (dst.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM).isNullOrBlank()) {
                        dst.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, meta.equiv35mm.toString())
                    }
                    if (dst.getAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO).isNullOrBlank()) {
                        dst.setAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, String.format(Locale.US, "%.2f", meta.zoomRatio))
                    }
                    if (dst.getAttribute(ExifInterface.TAG_EXPOSURE_BIAS_VALUE).isNullOrBlank()) {
                        val evNum = (meta.evStops * 100f).roundToInt()
                        dst.setAttribute(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, "$evNum/100")
                    }
                }

                dst.saveAttributes()
            }
        }.onFailure {
            Log.w(TAG, "Failed writing EXIF attributes", it)
        }
    }

    private fun lensRoleForPhysicalId(physId: String?): LensRole {
        if (useFrontCamera) return LensRole.FRONT
        return physId?.let { cameraSpecById[it]?.lensRole } ?: LensRole.MAIN
    }

    private fun fallbackApertureForLens(physId: String?): Float {
        val spec = physId?.let { cameraSpecById[it] }
            ?: cameraSpecById[if (useFrontCamera) hardwareReport.frontCameraId else mainPhysicalId]
            ?: cameraSpecById[hardwareReport.logicalBackCameraId]
        return spec?.apertures?.firstOrNull() ?: 1.62f
    }

    private fun fallbackFocalForLens(physId: String?): Float {
        val spec = physId?.let { cameraSpecById[it] }
            ?: cameraSpecById[if (useFrontCamera) hardwareReport.frontCameraId else mainPhysicalId]
            ?: cameraSpecById[hardwareReport.logicalBackCameraId]
        return spec?.focalLengthsMm?.firstOrNull() ?: 6.55f
    }

    private fun quantizeOrientation(rawDeg: Int, current: Int): Int {
        val threshold = 30
        fun dist(a: Int, b: Int): Int {
            val d = abs(a - b) % 360
            return if (d > 180) 360 - d else d
        }
        return when {
            dist(rawDeg, 0) <= threshold -> 0
            dist(rawDeg, 90) <= threshold -> 90
            dist(rawDeg, 180) <= threshold -> 180
            dist(rawDeg, 270) <= threshold -> 270
            else -> current
        }
    }

    private fun applyExifTransform(src: Bitmap, orientation: Int, mirrorHorizontal: Boolean): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f); m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f); m.postScale(-1f, 1f)
            }
        }
        if (mirrorHorizontal) {
            m.postScale(-1f, 1f)
        }
        if (m.isIdentity) return src
        val transformed = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (transformed !== src) src.recycle()
        return transformed
    }

    private fun applyVendorTagsToBuilder(builder: CaptureRequest.Builder) {
        if (isSessionUsingXiaomiLog) {
            vendorTagBinder.setByte(builder, XiaomiVendorTags.KEY_XIAOMI_LOG, 1)
        }
        if (isSessionUsingHorizonLock) {
            vendorTagBinder.setInt(builder, XiaomiVendorTags.KEY_HORIZON_LOCK, 1)
            vendorTagBinder.setInt(builder, XiaomiVendorTags.KEY_EIS_MODE, 1)
        }
        if (isSessionUsingHardwareHdr && currentMode == CaptureMode.VIDEO) {
            vendorTagBinder.setInt(builder, XiaomiVendorTags.KEY_VIDEO_HDR, 1)
        }
        if (isSessionUsingIdealRaw) {
            vendorTagBinder.setByte(builder, XiaomiVendorTags.KEY_IDEAL_RAW, 1)
        }
    }

    private fun selectMultiResRawStreams(chars: CameraCharacteristics): List<MultiResolutionStreamInfo> {
        val multiResMap = chars.get(CameraCharacteristics.SCALER_MULTI_RESOLUTION_STREAM_CONFIGURATION_MAP)
            ?: return emptyList()
        val allInfos = runCatching { multiResMap.getOutputInfo(ImageFormat.RAW_SENSOR) }.getOrNull()
            ?: return emptyList()
        if (allInfos.isEmpty()) return emptyList()
        val byPhys = allInfos.groupBy { it.physicalCameraId }
        val wantedPhys = listOfNotNull(uwPhysicalId, mainPhysicalId, telePhysicalId).distinct()
        val keysToUse = if (wantedPhys.size >= 2 && wantedPhys.all { byPhys.containsKey(it) }) {
            wantedPhys
        } else {
            byPhys.keys.sorted()
        }
        val chosen = mutableListOf<MultiResolutionStreamInfo>()
        for (pid in keysToUse) {
            val infos = byPhys[pid] ?: continue
            val best = infos.filter { it.width <= 4200 }.maxByOrNull { it.width * it.height }
                ?: infos.minByOrNull { it.width * it.height }
            if (best != null) chosen.add(best)
        }
        return if (chosen.size >= 2) chosen else emptyList()
    }

    private fun bestPhotoPreviewFpsRange(chars: CameraCharacteristics?): Range<Int>? {
        val ranges = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        return ranges
            .filter { it.upper == 60 && it.lower <= 15 }
            .minByOrNull { it.lower }
            ?: ranges.filter { it.upper == 30 && it.lower <= 15 }.minByOrNull { it.lower }
    }

    private fun handleRawImageAvailable(r: ImageReader, sensorOrient: Int, explicitPhysId: String?) {
        val image = r.acquireNextImage() ?: return
        try {
            val plane = image.planes[0]
            val byteBuf = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)
            val shortBuf = byteBuf.asShortBuffer()
            val shorts = ShortArray(shortBuf.remaining())
            shortBuf.get(shorts)

            val rowStrideShorts = plane.rowStride / 2
            val rotDeg = if (useFrontCamera) {
                (sensorOrient - deviceRotationDegrees + 360) % 360
            } else {
                (sensorOrient + deviceRotationDegrees) % 360
            }

            val pendingFrame = PendingRawFrame(
                rawShorts = shorts,
                width = image.width,
                height = image.height,
                rowStrideShorts = rowStrideShorts,
                timestampNs = image.timestamp,
                rotationDegrees = rotDeg,
                zoomRatio = currentZoom,
                activePhysicalId = explicitPhysId ?: boundFilmRawPhysicalId ?: activePhysicalId,
                isFront = useFrontCamera,
                look = currentLook,
                style = currentStyle,
                customLut = currentCustomLut,
                lutStrength = currentLutStrength,
                rawSettings = filmRawSettings,
                isIdealRaw = isSessionUsingIdealRaw
            )
            pendingRawFrames[pendingFrame.timestampNs] = pendingFrame
            pendingRawFrameInsertedAtMs[pendingFrame.timestampNs] = SystemClock.uptimeMillis()
            trimPendingRawQueues()
        } finally {
            image.close()
        }
        tryPairAndDispatchPendingRaw()
    }

    private fun prepareSessionSwitchInternal() {
        sessionGeneration++
        rawSweepRunnable?.let { cameraHandler.removeCallbacks(it) }
        rawSweepRunnable = null
        rawBurstTimeoutRunnable?.let { cameraHandler.removeCallbacks(it) }
        rawBurstTimeoutRunnable = null
        activeRawBurst = null
        pendingRawFrames.clear()
        pendingRawResults.clear()
        pendingRawFrameInsertedAtMs.clear()
        runCatching { captureSession?.stopRepeating() }
        captureSession = null
        imageReader?.let { deferredCloseReaders.add(it) }
        imageReader = null
        rawImageReader?.let { deferredCloseReaders.add(it) }
        rawImageReader = null
        multiResRawReader?.let { deferredCloseMultiResReaders.add(it) }
        multiResRawReader = null
        if (physicalRawReaders.isNotEmpty()) {
            deferredCloseReaders.addAll(physicalRawReaders.values)
            physicalRawReaders.clear()
        }
    }

    private fun flushDeferredResources() {
        if (deferredCloseReaders.isNotEmpty()) {
            deferredCloseReaders.forEach { r -> runCatching { r.close() } }
            deferredCloseReaders.clear()
        }
        if (deferredCloseMultiResReaders.isNotEmpty()) {
            deferredCloseMultiResReaders.forEach { r -> runCatching { r.close() } }
            deferredCloseMultiResReaders.clear()
        }
        if (deferredReleaseSurfaces.isNotEmpty()) {
            deferredReleaseSurfaces.forEach { s -> runCatching { s.release() } }
            deferredReleaseSurfaces.clear()
        }
    }

    private fun closeSessionInternal() {
        sessionGeneration++
        pendingReopenSessionRunnable?.let { cameraHandler.removeCallbacks(it) }
        pendingReopenSessionRunnable = null
        rawSweepRunnable?.let { cameraHandler.removeCallbacks(it) }
        rawSweepRunnable = null
        rawBurstTimeoutRunnable?.let { cameraHandler.removeCallbacks(it) }
        rawBurstTimeoutRunnable = null
        activeRawBurst = null
        pendingRawFrames.clear()
        pendingRawResults.clear()
        pendingRawFrameInsertedAtMs.clear()
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { rawImageReader?.close() }
        rawImageReader = null
        runCatching { multiResRawReader?.close() }
        multiResRawReader = null
        if (physicalRawReaders.isNotEmpty()) {
            physicalRawReaders.values.forEach { r -> runCatching { r.close() } }
            physicalRawReaders.clear()
        }
        runCatching { previewInputSurface?.release() }
        previewInputSurface = null
        previewInputSurfaceOwner = null
        flushDeferredResources()
    }

    private fun closeCameraInternal() {
        pendingReopenCameraRunnable?.let { cameraHandler.removeCallbacks(it) }
        pendingReopenCameraRunnable = null
        renderer.setZoomAnimating(false)
        renderer.cancelLensTransition()
        isOpeningCamera = false
        closeSecondaryCameraInternal()
        closeSessionInternal()
        runCatching { cameraDevice?.close() }
        cameraDevice = null
    }

    private fun emitRuntimeInfo() {
        val baseMm = if (useFrontCamera) frontBaseFocalMm else rearBaseFocalMm
        val equivMm = (baseMm * currentZoom).roundToInt().coerceAtLeast(12)
        onRuntimeUpdate(
            CameraRuntimeInfo(
                zoomRatio = currentZoom,
                minZoom = minZoom,
                maxZoom = maxZoom,
                activePhysicalId = activePhysicalId,
                equivFocalMm = equivMm,
                isFrontCamera = useFrontCamera,
                isRecording = isRecording,
                isRecordingPaused = isRecordingPaused,
                is10BitHlgActive = isSessionUsingHlg10,
                isXiaomiLogActive = isSessionUsingXiaomiLog,
                isHorizonLockActive = isSessionUsingHorizonLock,
                isHardwareHdrActive = isSessionUsingHardwareHdr,
                isIdealRawActive = isSessionUsingIdealRaw,
                isFilmRawActive = isSessionUsingFilmRaw,
                isDevelopingFilmRaw = isDevelopingRaw,
                developingLabel = developingLabel,
                isAeAfLocked = isAeAfLocked,
                isCinemaShutterLocked = isCinemaShutterLocked,
                isDualViewActive = currentMode == CaptureMode.VIDEO && currentDualViewLayout != DualViewLayout.OFF,
                isDualViewSwapped = dualViewSwapped,
                activeSlowMoFactor = activeSlowMoFactor,
                deviceRotationDegrees = deviceRotationDegrees,
                evIndex = evIndex,
                evRange = evMin..evMax
            )
        )
    }

    private enum class FilmRawRoutingMode {
        MULTI_RES,
        MULTI_PHYSICAL,
        SINGLE_PHYSICAL
    }

    companion object {
        private const val TAG = "CameraController"

        private val EXIF_TAGS_TO_COPY = listOf(
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_APERTURE_VALUE,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_SHUTTER_SPEED_VALUE,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
            ExifInterface.TAG_EXPOSURE_MODE,
            ExifInterface.TAG_EXPOSURE_PROGRAM,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_METERING_MODE,
            ExifInterface.TAG_LIGHT_SOURCE,
            ExifInterface.TAG_COLOR_SPACE,
            ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
            ExifInterface.TAG_LENS_MAKE,
            ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF
        )
    }
}
