package com.potret.app.coach

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class SmartFrameSuggestion(
    val hasSubject: Boolean = false,
    val subjectX: Float = 0.5f,
    val subjectY: Float = 0.5f,
    val targetX: Float = 0.333f,
    val targetY: Float = 0.333f,
    val isAligned: Boolean = false,
    val isFaceSubject: Boolean = false,
    val hintText: String? = null
)

class SmartFrameAnalyzer {

    private var smoothSubX = 0.5f
    private var smoothSubY = 0.5f
    private var hasSmooth = false

    private var lockedTargetX = 0.333f
    private var lockedTargetY = 0.333f
    private var lastFaceTimestampMs = 0L

    fun onFaceDetected(
        eyeNormX: Float,
        eyeNormY: Float,
        isPortraitMode: Boolean,
        isLevel: Boolean,
        nowMs: Long
    ): SmartFrameSuggestion {
        lastFaceTimestampMs = nowMs
        val clampedX = eyeNormX.coerceIn(0.08f, 0.92f)
        val clampedY = eyeNormY.coerceIn(0.08f, 0.92f)
        updateSmoothSubject(clampedX, clampedY, alpha = 0.28f)

        val candidates = if (isPortraitMode) {
            listOf(0.50f to 0.33f, 0.35f to 0.33f, 0.65f to 0.33f)
        } else {
            listOf(0.333f to 0.333f, 0.667f to 0.333f, 0.50f to 0.333f)
        }
        return buildSuggestion(
            candidates = candidates,
            isFace = true,
            isLevel = isLevel
        )
    }

    fun onSaliencyFrame(
        rgbaBytes: ByteArray,
        w: Int,
        h: Int,
        isPortraitMode: Boolean,
        isLevel: Boolean,
        nowMs: Long
    ): SmartFrameSuggestion? {
        if (nowMs - lastFaceTimestampMs < 600L) return null
        if (rgbaBytes.size < w * h * 4 || w < 12 || h < 12) return null

        var bgR = 0f; var bgG = 0f; var bgB = 0f; var bgCount = 0
        fun sampleBorder(x: Int, y: Int) {
            val i = (y * w + x) * 4
            bgR += (rgbaBytes[i].toInt() and 0xFF)
            bgG += (rgbaBytes[i + 1].toInt() and 0xFF)
            bgB += (rgbaBytes[i + 2].toInt() and 0xFF)
            bgCount++
        }
        for (x in 0 until w step 2) {
            sampleBorder(x, 1)
            sampleBorder(x, h - 2)
        }
        for (y in 2 until h - 2 step 2) {
            sampleBorder(1, y)
            sampleBorder(w - 2, y)
        }
        bgR /= max(1, bgCount); bgG /= max(1, bgCount); bgB /= max(1, bgCount)

        val luma = FloatArray(w * h)
        for (i in 0 until w * h) {
            val o = i * 4
            val r = (rgbaBytes[o].toInt() and 0xFF)
            val g = (rgbaBytes[o + 1].toInt() and 0xFF)
            val b = (rgbaBytes[o + 2].toInt() and 0xFF)
            luma[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }

        val xMin = (w * 0.12f).toInt()
        val xMax = (w * 0.88f).toInt()
        val yMin = (h * 0.12f).toInt()
        val yMax = (h * 0.88f).toInt()

        var totalWeight = 0.0
        var sumX = 0.0
        var sumY = 0.0
        var peakSal = 0f

        for (y in yMin until yMax) {
            val row = y * w
            val ny = y.toFloat() / h
            for (x in xMin until xMax) {
                val idx = row + x
                val gx = abs(luma[idx + 1] - luma[idx - 1])
                val gy = abs(luma[idx + w] - luma[idx - w])
                val edge = (gx + gy) * 0.5f

                val o = idx * 4
                val dr = abs((rgbaBytes[o].toInt() and 0xFF) - bgR)
                val dg = abs((rgbaBytes[o + 1].toInt() and 0xFF) - bgG)
                val db = abs((rgbaBytes[o + 2].toInt() and 0xFF) - bgB)
                val colorDiff = (dr + dg + db) * 0.333f

                val sal = edge * 0.65f + colorDiff * 0.45f
                if (sal > peakSal) peakSal = sal

                if (sal > 26f) {
                    val nx = x.toFloat() / w
                    val dx = nx - 0.5f
                    val dy = ny - 0.5f
                    val centerBias = (1.0f - (dx * dx + dy * dy) * 1.1f).coerceIn(0.35f, 1.0f)
                    val wgt = (sal - 24f) * (sal - 24f) * centerBias
                    sumX += nx * wgt
                    sumY += ny * wgt
                    totalWeight += wgt
                }
            }
        }

        if (totalWeight < 18_000.0 || peakSal < 38f) {
            hasSmooth = false
            return SmartFrameSuggestion(hasSubject = false)
        }

        val rawX = (sumX / totalWeight).toFloat().coerceIn(0.12f, 0.88f)
        val rawY = (1f - (sumY / totalWeight).toFloat()).coerceIn(0.12f, 0.88f)
        updateSmoothSubject(rawX, rawY, alpha = 0.20f)

        val candidates = if (isPortraitMode) {
            listOf(0.50f to 0.36f, 0.333f to 0.333f, 0.667f to 0.333f)
        } else {
            listOf(
                0.333f to 0.333f,
                0.667f to 0.333f,
                0.333f to 0.667f,
                0.667f to 0.667f
            )
        }

        return buildSuggestion(candidates = candidates, isFace = false, isLevel = isLevel)
    }

    fun reset() {
        hasSmooth = false
    }

    private fun updateSmoothSubject(x: Float, y: Float, alpha: Float) {
        if (!hasSmooth) {
            smoothSubX = x
            smoothSubY = y
            hasSmooth = true
        } else {
            smoothSubX += (x - smoothSubX) * alpha
            smoothSubY += (y - smoothSubY) * alpha
        }
    }

    private fun buildSuggestion(
        candidates: List<Pair<Float, Float>>,
        isFace: Boolean,
        isLevel: Boolean
    ): SmartFrameSuggestion {
        val curDist = hypot(smoothSubX - lockedTargetX, smoothSubY - lockedTargetY)
        var bestX = lockedTargetX
        var bestY = lockedTargetY
        var bestDist = curDist

        val currentIsValid = candidates.any { abs(it.first - lockedTargetX) < 0.03f && abs(it.second - lockedTargetY) < 0.03f }
        if (!currentIsValid) {
            bestDist = Float.POSITIVE_INFINITY
        }

        for ((cx, cy) in candidates) {
            val d = hypot(smoothSubX - cx, smoothSubY - cy)
            if (d < bestDist - (if (currentIsValid) 0.065f else 0f)) {
                bestDist = d
                bestX = cx
                bestY = cy
            }
        }
        lockedTargetX = bestX
        lockedTargetY = bestY

        val finalDist = hypot(smoothSubX - lockedTargetX, smoothSubY - lockedTargetY)
        val aligned = finalDist <= 0.068f && isLevel
        val hint = when {
            aligned -> "Best Shot"
            finalDist <= 0.068f && !isLevel -> "Level horizon"
            isFace && smoothSubY > 0.45f -> "Tilt down slightly"
            isFace && smoothSubY < 0.22f -> "Tilt up slightly"
            else -> null
        }

        return SmartFrameSuggestion(
            hasSubject = true,
            subjectX = smoothSubX,
            subjectY = smoothSubY,
            targetX = lockedTargetX,
            targetY = lockedTargetY,
            isAligned = aligned,
            isFaceSubject = isFace,
            hintText = hint
        )
    }
}
