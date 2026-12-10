package com.potret.app.gl

import com.potret.app.camera.CaptureMode
import com.potret.app.video.DualViewLayout
import kotlin.math.roundToInt

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun contains(nx: Float, ny: Float): Boolean =
        nx in left..right && ny in top..bottom
}

data class PixelRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int
)

data class SnapshotGeometry(
    val width: Int,
    val height: Int,
    val rotationDeg: Float
)

object ViewfinderGeometry {

    fun isFull9x16Video(mode: CaptureMode, isOpenGate: Boolean, dualViewLayout: DualViewLayout): Boolean {
        val openGateActive = mode == CaptureMode.VIDEO && isOpenGate && dualViewLayout == DualViewLayout.OFF
        return mode == CaptureMode.VIDEO && !openGateActive
    }

    fun viewfinderAspectRatio(mode: CaptureMode, isOpenGate: Boolean, dualViewLayout: DualViewLayout): Float =
        if (isFull9x16Video(mode, isOpenGate, dualViewLayout)) 9f / 16f else 3f / 4f

    fun cinemaBarInsets(
        isPreviewSurface: Boolean,
        targetWidth: Float,
        targetHeight: Float,
        deviceRotationDeg: Int
    ): Pair<Float, Float> {
        val isLandscapePreview = isPreviewSurface && (deviceRotationDeg == 90 || deviceRotationDeg == 270)
        return when {
            isLandscapePreview -> {
                val activeShort = targetHeight / 2.39f
                val barX = (((targetWidth - activeShort) / targetWidth) * 0.5f).coerceIn(0.08f, 0.28f)
                barX to 0f
            }
            targetWidth > targetHeight -> {
                val activeH = targetWidth / 2.39f
                val barY = (((targetHeight - activeH) / targetHeight) * 0.5f).coerceIn(0.08f, 0.30f)
                0f to barY
            }
            else -> 0f to 0.128f
        }
    }

    fun pipNormalizedPreviewRect(viewfinderWidth: Float, viewfinderHeight: Float): NormalizedRect {
        val w = 0.31f
        val h = (w * viewfinderWidth * (4f / 3f)) / viewfinderHeight.coerceAtLeast(1f)
        val marginX = 0.045f
        val topInset = 0.14f
        return NormalizedRect(
            left = (1f - w - marginX).coerceIn(0f, 1f),
            top = topInset.coerceIn(0f, 1f),
            right = (1f - marginX).coerceIn(0f, 1f),
            bottom = (topInset + h).coerceIn(0f, 1f)
        )
    }

    fun pipGlViewport(targetWidth: Int, targetHeight: Int, flipY: Boolean): PixelRect {
        return if (targetWidth > targetHeight) {
            val pipH = (targetHeight * 0.34f).roundToInt().coerceAtLeast(120)
            val pipW = (pipH * 4f / 3f).roundToInt()
            val margin = (targetHeight * 0.05f).roundToInt()
            PixelRect(
                x = targetWidth - pipW - margin,
                y = if (flipY) margin else targetHeight - pipH - margin,
                width = pipW,
                height = pipH
            )
        } else {
            val pipW = (targetWidth * 0.31f).roundToInt().coerceAtLeast(120)
            val pipH = (pipW * 4f / 3f).roundToInt()
            val marginX = (targetWidth * 0.045f).roundToInt()
            val topInset = (targetHeight * 0.14f).roundToInt()
            PixelRect(
                x = targetWidth - pipW - marginX,
                y = if (flipY) topInset else targetHeight - pipH - topInset,
                width = pipW,
                height = pipH
            )
        }
    }

    fun uprightSnapshotGeometry(
        isOpenGate: Boolean,
        isDualView: Boolean,
        deviceRotationDeg: Int,
        maxEdge: Int = 2560
    ): SnapshotGeometry {
        val is4x3 = isOpenGate && !isDualView
        val longEdge = maxEdge
        val shortEdge = if (is4x3) ((longEdge * 3f / 4f).roundToInt() / 2) * 2 else ((longEdge * 9f / 16f).roundToInt() / 2) * 2
        val isLandscapeHold = deviceRotationDeg == 90 || deviceRotationDeg == 270
        return if (isLandscapeHold) {
            SnapshotGeometry(
                width = longEdge,
                height = shortEdge,
                rotationDeg = if (deviceRotationDeg == 270) 90f else 270f
            )
        } else {
            SnapshotGeometry(
                width = shortEdge,
                height = longEdge,
                rotationDeg = if (deviceRotationDeg == 180) 180f else 0f
            )
        }
    }
}
