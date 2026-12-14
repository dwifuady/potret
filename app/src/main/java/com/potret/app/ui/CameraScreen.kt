package com.potret.app.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.potret.app.BuildConfig
import com.potret.app.camera.CaptureMode
import com.potret.app.camera.FlashMode
import com.potret.app.coach.LevelState
import com.potret.app.coach.SmartFrameSuggestion
import com.potret.app.color.ColorLook
import com.potret.app.color.StyleAdjustment
import com.potret.app.gl.ViewfinderGeometry
import com.potret.app.hardware.LensPreset
import com.potret.app.ui.theme.PotretColors
import com.potret.app.video.AudioMicMode
import com.potret.app.video.CinemaFrameMode
import com.potret.app.video.DualViewLayout
import com.potret.app.video.VideoQuality
import com.potret.app.video.VideoStabilizationMode
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    hasAudioPermission: Boolean
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboardManager.current

    val lutPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importCubeLuts(uris)
        }
    }

    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var showFocusUi by remember { mutableStateOf(false) }
    var focusTick by remember { mutableIntStateOf(0) }

    var isZoomWheelOpen by remember { mutableStateOf(false) }
    var zoomWheelInteractTick by remember { mutableIntStateOf(0) }

    BackHandler(
        enabled = state.depthStudio.isOpen || state.showGallery || state.showFramingGuide || state.showLookDrawer || state.showVideoDrawer || isZoomWheelOpen
    ) {
        when {
            state.depthStudio.isOpen -> viewModel.closeDepthStudio()
            state.showGallery -> viewModel.closeGallery()
            state.showFramingGuide -> viewModel.setShowFramingGuide(false)
            state.showVideoDrawer -> viewModel.closeVideoDrawer()
            state.showLookDrawer -> viewModel.closeLookDrawer()
            isZoomWheelOpen -> isZoomWheelOpen = false
        }
    }

    var prevBestShot by remember { mutableStateOf(false) }
    LaunchedEffect(state.smartFrame.isAligned) {
        if (state.smartFrame.isAligned && !prevBestShot && state.enableSmartFrame && state.mode != CaptureMode.VIDEO) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        prevBestShot = state.smartFrame.isAligned
    }

    var prevLevelSnap by remember { mutableStateOf(true) }
    LaunchedEffect(state.levelState.isLevel, state.levelState.showHorizonBar, state.levelState.isTopDownLevel) {
        val snapped = (state.levelState.showHorizonBar && state.levelState.isLevel) ||
            (state.levelState.isTopDown && state.levelState.isTopDownLevel)
        if (snapped && !prevLevelSnap && !state.runtime.isRecording) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        prevLevelSnap = snapped
    }

    LaunchedEffect(isZoomWheelOpen, zoomWheelInteractTick) {
        if (isZoomWheelOpen) {
            delay(3600L)
            isZoomWheelOpen = false
        }
    }

    val targetIconRotation = when (state.runtime.deviceRotationDegrees) {
        90 -> -90f
        270 -> 90f
        180 -> 180f
        else -> 0f
    }
    val iconRotation by animateFloatAsState(
        targetValue = targetIconRotation,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "uiIconRotation"
    )

    var showShutterBlink by remember { mutableStateOf(false) }
    LaunchedEffect(state.shutterFlashTick) {
        if (state.shutterFlashTick > 0) {
            showShutterBlink = true
            delay(75L)
            showShutterBlink = false
        }
    }

    LaunchedEffect(focusTick) {
        if (focusTick > 0) {
            showFocusUi = true
            delay(2600L)
            showFocusUi = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PotretColors.Obsidian)
    ) {
        val isFull9x16Video = ViewfinderGeometry.isFull9x16Video(
            mode = state.mode,
            isOpenGate = state.videoQuality.isOpenGate,
            dualViewLayout = state.dualViewLayout
        )
        val viewfinderAspect = ViewfinderGeometry.viewfinderAspectRatio(
            mode = state.mode,
            isOpenGate = state.videoQuality.isOpenGate,
            dualViewLayout = state.dualViewLayout
        )
        val viewfinderTopBias = if (isFull9x16Video) 0.dp else 72.dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(if (isFull9x16Video) Alignment.Center else Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = viewfinderTopBias)
                .aspectRatio(viewfinderAspect)
                .clip(RoundedCornerShape(if (isFull9x16Video) 0.dp else 6.dp))
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoomChange, _ ->
                        if (abs(zoomChange - 1f) > 0.004f) {
                            val current = viewModel.uiState.value.runtime.zoomRatio
                            viewModel.setZoomContinuous(current * zoomChange)
                            if (!viewModel.uiState.value.runtime.isFrontCamera) {
                                isZoomWheelOpen = true
                                zoomWheelInteractTick++
                            }
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { offset ->
                            viewModel.closeLookDrawer()
                            viewModel.closeVideoDrawer()
                            isZoomWheelOpen = false
                            val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                            val stNow = viewModel.uiState.value
                            if (stNow.mode == CaptureMode.VIDEO && stNow.dualViewLayout == DualViewLayout.PIP) {
                                val pipRect = ViewfinderGeometry.pipNormalizedPreviewRect(
                                    viewfinderWidth = size.width.toFloat(),
                                    viewfinderHeight = size.height.toFloat()
                                )
                                if (pipRect.contains(nx, ny)) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleDualViewSwap()
                                    return@detectTapGestures
                                }
                            }
                            focusPoint = offset
                            focusTick++
                            viewModel.focusAt(nx, ny)
                        },
                        onLongPress = { offset ->
                            viewModel.closeLookDrawer()
                            viewModel.closeVideoDrawer()
                            isZoomWheelOpen = false
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            focusPoint = offset
                            focusTick++
                            val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                            viewModel.lockAeAfAt(nx, ny)
                        }
                    )
                }
                .pointerInput(showFocusUi) {
                    if (showFocusUi) {
                        detectVerticalDragGestures { _, dragAmount ->
                            focusTick++
                            val curEv = viewModel.uiState.value.runtime.evIndex
                            val step = (-dragAmount / 18f).roundToInt()
                            if (step != 0) {
                                viewModel.setExposureCompensation(curEv + step)
                            }
                        }
                    }
                }
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                viewModel.cameraController.renderer.attachPreviewSurface(
                                    holder.surface,
                                    width.coerceAtLeast(1080),
                                    height.coerceAtLeast(1920)
                                )
                            }

                            override fun surfaceChanged(
                                holder: SurfaceHolder,
                                format: Int,
                                width: Int,
                                height: Int
                            ) {
                                viewModel.cameraController.renderer.updatePreviewSize(width, height)
                            }

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                viewModel.cameraController.renderer.detachPreviewSurface()
                            }
                        })
                    }
                }
            )

            if (state.showGrid) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val lineColor = Color.White.copy(alpha = 0.14f)
                    val stroke = 0.75.dp.toPx()
                    drawLine(lineColor, Offset(size.width / 3f, 0f), Offset(size.width / 3f, size.height), stroke)
                    drawLine(lineColor, Offset(size.width * 2f / 3f, 0f), Offset(size.width * 2f / 3f, size.height), stroke)
                    drawLine(lineColor, Offset(0f, size.height / 3f), Offset(size.width, size.height / 3f), stroke)
                    drawLine(lineColor, Offset(0f, size.height * 2f / 3f), Offset(size.width, size.height * 2f / 3f), stroke)
                }
            }

            if (state.mode == CaptureMode.VIDEO && state.cinemaFrameMode == CinemaFrameMode.GUIDES && state.dualViewLayout == DualViewLayout.OFF) {
                CinemaGuidesOverlay(deviceRotationDeg = state.runtime.deviceRotationDegrees)
            }

            if (!state.runtime.isRecording) {
                CompositionCoachOverlay(
                    levelState = state.levelState,
                    smartFrame = state.smartFrame,
                    showSmartFrame = state.enableSmartFrame && state.mode != CaptureMode.VIDEO && !state.showLookDrawer
                )
            }

            val pt = focusPoint
            if ((showFocusUi || state.runtime.isAeAfLocked) && pt != null) {
                FocusReticleOverlay(
                    center = pt,
                    evIndex = state.runtime.evIndex,
                    isLocked = state.runtime.isAeAfLocked
                )
            }

            if (showShutterBlink) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.55f))
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(145.dp)
                .background(
                    Brush.verticalGradient(listOf(Color(0xA80A0A0B), Color.Transparent))
                )
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isZoomWheelOpen) 330.dp else 265.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC0A0A0B), Color(0xF60A0A0B)))
                )
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(PotretColors.PillBg)
                        .border(
                            width = 1.dp,
                            color = if (state.showLookDrawer) PotretColors.WarmWhite.copy(alpha = 0.45f) else PotretColors.PillBorder,
                            shape = RoundedCornerShape(22.dp)
                        )
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.toggleLookDrawer()
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    val dotColor = if (state.activeCustomLut != null) {
                        PotretColors.FocusGold
                    } else {
                        Color(state.look.badgeColorHex)
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = state.activeLookDisplayName,
                        color = PotretColors.WarmWhite,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.3.sp
                    )
                    if (!state.styleAdjustment.isNeutral) {
                        Text(
                            text = "•",
                            color = PotretColors.FocusGold,
                            fontSize = 13.sp
                        )
                    }
                }

                if (state.runtime.isRecording) {
                    val mins = state.recordingElapsedSec / 60
                    val secs = state.recordingElapsedSec % 60
                    val isPaused = state.runtime.isRecordingPaused
                    val showAudioMeter = !state.videoQuality.isSlowMo && state.audioMicMode != AudioMicMode.MUTED && hasAudioPermission
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (isPaused) Color(0xE026262C) else PotretColors.LeicaRed)
                            .then(
                                if (isPaused) {
                                    Modifier.border(1.dp, PotretColors.FocusGold.copy(alpha = 0.7f), RoundedCornerShape(18.dp))
                                } else {
                                    Modifier
                                }
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isPaused) {
                            Text(
                                text = "PAUSED",
                                color = PotretColors.FocusGold,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(PotretColors.WarmWhite)
                            )
                        }
                        Text(
                            text = "%02d:%02d".format(mins, secs),
                            color = PotretColors.WarmWhite,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (state.videoQuality.isSlowMo) {
                            Text(
                                text = "2.5×",
                                color = PotretColors.WarmWhite.copy(alpha = 0.9f),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        } else if (state.runtime.isXiaomiLogActive) {
                            Text(
                                text = "LOG10",
                                color = PotretColors.FocusGold,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        } else if (state.runtime.is10BitHlgActive) {
                            Text(
                                text = "10B",
                                color = PotretColors.WarmWhite.copy(alpha = 0.85f),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (state.runtime.isCinemaShutterLocked) {
                            Text(
                                text = "180°",
                                color = PotretColors.FocusGold,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (showAudioMeter && !isPaused) {
                            StereoAudioMeter(
                                levelL = state.audioLevelL,
                                levelR = state.audioLevelR
                            )
                        }
                    }
                } else if (state.mode == CaptureMode.VIDEO) {
                    val videoSummaryLabel = when {
                        state.dualViewLayout != DualViewLayout.OFF -> "DUAL ${state.dualViewLayout.label}"
                        else -> state.videoQuality.shortLabel
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (state.showVideoDrawer || state.dualViewLayout != DualViewLayout.OFF) Color(0xE026262C) else PotretColors.PillBg)
                                .border(
                                    1.dp,
                                    if (state.showVideoDrawer || state.dualViewLayout != DualViewLayout.OFF) PotretColors.FocusGold.copy(alpha = 0.65f) else PotretColors.PillBorder,
                                    RoundedCornerShape(18.dp)
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleVideoDrawer()
                                }
                                .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = videoSummaryLabel,
                                color = if (state.dualViewLayout != DualViewLayout.OFF) PotretColors.FocusGold else PotretColors.WarmWhite,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium
                            )
                            if (state.runtime.isCinemaShutterLocked) {
                                Text(
                                    text = "•180°",
                                    color = PotretColors.FocusGold,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = "Video Options",
                                tint = PotretColors.MutedText,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        if (viewModel.hardwareReport.supportsRear10BitHlg && state.dualViewLayout == DualViewLayout.OFF && !state.videoQuality.isSlowMo) {
                            val isLog = state.enableXiaomiLog && viewModel.hardwareReport.vendorCapabilities.supportsXiaomiLog && !state.runtime.isFrontCamera
                            val isTenBit = isLog || state.enable10BitHlg
                            val badgeText = when {
                                isLog -> "LOG 10B"
                                state.enable10BitHlg -> "HLG10"
                                else -> "8-BIT"
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (isTenBit) Color(0xD9F3C65F) else PotretColors.PillBg)
                                    .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(18.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewModel.cycleVideoColorProfile()
                                    }
                                    .padding(horizontal = 9.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = badgeText,
                                    color = if (isTenBit) PotretColors.Obsidian else PotretColors.MutedText,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                } else if (state.mode == CaptureMode.PORTRAIT) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xE026262C))
                                .border(1.dp, PotretColors.FocusGold.copy(alpha = 0.65f), RoundedCornerShape(18.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.cyclePortraitAperture()
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = state.portraitAperture.label,
                                color = PotretColors.FocusGold,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (state.enableFilmRaw) Color(0xE0F3C65F) else PotretColors.PillBg)
                                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(18.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.toggleFilmRaw()
                                }
                                .padding(horizontal = 9.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = if (state.enableFilmRaw) "RAW" else "STD",
                                color = if (state.enableFilmRaw) PotretColors.Obsidian else PotretColors.MutedText,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (state.enableFilmRaw) Color(0xE0F3C65F) else PotretColors.PillBg)
                            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(18.dp))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggleFilmRaw()
                            }
                            .padding(horizontal = 11.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = if (state.enableFilmRaw) "FILM RAW" else "STD",
                            color = if (state.enableFilmRaw) PotretColors.Obsidian else PotretColors.MutedText,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.cycleFlashMode()
                        },
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(PotretColors.PillBg)
                            .border(1.dp, PotretColors.PillBorder, CircleShape)
                    ) {
                        val flashIcon = when (state.flashMode) {
                            FlashMode.AUTO -> Icons.Rounded.FlashAuto
                            FlashMode.ON -> Icons.Rounded.FlashOn
                            FlashMode.OFF -> Icons.Rounded.FlashOff
                        }
                        Icon(
                            imageVector = flashIcon,
                            contentDescription = "Flash",
                            tint = if (state.flashMode == FlashMode.ON) PotretColors.FocusGold else PotretColors.WarmWhite,
                            modifier = Modifier.size(19.dp).rotate(iconRotation)
                        )
                    }

                    if (!state.runtime.isRecording) {
                        Box {
                            IconButton(
                                onClick = { viewModel.setSettingsSheetOpen(true) },
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(PotretColors.PillBg)
                                    .border(1.dp, PotretColors.PillBorder, CircleShape)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = "Settings",
                                    tint = PotretColors.WarmWhite,
                                    modifier = Modifier.size(19.dp).rotate(iconRotation)
                                )
                            }
                            if (state.appUpdate.availableRelease != null) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .align(Alignment.TopEnd)
                                        .clip(CircleShape)
                                        .background(PotretColors.FocusGold)
                                        .border(1.5.dp, PotretColors.Obsidian, CircleShape)
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = state.showVideoDrawer && state.mode == CaptureMode.VIDEO && !state.runtime.isRecording,
                enter = fadeIn() + slideInVertically { -it / 3 },
                exit = fadeOut() + slideOutVertically { -it / 3 }
            ) {
                VideoProDrawer(
                    selectedQuality = state.videoQuality,
                    supportsDualView = viewModel.hardwareReport.supportsConcurrentDualView,
                    supportsHorizonLock = viewModel.hardwareReport.vendorCapabilities.supportsHorizonLock,
                    supportsXiaomiLog = viewModel.hardwareReport.vendorCapabilities.supportsXiaomiLog,
                    supportsVideoHdr = viewModel.hardwareReport.vendorCapabilities.supportsHardwareVideoHdr,
                    dualViewLayout = state.dualViewLayout,
                    cinemaFrameMode = state.cinemaFrameMode,
                    stabilization = state.videoStabilization,
                    cinemaShutter = state.enableCinemaShutter,
                    xiaomiLog = state.enableXiaomiLog,
                    logMonitorLut = state.enableLogMonitorLut,
                    hardwareHdr = state.enableHardwareHdr,
                    micMode = state.audioMicMode,
                    onSelectQuality = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.selectVideoQuality(it)
                    },
                    onSelectDualView = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.setDualViewLayout(it)
                    },
                    onSelectCinemaFrame = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.setCinemaFrameMode(it)
                    },
                    onSelectStabilization = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.setVideoStabilization(it)
                    },
                    onToggleCinemaShutter = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.toggleCinemaShutter()
                    },
                    onToggleXiaomiLog = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.toggleXiaomiLog()
                    },
                    onToggleLogMonitorLut = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.toggleLogMonitorLut()
                    },
                    onToggleHardwareHdr = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.toggleHardwareHdr()
                    },
                    onSelectMicMode = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.setAudioMicMode(it)
                    }
                )
            }

            AnimatedVisibility(
                visible = state.showLookDrawer,
                enter = fadeIn() + slideInVertically { -it / 3 },
                exit = fadeOut() + slideOutVertically { -it / 3 }
            ) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ColorLook.entries.forEach { look ->
                            val selected = state.activeCustomLut == null && look == state.look
                            LookChip(
                                title = look.displayName,
                                subtitle = look.subtitle,
                                accentColor = Color(look.badgeColorHex),
                                selected = selected,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.selectLook(look)
                                }
                            )
                        }

                        state.customLuts.forEach { lut ->
                            val selected = state.activeCustomLut?.id == lut.id
                            LookChip(
                                title = lut.name,
                                subtitle = "${lut.size}³ ${lut.sourceFormat} LUT",
                                accentColor = PotretColors.FocusGold,
                                selected = selected,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.selectCustomLut(lut)
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    viewModel.deleteCustomLut(lut)
                                }
                            )
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0xC81C1C22))
                                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(16.dp))
                                .clickable { lutPickerLauncher.launch(arrayOf("*/*")) }
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = PotretColors.WarmWhite, modifier = Modifier.size(16.dp))
                            Text(".cube / .png LUT", color = PotretColors.WarmWhite, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (state.showStylePad) Color(0xE026262C) else Color(0xA6141417))
                                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                                .clickable { viewModel.toggleStylePad() }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (state.showStylePad) "Hide Tone / Warmth" else "Tone & Warmth Pad",
                                color = if (!state.styleAdjustment.isNeutral) PotretColors.FocusGold else PotretColors.WarmWhite,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        if (!state.styleAdjustment.isNeutral) {
                            Text(
                                text = "Reset",
                                color = PotretColors.MutedText,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .clickable { viewModel.updateStyleAdjustment(StyleAdjustment()) }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                    }

                    AnimatedVisibility(visible = state.showStylePad) {
                        ToneWarmthPad(
                            style = state.styleAdjustment,
                            onChange = { viewModel.updateStyleAdjustment(it) },
                            onReset = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.updateStyleAdjustment(StyleAdjustment())
                            },
                            modifier = Modifier.padding(top = 10.dp)
                        )
                    }
                }
            }
        }

        val bannerText = state.toastMessage
            ?: state.runtime.developingLabel
            ?: if (state.mode == CaptureMode.PORTRAIT && !state.isDepthModelReady) {
                if (state.isDownloadingDepthModel) {
                    "Downloading Portrait AI... ${(state.depthDownloadProgress * 100).toInt()}%"
                } else {
                    "Tap to enable Portrait AI (25 MB)"
                }
            } else null

        val isDownloadPrompt = state.toastMessage == null &&
            state.runtime.developingLabel == null &&
            state.mode == CaptureMode.PORTRAIT &&
            !state.isDepthModelReady &&
            !state.isDownloadingDepthModel

        AnimatedVisibility(
            visible = bannerText != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 66.dp)
        ) {
            bannerText?.let { msg ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (isDownloadPrompt) Color(0xE6E20613) else Color(0xDC161619))
                        .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(20.dp))
                        .clickable(enabled = isDownloadPrompt) { viewModel.downloadDepthModel() }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = msg,
                        color = if (state.runtime.developingLabel != null && state.toastMessage == null) PotretColors.FocusGold else PotretColors.WarmWhite,
                        fontSize = 12.sp,
                        fontWeight = if (isDownloadPrompt) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = state.runtime.isAeAfLocked && !state.showLookDrawer && !state.showVideoDrawer,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = if (bannerText != null) 106.dp else 66.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE0F3C65F))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.unlockAeAf()
                    }
                    .padding(horizontal = 11.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Unlock AE/AF",
                    tint = PotretColors.Obsidian,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "AE/AF LOCK",
                    color = PotretColors.Obsidian,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!state.runtime.isFrontCamera) {
                val activePresets = if (state.mode == CaptureMode.PORTRAIT) {
                    remember {
                        listOf(
                            LensPreset(label = "35mm", focalMm = 35, zoomRatio = 1.5f),
                            LensPreset(label = "59mm", focalMm = 59, zoomRatio = 2.6f),
                            LensPreset(label = "75mm", focalMm = 75, zoomRatio = 3.3f)
                        )
                    }
                } else {
                    viewModel.hardwareReport.recommendedLensPresets
                }

                ZoomControlDeck(
                    presets = activePresets,
                    currentZoom = state.runtime.zoomRatio,
                    minZoom = state.runtime.minZoom,
                    maxZoom = state.runtime.maxZoom,
                    equivFocalMm = state.runtime.equivFocalMm,
                    iconRotation = iconRotation,
                    isWheelOpen = isZoomWheelOpen,
                    onOpenWheel = {
                        isZoomWheelOpen = true
                        zoomWheelInteractTick++
                    },
                    onTapPreset = { ratio ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.animateZoomTo(ratio)
                        if (isZoomWheelOpen) zoomWheelInteractTick++
                    },
                    onScrubZoom = { ratio, hitDetent ->
                        if (hitDetent) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        viewModel.setZoomContinuous(ratio)
                        zoomWheelInteractTick++
                    }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (!state.runtime.isRecording) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(26.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CaptureMode.entries.forEach { mode ->
                        val active = mode == state.mode
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    isZoomWheelOpen = false
                                    viewModel.selectMode(mode)
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = mode.name,
                                color = if (active) PotretColors.WarmWhite else PotretColors.MutedText,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                letterSpacing = 1.6.sp
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Box(
                                modifier = Modifier
                                    .size(if (active) 4.dp else 0.dp)
                                    .clip(CircleShape)
                                    .background(PotretColors.LeicaRed)
                            )
                        }
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(26.dp))
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 36.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (state.runtime.isRecording) {
                    val isPaused = state.runtime.isRecordingPaused
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.togglePauseRecording()
                        },
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(if (isPaused) PotretColors.WarmWhite else PotretColors.PillBg)
                            .border(
                                width = 1.dp,
                                color = if (isPaused) PotretColors.WarmWhite else PotretColors.PillBorder,
                                shape = CircleShape
                            )
                    ) {
                        Icon(
                            imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = if (isPaused) "Resume Recording" else "Pause Recording",
                            tint = if (isPaused) PotretColors.Obsidian else PotretColors.WarmWhite,
                            modifier = Modifier.size(26.dp).rotate(iconRotation)
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(PotretColors.PillBg)
                            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                            .clickable {
                                viewModel.openGallery()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        val thumb = state.lastPhotoThumb
                        if (thumb != null) {
                            val img = remember(thumb) { thumb.asImageBitmap() }
                            Image(
                                bitmap = img,
                                contentDescription = "Open Gallery",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().rotate(iconRotation)
                            )
                            if (state.lastMediaIsVideo) {
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xA80A0A0B)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        tint = PotretColors.WarmWhite,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PhotoLibrary,
                                contentDescription = "Open Gallery",
                                tint = PotretColors.MutedText,
                                modifier = Modifier.size(22.dp).rotate(iconRotation)
                            )
                        }
                    }
                }

                LeicaShutterButton(
                    mode = state.mode,
                    isRecording = state.runtime.isRecording,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        viewModel.onShutterPressed(hasAudioPermission)
                    }
                )

                if (!state.runtime.isRecording) {
                    val isDualActive = state.mode == CaptureMode.VIDEO && state.dualViewLayout != DualViewLayout.OFF
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            isZoomWheelOpen = false
                            viewModel.toggleFrontBack()
                        },
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(PotretColors.PillBg)
                            .border(
                                width = 1.dp,
                                color = if (isDualActive) PotretColors.FocusGold.copy(alpha = 0.7f) else PotretColors.PillBorder,
                                shape = CircleShape
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cameraswitch,
                            contentDescription = if (isDualActive) "Swap Dual Cameras" else "Switch Camera",
                            tint = if (isDualActive) PotretColors.FocusGold else PotretColors.WarmWhite,
                            modifier = Modifier.size(23.dp).rotate(iconRotation)
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(PotretColors.PillBg)
                            .border(2.dp, PotretColors.WarmWhite.copy(alpha = 0.85f), CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.captureVideoSnapshot()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(PotretColors.WarmWhite),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = "Take Snapshot",
                                tint = PotretColors.Obsidian,
                                modifier = Modifier.size(19.dp).rotate(iconRotation)
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = state.showGallery && !state.depthStudio.isOpen,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            GalleryOverlay(
                items = state.recentMedia,
                onClose = { viewModel.closeGallery() },
                onOpenDepthStudio = { uri -> viewModel.openDepthStudio(uri) }
            )
        }

        AnimatedVisibility(
            visible = state.depthStudio.isOpen,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            DepthStudioOverlay(
                state = state.depthStudio,
                onClose = { viewModel.closeDepthStudio() },
                onDownloadModel = { viewModel.downloadDepthModel() },
                onTapFocus = { x, y -> viewModel.updateDepthFocus(x, y) },
                onChangeFStop = { f -> viewModel.updateDepthFStop(f) },
                onToggleOriginal = { orig -> viewModel.setShowOriginalDepth(orig) },
                onSaveCopy = { viewModel.saveDepthEditedCopy() }
            )
        }

        if (state.showSettingsSheet) {
            ModalBottomSheet(
                onDismissRequest = { viewModel.setSettingsSheetOpen(false) },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = PotretColors.SurfaceDark,
                contentColor = PotretColors.WarmWhite
            ) {
                SettingsAndHardwareSheet(
                    showGrid = state.showGrid,
                    onToggleGrid = { viewModel.setShowGrid(it) },
                    enableSmartFrame = state.enableSmartFrame,
                    onToggleSmartFrame = { viewModel.setEnableSmartFrame(it) },
                    onOpenFramingGuide = {
                        viewModel.setSettingsSheetOpen(false)
                        viewModel.setShowFramingGuide(true)
                    },
                    enable10BitHlg = state.enable10BitHlg,
                    supports10Bit = viewModel.hardwareReport.supportsRear10BitHlg,
                    onToggle10BitHlg = { viewModel.toggle10BitHlg() },
                    enableXiaomiLog = state.enableXiaomiLog,
                    enableLogMonitorLut = state.enableLogMonitorLut,
                    onToggleXiaomiLog = { viewModel.toggleXiaomiLog() },
                    onToggleLogMonitorLut = { viewModel.toggleLogMonitorLut() },
                    enableHardwareHdr = state.enableHardwareHdr,
                    onToggleHardwareHdr = { viewModel.toggleHardwareHdr() },
                    videoStabilization = state.videoStabilization,
                    onSelectStabilization = { viewModel.setVideoStabilization(it) },
                    cinemaFrameMode = state.cinemaFrameMode,
                    onSelectCinemaFrame = { viewModel.setCinemaFrameMode(it) },
                    enableCinemaShutter = state.enableCinemaShutter,
                    onToggleCinemaShutter = { viewModel.toggleCinemaShutter() },
                    audioMicMode = state.audioMicMode,
                    onSelectAudioMicMode = { viewModel.setAudioMicMode(it) },
                    enableFilmRaw = state.enableFilmRaw,
                    enableBurstRaw = state.enableBurstRaw,
                    enableIdealRaw = state.enableIdealRaw,
                    filmRawSettings = state.filmRawSettings,
                    onToggleFilmRaw = { viewModel.toggleFilmRaw() },
                    onToggleBurstRaw = { viewModel.toggleBurstRaw() },
                    onToggleIdealRaw = { viewModel.toggleIdealRaw() },
                    onUpdateFilmRawSettings = { h, g -> viewModel.updateFilmRawSettings(h, g) },
                    isDepthModelReady = state.isDepthModelReady,
                    isDownloadingDepthModel = state.isDownloadingDepthModel,
                    depthDownloadProgress = state.depthDownloadProgress,
                    onDownloadDepthModel = { viewModel.downloadDepthModel() },
                    appUpdate = state.appUpdate,
                    onCheckUpdates = { viewModel.checkForAppUpdates(manual = true) },
                    onInstallUpdate = { viewModel.downloadAndInstallUpdate() },
                    report = viewModel.hardwareReport,
                    onCopyJson = {
                        clipboard.setText(AnnotatedString(viewModel.hardwareReportJson))
                        viewModel.showToast("Hardware JSON copied")
                    }
                )
            }
        }

        if (state.showFramingGuide) {
            ModalBottomSheet(
                onDismissRequest = { viewModel.setShowFramingGuide(false) },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = PotretColors.SurfaceDark,
                contentColor = PotretColors.WarmWhite
            ) {
                FramingGuideContent()
            }
        }
    }
}

@Composable
private fun CompositionCoachOverlay(
    levelState: LevelState,
    smartFrame: SmartFrameSuggestion,
    showSmartFrame: Boolean
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f

            if (levelState.isTopDown) {
                val crossR = 11.dp.toPx()
                val fixedColor = if (levelState.isTopDownLevel) PotretColors.FocusGold else Color.White.copy(alpha = 0.55f)
                drawLine(fixedColor, Offset(cx - crossR, cy), Offset(cx + crossR, cy), 1.3.dp.toPx())
                drawLine(fixedColor, Offset(cx, cy - crossR), Offset(cx, cy + crossR), 1.3.dp.toPx())

                val offX = levelState.topDownOffsetX * 42.dp.toPx()
                val offY = levelState.topDownOffsetY * 42.dp.toPx()
                val fx = cx + offX
                val fy = cy + offY
                val floatColor = if (levelState.isTopDownLevel) PotretColors.FocusGold else PotretColors.FocusGold.copy(alpha = 0.85f)
                drawLine(floatColor, Offset(fx - crossR, fy), Offset(fx + crossR, fy), 1.5.dp.toPx())
                drawLine(floatColor, Offset(fx, fy - crossR), Offset(fx, fy + crossR), 1.5.dp.toPx())
            } else if (levelState.showHorizonBar) {
                val levelColor = if (levelState.isLevel) PotretColors.FocusGold else Color.White.copy(alpha = 0.45f)
                val barHalf = 30.dp.toPx()
                val tickGap = 38.dp.toPx()
                val tickLen = 9.dp.toPx()

                drawLine(levelColor.copy(alpha = if (levelState.isLevel) 0.9f else 0.35f), Offset(cx - tickGap - tickLen, cy), Offset(cx - tickGap, cy), 1.2.dp.toPx())
                drawLine(levelColor.copy(alpha = if (levelState.isLevel) 0.9f else 0.35f), Offset(cx + tickGap, cy), Offset(cx + tickGap + tickLen, cy), 1.2.dp.toPx())

                val rad = Math.toRadians((-levelState.rollDegrees).toDouble())
                val dx = (barHalf * cos(rad)).toFloat()
                val dy = (barHalf * sin(rad)).toFloat()
                drawLine(
                    color = levelColor,
                    start = Offset(cx - dx, cy - dy),
                    end = Offset(cx + dx, cy + dy),
                    strokeWidth = if (levelState.isLevel) 1.8.dp.toPx() else 1.2.dp.toPx()
                )
            }

            if (showSmartFrame && smartFrame.hasSubject) {
                val tx = smartFrame.targetX * size.width
                val ty = smartFrame.targetY * size.height
                val sx = smartFrame.subjectX * size.width
                val sy = smartFrame.subjectY * size.height

                val ringRadius = 15.dp.toPx()
                val ringColor = if (smartFrame.isAligned) PotretColors.FocusGold else Color.White.copy(alpha = 0.72f)

                if (!smartFrame.isAligned) {
                    drawLine(
                        color = Color.White.copy(alpha = 0.26f),
                        start = Offset(sx, sy),
                        end = Offset(tx, ty),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                drawCircle(
                    color = ringColor,
                    radius = ringRadius,
                    center = Offset(tx, ty),
                    style = Stroke(width = if (smartFrame.isAligned) 2.2.dp.toPx() else 1.4.dp.toPx())
                )

                drawCircle(
                    color = if (smartFrame.isAligned) PotretColors.FocusGold else Color.White.copy(alpha = 0.92f),
                    radius = if (smartFrame.isAligned) 5.dp.toPx() else 4.dp.toPx(),
                    center = Offset(sx, sy)
                )
            }
        }

        val hint = if (showSmartFrame && smartFrame.hasSubject) smartFrame.hintText else null
        AnimatedVisibility(
            visible = hint != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
        ) {
            hint?.let { text ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xA60A0A0B))
                        .border(
                            width = 1.dp,
                            color = if (smartFrame.isAligned) PotretColors.FocusGold.copy(alpha = 0.7f) else PotretColors.PillBorder,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = text,
                        color = if (smartFrame.isAligned) PotretColors.FocusGold else PotretColors.WarmWhite,
                        fontSize = 11.sp,
                        fontWeight = if (smartFrame.isAligned) FontWeight.SemiBold else FontWeight.Normal,
                        letterSpacing = 0.4.sp
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LookChip(
    title: String,
    subtitle: String,
    accentColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color(0xEB24242A) else Color(0xBD141417))
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) accentColor else PotretColors.PillBorder,
                shape = RoundedCornerShape(16.dp)
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            Text(
                text = title,
                color = PotretColors.WarmWhite,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = subtitle, color = PotretColors.MutedText, fontSize = 10.sp)
    }
}

@Composable
private fun ToneWarmthPad(
    style: StyleAdjustment,
    onChange: (StyleAdjustment) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(width = 210.dp, height = 128.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xDD141418))
            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(18.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { onReset() },
                    onTap = { pos ->
                        val warmth = ((pos.x / size.width) * 2f - 1f).coerceIn(-1f, 1f)
                        val tone = (1f - (pos.y / size.height) * 2f).coerceIn(-1f, 1f)
                        onChange(StyleAdjustment(tone = tone, warmth = warmth))
                    }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val pos = change.position
                    val warmth = ((pos.x / size.width) * 2f - 1f).coerceIn(-1f, 1f)
                    val tone = (1f - (pos.y / size.height) * 2f).coerceIn(-1f, 1f)
                    onChange(StyleAdjustment(tone = tone, warmth = warmth))
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val dotColor = Color.White.copy(alpha = 0.16f)
            for (gx in 1..5) {
                for (gy in 1..3) {
                    drawCircle(
                        color = dotColor,
                        radius = 1.4.dp.toPx(),
                        center = Offset(w * gx / 6f, h * gy / 4f)
                    )
                }
            }
            drawLine(Color.White.copy(alpha = 0.18f), Offset(w / 2f, 10f), Offset(w / 2f, h - 10f), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.18f), Offset(10f, h / 2f), Offset(w - 10f, h / 2f), 1.dp.toPx())

            val px = ((style.warmth + 1f) * 0.5f) * w
            val py = ((1f - style.tone) * 0.5f) * h
            drawCircle(
                color = PotretColors.FocusGold.copy(alpha = 0.30f),
                radius = 13.dp.toPx(),
                center = Offset(px, py)
            )
            drawCircle(
                color = PotretColors.WarmWhite,
                radius = 6.dp.toPx(),
                center = Offset(px, py)
            )
        }

        Text("Punchy", color = PotretColors.MutedText, fontSize = 9.sp, modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp))
        Text("Soft", color = PotretColors.MutedText, fontSize = 9.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
        Text("Cool", color = PotretColors.MutedText, fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp))
        Text("Warm", color = PotretColors.MutedText, fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp))
    }
}

@Composable
private fun ZoomControlDeck(
    presets: List<LensPreset>,
    currentZoom: Float,
    minZoom: Float,
    maxZoom: Float,
    equivFocalMm: Int,
    iconRotation: Float,
    isWheelOpen: Boolean,
    onOpenWheel: () -> Unit,
    onTapPreset: (Float) -> Unit,
    onScrubZoom: (Float, Boolean) -> Unit
) {
    val minLog = remember(minZoom) { ln(minZoom.coerceAtLeast(0.1f)) }
    val maxLog = remember(maxZoom) { ln(maxZoom.coerceAtLeast(minZoom + 0.1f)) }
    var dragStartLog by remember { mutableFloatStateOf(0f) }
    var dragAccumPx by remember { mutableFloatStateOf(0f) }
    var lastDetentZoom by remember { mutableFloatStateOf(-1f) }
    val detents = remember(presets) { presets.map { it.zoomRatio } }

    fun applyScrub(deltaPx: Float, sensitivityPx: Float) {
        dragAccumPx += deltaPx
        val newLog = (dragStartLog + dragAccumPx / sensitivityPx).coerceIn(minLog, maxLog)
        val newZoom = exp(newLog).coerceIn(minZoom, maxZoom)

        val nearDetent = detents.firstOrNull { abs(it - newZoom) < (it * 0.045f) }
        val hitNewDetent = nearDetent != null && nearDetent != lastDetentZoom
        if (nearDetent != null) {
            if (hitNewDetent) lastDetentZoom = nearDetent
        } else {
            lastDetentZoom = -1f
        }
        onScrubZoom(newZoom, hitNewDetent)
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedVisibility(
            visible = isWheelOpen,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut() + slideOutVertically { it / 3 }
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .pointerInput(minZoom, maxZoom) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                dragStartLog = ln(currentZoom.coerceAtLeast(0.1f))
                                dragAccumPx = 0f
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                applyScrub(-dragAmount, sensitivityPx = 220f)
                            }
                        )
                    }
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xD916161A))
                        .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${equivFocalMm}mm  •  ${"%.1f".format(currentZoom)}x",
                        color = PotretColors.FocusGold,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .height(54.dp)
                ) {
                    val w = size.width
                    val h = size.height
                    val curLog = ln(currentZoom.coerceAtLeast(0.1f))
                    val arcRadius = w * 1.15f
                    val centerX = w / 2f
                    val centerY = arcRadius + 10.dp.toPx()

                    val totalSpanLog = (maxLog - minLog).coerceAtLeast(0.5f)
                    val visibleHalfSpan = 1.05f

                    val tickCount = 48
                    for (i in 0..tickCount) {
                        val frac = i.toFloat() / tickCount.toFloat()
                        val tickLog = minLog + frac * totalSpanLog
                        val rel = (tickLog - curLog) / visibleHalfSpan
                        if (abs(rel) > 1.05f) continue

                        val angleRad = (-PI / 2.0) + (rel * 0.36)
                        val tickZoom = exp(tickLog)
                        val isStop = detents.any { abs(it - tickZoom) < (it * 0.06f) }
                        val isMajor = i % 4 == 0

                        val tickLen = when {
                            isStop -> 18.dp.toPx()
                            isMajor -> 12.dp.toPx()
                            else -> 7.dp.toPx()
                        }

                        val outerR = arcRadius
                        val innerR = arcRadius - tickLen
                        val x0 = centerX + (outerR * cos(angleRad)).toFloat()
                        val y0 = centerY + (outerR * sin(angleRad)).toFloat()
                        val x1 = centerX + (innerR * cos(angleRad)).toFloat()
                        val y1 = centerY + (innerR * sin(angleRad)).toFloat()

                        val edgeAlpha = (1f - abs(rel)).coerceIn(0.08f, 1f)
                        drawLine(
                            color = if (isStop) PotretColors.FocusGold.copy(alpha = edgeAlpha) else Color.White.copy(alpha = edgeAlpha * if (isMajor) 0.72f else 0.35f),
                            start = Offset(x0, y0),
                            end = Offset(x1, y1),
                            strokeWidth = if (isStop) 2.2.dp.toPx() else 1.2.dp.toPx()
                        )
                    }

                    drawLine(
                        color = PotretColors.LeicaRed,
                        start = Offset(centerX, 2.dp.toPx()),
                        end = Offset(centerX, 26.dp.toPx()),
                        strokeWidth = 2.4.dp.toPx()
                    )
                    drawCircle(
                        color = PotretColors.LeicaRed,
                        radius = 3.dp.toPx(),
                        center = Offset(centerX, 2.dp.toPx())
                    )
                }

                Text(
                    text = "Slide wheel for smooth zoom",
                    color = PotretColors.MutedText.copy(alpha = 0.75f),
                    fontSize = 10.sp
                )
            }
        }

        if (!isWheelOpen) {
            Text(
                text = "${equivFocalMm}mm",
                color = PotretColors.MutedText,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.sp
            )
            Spacer(modifier = Modifier.height(6.dp))
        }

        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(24.dp))
                .background(PotretColors.PillBg)
                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(24.dp))
                .pointerInput(minZoom, maxZoom) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            onOpenWheel()
                            dragStartLog = ln(currentZoom.coerceAtLeast(0.1f))
                            dragAccumPx = 0f
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            applyScrub(dragAmount, sensitivityPx = 240f)
                        }
                    )
                }
                .padding(horizontal = 5.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val closestPreset = presets.minByOrNull { abs(it.zoomRatio - currentZoom) }
            presets.forEach { preset ->
                val isSelected = preset == closestPreset
                val displayLabel = if (isSelected && abs(currentZoom - preset.zoomRatio) > 0.12f) {
                    "${"%.1f".format(currentZoom)}x"
                } else {
                    preset.label
                }
                Box(
                    modifier = Modifier
                        .size(width = 50.dp, height = 34.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) Color(0xFF28282E) else Color.Transparent)
                        .border(
                            width = if (isSelected) 1.dp else 0.dp,
                            color = if (isSelected) PotretColors.WarmWhite.copy(alpha = 0.30f) else Color.Transparent,
                            shape = CircleShape
                        )
                        .clickable {
                            if (isSelected && abs(currentZoom - preset.zoomRatio) <= 0.12f) {
                                onOpenWheel()
                            } else {
                                onTapPreset(preset.zoomRatio)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = displayLabel,
                        color = if (isSelected) PotretColors.FocusGold else PotretColors.WarmWhite.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.rotate(iconRotation)
                    )
                }
            }
        }
    }
}

@Composable
private fun LeicaShutterButton(
    mode: CaptureMode,
    isRecording: Boolean,
    onClick: () -> Unit
) {
    val innerSize by animateDpAsState(
        targetValue = if (isRecording) 28.dp else 60.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "shutterSize"
    )
    val innerCorner by animateDpAsState(
        targetValue = if (isRecording) 8.dp else 30.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "shutterCorner"
    )
    val innerColor = if (mode == CaptureMode.VIDEO) {
        PotretColors.LeicaRed
    } else {
        PotretColors.WarmWhite
    }

    Box(
        modifier = Modifier
            .size(76.dp)
            .clip(CircleShape)
            .border(3.dp, PotretColors.WarmWhite, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(innerCorner))
                .background(innerColor)
        )
    }
}

@Composable
private fun FocusReticleOverlay(
    center: Offset,
    evIndex: Int,
    isLocked: Boolean = false
) {
    val scale by animateFloatAsState(
        targetValue = 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMedium),
        label = "focusScale"
    )
    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (center.x - 36.dp.toPx()).roundToInt(),
                    (center.y - 36.dp.toPx()).roundToInt()
                )
            }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(
                modifier = Modifier
                    .size(72.dp)
                    .scale(scale)
            ) {
                drawRect(
                    color = PotretColors.FocusGold.copy(alpha = if (isLocked) 1f else 0.9f),
                    style = Stroke(width = if (isLocked) 2.dp.toPx() else 1.5.dp.toPx())
                )
                if (isLocked) {
                    val inset = 6.dp.toPx()
                    drawRect(
                        color = PotretColors.FocusGold.copy(alpha = 0.65f),
                        topLeft = Offset(inset, inset),
                        size = androidx.compose.ui.geometry.Size(size.width - inset * 2f, size.height - inset * 2f),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
                drawCircle(
                    color = PotretColors.FocusGold,
                    radius = 2.5.dp.toPx(),
                    center = Offset(size.width / 2f, size.height / 2f)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = if (isLocked) Icons.Rounded.Lock else Icons.Rounded.WbSunny,
                    contentDescription = if (isLocked) "Locked" else "Exposure",
                    tint = PotretColors.FocusGold,
                    modifier = Modifier.size(16.dp)
                )
                if (evIndex != 0) {
                    val evStops = evIndex / 6f
                    Text(
                        text = "%+.1f".format(evStops),
                        color = PotretColors.FocusGold,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun StereoAudioMeter(
    levelL: Float,
    levelR: Float
) {
    val animL by animateFloatAsState(
        targetValue = levelL.coerceIn(0.08f, 1f),
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "audioL"
    )
    val animR by animateFloatAsState(
        targetValue = levelR.coerceIn(0.08f, 1f),
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "audioR"
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(13.dp)
    ) {
        listOf(animL, animR).forEach { lvl ->
            val color = when {
                lvl > 0.90f -> PotretColors.FocusGold
                else -> PotretColors.WarmWhite.copy(alpha = 0.92f)
            }
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height((13f * lvl).dp.coerceAtLeast(2.dp))
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(color)
            )
        }
    }
}

@Composable
private fun CinemaGuidesOverlay(deviceRotationDeg: Int) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val (barX, barY) = ViewfinderGeometry.cinemaBarInsets(
            isPreviewSurface = true,
            targetWidth = size.width,
            targetHeight = size.height,
            deviceRotationDeg = deviceRotationDeg
        )
        val maskColor = Color.Black.copy(alpha = 0.42f)
        val lineColor = PotretColors.FocusGold.copy(alpha = 0.55f)
        val stroke = 1.dp.toPx()

        if (barX > 0.001f) {
            val barW = size.width * barX
            drawRect(maskColor, Offset.Zero, androidx.compose.ui.geometry.Size(barW, size.height))
            drawRect(maskColor, Offset(size.width - barW, 0f), androidx.compose.ui.geometry.Size(barW, size.height))
            drawLine(lineColor, Offset(barW, 0f), Offset(barW, size.height), stroke)
            drawLine(lineColor, Offset(size.width - barW, 0f), Offset(size.width - barW, size.height), stroke)
        } else if (barY > 0.001f) {
            val barH = size.height * barY
            drawRect(maskColor, Offset.Zero, androidx.compose.ui.geometry.Size(size.width, barH))
            drawRect(maskColor, Offset(0f, size.height - barH), androidx.compose.ui.geometry.Size(size.width, barH))
            drawLine(lineColor, Offset(0f, barH), Offset(size.width, barH), stroke)
            drawLine(lineColor, Offset(0f, size.height - barH), Offset(size.width, size.height - barH), stroke)
        }
    }
}

@Composable
private fun VideoProDrawer(
    selectedQuality: VideoQuality,
    supportsDualView: Boolean,
    supportsHorizonLock: Boolean,
    supportsXiaomiLog: Boolean,
    supportsVideoHdr: Boolean,
    dualViewLayout: DualViewLayout,
    cinemaFrameMode: CinemaFrameMode,
    stabilization: VideoStabilizationMode,
    cinemaShutter: Boolean,
    xiaomiLog: Boolean,
    logMonitorLut: Boolean,
    hardwareHdr: Boolean,
    micMode: AudioMicMode,
    onSelectQuality: (VideoQuality) -> Unit,
    onSelectDualView: (DualViewLayout) -> Unit,
    onSelectCinemaFrame: (CinemaFrameMode) -> Unit,
    onSelectStabilization: (VideoStabilizationMode) -> Unit,
    onToggleCinemaShutter: () -> Unit,
    onToggleXiaomiLog: () -> Unit,
    onToggleLogMonitorLut: () -> Unit,
    onToggleHardwareHdr: () -> Unit,
    onSelectMicMode: (AudioMicMode) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xEB131317))
            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(18.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DrawerRowLabel("FORMAT")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VideoQuality.entries.forEach { q ->
                DrawerPill(
                    text = q.label,
                    selected = q == selectedQuality && dualViewLayout == DualViewLayout.OFF,
                    accentGold = q.isOpenGate || q.isSlowMo,
                    onClick = { onSelectQuality(q) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (supportsDualView) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    DrawerRowLabel("DUAL-VIEW")
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        DualViewLayout.entries.forEach { layout ->
                            DrawerPill(
                                text = layout.label,
                                selected = layout == dualViewLayout,
                                accentGold = layout != DualViewLayout.OFF,
                                onClick = { onSelectDualView(layout) }
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                DrawerRowLabel("FRAME")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    CinemaFrameMode.entries.forEach { fm ->
                        DrawerPill(
                            text = fm.label,
                            selected = fm == cinemaFrameMode,
                            accentGold = fm != CinemaFrameMode.OFF,
                            onClick = { onSelectCinemaFrame(fm) }
                        )
                    }
                }
            }
        }

        DrawerRowLabel("MOTION & AUDIO")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            VideoStabilizationMode.entries
                .filter { it != VideoStabilizationMode.HORIZON_LOCK || supportsHorizonLock }
                .forEach { st ->
                    DrawerPill(
                        text = if (st == VideoStabilizationMode.HORIZON_LOCK) st.label else "Stab: ${st.label}",
                        selected = st == stabilization,
                        accentGold = st == VideoStabilizationMode.HORIZON_LOCK,
                        onClick = { onSelectStabilization(st) }
                    )
                }
            DrawerPill(
                text = "180° Shutter",
                selected = cinemaShutter,
                accentGold = true,
                onClick = onToggleCinemaShutter
            )
            if (supportsXiaomiLog) {
                DrawerPill(
                    text = "Xiaomi Log 10B",
                    selected = xiaomiLog,
                    accentGold = true,
                    onClick = onToggleXiaomiLog
                )
                if (xiaomiLog) {
                    DrawerPill(
                        text = if (logMonitorLut) "Monitor LUT: On" else "Monitor LUT: Off",
                        selected = logMonitorLut,
                        accentGold = false,
                        onClick = onToggleLogMonitorLut
                    )
                }
            }
            if (supportsVideoHdr && !xiaomiLog) {
                DrawerPill(
                    text = "HW HDR",
                    selected = hardwareHdr,
                    accentGold = true,
                    onClick = onToggleHardwareHdr
                )
            }
            AudioMicMode.entries.forEach { mic ->
                DrawerPill(
                    text = "Mic: ${mic.label}",
                    selected = mic == micMode,
                    accentGold = mic == AudioMicMode.MUTED,
                    onClick = { onSelectMicMode(mic) }
                )
            }
        }
    }
}

@Composable
private fun DrawerRowLabel(text: String) {
    Text(
        text = text,
        color = PotretColors.MutedText,
        fontSize = 9.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp
    )
}

@Composable
private fun DrawerPill(
    text: String,
    selected: Boolean,
    accentGold: Boolean,
    onClick: () -> Unit
) {
    val activeBg = if (accentGold) Color(0xE0F3C65F) else Color(0xFF2B2B33)
    val activeBorder = if (accentGold) PotretColors.FocusGold else PotretColors.WarmWhite.copy(alpha = 0.45f)
    val activeText = if (accentGold) PotretColors.Obsidian else PotretColors.WarmWhite

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) activeBg else Color(0x991C1C22))
            .border(1.dp, if (selected) activeBorder else PotretColors.PillBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            color = if (selected) activeText else PotretColors.WarmWhite.copy(alpha = 0.8f),
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun SettingsAndHardwareSheet(
    showGrid: Boolean,
    onToggleGrid: (Boolean) -> Unit,
    enableSmartFrame: Boolean,
    onToggleSmartFrame: (Boolean) -> Unit,
    onOpenFramingGuide: () -> Unit,
    enable10BitHlg: Boolean,
    supports10Bit: Boolean,
    onToggle10BitHlg: () -> Unit,
    enableXiaomiLog: Boolean,
    enableLogMonitorLut: Boolean,
    onToggleXiaomiLog: () -> Unit,
    onToggleLogMonitorLut: () -> Unit,
    enableHardwareHdr: Boolean,
    onToggleHardwareHdr: () -> Unit,
    videoStabilization: VideoStabilizationMode,
    onSelectStabilization: (VideoStabilizationMode) -> Unit,
    cinemaFrameMode: CinemaFrameMode,
    onSelectCinemaFrame: (CinemaFrameMode) -> Unit,
    enableCinemaShutter: Boolean,
    onToggleCinemaShutter: () -> Unit,
    audioMicMode: AudioMicMode,
    onSelectAudioMicMode: (AudioMicMode) -> Unit,
    enableFilmRaw: Boolean,
    enableBurstRaw: Boolean,
    enableIdealRaw: Boolean,
    filmRawSettings: com.potret.app.raw.FilmRawSettings,
    onToggleFilmRaw: () -> Unit,
    onToggleBurstRaw: () -> Unit,
    onToggleIdealRaw: () -> Unit,
    onUpdateFilmRawSettings: (Float, Float) -> Unit,
    isDepthModelReady: Boolean,
    isDownloadingDepthModel: Boolean,
    depthDownloadProgress: Float,
    onDownloadDepthModel: () -> Unit,
    appUpdate: AppUpdateUiState,
    onCheckUpdates: () -> Unit,
    onInstallUpdate: () -> Unit,
    report: com.potret.app.hardware.HardwareProbeReport,
    onCopyJson: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .navigationBarsPadding()
    ) {
        Text(
            text = "CAMERA",
            color = PotretColors.MutedText,
            fontSize = 11.sp,
            letterSpacing = 1.8.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Composition Grid", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("Subtle rule-of-thirds guides in viewfinder", color = PotretColors.MutedText, fontSize = 12.sp)
            }
            Switch(
                checked = showGrid,
                onCheckedChange = onToggleGrid,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = PotretColors.WarmWhite,
                    checkedTrackColor = PotretColors.LeicaRed
                )
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Smart Frame Coach", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("Quiet target ring guiding subject to Rule of Thirds", color = PotretColors.MutedText, fontSize = 12.sp)
            }
            Switch(
                checked = enableSmartFrame,
                onCheckedChange = onToggleSmartFrame,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = PotretColors.WarmWhite,
                    checkedTrackColor = PotretColors.FocusGold
                )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(PotretColors.Obsidian)
                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                .clickable(onClick = onOpenFramingGuide)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = PotretColors.FocusGold, modifier = Modifier.size(18.dp))
                Column {
                    Text("Quick Framing Guide", color = PotretColors.WarmWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("4 visual habits for better photos", color = PotretColors.MutedText, fontSize = 11.sp)
                }
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = PotretColors.MutedText, modifier = Modifier.size(20.dp))
        }

        if (supports10Bit) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("10-Bit HLG10 Video", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Capture wider dynamic range (BT.2020) for grading", color = PotretColors.MutedText, fontSize = 12.sp)
                }
                Switch(
                    checked = enable10BitHlg,
                    onCheckedChange = { onToggle10BitHlg() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PotretColors.WarmWhite,
                        checkedTrackColor = PotretColors.FocusGold
                    )
                )
            }
        }

        if (report.vendorCapabilities.supportsXiaomiLog && supports10Bit) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("10-Bit Xiaomi Log Video", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Record flat high-latitude Log straight from ISP", color = PotretColors.MutedText, fontSize = 12.sp)
                }
                Switch(
                    checked = enableXiaomiLog,
                    onCheckedChange = { onToggleXiaomiLog() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PotretColors.WarmWhite,
                        checkedTrackColor = PotretColors.FocusGold
                    )
                )
            }
            if (enableXiaomiLog) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Live Monitoring LUT", color = PotretColors.WarmWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("Preview active Look/LUT on screen while saving flat Log", color = PotretColors.MutedText, fontSize = 12.sp)
                    }
                    Switch(
                        checked = enableLogMonitorLut,
                        onCheckedChange = { onToggleLogMonitorLut() },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = PotretColors.WarmWhite,
                            checkedTrackColor = PotretColors.FocusGold
                        )
                    )
                }
            }
        }

        if (report.vendorCapabilities.supportsHardwareVideoHdr && supports10Bit) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hardware Video HDR (10-Bit)", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Spectra ISP video HDR on 10-bit HLG10 streams", color = PotretColors.MutedText, fontSize = 12.sp)
                }
                Switch(
                    checked = enableHardwareHdr,
                    onCheckedChange = { onToggleHardwareHdr() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PotretColors.WarmWhite,
                        checkedTrackColor = PotretColors.FocusGold
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(PotretColors.Obsidian)
                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Portrait Depth AI", color = PotretColors.WarmWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    text = when {
                        isDepthModelReady -> "Installed • Active in Portrait mode & Gallery Depth Studio"
                        isDownloadingDepthModel -> "Downloading Depth Anything V2... ${(depthDownloadProgress * 100).toInt()}%"
                        else -> "Not downloaded (~25 MB on-device bokeh model)"
                    },
                    color = PotretColors.MutedText,
                    fontSize = 11.sp
                )
            }
            if (isDepthModelReady) {
                Text(
                    text = "READY",
                    color = PotretColors.FocusGold,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            } else if (!isDownloadingDepthModel) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(PotretColors.FocusGold)
                        .clickable(onClick = onDownloadDepthModel)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Download",
                        color = PotretColors.Obsidian,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))
        HorizontalDivider(color = PotretColors.PillBorder)
        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = "VIDEO CINEMA & AUDIO",
            color = PotretColors.MutedText,
            fontSize = 11.sp,
            letterSpacing = 1.8.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(10.dp))

        Text("Stabilization", color = PotretColors.WarmWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(videoStabilization.subtitle, color = PotretColors.MutedText, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VideoStabilizationMode.entries
                .filter { it != VideoStabilizationMode.HORIZON_LOCK || report.vendorCapabilities.supportsHorizonLock }
                .forEach { mode ->
                    DrawerPill(
                        text = mode.label,
                        selected = mode == videoStabilization,
                        accentGold = mode == VideoStabilizationMode.HORIZON_LOCK,
                        onClick = { onSelectStabilization(mode) }
                    )
                }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text("2.39:1 Cinema Frame", color = PotretColors.WarmWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(cinemaFrameMode.subtitle, color = PotretColors.MutedText, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CinemaFrameMode.entries.forEach { mode ->
                DrawerPill(
                    text = mode.label,
                    selected = mode == cinemaFrameMode,
                    accentGold = mode != CinemaFrameMode.OFF,
                    onClick = { onSelectCinemaFrame(mode) }
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("180° Cinema Shutter", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("Natural motion blur (1/48s–1/60s) with Auto-ISO blowout protection", color = PotretColors.MutedText, fontSize = 12.sp)
            }
            Switch(
                checked = enableCinemaShutter,
                onCheckedChange = { onToggleCinemaShutter() },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = PotretColors.WarmWhite,
                    checkedTrackColor = PotretColors.FocusGold
                )
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        Text("Microphone", color = PotretColors.WarmWhite, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(audioMicMode.subtitle, color = PotretColors.MutedText, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AudioMicMode.entries.forEach { mode ->
                DrawerPill(
                    text = mode.label,
                    selected = mode == audioMicMode,
                    accentGold = mode == AudioMicMode.MUTED,
                    onClick = { onSelectAudioMicMode(mode) }
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))
        HorizontalDivider(color = PotretColors.PillBorder)
        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = "FILM RAW ENGINE (SCENE-LINEAR AgX)",
            color = PotretColors.MutedText,
            fontSize = 11.sp,
            letterSpacing = 1.8.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Film RAW Photo Mode", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("Natural 35mm film color & contrast straight from raw sensor", color = PotretColors.MutedText, fontSize = 12.sp)
            }
            Switch(
                checked = enableFilmRaw,
                onCheckedChange = { onToggleFilmRaw() },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = PotretColors.WarmWhite,
                    checkedTrackColor = PotretColors.FocusGold
                )
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("4-Frame Burst RAW (HDR+)", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text("Align & merge 4 linear RAW frames for cleaner low-light shadows", color = PotretColors.MutedText, fontSize = 12.sp)
            }
            Switch(
                checked = enableBurstRaw,
                onCheckedChange = { onToggleBurstRaw() },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = PotretColors.WarmWhite,
                    checkedTrackColor = PotretColors.FocusGold
                )
            )
        }

        if (report.vendorCapabilities.supportsIdealRaw) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Spectra Ideal RAW", color = PotretColors.WarmWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Use ISP pre-cleaned linear Bayer (hardware BPC & roll-off)", color = PotretColors.MutedText, fontSize = 12.sp)
                }
                Switch(
                    checked = enableIdealRaw,
                    onCheckedChange = { onToggleIdealRaw() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = PotretColors.WarmWhite,
                        checkedTrackColor = PotretColors.FocusGold
                    )
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))
        HorizontalDivider(color = PotretColors.PillBorder)
        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "APP UPDATES",
                    color = PotretColors.MutedText,
                    fontSize = 11.sp,
                    letterSpacing = 1.8.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Potret v${BuildConfig.VERSION_NAME}",
                    color = PotretColors.WarmWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF24242A))
                    .clickable(enabled = !appUpdate.isChecking && !appUpdate.isDownloading) { onCheckUpdates() }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (appUpdate.isChecking) "Checking..." else "Check Updates",
                    color = PotretColors.WarmWhite,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        val rel = appUpdate.availableRelease
        if (rel != null) {
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PotretColors.Obsidian)
                    .border(1.dp, PotretColors.FocusGold.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdateAlt,
                        contentDescription = null,
                        tint = PotretColors.FocusGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Potret v${rel.versionName} available",
                        color = PotretColors.FocusGold,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (rel.releaseNotes.isNotBlank()) {
                    Text(
                        text = rel.releaseNotes.take(220),
                        color = PotretColors.MutedText,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
                if (appUpdate.isDownloading) {
                    LinearProgressIndicator(
                        progress = { appUpdate.downloadProgress },
                        modifier = Modifier.fillMaxWidth(),
                        color = PotretColors.FocusGold,
                        trackColor = Color(0xFF26262C)
                    )
                    Text(
                        text = "Downloading... ${(appUpdate.downloadProgress * 100).toInt()}%",
                        color = PotretColors.WarmWhite,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(PotretColors.FocusGold)
                            .clickable(onClick = onInstallUpdate)
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = if (appUpdate.downloadedApkPath != null) "Install v${rel.versionName}" else "Download & Install",
                            color = PotretColors.Obsidian,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        } else if (!appUpdate.statusText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = appUpdate.statusText,
                color = PotretColors.MutedText,
                fontSize = 12.sp
            )
        }

        Spacer(modifier = Modifier.height(18.dp))
        HorizontalDivider(color = PotretColors.PillBorder)
        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "HARDWARE DIAGNOSTICS",
                    color = PotretColors.MutedText,
                    fontSize = 11.sp,
                    letterSpacing = 1.8.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "${report.manufacturer} ${report.model} • Android ${report.androidVersion}",
                    color = PotretColors.WarmWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF24242A))
                    .clickable(onClick = onCopyJson)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = PotretColors.WarmWhite, modifier = Modifier.size(15.dp))
                Text("Copy JSON", color = PotretColors.WarmWhite, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(PotretColors.Obsidian)
                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DiagnosticLine("Rear Logical Zoom", report.rearZoomRange)
            DiagnosticLine("Ultrawide in Logical 0", if (report.supportsRearUltrawideInLogical) "YES (Seamless)" else "Separate ID")
            DiagnosticLine("Rear 10-bit HLG10", if (report.supportsRear10BitHlg) "UNLOCKED" else "Not exposed")
            DiagnosticLine("10-bit Xiaomi Log", if (report.vendorCapabilities.supportsXiaomiLog) "UNLOCKED" else "Not exposed")
            DiagnosticLine("Horizon Lock EIS", if (report.vendorCapabilities.supportsHorizonLock) "UNLOCKED" else "Not exposed")
            DiagnosticLine("Hardware HDR (ISP)", if (report.vendorCapabilities.supportsHardwareVideoHdr || report.vendorCapabilities.supportsHardwarePhotoHdr) "UNLOCKED" else "Not exposed")
            DiagnosticLine("Spectra Ideal RAW", if (report.vendorCapabilities.supportsIdealRaw) "UNLOCKED" else "Not exposed")
            val extensionSummary = report.cameras.firstOrNull { it.id == report.logicalBackCameraId }
                ?.extensionModes?.joinToString("/") ?: ""
            DiagnosticLine("Camera Extensions", if (extensionSummary.isBlank()) "Not exposed" else extensionSummary)
            DiagnosticLine(
                "Night Mode Extension",
                if (report.supportsRearNightExtension) "UNLOCKED • ${report.rearNightExtensionMaxJpeg ?: "?"} JPEG" else "Not exposed"
            )
            DiagnosticLine("Dual-View Concurrent", if (report.supportsConcurrentDualView) "UNLOCKED (Rear + Front)" else "Not exposed")
            DiagnosticLine("Slow-Mo Engine", "2.5× Cinema (60→24fps, Full LUTs)")
            DiagnosticLine(
                "Concurrent Camera Sets",
                if (report.concurrentCameraSets.isEmpty()) "None" else report.concurrentCameraSets.joinToString(" | ") { it.joinToString("+") }
            )
            HorizontalDivider(color = PotretColors.PillBorder, modifier = Modifier.padding(vertical = 4.dp))
            report.cameras.forEach { cam ->
                val tag = if (cam.isPhysicalOnly) "Phys" else "Logi"
                val mm = cam.equiv35mm?.let { "${it}mm" } ?: "?"
                val tenBit = if (cam.supports10Bit) "10b" else "8b"
                DiagnosticLine(
                    "$tag ID ${cam.id} (${cam.facing})",
                    "$mm • ${cam.hardwareLevel} • $tenBit • ${"%.1f".format(cam.minZoomRatio)}..${"%.0f".format(cam.maxZoomRatio)}x"
                )
            }
        }

        Spacer(modifier = Modifier.height(22.dp))
    }
}

@Composable
private fun DiagnosticLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = PotretColors.MutedText, fontSize = 12.sp)
        Text(
            text = value,
            color = PotretColors.WarmWhite,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}
