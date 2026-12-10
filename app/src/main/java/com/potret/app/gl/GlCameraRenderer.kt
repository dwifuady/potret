package com.potret.app.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.potret.app.color.ColorLook
import com.potret.app.color.CubeLut
import com.potret.app.color.StyleAdjustment
import com.potret.app.hardware.LensRole
import com.potret.app.video.CinemaFrameMode
import com.potret.app.video.DualViewLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

private data class PendingSnapshotRequest(
    val width: Int,
    val height: Int,
    val rotationDeg: Float,
    val onCaptured: (Bitmap?) -> Unit
)

private class ShaderProgram(val id: Int) {
    val uMvpLoc = GLES30.glGetUniformLocation(id, "uMvpMatrix")
    val uTexMatLoc = GLES30.glGetUniformLocation(id, "uTexMatrix")
    val uContrastLoc = GLES30.glGetUniformLocation(id, "uContrast")
    val uSaturationLoc = GLES30.glGetUniformLocation(id, "uSaturation")
    val uWarmthLoc = GLES30.glGetUniformLocation(id, "uWarmth")
    val uTintLoc = GLES30.glGetUniformLocation(id, "uTint")
    val uShadowLiftLoc = GLES30.glGetUniformLocation(id, "uShadowLift")
    val uHighlightRollLoc = GLES30.glGetUniformLocation(id, "uHighlightRoll")
    val uShadowTintLoc = GLES30.glGetUniformLocation(id, "uShadowTint")
    val uHighTintLoc = GLES30.glGetUniformLocation(id, "uHighTint")
    val uVignetteLoc = GLES30.glGetUniformLocation(id, "uVignette")
    val uMonoLoc = GLES30.glGetUniformLocation(id, "uMono")
    val uIsLogLoc = GLES30.glGetUniformLocation(id, "uIsLog")
    val uUseLutLoc = GLES30.glGetUniformLocation(id, "uUseLut")
    val uLutStrengthLoc = GLES30.glGetUniformLocation(id, "uLutStrength")
    val uStyleToneLoc = GLES30.glGetUniformLocation(id, "uStyleTone")
    val uStyleWarmthLoc = GLES30.glGetUniformLocation(id, "uStyleWarmth")
    val uLutTexLoc = GLES30.glGetUniformLocation(id, "sLutTexture")
    val uCornerRadiusLoc = GLES30.glGetUniformLocation(id, "uCornerRadius")
    val uCinemaBarXLoc = GLES30.glGetUniformLocation(id, "uCinemaBarX")
    val uCinemaBarYLoc = GLES30.glGetUniformLocation(id, "uCinemaBarY")
    val uBypassGradingLoc = GLES30.glGetUniformLocation(id, "uBypassGrading")
}

private class TransitionShaderProgram(val id: Int) {
    val uTextureLoc = GLES30.glGetUniformLocation(id, "uTexture")
    val uScaleLoc = GLES30.glGetUniformLocation(id, "uScale")
    val uAlphaLoc = GLES30.glGetUniformLocation(id, "uAlpha")
    val uBlurLoc = GLES30.glGetUniformLocation(id, "uBlur")
}

private enum class LensTransitionPhase {
    IDLE,
    WAITING_NEW_LENS,
    CROSSFADING,
    HANDOFF_CROSSFADE
}

class GlCameraRenderer(
    private val onCameraSurfaceReady: (SurfaceTexture) -> Unit
) {
    private val glThread = HandlerThread("PotretGlRenderer").apply { start() }
    private val glHandler = Handler(glThread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglContext10Bit: EGLContext = EGL14.EGL_NO_CONTEXT
    private var activeEncoderContext: EGLContext = EGL14.EGL_NO_CONTEXT

    private var eglConfig: EGLConfig? = null
    private var eglConfig10Bit: EGLConfig? = null
    private var supportsBt2020HlgExt = false

    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var previewWidth = 1080
    private var previewHeight = 1920
    private var encoderWidth = 1080
    private var encoderHeight = 1920
    private var encoderRotationDeg = 0f

    private var cameraBufferWidth = 1920
    private var cameraBufferHeight = 1080
    private var sensorOrientation = 90
    private var isFrontCamera = false

    private var secondaryBufferWidth = 1280
    private var secondaryBufferHeight = 720
    private var secondarySensorOrientation = 270
    private var secondaryIsFront = true

    private var oesTextureId = 0
    private var secondaryOesTextureId = 0
    private var lutTextureId = 0
    private var saliencyFboId = 0
    private var saliencyTexId = 0
    private var saliencyBuffer: ByteBuffer? = null
    private var lastSaliencyReadMs = 0L
    @Volatile var onSaliencyFrame: ((ByteArray, Int, Int) -> Unit)? = null
    @Volatile var enableSaliencySampling: Boolean = false
    @Volatile var onLumaSample: ((Float) -> Unit)? = null
    @Volatile var enableLumaMetering: Boolean = false

    private var hasUploadedLut = false
    private var surfaceTexture: SurfaceTexture? = null
    private var secondarySurfaceTexture: SurfaceTexture? = null
    private var pendingSecondaryReadyCallback: ((SurfaceTexture) -> Unit)? = null
    @Volatile private var secondaryFrameAvailable = false
    private var hasSecondaryFrame = false

    private var previewProgram: ShaderProgram? = null
    private var transitionProgram: TransitionShaderProgram? = null
    private var encoder10BitProgram: ShaderProgram? = null
    private var activeEncoderProgram: ShaderProgram? = null

    private var transitionFboId = 0
    private var transitionTexId = 0
    private var transitionTexW = 0
    private var transitionTexH = 0
    private var hasRenderedFirstFrame = false
    private var hasValidTransitionSnapshot = false
    private var handoffCaptureActive = false
    private var transitionPhase = LensTransitionPhase.IDLE
    private var transSnapshotZoom = 1f
    private var transToZoom = 1f
    private var transStartScale = 1f
    private var transCurrentOldScale = 1f
    private var transCurrentLiveScale = 1f
    private var transZoomingIn = true
    private var transStartMs = 0L
    private var transSessionReadyMs = 0L
    private var transCrossfadeStartMs = 0L
    private var transHandoffDurationMs = 110L
    private var transAwaitingNewSession = false
    private var transNewLensFramesSeen = 0
    private val transitionTickRunnable = Runnable { onTransitionTick() }

    private var vertexBuffer: FloatBuffer? = null
    private var texCoordBuffer: FloatBuffer? = null

    private val stMatrix = FloatArray(16)
    private val secondaryStMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    @Volatile
    private var activeLook: ColorLook = ColorLook.AUTHENTIC

    @Volatile
    private var activeStyle: StyleAdjustment = StyleAdjustment()

    @Volatile
    private var lutStrength: Float = 0.85f

    @Volatile
    private var useLutActive: Boolean = false

    @Volatile
    private var dualViewLayout: DualViewLayout = DualViewLayout.OFF

    @Volatile
    private var dualViewSwapped: Boolean = false

    @Volatile
    private var cinemaFrameMode: CinemaFrameMode = CinemaFrameMode.OFF

    @Volatile
    private var previewDeviceRotationDeg: Int = 0

    @Volatile
    private var bypassPreviewGrading: Boolean = false

    @Volatile
    private var bypassEncoderGrading: Boolean = false

    @Volatile
    private var isRecording = false

    @Volatile
    private var isRecordingPaused = false

    @Volatile
    private var pendingSnapshot: PendingSnapshotRequest? = null

    private var pauseGapPending = false
    private var firstRawEncodedTsNs = 0L
    private var lastRawEncodedTsNs = 0L
    private var lastAdjustedEncodedTsNs = 0L
    private var totalPausedCameraNs = 0L
    private var estimatedFrameStepNs = 33_333_333L
    private var slowMotionFactor = 1.0f

    @Volatile
    private var isReleased = false

    @Volatile
    private var targetLensWarmth = 0f
    @Volatile
    private var targetLensTint = 0f
    @Volatile
    private var targetLensSat = 1f
    private var currentLensWarmth = 0f
    private var currentLensTint = 0f
    private var currentLensSat = 1f

    private var onEncoderFrameRendered: (() -> Unit)? = null

    fun setLook(look: ColorLook) {
        activeLook = look
    }

    fun setStyleAdjustment(style: StyleAdjustment) {
        activeStyle = style
    }

    fun setDualViewState(layout: DualViewLayout, swapped: Boolean) {
        dualViewLayout = layout
        dualViewSwapped = swapped
        if (layout == DualViewLayout.OFF) {
            hasSecondaryFrame = false
        }
    }

    fun clearSecondaryFrame() {
        hasSecondaryFrame = false
        secondaryFrameAvailable = false
    }

    fun setCinemaFrameMode(mode: CinemaFrameMode) {
        cinemaFrameMode = mode
    }

    fun setPreviewDeviceRotation(degrees: Int) {
        previewDeviceRotationDeg = degrees
    }

    fun setLogMonitoringState(isXiaomiLog: Boolean, enableMonitorLut: Boolean) {
        bypassEncoderGrading = isXiaomiLog
        bypassPreviewGrading = isXiaomiLog && !enableMonitorLut
    }

    fun beginLensTransition(fromZoom: Float, toZoom: Float) {
        val safeFrom = fromZoom.coerceAtLeast(0.1f)
        val safeTo = toZoom.coerceAtLeast(0.1f)
        glHandler.post {
            if (isReleased || isRecording || dualViewLayout != DualViewLayout.OFF) return@post
            if (previewEglSurface == EGL14.EGL_NO_SURFACE || previewProgram == null || transitionProgram == null) return@post
            if (!hasRenderedFirstFrame) return@post
            if (!EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) return@post

            val now = SystemClock.uptimeMillis()
            val bakeCinemaBars = cinemaFrameMode == CinemaFrameMode.CINEMA_BARS
            when (transitionPhase) {
                LensTransitionPhase.IDLE, LensTransitionPhase.HANDOFF_CROSSFADE -> {
                    if (captureSceneToTransitionFbo(bakeCinemaBars, previewZoomScale = 1f)) {
                        transSnapshotZoom = safeFrom
                        transStartScale = 1f
                        transCurrentOldScale = 1f
                        hasValidTransitionSnapshot = true
                    } else {
                        return@post
                    }
                }
                LensTransitionPhase.CROSSFADING -> {
                    val liveZoom = (transToZoom * transCurrentLiveScale).coerceAtLeast(0.1f)
                    if (captureSceneToTransitionFbo(bakeCinemaBars, previewZoomScale = transCurrentLiveScale)) {
                        transSnapshotZoom = liveZoom
                        transStartScale = 1f
                        transCurrentOldScale = 1f
                        hasValidTransitionSnapshot = true
                    }
                }
                LensTransitionPhase.WAITING_NEW_LENS -> {
                    if (!hasValidTransitionSnapshot) return@post
                    transStartScale = transCurrentOldScale
                }
            }

            transToZoom = safeTo
            transZoomingIn = safeTo > transSnapshotZoom
            transStartMs = now
            transCrossfadeStartMs = 0L
            transCurrentLiveScale = 1f
            transAwaitingNewSession = true
            transNewLensFramesSeen = 0
            transitionPhase = LensTransitionPhase.WAITING_NEW_LENS
            scheduleTransitionTick()
            renderTransitionFrame()
        }
    }

    fun notifyLensSessionReady() {
        glHandler.post {
            if (transitionPhase == LensTransitionPhase.WAITING_NEW_LENS) {
                transAwaitingNewSession = false
                transSessionReadyMs = SystemClock.uptimeMillis()
                transNewLensFramesSeen = 0
            }
        }
    }

    fun cancelLensTransition() {
        glHandler.post {
            finishTransition()
        }
    }

    fun setHandoffCaptureActive(active: Boolean) {
        glHandler.post {
            handoffCaptureActive = active
        }
    }

    fun triggerHandoffCrossfade(durationMs: Long = 110L) {
        glHandler.post {
            if (isReleased || isRecording || dualViewLayout != DualViewLayout.OFF) return@post
            if (transitionPhase != LensTransitionPhase.IDLE || !hasValidTransitionSnapshot) return@post
            transCrossfadeStartMs = SystemClock.uptimeMillis()
            transHandoffDurationMs = durationMs.coerceIn(60L, 180L)
            transitionPhase = LensTransitionPhase.HANDOFF_CROSSFADE
            scheduleTransitionTick()
        }
    }

    fun requestSecondarySurfaceTexture(onReady: (SurfaceTexture) -> Unit) {
        glHandler.post {
            val st = secondarySurfaceTexture
            if (st != null) {
                onReady(st)
            } else {
                pendingSecondaryReadyCallback = onReady
            }
        }
    }

    fun updateSecondaryCameraGeometry(
        bufferWidth: Int,
        bufferHeight: Int,
        sensorOrientation: Int,
        isFront: Boolean
    ) {
        glHandler.post {
            secondaryBufferWidth = bufferWidth
            secondaryBufferHeight = bufferHeight
            secondarySensorOrientation = sensorOrientation
            secondaryIsFront = isFront
            secondarySurfaceTexture?.setDefaultBufferSize(bufferWidth, bufferHeight)
        }
    }

    fun captureSnapshot(
        width: Int,
        height: Int,
        rotationDeg: Float,
        onCaptured: (Bitmap?) -> Unit
    ) {
        pendingSnapshot = PendingSnapshotRequest(
            width = width.coerceIn(320, 2560),
            height = height.coerceIn(320, 2560),
            rotationDeg = rotationDeg,
            onCaptured = onCaptured
        )
    }

    fun setCustomLut(lut: CubeLut?, strength: Float = 0.85f) {
        lutStrength = strength.coerceIn(0f, 1f)
        if (lut == null) {
            useLutActive = false
            return
        }
        glHandler.post {
            if (isReleased || eglDisplay == EGL14.EGL_NO_DISPLAY) return@post
            val surf = if (previewEglSurface != EGL14.EGL_NO_SURFACE) previewEglSurface else pbufferSurface
            if (EGL14.eglMakeCurrent(eglDisplay, surf, surf, eglContext)) {
                uploadLut3dTexture(lut)
                useLutActive = true
            }
        }
    }

    fun supportsTrue10BitEgl(): Boolean =
        eglConfig10Bit != null && eglContext10Bit != EGL14.EGL_NO_CONTEXT

    fun setActiveLensRole(role: LensRole) {
        when (role) {
            LensRole.ULTRAWIDE -> {
                targetLensWarmth = 0.014f
                targetLensTint = 0.004f
                targetLensSat = 0.98f
            }
            LensRole.TELEPHOTO -> {
                targetLensWarmth = -0.008f
                targetLensTint = -0.003f
                targetLensSat = 1.03f
            }
            else -> {
                targetLensWarmth = 0f
                targetLensTint = 0f
                targetLensSat = 1f
            }
        }
    }

    fun updateCameraGeometry(
        bufferWidth: Int,
        bufferHeight: Int,
        sensorOrientation: Int,
        isFront: Boolean
    ) {
        glHandler.post {
            cameraBufferWidth = bufferWidth
            cameraBufferHeight = bufferHeight
            this.sensorOrientation = sensorOrientation
            this.isFrontCamera = isFront
            surfaceTexture?.setDefaultBufferSize(bufferWidth, bufferHeight)
        }
    }

    fun attachPreviewSurface(surface: Surface, width: Int, height: Int) {
        glHandler.post {
            if (isReleased) return@post
            if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
                initEgl()
                previewProgram = createShaderProgram()
                transitionProgram = createTransitionShaderProgram()
                initQuadBuffers()
                initCameraTexture()
            }
            destroyPreviewSurface()
            previewWidth = width.coerceAtLeast(1)
            previewHeight = height.coerceAtLeast(1)
            val attrs = intArrayOf(EGL14.EGL_NONE)
            previewEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attrs, 0)
            if (previewEglSurface == EGL14.EGL_NO_SURFACE) {
                Log.e(TAG, "Failed to create preview EGLSurface: 0x${Integer.toHexString(EGL14.eglGetError())}")
            }
            surfaceTexture?.let { onCameraSurfaceReady(it) }
        }
    }

    fun updatePreviewSize(width: Int, height: Int) {
        glHandler.post {
            previewWidth = width.coerceAtLeast(1)
            previewHeight = height.coerceAtLeast(1)
        }
    }

    fun detachPreviewSurface() {
        val latch = CountDownLatch(1)
        glHandler.post {
            destroyPreviewSurface()
            latch.countDown()
        }
        latch.await(500, TimeUnit.MILLISECONDS)
    }

    fun startRecordingSurface(
        encoderSurface: Surface,
        width: Int,
        height: Int,
        rotationDeg: Float,
        prefer10Bit: Boolean,
        slowMotionFactor: Float = 1.0f,
        onFrameEncoded: () -> Unit
    ): Boolean {
        var success = false
        val latch = CountDownLatch(1)
        glHandler.post {
            destroyEncoderSurface()
            encoderWidth = width
            encoderHeight = height
            encoderRotationDeg = rotationDeg
            this.slowMotionFactor = slowMotionFactor.coerceIn(1.0f, 8.0f)
            onEncoderFrameRendered = onFrameEncoded

            if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglConfig != null) {
                if (prefer10Bit && eglConfig10Bit != null && eglContext10Bit != EGL14.EGL_NO_CONTEXT) {
                    val surf10 = createEncoderWindowSurface(eglConfig10Bit!!, encoderSurface, useHlgColorspace = true)
                    if (surf10 != EGL14.EGL_NO_SURFACE) {
                        if (EGL14.eglMakeCurrent(eglDisplay, surf10, surf10, eglContext10Bit)) {
                            if (encoder10BitProgram == null) {
                                encoder10BitProgram = createShaderProgram()
                            }
                            encoderEglSurface = surf10
                            activeEncoderContext = eglContext10Bit
                            activeEncoderProgram = encoder10BitProgram
                            success = true
                            Log.i(TAG, "Encoder surface bound on TRUE 10-bit EGLContext (RGB10_A2)")
                        } else {
                            Log.w(TAG, "10-bit eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                            EGL14.eglDestroySurface(eglDisplay, surf10)
                        }
                    }
                }

                if (!success && !prefer10Bit) {
                    val surf8 = createEncoderWindowSurface(eglConfig!!, encoderSurface, useHlgColorspace = false)
                    if (surf8 != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(eglDisplay, surf8, surf8, eglContext)) {
                        encoderEglSurface = surf8
                        activeEncoderContext = eglContext
                        activeEncoderProgram = previewProgram
                        success = true
                        Log.i(TAG, "Encoder surface bound on 8-bit SDR EGLContext")
                    } else {
                        Log.e(TAG, "8-bit encoder eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
                        if (surf8 != EGL14.EGL_NO_SURFACE) {
                            EGL14.eglDestroySurface(eglDisplay, surf8)
                        }
                    }
                }

                val restoreSurf = if (previewEglSurface != EGL14.EGL_NO_SURFACE) previewEglSurface else pbufferSurface
                EGL14.eglMakeCurrent(eglDisplay, restoreSurf, restoreSurf, eglContext)
                isRecordingPaused = false
                pauseGapPending = false
                firstRawEncodedTsNs = 0L
                lastRawEncodedTsNs = 0L
                lastAdjustedEncodedTsNs = 0L
                totalPausedCameraNs = 0L
                estimatedFrameStepNs = 33_333_333L
                isRecording = success
            }
            latch.countDown()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
        return success
    }

    private fun createEncoderWindowSurface(
        config: EGLConfig,
        surface: Surface,
        useHlgColorspace: Boolean
    ): EGLSurface {
        if (useHlgColorspace && supportsBt2020HlgExt) {
            val hlgAttrs = intArrayOf(
                EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_HLG_EXT,
                EGL14.EGL_NONE
            )
            val s = EGL14.eglCreateWindowSurface(eglDisplay, config, surface, hlgAttrs, 0)
            if (s != EGL14.EGL_NO_SURFACE) return s
            Log.w(TAG, "BT2020_HLG surface attrs rejected (0x${Integer.toHexString(EGL14.eglGetError())}); retrying default attrs")
        }
        return EGL14.eglCreateWindowSurface(eglDisplay, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
    }

    fun setRecordingPaused(paused: Boolean) {
        isRecordingPaused = paused
    }

    fun stopRecordingSurface() {
        val latch = CountDownLatch(1)
        glHandler.post {
            isRecording = false
            isRecordingPaused = false
            pauseGapPending = false
            onEncoderFrameRendered = null
            destroyEncoderSurface()
            latch.countDown()
        }
        latch.await(1, TimeUnit.SECONDS)
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        val latch = CountDownLatch(1)
        glHandler.post {
            isRecording = false
            destroyEncoderSurface()
            destroyPreviewSurface()
            surfaceTexture?.setOnFrameAvailableListener(null)
            surfaceTexture?.release()
            surfaceTexture = null
            secondarySurfaceTexture?.setOnFrameAvailableListener(null)
            secondarySurfaceTexture?.release()
            secondarySurfaceTexture = null
            if (oesTextureId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
                oesTextureId = 0
            }
            if (secondaryOesTextureId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(secondaryOesTextureId), 0)
                secondaryOesTextureId = 0
            }
            if (lutTextureId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
                lutTextureId = 0
            }
            if (saliencyTexId != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(saliencyTexId), 0)
                saliencyTexId = 0
            }
            if (saliencyFboId != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(saliencyFboId), 0)
                saliencyFboId = 0
            }
            finishTransition()
            destroyTransitionFbo()
            previewProgram?.let { GLES30.glDeleteProgram(it.id) }
            previewProgram = null
            transitionProgram?.let { GLES30.glDeleteProgram(it.id) }
            transitionProgram = null
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                if (eglContext10Bit != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext10Bit)
                    eglContext10Bit = EGL14.EGL_NO_CONTEXT
                }
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
                if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
                    pbufferSurface = EGL14.EGL_NO_SURFACE
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    eglContext = EGL14.EGL_NO_CONTEXT
                }
                EGL14.eglTerminate(eglDisplay)
                eglDisplay = EGL14.EGL_NO_DISPLAY
            }
            latch.countDown()
        }
        latch.await(1, TimeUnit.SECONDS)
        glThread.quitSafely()
    }

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val exts = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS) ?: ""
        supportsBt2020HlgExt = exts.contains("EGL_EXT_gl_colorspace_bt2020_hlg")

        val configAttrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, configAttrs, 0, configs, 0, 1, numConfigs, 0)
        eglConfig = configs[0] ?: error("No EGL3 recordable config found")

        val ctxAttrs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)

        val config10Attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 10,
            EGL14.EGL_GREEN_SIZE, 10,
            EGL14.EGL_BLUE_SIZE, 10,
            EGL14.EGL_ALPHA_SIZE, 2,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs10 = arrayOfNulls<EGLConfig>(1)
        val num10 = IntArray(1)
        if (EGL14.eglChooseConfig(eglDisplay, config10Attrs, 0, configs10, 0, 1, num10, 0) && num10[0] > 0) {
            eglConfig10Bit = configs10[0]
            val shared10 = EGL14.eglCreateContext(eglDisplay, eglConfig10Bit, eglContext, ctxAttrs, 0)
            if (shared10 != EGL14.EGL_NO_CONTEXT) {
                eglContext10Bit = shared10
            }
        }

        val pbufAttrs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE
        )
        pbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufAttrs, 0)
        EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
    }

    private fun initCameraTexture() {
        val tex = IntArray(3)
        GLES30.glGenTextures(3, tex, 0)
        oesTextureId = tex[0]
        lutTextureId = tex[1]
        secondaryOesTextureId = tex[2]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, secondaryOesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val idBytes = byteArrayOf(
            0, 0, 0,   -1, 0, 0,   0, -1, 0,   -1, -1, 0,
            0, 0, -1,  -1, 0, -1,  0, -1, -1,  -1, -1, -1
        )
        val bb = ByteBuffer.allocateDirect(idBytes.size).put(idBytes).apply { position(0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8,
            2, 2, 2, 0, GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, bb
        )

        val st = SurfaceTexture(oesTextureId)
        st.setDefaultBufferSize(cameraBufferWidth, cameraBufferHeight)
        st.setOnFrameAvailableListener({ onFrameAvailable() }, glHandler)
        surfaceTexture = st

        val secSt = SurfaceTexture(secondaryOesTextureId)
        secSt.setDefaultBufferSize(secondaryBufferWidth, secondaryBufferHeight)
        secSt.setOnFrameAvailableListener({ secondaryFrameAvailable = true }, glHandler)
        secondarySurfaceTexture = secSt
        Matrix.setIdentityM(secondaryStMatrix, 0)
        pendingSecondaryReadyCallback?.let { cb ->
            pendingSecondaryReadyCallback = null
            cb(secSt)
        }

        initSaliencyFbo()
    }

    private fun initSaliencyFbo() {
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        saliencyFboId = fbos[0]
        saliencyTexId = texs[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, saliencyTexId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            SALIENCY_W, SALIENCY_H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, saliencyFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, saliencyTexId, 0
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        saliencyBuffer = ByteBuffer.allocateDirect(SALIENCY_W * SALIENCY_H * 4)
    }

    private fun uploadLut3dTexture(lut: CubeLut) {
        val count = lut.size * lut.size * lut.size * 3
        val bytes = ByteArray(count)
        for (i in 0 until count) {
            bytes[i] = (lut.data[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
        }
        val bb = ByteBuffer.allocateDirect(count).put(bytes).apply { position(0) }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB8,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_UNSIGNED_BYTE,
            bb
        )
        hasUploadedLut = true
    }

    private fun onFrameAvailable() {
        if (isReleased) return
        val st = surfaceTexture ?: return
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return

        currentLensWarmth += (targetLensWarmth - currentLensWarmth) * 0.14f
        currentLensTint += (targetLensTint - currentLensTint) * 0.14f
        currentLensSat += (targetLensSat - currentLensSat) * 0.14f

        val baseSurface = if (previewEglSurface != EGL14.EGL_NO_SURFACE) previewEglSurface else pbufferSurface
        if (!EGL14.eglMakeCurrent(eglDisplay, baseSurface, baseSurface, eglContext)) {
            return
        }

        val bakeCinemaBars = cinemaFrameMode == CinemaFrameMode.CINEMA_BARS
        if (handoffCaptureActive &&
            transitionPhase == LensTransitionPhase.IDLE &&
            hasRenderedFirstFrame &&
            !isRecording &&
            dualViewLayout == DualViewLayout.OFF &&
            previewEglSurface != EGL14.EGL_NO_SURFACE
        ) {
            if (captureSceneToTransitionFbo(bakeCinemaBars, previewZoomScale = 1f)) {
                hasValidTransitionSnapshot = true
            }
        }

        try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
        } catch (e: Exception) {
            Log.w(TAG, "updateTexImage failed", e)
            return
        }
        hasRenderedFirstFrame = true

        if (dualViewLayout != DualViewLayout.OFF && secondaryFrameAvailable) {
            runCatching {
                secondarySurfaceTexture?.updateTexImage()
                secondarySurfaceTexture?.getTransformMatrix(secondaryStMatrix)
                secondaryFrameAvailable = false
                hasSecondaryFrame = true
            }
        }

        val timestampNs = st.timestamp

        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            previewProgram?.let { prog ->
                when (transitionPhase) {
                    LensTransitionPhase.WAITING_NEW_LENS -> {
                        if (!transAwaitingNewSession) {
                            transNewLensFramesSeen++
                            val now = SystemClock.uptimeMillis()
                            if (transNewLensFramesSeen >= 2 || (transNewLensFramesSeen >= 1 && now - transSessionReadyMs >= 40L)) {
                                transitionPhase = LensTransitionPhase.CROSSFADING
                                transCrossfadeStartMs = now
                                renderTransitionFrame()
                                scheduleTransitionTick()
                            }
                        }
                    }
                    LensTransitionPhase.CROSSFADING, LensTransitionPhase.HANDOFF_CROSSFADE -> {
                        renderTransitionFrame()
                        scheduleTransitionTick()
                    }
                    LensTransitionPhase.IDLE -> {
                        drawScene(
                            prog = prog,
                            targetWidth = previewWidth,
                            targetHeight = previewHeight,
                            rotationDeg = 0f,
                            flipY = false,
                            applyCinemaBars = bakeCinemaBars,
                            isPreviewSurface = true,
                            bypassGrading = bypassPreviewGrading
                        )
                        EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
                    }
                }

                val salCb = onSaliencyFrame
                val lumaCb = onLumaSample
                val wantSal = enableSaliencySampling && !isRecording && salCb != null
                val wantLuma = enableLumaMetering && lumaCb != null
                if ((wantSal || wantLuma) && saliencyFboId != 0) {
                    val nowMs = android.os.SystemClock.uptimeMillis()
                    if (nowMs - lastSaliencyReadMs >= 180L) {
                        lastSaliencyReadMs = nowMs
                        val buf = saliencyBuffer
                        if (buf != null) {
                            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, saliencyFboId)
                            drawQuad(
                                prog = prog,
                                texId = oesTextureId,
                                texMat = stMatrix,
                                bufW = cameraBufferWidth,
                                bufH = cameraBufferHeight,
                                bufOrient = sensorOrientation,
                                vpX = 0,
                                vpY = 0,
                                vpW = SALIENCY_W,
                                vpH = SALIENCY_H,
                                rotationDeg = 0f,
                                flipY = false,
                                cornerRadius = 0f,
                                cinemaBarX = 0f,
                                cinemaBarY = 0f,
                                bypassGrading = true
                            )
                            buf.position(0)
                            GLES30.glReadPixels(0, 0, SALIENCY_W, SALIENCY_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
                            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                            val copy = ByteArray(SALIENCY_W * SALIENCY_H * 4)
                            buf.position(0)
                            buf.get(copy)
                            if (wantSal) {
                                salCb?.invoke(copy, SALIENCY_W, SALIENCY_H)
                            }
                            if (wantLuma) {
                                lumaCb?.invoke(computeCenterAverageLuma(copy, SALIENCY_W, SALIENCY_H))
                            }
                        }
                    }
                }
            }
        }

        val snapReq = pendingSnapshot
        if (snapReq != null) {
            pendingSnapshot = null
            val prog = previewProgram
            if (prog != null) {
                val bmp = renderSnapshotOnMainContext(prog, snapReq, applyCinemaBars = bakeCinemaBars)
                snapReq.onCaptured(bmp)
            } else {
                snapReq.onCaptured(null)
            }
        }

        if (isRecording && encoderEglSurface != EGL14.EGL_NO_SURFACE && activeEncoderContext != EGL14.EGL_NO_CONTEXT) {
            if (isRecordingPaused) {
                pauseGapPending = true
            } else {
                if (pauseGapPending) {
                    if (lastRawEncodedTsNs > 0L) {
                        val nominalStep = estimatedFrameStepNs.coerceIn(6_000_000L, 60_000_000L)
                        val gapNs = (timestampNs - lastRawEncodedTsNs - nominalStep).coerceAtLeast(0L)
                        totalPausedCameraNs += gapNs
                    }
                    pauseGapPending = false
                } else if (lastRawEncodedTsNs > 0L) {
                    val delta = timestampNs - lastRawEncodedTsNs
                    if (delta in 6_000_000L..60_000_000L) {
                        estimatedFrameStepNs = (estimatedFrameStepNs * 3L + delta) / 4L
                    }
                }
                lastRawEncodedTsNs = timestampNs
                val rawAdjusted = timestampNs - totalPausedCameraNs
                if (firstRawEncodedTsNs == 0L) {
                    firstRawEncodedTsNs = rawAdjusted
                }
                val activeElapsedNs = (rawAdjusted - firstRawEncodedTsNs).coerceAtLeast(0L)
                val scaledNs = firstRawEncodedTsNs + (activeElapsedNs.toDouble() * slowMotionFactor.toDouble()).toLong()
                val adjustedTsNs = if (lastAdjustedEncodedTsNs > 0L) {
                    scaledNs.coerceAtLeast(lastAdjustedEncodedTsNs + 1_000_000L)
                } else {
                    scaledNs
                }
                lastAdjustedEncodedTsNs = adjustedTsNs

                val encProg = activeEncoderProgram
                if (encProg != null && EGL14.eglMakeCurrent(eglDisplay, encoderEglSurface, encoderEglSurface, activeEncoderContext)) {
                    drawScene(
                        prog = encProg,
                        targetWidth = encoderWidth,
                        targetHeight = encoderHeight,
                        rotationDeg = encoderRotationDeg,
                        flipY = false,
                        applyCinemaBars = bakeCinemaBars,
                        isPreviewSurface = false,
                        bypassGrading = bypassEncoderGrading
                    )
                    EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, adjustedTsNs)
                    EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
                    onEncoderFrameRendered?.invoke()
                    EGL14.eglMakeCurrent(eglDisplay, baseSurface, baseSurface, eglContext)
                }
            }
        }
    }

    private fun computeCenterAverageLuma(rgba: ByteArray, w: Int, h: Int): Float {
        val x0 = w / 5
        val x1 = w - x0
        val y0 = h / 5
        val y1 = h - y0
        var sum = 0.0
        var count = 0
        for (y in y0 until y1) {
            var idx = (y * w + x0) * 4
            for (x in x0 until x1) {
                val r = (rgba[idx].toInt() and 0xFF)
                val g = (rgba[idx + 1].toInt() and 0xFF)
                val b = (rgba[idx + 2].toInt() and 0xFF)
                sum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
                count++
                idx += 4
            }
        }
        return if (count > 0) (sum / count).toFloat() else 0.45f
    }

    private fun renderSnapshotOnMainContext(
        prog: ShaderProgram,
        req: PendingSnapshotRequest,
        applyCinemaBars: Boolean
    ): Bitmap? {
        val fbos = IntArray(1)
        val texs = IntArray(1)
        return try {
            GLES30.glGenFramebuffers(1, fbos, 0)
            GLES30.glGenTextures(1, texs, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texs[0])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
                req.width, req.height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, texs[0], 0
            )

            drawScene(
                prog = prog,
                targetWidth = req.width,
                targetHeight = req.height,
                rotationDeg = req.rotationDeg,
                flipY = true,
                applyCinemaBars = applyCinemaBars,
                isPreviewSurface = false,
                bypassGrading = bypassPreviewGrading
            )

            val buf = ByteBuffer.allocateDirect(req.width * req.height * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, req.width, req.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

            buf.rewind()
            Bitmap.createBitmap(req.width, req.height, Bitmap.Config.ARGB_8888).apply {
                copyPixelsFromBuffer(buf)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "renderSnapshotOnMainContext failed", t)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            null
        } finally {
            if (texs[0] != 0) GLES30.glDeleteTextures(1, texs, 0)
            if (fbos[0] != 0) GLES30.glDeleteFramebuffers(1, fbos, 0)
        }
    }

    private fun drawScene(
        prog: ShaderProgram,
        targetWidth: Int,
        targetHeight: Int,
        rotationDeg: Float,
        flipY: Boolean,
        applyCinemaBars: Boolean,
        isPreviewSurface: Boolean,
        bypassGrading: Boolean = false,
        previewZoomScale: Float = 1f
    ) {
        GLES30.glViewport(0, 0, targetWidth, targetHeight)
        GLES30.glClearColor(0.04f, 0.04f, 0.045f, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        val layout = dualViewLayout
        val showDual = layout != DualViewLayout.OFF && hasSecondaryFrame

        val (barX, barY) = if (applyCinemaBars && !showDual) {
            ViewfinderGeometry.cinemaBarInsets(
                isPreviewSurface = isPreviewSurface,
                targetWidth = targetWidth.toFloat(),
                targetHeight = targetHeight.toFloat(),
                deviceRotationDeg = previewDeviceRotationDeg
            )
        } else {
            0f to 0f
        }

        if (!showDual) {
            drawQuad(
                prog = prog,
                texId = oesTextureId,
                texMat = stMatrix,
                bufW = cameraBufferWidth,
                bufH = cameraBufferHeight,
                bufOrient = sensorOrientation,
                vpX = 0,
                vpY = 0,
                vpW = targetWidth,
                vpH = targetHeight,
                rotationDeg = rotationDeg,
                flipY = flipY,
                cornerRadius = 0f,
                cinemaBarX = barX,
                cinemaBarY = barY,
                bypassGrading = bypassGrading,
                zoomScale = if (isPreviewSurface) previewZoomScale else 1f
            )
            return
        }

        val swapped = dualViewSwapped
        val mainTex = if (swapped) secondaryOesTextureId else oesTextureId
        val mainMat = if (swapped) secondaryStMatrix else stMatrix
        val mainW = if (swapped) secondaryBufferWidth else cameraBufferWidth
        val mainH = if (swapped) secondaryBufferHeight else cameraBufferHeight
        val mainOrient = if (swapped) secondarySensorOrientation else sensorOrientation

        val subTex = if (swapped) oesTextureId else secondaryOesTextureId
        val subMat = if (swapped) stMatrix else secondaryStMatrix
        val subW = if (swapped) cameraBufferWidth else secondaryBufferWidth
        val subH = if (swapped) cameraBufferHeight else secondaryBufferHeight
        val subOrient = if (swapped) sensorOrientation else secondarySensorOrientation

        if (layout == DualViewLayout.PIP) {
            drawQuad(
                prog = prog,
                texId = mainTex,
                texMat = mainMat,
                bufW = mainW,
                bufH = mainH,
                bufOrient = mainOrient,
                vpX = 0,
                vpY = 0,
                vpW = targetWidth,
                vpH = targetHeight,
                rotationDeg = rotationDeg,
                flipY = flipY,
                cornerRadius = 0f,
                cinemaBarX = 0f,
                cinemaBarY = 0f,
                bypassGrading = bypassGrading
            )

            val pip = ViewfinderGeometry.pipGlViewport(targetWidth, targetHeight, flipY)

            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            drawQuad(
                prog = prog,
                texId = subTex,
                texMat = subMat,
                bufW = subW,
                bufH = subH,
                bufOrient = subOrient,
                vpX = pip.x,
                vpY = pip.y,
                vpW = pip.width,
                vpH = pip.height,
                rotationDeg = rotationDeg,
                flipY = flipY,
                cornerRadius = 0.11f,
                cinemaBarX = 0f,
                cinemaBarY = 0f,
                bypassGrading = bypassGrading
            )
            GLES30.glDisable(GLES30.GL_BLEND)
        } else {
            if (targetWidth > targetHeight) {
                val gap = (targetWidth * 0.004f).roundToInt().coerceAtLeast(2)
                val halfW = (targetWidth - gap) / 2
                drawQuad(
                    prog, mainTex, mainMat, mainW, mainH, mainOrient,
                    vpX = 0, vpY = 0, vpW = halfW, vpH = targetHeight,
                    rotationDeg = rotationDeg, flipY = flipY, cornerRadius = 0f, cinemaBarX = 0f, cinemaBarY = 0f,
                    bypassGrading = bypassGrading
                )
                drawQuad(
                    prog, subTex, subMat, subW, subH, subOrient,
                    vpX = halfW + gap, vpY = 0, vpW = targetWidth - halfW - gap, vpH = targetHeight,
                    rotationDeg = rotationDeg, flipY = flipY, cornerRadius = 0f, cinemaBarX = 0f, cinemaBarY = 0f,
                    bypassGrading = bypassGrading
                )
            } else {
                val gap = (targetHeight * 0.004f).roundToInt().coerceAtLeast(2)
                val halfH = (targetHeight - gap) / 2
                val topY = if (flipY) 0 else halfH + gap
                val botY = if (flipY) halfH + gap else 0
                drawQuad(
                    prog, mainTex, mainMat, mainW, mainH, mainOrient,
                    vpX = 0, vpY = topY, vpW = targetWidth, vpH = targetHeight - halfH - gap,
                    rotationDeg = rotationDeg, flipY = flipY, cornerRadius = 0f, cinemaBarX = 0f, cinemaBarY = 0f,
                    bypassGrading = bypassGrading
                )
                drawQuad(
                    prog, subTex, subMat, subW, subH, subOrient,
                    vpX = 0, vpY = botY, vpW = targetWidth, vpH = halfH,
                    rotationDeg = rotationDeg, flipY = flipY, cornerRadius = 0f, cinemaBarX = 0f, cinemaBarY = 0f,
                    bypassGrading = bypassGrading
                )
            }
        }
    }

    private fun drawQuad(
        prog: ShaderProgram,
        texId: Int,
        texMat: FloatArray,
        bufW: Int,
        bufH: Int,
        bufOrient: Int,
        vpX: Int,
        vpY: Int,
        vpW: Int,
        vpH: Int,
        rotationDeg: Float,
        flipY: Boolean,
        cornerRadius: Float,
        cinemaBarX: Float,
        cinemaBarY: Float,
        bypassGrading: Boolean = false,
        zoomScale: Float = 1f
    ) {
        GLES30.glViewport(vpX, vpY, vpW, vpH)

        val isSensorRotated = bufOrient == 90 || bufOrient == 270
        val contentW = if (isSensorRotated) bufH.toFloat() else bufW.toFloat()
        val contentH = if (isSensorRotated) bufW.toFloat() else bufH.toFloat()

        val normRot = ((rotationDeg % 360f) + 360f) % 360f
        val isQuarterTurn = normRot == 90f || normRot == 270f
        val effTargetW = if (isQuarterTurn) vpH.toFloat() else vpW.toFloat()
        val effTargetH = if (isQuarterTurn) vpW.toFloat() else vpH.toFloat()

        val contentAspect = contentW / contentH
        val targetAspect = effTargetW / effTargetH

        var scaleX = 1f
        var scaleY = 1f
        if (contentAspect > targetAspect) {
            scaleX = contentAspect / targetAspect
        } else {
            scaleY = targetAspect / contentAspect
        }

        val safeZoom = zoomScale.coerceAtLeast(1f)
        Matrix.setIdentityM(mvpMatrix, 0)
        if (flipY) {
            Matrix.scaleM(mvpMatrix, 0, 1f, -1f, 1f)
        }
        if (normRot != 0f) {
            Matrix.rotateM(mvpMatrix, 0, normRot, 0f, 0f, 1f)
        }
        Matrix.scaleM(mvpMatrix, 0, scaleX * safeZoom, scaleY * safeZoom, 1f)

        val look = activeLook
        val style = activeStyle
        val effContrast = (look.contrast + style.tone * 0.28f).coerceIn(0.55f, 1.65f)
        val effWarmth = look.warmth + style.warmth * 0.085f + currentLensWarmth
        val effTint = look.tint + currentLensTint
        val effSat = if (look.monochrome) 0f else (look.saturation * currentLensSat + style.warmth * 0.08f).coerceIn(0.2f, 1.5f)
        val effLift = (look.shadowLift - style.tone * 0.025f).coerceIn(0f, 0.14f)

        GLES30.glUseProgram(prog.id)
        GLES30.glUniformMatrix4fv(prog.uMvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(prog.uTexMatLoc, 1, false, texMat, 0)
        GLES30.glUniform1f(prog.uContrastLoc, effContrast)
        GLES30.glUniform1f(prog.uSaturationLoc, effSat)
        GLES30.glUniform1f(prog.uWarmthLoc, effWarmth)
        GLES30.glUniform1f(prog.uTintLoc, effTint)
        GLES30.glUniform1f(prog.uShadowLiftLoc, effLift)
        GLES30.glUniform1f(prog.uHighlightRollLoc, look.highlightRoll)
        GLES30.glUniform3f(prog.uShadowTintLoc, look.shadowTintR, look.shadowTintG, look.shadowTintB)
        GLES30.glUniform3f(prog.uHighTintLoc, look.highTintR, look.highTintG, look.highTintB)
        GLES30.glUniform1f(prog.uVignetteLoc, look.vignette)
        GLES30.glUniform1i(prog.uMonoLoc, if (look.monochrome) 1 else 0)
        GLES30.glUniform1i(prog.uIsLogLoc, if (look.isLogCurve) 1 else 0)
        GLES30.glUniform1i(prog.uUseLutLoc, if (useLutActive && hasUploadedLut) 1 else 0)
        GLES30.glUniform1f(prog.uLutStrengthLoc, lutStrength)
        GLES30.glUniform1f(prog.uStyleToneLoc, style.tone)
        GLES30.glUniform1f(prog.uStyleWarmthLoc, style.warmth)
        GLES30.glUniform1f(prog.uCornerRadiusLoc, cornerRadius)
        GLES30.glUniform1f(prog.uCinemaBarXLoc, cinemaBarX)
        GLES30.glUniform1f(prog.uCinemaBarYLoc, cinemaBarY)
        GLES30.glUniform1i(prog.uBypassGradingLoc, if (bypassGrading) 1 else 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(prog.uLutTexLoc, 1)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, vertexBuffer)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 0, texCoordBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun createShaderProgram(): ShaderProgram {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val progId = GLES30.glCreateProgram()
        GLES30.glAttachShader(progId, vs)
        GLES30.glAttachShader(progId, fs)
        GLES30.glLinkProgram(progId)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return ShaderProgram(progId)
    }

    private fun initQuadBuffers() {
        val quadVerts = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val texCoords = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
        vertexBuffer = ByteBuffer.allocateDirect(quadVerts.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(quadVerts); position(0) }
        texCoordBuffer = ByteBuffer.allocateDirect(texCoords.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(texCoords); position(0) }
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val info = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("Shader compile failed: $info")
        }
        return shader
    }

    private fun createTransitionShaderProgram(): TransitionShaderProgram {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, TRANSITION_VERTEX_SHADER)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, TRANSITION_FRAGMENT_SHADER)
        val progId = GLES30.glCreateProgram()
        GLES30.glAttachShader(progId, vs)
        GLES30.glAttachShader(progId, fs)
        GLES30.glLinkProgram(progId)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return TransitionShaderProgram(progId)
    }

    private fun ensureTransitionFbo(width: Int, height: Int): Boolean {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        if (transitionFboId != 0 && transitionTexId != 0 && transitionTexW == w && transitionTexH == h) {
            return true
        }
        destroyTransitionFbo()
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        if (fbos[0] == 0 || texs[0] == 0) {
            return false
        }
        transitionFboId = fbos[0]
        transitionTexId = texs[0]
        transitionTexW = w
        transitionTexH = h

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, transitionTexId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, transitionFboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, transitionTexId, 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            destroyTransitionFbo()
            return false
        }
        return true
    }

    private fun destroyTransitionFbo() {
        if (transitionTexId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(transitionTexId), 0)
            transitionTexId = 0
        }
        if (transitionFboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(transitionFboId), 0)
            transitionFboId = 0
        }
        transitionTexW = 0
        transitionTexH = 0
        hasValidTransitionSnapshot = false
    }

    private fun captureSceneToTransitionFbo(bakeCinemaBars: Boolean, previewZoomScale: Float): Boolean {
        val prog = previewProgram ?: return false
        if (!ensureTransitionFbo(previewWidth, previewHeight)) return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, transitionFboId)
        try {
            drawScene(
                prog = prog,
                targetWidth = transitionTexW,
                targetHeight = transitionTexH,
                rotationDeg = 0f,
                flipY = false,
                applyCinemaBars = bakeCinemaBars,
                isPreviewSurface = true,
                bypassGrading = bypassPreviewGrading,
                previewZoomScale = previewZoomScale
            )
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
        return true
    }

    private fun scheduleTransitionTick() {
        glHandler.removeCallbacks(transitionTickRunnable)
        if (transitionPhase != LensTransitionPhase.IDLE && !isReleased) {
            glHandler.postDelayed(transitionTickRunnable, 10L)
        }
    }

    private fun finishTransition() {
        glHandler.removeCallbacks(transitionTickRunnable)
        transitionPhase = LensTransitionPhase.IDLE
        transAwaitingNewSession = false
        transNewLensFramesSeen = 0
        transCurrentOldScale = 1f
        transCurrentLiveScale = 1f
    }

    private fun onTransitionTick() {
        if (isReleased || transitionPhase == LensTransitionPhase.IDLE) return
        if (previewEglSurface == EGL14.EGL_NO_SURFACE) {
            finishTransition()
            return
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, previewEglSurface, previewEglSurface, eglContext)) {
            finishTransition()
            return
        }
        renderTransitionFrame()
        if (transitionPhase != LensTransitionPhase.IDLE) {
            scheduleTransitionTick()
        }
    }

    private fun renderTransitionFrame() {
        val prog = previewProgram ?: return
        val tProg = transitionProgram ?: return
        if (previewEglSurface == EGL14.EGL_NO_SURFACE || !hasValidTransitionSnapshot || transitionTexId == 0) {
            finishTransition()
            return
        }

        val now = SystemClock.uptimeMillis()
        val bakeCinemaBars = cinemaFrameMode == CinemaFrameMode.CINEMA_BARS

        when (transitionPhase) {
            LensTransitionPhase.WAITING_NEW_LENS -> {
                val elapsed = now - transStartMs
                if (elapsed > 1200L) {
                    finishTransition()
                    return
                }
                val (oldScale, blur) = if (transZoomingIn) {
                    val targetRatio = (transToZoom / transSnapshotZoom).coerceIn(1f, 8f)
                    val logSpan = ln(targetRatio).coerceAtLeast(0.01f)
                    val zoomDurMs = (260f + logSpan * 75f).coerceIn(260f, 380f)
                    val u = (elapsed / zoomDurMs).coerceIn(0f, 1f)
                    val inv = 1f - u
                    val eased = 1f - inv * inv * inv
                    val s = exp(ln(transStartScale.coerceAtLeast(1f)) + (ln(targetRatio) - ln(transStartScale.coerceAtLeast(1f))) * eased)
                    val b = (sin(u * PI).toFloat() * 0.0042f).coerceIn(0f, 0.005f)
                    s to b
                } else {
                    val u = (elapsed / 160f).coerceIn(0f, 1f)
                    1f to (u * 0.0038f)
                }
                transCurrentOldScale = oldScale
                transCurrentLiveScale = 1f
                GLES30.glViewport(0, 0, previewWidth, previewHeight)
                GLES30.glClearColor(0.04f, 0.04f, 0.045f, 1.0f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                drawTransitionOverlay(tProg, scale = oldScale, alpha = 1f, blur = blur, blend = false)
                EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
            }

            LensTransitionPhase.CROSSFADING -> {
                val cfElapsed = (now - transCrossfadeStartMs).coerceAtLeast(0L)
                if (transZoomingIn) {
                    val cfDurationMs = 150f
                    val cfU = (cfElapsed / cfDurationMs).coerceIn(0f, 1f)
                    val cfSmooth = cfU * cfU * (3f - 2f * cfU)
                    val targetRatio = (transToZoom / transSnapshotZoom).coerceIn(1f, 8f)
                    val logSpan = ln(targetRatio).coerceAtLeast(0.01f)
                    val zoomDurMs = (260f + logSpan * 75f).coerceIn(260f, 380f)
                    val totalU = ((now - transStartMs) / zoomDurMs).coerceIn(0f, 1f)
                    val inv = 1f - totalU
                    val eased = 1f - inv * inv * inv
                    val oldScale = exp(ln(transStartScale.coerceAtLeast(1f)) + (ln(targetRatio) - ln(transStartScale.coerceAtLeast(1f))) * eased)
                    val blur = (1f - cfSmooth) * 0.0025f
                    transCurrentOldScale = oldScale
                    transCurrentLiveScale = 1f

                    drawScene(
                        prog = prog,
                        targetWidth = previewWidth,
                        targetHeight = previewHeight,
                        rotationDeg = 0f,
                        flipY = false,
                        applyCinemaBars = bakeCinemaBars,
                        isPreviewSurface = true,
                        bypassGrading = bypassPreviewGrading,
                        previewZoomScale = 1f
                    )
                    val overlayAlpha = (1f - cfSmooth).coerceIn(0f, 1f)
                    if (overlayAlpha > 0.005f) {
                        drawTransitionOverlay(tProg, scale = oldScale, alpha = overlayAlpha, blur = blur, blend = true)
                    }
                    EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
                    if (cfU >= 1f) {
                        finishTransition()
                    }
                } else {
                    val invRatio = (transSnapshotZoom / transToZoom).coerceIn(1f, 8f)
                    val logSpan = ln(invRatio).coerceAtLeast(0.01f)
                    val glideDurMs = (250f + logSpan * 75f).coerceIn(250f, 360f)
                    val u = (cfElapsed / glideDurMs).coerceIn(0f, 1f)
                    val smoothGlide = u * u * (3f - 2f * u)
                    val liveScale = exp(ln(invRatio) * (1f - smoothGlide)).coerceAtLeast(1f)
                    transCurrentLiveScale = liveScale

                    val dissolveU = (cfElapsed / 85f).coerceIn(0f, 1f)
                    val dissolveSmooth = dissolveU * dissolveU * (3f - 2f * dissolveU)
                    val overlayAlpha = (1f - dissolveSmooth).coerceIn(0f, 1f)
                    val blur = overlayAlpha * 0.0032f

                    drawScene(
                        prog = prog,
                        targetWidth = previewWidth,
                        targetHeight = previewHeight,
                        rotationDeg = 0f,
                        flipY = false,
                        applyCinemaBars = bakeCinemaBars,
                        isPreviewSurface = true,
                        bypassGrading = bypassPreviewGrading,
                        previewZoomScale = liveScale
                    )
                    if (overlayAlpha > 0.005f) {
                        drawTransitionOverlay(tProg, scale = 1f, alpha = overlayAlpha, blur = blur, blend = true)
                    }
                    EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
                    if (u >= 1f) {
                        finishTransition()
                    }
                }
            }

            LensTransitionPhase.HANDOFF_CROSSFADE -> {
                val cfElapsed = (now - transCrossfadeStartMs).coerceAtLeast(0L)
                val u = (cfElapsed / transHandoffDurationMs.toFloat()).coerceIn(0f, 1f)
                val smooth = u * u * (3f - 2f * u)
                val overlayAlpha = (1f - smooth).coerceIn(0f, 1f)
                drawScene(
                    prog = prog,
                    targetWidth = previewWidth,
                    targetHeight = previewHeight,
                    rotationDeg = 0f,
                    flipY = false,
                    applyCinemaBars = bakeCinemaBars,
                    isPreviewSurface = true,
                    bypassGrading = bypassPreviewGrading,
                    previewZoomScale = 1f
                )
                if (overlayAlpha > 0.005f) {
                    drawTransitionOverlay(tProg, scale = 1f, alpha = overlayAlpha, blur = overlayAlpha * 0.0018f, blend = true)
                }
                EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)
                if (u >= 1f) {
                    finishTransition()
                }
            }

            LensTransitionPhase.IDLE -> Unit
        }
    }

    private fun drawTransitionOverlay(
        prog: TransitionShaderProgram,
        scale: Float,
        alpha: Float,
        blur: Float,
        blend: Boolean
    ) {
        GLES30.glViewport(0, 0, previewWidth, previewHeight)
        if (blend) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        }
        GLES30.glUseProgram(prog.id)
        GLES30.glUniform1f(prog.uScaleLoc, scale.coerceAtLeast(1f))
        GLES30.glUniform1f(prog.uAlphaLoc, alpha.coerceIn(0f, 1f))
        GLES30.glUniform1f(prog.uBlurLoc, blur.coerceAtLeast(0f))

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, transitionTexId)
        GLES30.glUniform1i(prog.uTextureLoc, 0)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, vertexBuffer)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 0, texCoordBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        if (blend) {
            GLES30.glDisable(GLES30.GL_BLEND)
        }
    }

    private fun destroyPreviewSurface() {
        finishTransition()
        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
            EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
            previewEglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private fun destroyEncoderSurface() {
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            val restoreSurf = if (previewEglSurface != EGL14.EGL_NO_SURFACE) previewEglSurface else pbufferSurface
            EGL14.eglMakeCurrent(eglDisplay, restoreSurf, restoreSurf, eglContext)
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
        activeEncoderContext = EGL14.EGL_NO_CONTEXT
        activeEncoderProgram = null
    }

    companion object {
        private const val TAG = "GlCameraRenderer"
        private const val SALIENCY_W = 64
        private const val SALIENCY_H = 48
        private const val EGL_RECORDABLE_ANDROID = 0x3142
        private const val EGL_GL_COLORSPACE_KHR = 0x309D
        private const val EGL_GL_COLORSPACE_BT2020_HLG_EXT = 0x3540

        private const val TRANSITION_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;

out vec2 vTexCoord;

void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vTexCoord = aTexCoord;
}
"""

        private const val TRANSITION_FRAGMENT_SHADER = """#version 300 es
precision mediump float;

in vec2 vTexCoord;

uniform sampler2D uTexture;
uniform float uScale;
uniform float uAlpha;
uniform float uBlur;

out vec4 fragColor;

void main() {
    vec2 uv = (vTexCoord - vec2(0.5)) / max(uScale, 0.01) + vec2(0.5);
    vec3 col = texture(uTexture, uv).rgb;
    if (uBlur > 0.0004) {
        vec2 o = vec2(uBlur);
        vec3 s1 = texture(uTexture, uv + vec2(o.x, 0.0)).rgb;
        vec3 s2 = texture(uTexture, uv - vec2(o.x, 0.0)).rgb;
        vec3 s3 = texture(uTexture, uv + vec2(0.0, o.y)).rgb;
        vec3 s4 = texture(uTexture, uv - vec2(0.0, o.y)).rgb;
        vec3 s5 = texture(uTexture, uv + vec2(o.x, o.y) * 0.707).rgb;
        vec3 s6 = texture(uTexture, uv + vec2(-o.x, o.y) * 0.707).rgb;
        vec3 s7 = texture(uTexture, uv + vec2(o.x, -o.y) * 0.707).rgb;
        vec3 s8 = texture(uTexture, uv + vec2(-o.x, -o.y) * 0.707).rgb;
        col = col * 0.24 + (s1 + s2 + s3 + s4) * 0.12 + (s5 + s6 + s7 + s8) * 0.07;
    }
    fragColor = vec4(col, uAlpha);
}
"""

        private const val VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;

uniform mat4 uMvpMatrix;
uniform mat4 uTexMatrix;

out vec2 vTexCoord;
out vec2 vScreenUv;

void main() {
    vec4 pos = uMvpMatrix * vec4(aPosition, 0.0, 1.0);
    gl_Position = pos;
    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
    vScreenUv = pos.xy * 0.5 + 0.5;
}
"""

        private const val FRAGMENT_SHADER = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vTexCoord;
in vec2 vScreenUv;

uniform samplerExternalOES sTexture;
uniform highp sampler3D sLutTexture;
uniform float uContrast;
uniform float uSaturation;
uniform float uWarmth;
uniform float uTint;
uniform float uShadowLift;
uniform float uHighlightRoll;
uniform vec3 uShadowTint;
uniform vec3 uHighTint;
uniform float uVignette;
uniform int uMono;
uniform int uIsLog;
uniform int uUseLut;
uniform float uLutStrength;
uniform float uStyleTone;
uniform float uStyleWarmth;
uniform float uCornerRadius;
uniform float uCinemaBarX;
uniform float uCinemaBarY;
uniform int uBypassGrading;

out vec4 fragColor;

float applyCurve(float v) {
    if (uIsLog == 1) {
        float l = log(1.0 + v * 12.0) / log(13.0);
        return clamp(uShadowLift + l * (1.0 - uShadowLift - 0.07), 0.0, 1.0);
    }
    if (uHighlightRoll > 0.0 && v > 0.65) {
        float t = (v - 0.65) / 0.35;
        float soft = t / (1.0 + uHighlightRoll * t);
        v = 0.65 + soft * 0.35;
    }
    v = clamp((v - 0.5) * uContrast + 0.5, 0.0, 1.0);
    v = uShadowLift + v * (1.0 - uShadowLift);
    return clamp(v, 0.0, 1.0);
}

void main() {
    if ((uCinemaBarX > 0.001 && (vScreenUv.x < uCinemaBarX || vScreenUv.x > 1.0 - uCinemaBarX)) ||
        (uCinemaBarY > 0.001 && (vScreenUv.y < uCinemaBarY || vScreenUv.y > 1.0 - uCinemaBarY))) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    float outAlpha = 1.0;
    float borderMix = 0.0;
    if (uCornerRadius > 0.001) {
        vec2 p = abs(vScreenUv - vec2(0.5)) - vec2(0.5 - uCornerRadius);
        float dist = length(max(p, 0.0)) + min(max(p.x, p.y), 0.0) - uCornerRadius;
        if (dist > 0.004) {
            discard;
        }
        outAlpha = 1.0 - smoothstep(-0.004, 0.004, dist);
        borderMix = smoothstep(-0.018, -0.006, dist) * 0.65;
    }

    vec3 raw = texture(sTexture, vTexCoord).rgb;

    if (uBypassGrading == 1) {
        fragColor = vec4(clamp(raw, 0.0, 1.0), 1.0);
        return;
    }

    if (uUseLut == 1) {
        vec3 mapped = texture(sLutTexture, clamp(raw, 0.0, 1.0)).rgb;
        vec3 c = mix(raw, mapped, uLutStrength);
        c = (c - 0.5) * (1.0 + uStyleTone * 0.25) + 0.5;
        c.r += uStyleWarmth * 0.08;
        c.b -= uStyleWarmth * 0.07;
        c = mix(clamp(c, 0.0, 1.0), vec3(0.96, 0.95, 0.93), borderMix);
        fragColor = vec4(c, outAlpha);
        return;
    }

    vec3 c = raw;
    c.r = applyCurve(c.r);
    c.g = applyCurve(c.g);
    c.b = applyCurve(c.b);

    c.r += uWarmth;
    c.b -= uWarmth * 0.85;
    c.g += uTint;

    float luma = (uMono == 1)
        ? clamp(dot(c, vec3(0.36, 0.54, 0.10)), 0.0, 1.0)
        : clamp(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);

    if (uMono == 1) {
        c = vec3(luma);
    } else {
        c = mix(vec3(luma), c, uSaturation);
    }

    float shW = pow(1.0 - luma, 1.6);
    float hiW = pow(luma, 1.6);
    c += uShadowTint * shW + uHighTint * hiW;

    if (uVignette > 0.001) {
        vec2 d = vScreenUv - vec2(0.5);
        float dist2 = dot(d, d);
        float vig = clamp(1.0 - dist2 * 2.1 * uVignette, 0.45, 1.0);
        c *= vig;
    }

    c = mix(clamp(c, 0.0, 1.0), vec3(0.96, 0.95, 0.93), borderMix);
    fragColor = vec4(c, outAlpha);
}
"""
    }
}
