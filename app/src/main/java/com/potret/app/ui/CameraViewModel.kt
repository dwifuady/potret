package com.potret.app.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.potret.app.camera.CameraController
import com.potret.app.camera.CameraRuntimeInfo
import com.potret.app.camera.CaptureMode
import com.potret.app.camera.FlashMode
import com.potret.app.camera.PortraitAperture
import com.potret.app.coach.LevelSensor
import com.potret.app.coach.LevelState
import com.potret.app.coach.SmartFrameAnalyzer
import com.potret.app.coach.SmartFrameSuggestion
import com.potret.app.color.ColorLook
import com.potret.app.color.CubeLut
import com.potret.app.color.CubeLutStore
import com.potret.app.color.StyleAdjustment
import com.potret.app.depth.DepthEngine
import com.potret.app.depth.DepthMap
import com.potret.app.hardware.CameraHardwareProbe
import com.potret.app.hardware.HardwareProbeReport
import com.potret.app.raw.FilmRawSettings
import com.potret.app.update.AppUpdater
import com.potret.app.update.AvailableRelease
import com.potret.app.update.InstallLaunchResult
import com.potret.app.video.AudioMicMode
import com.potret.app.video.CinemaFrameMode
import com.potret.app.video.DualViewLayout
import com.potret.app.video.VideoQuality
import com.potret.app.video.VideoStabilizationMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val Context.potretPrefs by preferencesDataStore(name = "potret_prefs")

data class DepthStudioState(
    val isOpen: Boolean = false,
    val photoUri: Uri? = null,
    val originalBitmap: Bitmap? = null,
    val renderedBitmap: Bitmap? = null,
    val depthMap: DepthMap? = null,
    val isModelReady: Boolean = false,
    val isDownloadingModel: Boolean = false,
    val downloadProgress: Float = 0f,
    val isComputingDepth: Boolean = false,
    val isRenderingBokeh: Boolean = false,
    val isSaving: Boolean = false,
    val focusX: Float = 0.5f,
    val focusY: Float = 0.45f,
    val fStop: Float = 2.8f,
    val showOriginal: Boolean = false,
    val statusMessage: String? = null
)

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val availableRelease: AvailableRelease? = null,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedApkPath: String? = null,
    val statusText: String? = null,
    val bannerDismissed: Boolean = false
)

data class CameraUiState(
    val mode: CaptureMode = CaptureMode.PHOTO,
    val look: ColorLook = ColorLook.AUTHENTIC,
    val customLuts: List<CubeLut> = emptyList(),
    val activeCustomLut: CubeLut? = null,
    val styleAdjustment: StyleAdjustment = StyleAdjustment(),
    val showStylePad: Boolean = false,
    val flashMode: FlashMode = FlashMode.OFF,
    val videoQuality: VideoQuality = VideoQuality.UHD_30,
    val videoStabilization: VideoStabilizationMode = VideoStabilizationMode.SMOOTH,
    val cinemaFrameMode: CinemaFrameMode = CinemaFrameMode.OFF,
    val enableCinemaShutter: Boolean = false,
    val dualViewLayout: DualViewLayout = DualViewLayout.OFF,
    val audioMicMode: AudioMicMode = AudioMicMode.STANDARD,
    val audioLevelL: Float = 0f,
    val audioLevelR: Float = 0f,
    val showVideoDrawer: Boolean = false,
    val enable10BitHlg: Boolean = false,
    val enableXiaomiLog: Boolean = false,
    val enableLogMonitorLut: Boolean = true,
    val enableHardwareHdr: Boolean = false,
    val enableBurstRaw: Boolean = true,
    val enableIdealRaw: Boolean = false,
    val enableFilmRaw: Boolean = false,
    val filmRawSettings: FilmRawSettings = FilmRawSettings(),
    val portraitAperture: PortraitAperture = PortraitAperture.F2_0,
    val isDepthModelReady: Boolean = false,
    val isDownloadingDepthModel: Boolean = false,
    val depthDownloadProgress: Float = 0f,
    val showGrid: Boolean = true,
    val enableSmartFrame: Boolean = true,
    val showFramingGuide: Boolean = false,
    val levelState: LevelState = LevelState(),
    val smartFrame: SmartFrameSuggestion = SmartFrameSuggestion(),
    val showLookDrawer: Boolean = false,
    val showSettingsSheet: Boolean = false,
    val runtime: CameraRuntimeInfo = CameraRuntimeInfo(),
    val recordingElapsedSec: Int = 0,
    val lastPhotoUri: Uri? = null,
    val lastPhotoThumb: Bitmap? = null,
    val lastMediaIsVideo: Boolean = false,
    val showGallery: Boolean = false,
    val recentMedia: List<RecentMediaItem> = emptyList(),
    val shutterFlashTick: Int = 0,
    val toastMessage: String? = null,
    val depthStudio: DepthStudioState = DepthStudioState(),
    val appUpdate: AppUpdateUiState = AppUpdateUiState()
) {
    val activeLookDisplayName: String
        get() = activeCustomLut?.name ?: look.displayName
}

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val keyLook = stringPreferencesKey("active_look")
    private val keyFlash = stringPreferencesKey("flash_mode")
    private val keyGrid = booleanPreferencesKey("show_grid")
    private val keySmartFrame = booleanPreferencesKey("enable_smart_frame")
    private val keyVideoQuality = stringPreferencesKey("video_quality")
    private val keyVideoStab = stringPreferencesKey("video_stabilization")
    private val keyCinemaFrame = stringPreferencesKey("cinema_frame_mode")
    private val keyCinemaShutter = booleanPreferencesKey("enable_cinema_shutter")
    private val keyAudioMic = stringPreferencesKey("audio_mic_mode")
    private val keyHlg10 = booleanPreferencesKey("enable_10bit_hlg")
    private val keyXiaomiLog = booleanPreferencesKey("enable_xiaomi_log")
    private val keyLogMonitorLut = booleanPreferencesKey("enable_log_monitor_lut")
    private val keyHardwareHdr = booleanPreferencesKey("enable_hardware_hdr")
    private val keyBurstRaw = booleanPreferencesKey("enable_burst_raw")
    private val keyIdealRaw = booleanPreferencesKey("enable_ideal_raw")
    private val keyFilmRaw = booleanPreferencesKey("enable_film_raw")
    private val keyHalation = floatPreferencesKey("film_raw_halation")
    private val keyGrain = floatPreferencesKey("film_raw_grain")
    private val keyPortraitAperture = stringPreferencesKey("portrait_aperture")

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    val depthEngine = DepthEngine(appContext)
    private val smartFrameAnalyzer = SmartFrameAnalyzer()
    private val levelSensor = LevelSensor(appContext) { lvl ->
        _uiState.update { it.copy(levelState = lvl) }
    }

    val cameraController: CameraController = CameraController(
        context = appContext,
        depthEngine = depthEngine,
        onRuntimeUpdate = { info ->
            _uiState.update { st ->
                val syncedDual = if (st.mode == CaptureMode.VIDEO && !info.isDualViewActive && st.dualViewLayout != DualViewLayout.OFF) {
                    DualViewLayout.OFF
                } else {
                    st.dualViewLayout
                }
                st.copy(runtime = info, dualViewLayout = syncedDual)
            }
            updateSaliencySamplingFlag()
        },
        onPhotoSaved = { uri ->
            val wasRecording = _uiState.value.runtime.isRecording
            if (wasRecording) {
                showToast("Snapshot saved to DCIM/Potret")
            }
            viewModelScope.launch {
                val thumb = depthEngine.loadBitmapForPreview(uri, maxEdge = 256)
                _uiState.update {
                    it.copy(
                        lastPhotoUri = uri,
                        lastPhotoThumb = thumb,
                        lastMediaIsVideo = false
                    )
                }
            }
        },
        onVideoSaved = { uri ->
            val st = _uiState.value
            val tag = when {
                st.dualViewLayout != DualViewLayout.OFF -> "Dual-View video"
                st.videoQuality.isSlowMo -> "2.5× Slow-Mo video"
                st.videoQuality.isOpenGate -> "4:3 Open-Gate video"
                st.runtime.isXiaomiLogActive -> "10-bit Xiaomi Log video"
                st.enable10BitHlg -> "10-bit HLG10 video"
                else -> "Video"
            }
            showToast("$tag saved to Movies/Potret")
            viewModelScope.launch {
                val item = RecentMediaItem(uri, isVideo = true, dateAddedSec = System.currentTimeMillis() / 1000L, displayName = "Video")
                val thumb = RecentMediaLoader.loadThumbnail(appContext, item, maxEdge = 256)
                _uiState.update {
                    it.copy(
                        lastPhotoUri = uri,
                        lastPhotoThumb = thumb ?: it.lastPhotoThumb,
                        lastMediaIsVideo = true
                    )
                }
            }
        },
        onAudioLevels = { l, r ->
            _uiState.update { it.copy(audioLevelL = l, audioLevelR = r) }
        },
        onFaceEyeDetected = { ex, ey ->
            val st = _uiState.value
            if (st.enableSmartFrame && st.mode != CaptureMode.VIDEO && !st.runtime.isRecording) {
                val suggestion = smartFrameAnalyzer.onFaceDetected(
                    eyeNormX = ex,
                    eyeNormY = ey,
                    isPortraitMode = st.mode == CaptureMode.PORTRAIT,
                    isLevel = st.levelState.isLevel,
                    nowMs = android.os.SystemClock.uptimeMillis()
                )
                _uiState.update { it.copy(smartFrame = suggestion) }
            }
        },
        onError = { msg ->
            showToast(msg)
        }
    )

    val hardwareReport: HardwareProbeReport get() = cameraController.hardwareReport
    val hardwareReportJson: String by lazy { CameraHardwareProbe.toJson(hardwareReport) }

    private var timerJob: Job? = null
    private var bokehRenderJob: Job? = null
    private var toastJob: Job? = null

    init {
        cameraController.renderer.onSaliencyFrame = { bytes, w, h ->
            val st = _uiState.value
            if (st.enableSmartFrame && st.mode != CaptureMode.VIDEO && !st.runtime.isRecording) {
                val suggestion = smartFrameAnalyzer.onSaliencyFrame(
                    rgbaBytes = bytes,
                    w = w,
                    h = h,
                    isPortraitMode = st.mode == CaptureMode.PORTRAIT,
                    isLevel = st.levelState.isLevel,
                    nowMs = android.os.SystemClock.uptimeMillis()
                )
                if (suggestion != null) {
                    _uiState.update { it.copy(smartFrame = suggestion) }
                }
            }
        }
        viewModelScope.launch {
            val prefs = appContext.potretPrefs.data.first()
            val savedLook = ColorLook.fromId(prefs[keyLook])
            val savedFlash = FlashMode.entries.firstOrNull { it.name == prefs[keyFlash] } ?: FlashMode.OFF
            val savedGrid = prefs[keyGrid] ?: true
            val savedSmartFrame = prefs[keySmartFrame] ?: true
            val savedQual = VideoQuality.entries.firstOrNull { it.name == prefs[keyVideoQuality] }
                ?: VideoQuality.UHD_30
            val savedStab = VideoStabilizationMode.entries.firstOrNull { it.name == prefs[keyVideoStab] }
                ?: VideoStabilizationMode.SMOOTH
            val savedCinemaFrame = CinemaFrameMode.entries.firstOrNull { it.name == prefs[keyCinemaFrame] }
                ?: CinemaFrameMode.OFF
            val savedCinemaShutter = prefs[keyCinemaShutter] ?: false
            val savedMic = AudioMicMode.entries.firstOrNull { it.name == prefs[keyAudioMic] }
                ?: AudioMicMode.STANDARD
            val savedHlg10 = prefs[keyHlg10] ?: false
            val savedXiaomiLog = (prefs[keyXiaomiLog] ?: false) && hardwareReport.vendorCapabilities.supportsXiaomiLog
            val savedLogMonitorLut = prefs[keyLogMonitorLut] ?: true
            val savedHardwareHdr = (prefs[keyHardwareHdr] ?: false) &&
                hardwareReport.vendorCapabilities.supportsHardwareVideoHdr
            val savedBurstRaw = prefs[keyBurstRaw] ?: true
            val savedIdealRaw = (prefs[keyIdealRaw] ?: false) && hardwareReport.vendorCapabilities.supportsIdealRaw
            val savedFilmRaw = prefs[keyFilmRaw] ?: false
            val savedHalation = prefs[keyHalation] ?: 0.32f
            val savedGrain = prefs[keyGrain] ?: 0.20f
            val savedPortraitAp = PortraitAperture.entries.firstOrNull { it.name == prefs[keyPortraitAperture] }
                ?: PortraitAperture.F2_0
            val rawSettings = FilmRawSettings(halationStrength = savedHalation, grainStrength = savedGrain)
            val loadedLuts = CubeLutStore.loadAll(appContext)
            val modelReady = depthEngine.isModelReady()

            cameraController.setPortraitAperture(savedPortraitAp)
            cameraController.applyInitialPreferences(
                look = savedLook,
                flash = savedFlash,
                videoQuality = savedQual,
                enable10BitHlg = savedHlg10,
                enableFilmRaw = savedFilmRaw,
                rawSettings = rawSettings,
                stabilization = savedStab,
                cinemaFrame = savedCinemaFrame,
                cinemaShutter = savedCinemaShutter,
                micMode = savedMic,
                enableXiaomiLog = savedXiaomiLog,
                enableLogMonitorLut = savedLogMonitorLut,
                enableHardwareHdr = savedHardwareHdr,
                enableBurstRaw = savedBurstRaw,
                enableIdealRaw = savedIdealRaw
            )

            _uiState.update {
                it.copy(
                    look = savedLook,
                    flashMode = savedFlash,
                    customLuts = loadedLuts,
                    showGrid = savedGrid,
                    enableSmartFrame = savedSmartFrame,
                    videoQuality = savedQual,
                    videoStabilization = savedStab,
                    cinemaFrameMode = savedCinemaFrame,
                    enableCinemaShutter = savedCinemaShutter,
                    audioMicMode = savedMic,
                    enable10BitHlg = savedHlg10,
                    enableXiaomiLog = savedXiaomiLog,
                    enableLogMonitorLut = savedLogMonitorLut,
                    enableHardwareHdr = savedHardwareHdr,
                    enableBurstRaw = savedBurstRaw,
                    enableIdealRaw = savedIdealRaw,
                    enableFilmRaw = savedFilmRaw,
                    filmRawSettings = rawSettings,
                    portraitAperture = savedPortraitAp,
                    isDepthModelReady = modelReady,
                    depthStudio = it.depthStudio.copy(isModelReady = modelReady)
                )
            }
            loadMostRecentPhoto()
            updateSaliencySamplingFlag()
            if (modelReady) {
                viewModelScope.launch { depthEngine.prewarmIfReady() }
            }
            checkForAppUpdates(manual = false)
        }
    }

    fun checkForAppUpdates(manual: Boolean = true) {
        if (_uiState.value.appUpdate.isChecking || _uiState.value.appUpdate.isDownloading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        isChecking = true,
                        statusText = if (manual) "Checking GitHub Releases..." else it.appUpdate.statusText
                    )
                )
            }
            val result = AppUpdater.checkForUpdate()
            if (result.isSuccess) {
                val rel = result.getOrNull()
                _uiState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            isChecking = false,
                            availableRelease = rel,
                            bannerDismissed = if (rel != null && manual) false else it.appUpdate.bannerDismissed,
                            statusText = if (rel != null) {
                                "Update v${rel.versionName} available"
                            } else if (manual) {
                                "You're up to date"
                            } else {
                                null
                            }
                        )
                    )
                }
                if (manual && rel == null) {
                    showToast("Potret is up to date")
                }
            } else {
                _uiState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            isChecking = false,
                            statusText = if (manual) "Update check failed" else null
                        )
                    )
                }
                if (manual) {
                    showToast("Couldn't reach GitHub Releases")
                }
            }
        }
    }

    fun dismissUpdateBanner() {
        _uiState.update { it.copy(appUpdate = it.appUpdate.copy(bannerDismissed = true)) }
    }

    fun downloadAndInstallUpdate() {
        val upd = _uiState.value.appUpdate
        val release = upd.availableRelease ?: return
        if (upd.isDownloading) return

        val existingFile = upd.downloadedApkPath?.let { java.io.File(it) }?.takeIf { it.exists() }
        if (existingFile != null) {
            val res = AppUpdater.launchInstall(appContext, existingFile)
            if (res == InstallLaunchResult.NEEDS_INSTALL_PERMISSION) {
                showToast("Allow installing updates from Potret, then tap Install again")
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    appUpdate = it.appUpdate.copy(
                        isDownloading = true,
                        downloadProgress = 0f,
                        statusText = "Downloading v${release.versionName}..."
                    )
                )
            }
            val result = AppUpdater.downloadUpdateApk(appContext, release) { progress ->
                _uiState.update {
                    it.copy(appUpdate = it.appUpdate.copy(downloadProgress = progress))
                }
            }
            if (result.isSuccess) {
                val apkFile = result.getOrThrow()
                _uiState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            isDownloading = false,
                            downloadProgress = 1f,
                            downloadedApkPath = apkFile.absolutePath,
                            statusText = "Ready to install v${release.versionName}"
                        )
                    )
                }
                val launchRes = AppUpdater.launchInstall(appContext, apkFile)
                if (launchRes == InstallLaunchResult.NEEDS_INSTALL_PERMISSION) {
                    showToast("Allow installing updates from Potret, then tap Install again")
                }
            } else {
                _uiState.update {
                    it.copy(
                        appUpdate = it.appUpdate.copy(
                            isDownloading = false,
                            statusText = "Download failed: ${result.exceptionOrNull()?.message ?: "Check internet"}"
                        )
                    )
                }
                showToast("Update download failed")
            }
        }
    }

    fun startSensors() {
        levelSensor.start()
        updateSaliencySamplingFlag()
    }

    fun stopSensors() {
        levelSensor.stop()
        cameraController.renderer.enableSaliencySampling = false
    }

    fun setEnableSmartFrame(enabled: Boolean) {
        _uiState.update {
            it.copy(
                enableSmartFrame = enabled,
                smartFrame = if (!enabled) SmartFrameSuggestion() else it.smartFrame
            )
        }
        if (!enabled) smartFrameAnalyzer.reset()
        updateSaliencySamplingFlag()
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keySmartFrame] = enabled }
        }
    }

    fun setShowFramingGuide(show: Boolean) {
        _uiState.update { it.copy(showFramingGuide = show) }
    }

    private fun updateSaliencySamplingFlag() {
        val st = _uiState.value
        cameraController.renderer.enableSaliencySampling =
            st.enableSmartFrame && st.mode != CaptureMode.VIDEO && !st.runtime.isRecording && !st.showGallery && !st.depthStudio.isOpen
    }

    fun selectMode(mode: CaptureMode) {
        if (_uiState.value.runtime.isRecording) return
        smartFrameAnalyzer.reset()
        _uiState.update {
            it.copy(
                mode = mode,
                smartFrame = SmartFrameSuggestion(),
                showVideoDrawer = false
            )
        }
        cameraController.setMode(mode)
        updateSaliencySamplingFlag()
    }

    fun selectLook(look: ColorLook) {
        _uiState.update { it.copy(look = look, activeCustomLut = null) }
        cameraController.setLook(look)
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyLook] = look.id }
        }
    }

    fun selectCustomLut(lut: CubeLut) {
        _uiState.update { it.copy(activeCustomLut = lut) }
        cameraController.setCustomLut(lut)
    }

    fun importCubeLut(uri: Uri) {
        importCubeLuts(listOf(uri))
    }

    fun importCubeLuts(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val imported = mutableListOf<CubeLut>()
            var lastError: String? = null
            for (uri in uris) {
                val result = CubeLutStore.importFromUri(appContext, uri)
                if (result.isSuccess) {
                    imported.add(result.getOrThrow())
                } else {
                    lastError = result.exceptionOrNull()?.message
                }
            }
            if (imported.isNotEmpty()) {
                val importedIds = imported.map { it.id }.toSet()
                val updated = imported.reversed() + _uiState.value.customLuts.filterNot { it.id in importedIds }
                val active = imported.last()
                _uiState.update {
                    it.copy(customLuts = updated, activeCustomLut = active)
                }
                cameraController.setCustomLut(active)
                val msg = if (imported.size == 1) {
                    "Imported LUT: ${active.name}"
                } else {
                    "Imported ${imported.size} LUTs"
                }
                showToast(msg)
            } else {
                showToast("LUT import failed: ${lastError ?: "Unsupported file"}")
            }
        }
    }

    fun deleteCustomLut(lut: CubeLut) {
        CubeLutStore.deleteLut(lut)
        val wasActive = _uiState.value.activeCustomLut?.id == lut.id
        _uiState.update { st ->
            st.copy(
                customLuts = st.customLuts.filterNot { it.id == lut.id },
                activeCustomLut = if (wasActive) null else st.activeCustomLut
            )
        }
        if (wasActive) {
            cameraController.setLook(_uiState.value.look)
        }
        showToast("Removed LUT: ${lut.name}")
    }

    fun updateStyleAdjustment(style: StyleAdjustment) {
        _uiState.update { it.copy(styleAdjustment = style) }
        cameraController.setStyleAdjustment(style)
    }

    fun toggleStylePad() {
        _uiState.update { it.copy(showStylePad = !it.showStylePad) }
    }

    fun toggleLookDrawer() {
        _uiState.update {
            val next = !it.showLookDrawer
            it.copy(
                showLookDrawer = next,
                showStylePad = if (!next) false else it.showStylePad,
                showVideoDrawer = if (next) false else it.showVideoDrawer
            )
        }
    }

    fun closeLookDrawer() {
        if (_uiState.value.showLookDrawer) {
            _uiState.update { it.copy(showLookDrawer = false, showStylePad = false) }
        }
    }

    fun toggleVideoDrawer() {
        if (_uiState.value.runtime.isRecording) return
        _uiState.update {
            val next = !it.showVideoDrawer
            it.copy(
                showVideoDrawer = next,
                showLookDrawer = if (next) false else it.showLookDrawer,
                showStylePad = if (next) false else it.showStylePad
            )
        }
    }

    fun closeVideoDrawer() {
        if (_uiState.value.showVideoDrawer) {
            _uiState.update { it.copy(showVideoDrawer = false) }
        }
    }

    fun cycleFlashMode() {
        val next = when (_uiState.value.flashMode) {
            FlashMode.OFF -> FlashMode.AUTO
            FlashMode.AUTO -> FlashMode.ON
            FlashMode.ON -> FlashMode.OFF
        }
        _uiState.update { it.copy(flashMode = next) }
        cameraController.setFlashMode(next)
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyFlash] = next.name }
        }
    }

    fun selectVideoQuality(quality: VideoQuality) {
        if (_uiState.value.runtime.isRecording) return
        val clearDual = quality.isSlowMo && _uiState.value.dualViewLayout != DualViewLayout.OFF
        _uiState.update {
            it.copy(
                videoQuality = quality,
                dualViewLayout = if (clearDual) DualViewLayout.OFF else it.dualViewLayout
            )
        }
        cameraController.setVideoQuality(quality)
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyVideoQuality] = quality.name }
        }
    }

    fun setVideoStabilization(mode: VideoStabilizationMode) {
        _uiState.update { it.copy(videoStabilization = mode) }
        cameraController.setVideoStabilization(mode)
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyVideoStab] = mode.name }
        }
    }

    fun setCinemaFrameMode(mode: CinemaFrameMode) {
        _uiState.update { it.copy(cinemaFrameMode = mode) }
        cameraController.setCinemaFrameMode(mode)
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyCinemaFrame] = mode.name }
        }
    }

    fun toggleCinemaShutter() {
        val next = !_uiState.value.enableCinemaShutter
        _uiState.update { it.copy(enableCinemaShutter = next) }
        cameraController.setEnableCinemaShutter(next)
        showToast(if (next) "180° Cinema Shutter active when light allows" else "Auto shutter restored")
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyCinemaShutter] = next }
        }
    }

    fun setAudioMicMode(mode: AudioMicMode) {
        _uiState.update { it.copy(audioMicMode = mode) }
        cameraController.setAudioMicMode(mode)
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyAudioMic] = mode.name }
        }
    }

    fun setDualViewLayout(layout: DualViewLayout) {
        if (_uiState.value.runtime.isRecording) return
        if (layout != DualViewLayout.OFF && !hardwareReport.supportsConcurrentDualView) {
            showToast("Dual-View not supported on this device")
            return
        }
        val switchOutOfSlowMo = layout != DualViewLayout.OFF && _uiState.value.videoQuality.isSlowMo
        _uiState.update {
            it.copy(
                dualViewLayout = layout,
                videoQuality = if (switchOutOfSlowMo) VideoQuality.UHD_30 else it.videoQuality
            )
        }
        cameraController.setDualViewLayout(layout)
    }

    fun toggleDualViewSwap() {
        cameraController.toggleDualViewSwap()
    }

    fun toggle10BitHlg() {
        if (_uiState.value.runtime.isRecording) return
        val next = !_uiState.value.enable10BitHlg
        _uiState.update {
            it.copy(
                enable10BitHlg = next,
                enableXiaomiLog = if (!next) false else it.enableXiaomiLog
            )
        }
        if (!next) cameraController.setEnableXiaomiLog(false)
        cameraController.setEnable10BitHlg(next)
        showToast(if (next) "10-bit HLG10 Video enabled" else "Standard 8-bit Video enabled")
        viewModelScope.launch {
            appContext.potretPrefs.edit {
                it[keyHlg10] = next
                if (!next) it[keyXiaomiLog] = false
            }
        }
    }

    fun cycleVideoColorProfile() {
        if (_uiState.value.runtime.isRecording) return
        val st = _uiState.value
        val canLog = hardwareReport.vendorCapabilities.supportsXiaomiLog && !st.runtime.isFrontCamera
        when {
            !st.enable10BitHlg && !st.enableXiaomiLog -> {
                _uiState.update { it.copy(enable10BitHlg = true, enableXiaomiLog = false) }
                cameraController.setEnableXiaomiLog(false)
                cameraController.setEnable10BitHlg(true)
                showToast("10-bit HLG10 Video enabled")
                viewModelScope.launch {
                    appContext.potretPrefs.edit {
                        it[keyHlg10] = true
                        it[keyXiaomiLog] = false
                    }
                }
            }
            st.enable10BitHlg && !st.enableXiaomiLog && canLog -> {
                _uiState.update { it.copy(enable10BitHlg = true, enableXiaomiLog = true) }
                cameraController.setEnable10BitHlg(true)
                cameraController.setEnableXiaomiLog(true)
                showToast(
                    if (st.enableLogMonitorLut) "10-bit Xiaomi Log + Live Monitor LUT" else "10-bit Xiaomi Log (Flat)"
                )
                viewModelScope.launch {
                    appContext.potretPrefs.edit {
                        it[keyHlg10] = true
                        it[keyXiaomiLog] = true
                    }
                }
            }
            else -> {
                _uiState.update { it.copy(enable10BitHlg = false, enableXiaomiLog = false) }
                cameraController.setEnableXiaomiLog(false)
                cameraController.setEnable10BitHlg(false)
                showToast("Standard 8-bit Video enabled")
                viewModelScope.launch {
                    appContext.potretPrefs.edit {
                        it[keyHlg10] = false
                        it[keyXiaomiLog] = false
                    }
                }
            }
        }
    }

    fun toggleXiaomiLog() {
        if (_uiState.value.runtime.isRecording) return
        if (!hardwareReport.vendorCapabilities.supportsXiaomiLog) return
        val next = !_uiState.value.enableXiaomiLog
        _uiState.update {
            it.copy(
                enableXiaomiLog = next,
                enable10BitHlg = if (next) true else it.enable10BitHlg
            )
        }
        if (next) cameraController.setEnable10BitHlg(true)
        cameraController.setEnableXiaomiLog(next)
        showToast(
            if (next) "10-bit Xiaomi Log enabled (clean flat file + live LUT monitor)"
            else "Xiaomi Log disabled"
        )
        viewModelScope.launch {
            appContext.potretPrefs.edit {
                it[keyXiaomiLog] = next
                if (next) it[keyHlg10] = true
            }
        }
    }

    fun toggleLogMonitorLut() {
        val next = !_uiState.value.enableLogMonitorLut
        _uiState.update { it.copy(enableLogMonitorLut = next) }
        cameraController.setEnableLogMonitorLut(next)
        showToast(if (next) "Live Monitoring LUT on (recording stays flat Log)" else "Viewing raw flat Xiaomi Log")
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyLogMonitorLut] = next }
        }
    }

    fun toggleHardwareHdr() {
        if (_uiState.value.runtime.isRecording) return
        val next = !_uiState.value.enableHardwareHdr
        _uiState.update {
            it.copy(
                enableHardwareHdr = next,
                enable10BitHlg = if (next) true else it.enable10BitHlg,
                enableXiaomiLog = if (next) false else it.enableXiaomiLog
            )
        }
        if (next) {
            cameraController.setEnableXiaomiLog(false)
            cameraController.setEnable10BitHlg(true)
        }
        cameraController.setEnableHardwareHdr(next)
        showToast(if (next) "Hardware Video HDR (10-bit HLG10) enabled" else "Hardware Video HDR disabled")
        viewModelScope.launch {
            appContext.potretPrefs.edit {
                it[keyHardwareHdr] = next
                if (next) {
                    it[keyHlg10] = true
                    it[keyXiaomiLog] = false
                }
            }
        }
    }

    fun toggleBurstRaw() {
        val next = !_uiState.value.enableBurstRaw
        _uiState.update { it.copy(enableBurstRaw = next) }
        cameraController.setEnableBurstRaw(next)
        showToast(if (next) "4-Frame Burst RAW (HDR+) enabled" else "Single-frame Film RAW enabled")
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyBurstRaw] = next }
        }
    }

    fun toggleIdealRaw() {
        if (_uiState.value.runtime.isRecording) return
        if (!hardwareReport.vendorCapabilities.supportsIdealRaw) return
        val next = !_uiState.value.enableIdealRaw
        _uiState.update { it.copy(enableIdealRaw = next) }
        cameraController.setEnableIdealRaw(next)
        showToast(if (next) "Spectra Ideal RAW enabled" else "Standard sensor RAW restored")
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyIdealRaw] = next }
        }
    }

    fun toggleFilmRaw() {
        if (_uiState.value.runtime.isRecording) return
        val next = !_uiState.value.enableFilmRaw
        _uiState.update { it.copy(enableFilmRaw = next) }
        cameraController.setEnableFilmRaw(next)
        showToast(if (next) "Film RAW (AgX + Halation) enabled" else "Standard instant photo enabled")
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyFilmRaw] = next }
        }
    }

    fun updateFilmRawSettings(halation: Float, grain: Float) {
        val updated = FilmRawSettings(
            halationStrength = halation.coerceIn(0f, 1f),
            grainStrength = grain.coerceIn(0f, 1f)
        )
        _uiState.update { it.copy(filmRawSettings = updated) }
        cameraController.setFilmRawSettings(updated)
        viewModelScope.launch {
            appContext.potretPrefs.edit {
                it[keyHalation] = updated.halationStrength
                it[keyGrain] = updated.grainStrength
            }
        }
    }

    fun setShowGrid(show: Boolean) {
        _uiState.update { it.copy(showGrid = show) }
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyGrid] = show }
        }
    }

    fun setSettingsSheetOpen(open: Boolean) {
        _uiState.update { it.copy(showSettingsSheet = open) }
    }

    fun cyclePortraitAperture() {
        val list = PortraitAperture.entries
        val next = list[(list.indexOf(_uiState.value.portraitAperture) + 1) % list.size]
        _uiState.update { it.copy(portraitAperture = next) }
        cameraController.setPortraitAperture(next)
        viewModelScope.launch {
            appContext.potretPrefs.edit { it[keyPortraitAperture] = next.name }
        }
    }

    fun onShutterPressed(hasAudioPermission: Boolean) {
        val state = _uiState.value
        if (state.mode == CaptureMode.PHOTO || state.mode == CaptureMode.PORTRAIT) {
            if (state.mode == CaptureMode.PORTRAIT && !depthEngine.isModelReady()) {
                showToast("Tap 'Enable Portrait AI' above for background blur")
            }
            _uiState.update { it.copy(shutterFlashTick = it.shutterFlashTick + 1) }
            cameraController.capturePhoto()
        } else {
            if (state.runtime.isRecording) {
                stopRecordingTimer()
                cameraController.stopVideoRecording()
                _uiState.update { it.copy(audioLevelL = 0f, audioLevelR = 0f) }
            } else {
                _uiState.update { it.copy(showVideoDrawer = false, showLookDrawer = false, showStylePad = false) }
                cameraController.startVideoRecording(includeAudio = hasAudioPermission)
                startRecordingTimer()
            }
        }
    }

    fun togglePauseRecording() {
        if (!_uiState.value.runtime.isRecording) return
        cameraController.togglePauseVideoRecording()
    }

    fun captureVideoSnapshot() {
        if (!_uiState.value.runtime.isRecording) return
        _uiState.update { it.copy(shutterFlashTick = it.shutterFlashTick + 1) }
        cameraController.captureVideoSnapshot()
    }

    fun animateZoomTo(ratio: Float) {
        cameraController.animateZoomTo(ratio)
    }

    fun setZoomContinuous(ratio: Float) {
        cameraController.setZoomImmediate(ratio)
    }

    fun focusAt(normX: Float, normY: Float) {
        cameraController.focusAt(normX, normY)
    }

    fun lockAeAfAt(normX: Float, normY: Float) {
        cameraController.lockAeAfAt(normX, normY)
    }

    fun unlockAeAf() {
        cameraController.unlockAeAf()
    }

    fun setExposureCompensation(evIndex: Int) {
        cameraController.setExposureCompensation(evIndex)
    }

    fun toggleFrontBack() {
        cameraController.toggleFrontBack()
    }

    fun openGallery() {
        viewModelScope.launch {
            val media = RecentMediaLoader.loadRecentPotretMedia(appContext)
            if (media.isEmpty()) {
                showToast("No recent shots yet")
                return@launch
            }
            _uiState.update {
                it.copy(
                    recentMedia = media,
                    showGallery = true
                )
            }
        }
    }

    fun closeGallery() {
        _uiState.update { it.copy(showGallery = false) }
    }

    fun openDepthStudio(uri: Uri? = _uiState.value.lastPhotoUri) {
        if (uri == null) {
            showToast("Take a photo first to adjust depth")
            return
        }
        viewModelScope.launch {
            val preview = depthEngine.loadBitmapForPreview(uri, maxEdge = 1280)
            if (preview == null) {
                showToast("Could not load photo")
                return@launch
            }
            val modelReady = depthEngine.isModelReady()
            _uiState.update {
                it.copy(
                    depthStudio = DepthStudioState(
                        isOpen = true,
                        photoUri = uri,
                        originalBitmap = preview,
                        renderedBitmap = preview,
                        isModelReady = modelReady,
                        focusX = 0.5f,
                        focusY = 0.45f,
                        fStop = 2.8f
                    )
                )
            }
            if (modelReady) {
                computeDepthForCurrentPhoto()
            }
        }
    }

    fun closeDepthStudio() {
        bokehRenderJob?.cancel()
        _uiState.update {
            it.copy(depthStudio = DepthStudioState(isModelReady = depthEngine.isModelReady()))
        }
    }

    fun downloadDepthModel() {
        if (_uiState.value.isDownloadingDepthModel || _uiState.value.depthStudio.isDownloadingModel) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingDepthModel = true,
                    depthDownloadProgress = 0f,
                    depthStudio = it.depthStudio.copy(
                        isDownloadingModel = true,
                        downloadProgress = 0f,
                        statusMessage = "Downloading Depth Anything V2 (~25 MB)..."
                    )
                )
            }
            val result = depthEngine.downloadModel { progress ->
                _uiState.update {
                    it.copy(
                        depthDownloadProgress = progress,
                        depthStudio = it.depthStudio.copy(downloadProgress = progress)
                    )
                }
            }
            if (result.isSuccess) {
                _uiState.update {
                    it.copy(
                        isDownloadingDepthModel = false,
                        isDepthModelReady = true,
                        depthDownloadProgress = 1f,
                        depthStudio = it.depthStudio.copy(
                            isDownloadingModel = false,
                            isModelReady = true,
                            statusMessage = null
                        )
                    )
                }
                if (_uiState.value.depthStudio.isOpen) {
                    computeDepthForCurrentPhoto()
                } else {
                    showToast("Portrait AI ready!")
                }
            } else {
                _uiState.update {
                    it.copy(
                        isDownloadingDepthModel = false,
                        depthStudio = it.depthStudio.copy(
                            isDownloadingModel = false,
                            statusMessage = "Download failed: ${result.exceptionOrNull()?.message ?: "Check internet"}"
                        )
                    )
                }
                showToast("Download failed — check internet")
            }
        }
    }

    private fun computeDepthForCurrentPhoto() {
        val original = _uiState.value.depthStudio.originalBitmap ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    depthStudio = it.depthStudio.copy(
                        isComputingDepth = true,
                        statusMessage = "Mapping depth on-device..."
                    )
                )
            }
            val depthResult = runCatching { depthEngine.estimateDepth(original) }
            if (depthResult.isSuccess) {
                val map = depthResult.getOrThrow()
                _uiState.update {
                    it.copy(
                        depthStudio = it.depthStudio.copy(
                            depthMap = map,
                            isComputingDepth = false,
                            statusMessage = null
                        )
                    )
                }
                rerenderDepthPreview()
            } else {
                _uiState.update {
                    it.copy(
                        depthStudio = it.depthStudio.copy(
                            isComputingDepth = false,
                            statusMessage = "Depth error: ${depthResult.exceptionOrNull()?.message}"
                        )
                    )
                }
            }
        }
    }

    fun updateDepthFocus(normX: Float, normY: Float) {
        _uiState.update {
            it.copy(
                depthStudio = it.depthStudio.copy(
                    focusX = normX.coerceIn(0.02f, 0.98f),
                    focusY = normY.coerceIn(0.02f, 0.98f),
                    showOriginal = false
                )
            )
        }
        rerenderDepthPreview()
    }

    fun updateDepthFStop(fStop: Float) {
        _uiState.update {
            it.copy(
                depthStudio = it.depthStudio.copy(
                    fStop = fStop.coerceIn(1.4f, 16.0f),
                    showOriginal = false
                )
            )
        }
        rerenderDepthPreview()
    }

    fun setShowOriginalDepth(show: Boolean) {
        _uiState.update { it.copy(depthStudio = it.depthStudio.copy(showOriginal = show)) }
    }

    fun saveDepthEditedCopy() {
        val studio = _uiState.value.depthStudio
        val uri = studio.photoUri ?: return
        val depthMap = studio.depthMap ?: return
        if (studio.isSaving) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(depthStudio = it.depthStudio.copy(isSaving = true, statusMessage = "Rendering full-res portrait..."))
            }
            val fullBitmap = depthEngine.loadBitmapForPreview(uri, maxEdge = 2560) ?: studio.originalBitmap
            if (fullBitmap != null) {
                val rendered = depthEngine.renderDepthOfField(
                    source = fullBitmap,
                    depthMap = depthMap,
                    focusNormX = studio.focusX,
                    focusNormY = studio.focusY,
                    fStop = studio.fStop
                )
                val savedUri = depthEngine.saveEditedCopy(rendered, sourceUri = uri, fStop = studio.fStop)
                if (fullBitmap !== studio.originalBitmap) fullBitmap.recycle()
                rendered.recycle()

                if (savedUri != null) {
                    val thumb = depthEngine.loadBitmapForPreview(savedUri, maxEdge = 256)
                    _uiState.update {
                        it.copy(
                            lastPhotoUri = savedUri,
                            lastPhotoThumb = thumb,
                            depthStudio = it.depthStudio.copy(
                                isSaving = false,
                                statusMessage = "Saved portrait copy to DCIM/Potret"
                            )
                        )
                    }
                    return@launch
                }
            }
            _uiState.update {
                it.copy(depthStudio = it.depthStudio.copy(isSaving = false, statusMessage = "Save failed"))
            }
        }
    }

    private fun rerenderDepthPreview() {
        val studio = _uiState.value.depthStudio
        val original = studio.originalBitmap ?: return
        val depthMap = studio.depthMap ?: return

        bokehRenderJob?.cancel()
        bokehRenderJob = viewModelScope.launch {
            _uiState.update { it.copy(depthStudio = it.depthStudio.copy(isRenderingBokeh = true)) }
            val result = depthEngine.renderDepthOfField(
                source = original,
                depthMap = depthMap,
                focusNormX = studio.focusX,
                focusNormY = studio.focusY,
                fStop = studio.fStop
            )
            _uiState.update {
                it.copy(
                    depthStudio = it.depthStudio.copy(
                        renderedBitmap = result,
                        isRenderingBokeh = false
                    )
                )
            }
        }
    }

    private fun startRecordingTimer() {
        timerJob?.cancel()
        _uiState.update { it.copy(recordingElapsedSec = 0) }
        timerJob = viewModelScope.launch {
            var activeMs = 0L
            while (true) {
                delay(100L)
                if (!_uiState.value.runtime.isRecordingPaused) {
                    activeMs += 100L
                    val secs = (activeMs / 1000L).toInt()
                    if (secs != _uiState.value.recordingElapsedSec) {
                        _uiState.update { it.copy(recordingElapsedSec = secs) }
                    }
                }
            }
        }
    }

    private fun stopRecordingTimer() {
        timerJob?.cancel()
        timerJob = null
        _uiState.update { it.copy(recordingElapsedSec = 0) }
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = message) }
        toastJob = viewModelScope.launch {
            delay(2400L)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    private fun loadMostRecentPhoto() {
        viewModelScope.launch(Dispatchers.IO) {
            val media = RecentMediaLoader.loadRecentPotretMedia(appContext, limit = 1)
            val latest = media.firstOrNull() ?: return@launch
            val thumb = RecentMediaLoader.loadThumbnail(appContext, latest, maxEdge = 256)
            _uiState.update {
                it.copy(
                    lastPhotoUri = latest.uri,
                    lastPhotoThumb = thumb,
                    lastMediaIsVideo = latest.isVideo
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        levelSensor.stop()
        cameraController.release()
        depthEngine.close()
    }
}
