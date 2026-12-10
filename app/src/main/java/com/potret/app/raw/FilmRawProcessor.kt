package com.potret.app.raw

import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.util.Log
import android.util.Rational
import com.potret.app.color.ColorLook
import com.potret.app.color.CubeLut
import com.potret.app.color.StyleAdjustment
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class FilmRawSettings(
    val halationStrength: Float = 0.32f,
    val grainStrength: Float = 0.20f
)

object FilmRawProcessor {
    private const val TAG = "FilmRawProcessor"

    fun developRaw(
        rawShorts: ShortArray,
        rawWidth: Int,
        rawHeight: Int,
        rowStrideShorts: Int,
        chars: CameraCharacteristics,
        result: TotalCaptureResult?,
        zoomRatio: Float,
        nativeZoom: Float,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean,
        settings: FilmRawSettings,
        look: ColorLook,
        style: StyleAdjustment,
        customLut: CubeLut?,
        lutStrength: Float = 0.85f,
        isIdealRaw: Boolean = false
    ): Bitmap {
        val t0 = System.currentTimeMillis()

        val cfa = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
            ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
        val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023)
            .toFloat().coerceAtLeast(255f)
        val sensorBlackLevels = extractBlackLevels(chars, result)
        val blackLevels = if (isIdealRaw) FloatArray(4) { 0f } else sensorBlackLevels
        val invRanges = FloatArray(4) { ch -> 1f / (whiteLevel - sensorBlackLevels[ch]).coerceAtLeast(1f) }

        val (rRow, rCol, bRow, bCol) = when (cfa) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> intArrayOf(0, 0, 1, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(0, 1, 1, 0)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 0, 0, 1)
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(1, 1, 0, 0)
            else -> intArrayOf(0, 0, 1, 1)
        }

        val digitalZoom = (zoomRatio / nativeZoom.coerceAtLeast(0.5f)).coerceIn(1.0f, 8.0f)
        val cropW = (((rawWidth / digitalZoom).toInt()) and 0xFFFE).coerceIn(64, rawWidth)
        val cropH = (((rawHeight / digitalZoom).toInt()) and 0xFFFE).coerceIn(64, rawHeight)
        val cropX = (((rawWidth - cropW) / 2) and 0xFFFE).coerceAtLeast(0)
        val cropY = (((rawHeight - cropH) / 2) and 0xFFFE).coerceAtLeast(0)

        val use2x2Binning = cropW > 4500 || cropH > 3500
        val outW = if (use2x2Binning) cropW / 2 else cropW
        val outH = if (use2x2Binning) cropH / 2 else cropH

        val shadingMap = if (isIdealRaw) null else result?.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
        val shCols = shadingMap?.columnCount ?: 0
        val shRows = shadingMap?.rowCount ?: 0
        val shGains = if (shadingMap != null && shCols > 1 && shRows > 1) {
            FloatArray(shCols * shRows * 4).also { shadingMap.copyGainFactors(it, 0) }
        } else null

        val invRawW = 1f / max(1, rawWidth - 1)
        val invRawH = 1f / max(1, rawHeight - 1)

        fun sampleBayer(sx: Int, sy: Int): Float {
            val cx = sx.coerceIn(0, rawWidth - 1)
            val cy = sy.coerceIn(0, rawHeight - 1)
            val rawIdx = cy * rowStrideShorts + cx
            if (rawIdx < 0 || rawIdx >= rawShorts.size) return 0f
            val rawVal = (rawShorts[rawIdx].toInt() and 0xFFFF).toFloat()
            val py = cy and 1
            val px = cx and 1
            val pIdx = (py shl 1) or px
            var v = (rawVal - blackLevels[pIdx]) * invRanges[pIdx]
            if (v <= 0f) return 0f

            if (shGains != null) {
                val gx = (cx * invRawW * (shCols - 1)).coerceIn(0f, (shCols - 1).toFloat())
                val gy = (cy * invRawH * (shRows - 1)).coerceIn(0f, (shRows - 1).toFloat())
                val x0 = gx.toInt().coerceAtMost(shCols - 2)
                val y0 = gy.toInt().coerceAtMost(shRows - 2)
                val fx = gx - x0
                val fy = gy - y0
                val ch = cfaToRggbChannel(cfa, py, px)
                val g00 = shGains[(y0 * shCols + x0) * 4 + ch]
                val g10 = shGains[(y0 * shCols + (x0 + 1)) * 4 + ch]
                val g01 = shGains[((y0 + 1) * shCols + x0) * 4 + ch]
                val g11 = shGains[((y0 + 1) * shCols + (x0 + 1)) * 4 + ch]
                val gain = (g00 + (g10 - g00) * fx) * (1f - fy) + (g01 + (g11 - g01) * fx) * fy
                v *= gain.coerceIn(0.8f, 3.5f)
            }
            return v
        }

        val camToLinearSrgb = computeCameraToLinearSrgbMatrix(chars)
        val m00 = camToLinearSrgb[0]; val m01 = camToLinearSrgb[1]; val m02 = camToLinearSrgb[2]
        val m10 = camToLinearSrgb[3]; val m11 = camToLinearSrgb[4]; val m12 = camToLinearSrgb[5]
        val m20 = camToLinearSrgb[6]; val m21 = camToLinearSrgb[7]; val m22 = camToLinearSrgb[8]

        val dsStep = max(2, ((cropW / 960) and 0xFFFE).coerceAtLeast(2))
        val dw = (cropW / dsStep).coerceAtLeast(32)
        val dh = (cropH / dsStep).coerceAtLeast(32)
        val dn = dw * dh
        val dsR = FloatArray(dn)
        val dsG = FloatArray(dn)
        val dsB = FloatArray(dn)

        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0
        for (dy in 0 until dh) {
            val baseY = (cropY + dy * dsStep) and 0xFFFE
            val rowOff = dy * dw
            for (dx in 0 until dw) {
                val baseX = (cropX + dx * dsStep) and 0xFFFE
                val q00 = sampleBayer(baseX, baseY)
                val q01 = sampleBayer(baseX + 1, baseY)
                val q10 = sampleBayer(baseX, baseY + 1)
                val q11 = sampleBayer(baseX + 1, baseY + 1)

                val r = when { rRow == 0 && rCol == 0 -> q00; rRow == 0 -> q01; rCol == 0 -> q10; else -> q11 }
                val b = when { bRow == 0 && bCol == 0 -> q00; bRow == 0 -> q01; bCol == 0 -> q10; else -> q11 }
                val g = (q00 + q01 + q10 + q11 - r - b) * 0.5f

                dsR[rowOff + dx] = r
                dsG[rowOff + dx] = g
                dsB[rowOff + dx] = b
                sumR += r; sumG += g; sumB += b
            }
        }

        val wb = computeWhiteBalanceGains(result, sumR, sumG, sumB)
        val wbR = wb[0]; val wbG = wb[1]; val wbB = wb[2]

        val postRawBoost = ((result?.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100f)
            .coerceIn(1.0f, 16.0f)

        val lumaSamples = FloatArray(dn)
        var logLumaSum = 0.0
        var lumaCount = 0
        for (i in 0 until dn) {
            val sr = dsR[i] * wbR * postRawBoost
            val sg = dsG[i] * wbG * postRawBoost
            val sb = dsB[i] * wbB * postRawBoost
            val lr = (m00 * sr + m01 * sg + m02 * sb).coerceAtLeast(0f)
            val lg = (m10 * sr + m11 * sg + m12 * sb).coerceAtLeast(0f)
            val lb = (m20 * sr + m21 * sg + m22 * sb).coerceAtLeast(0f)
            dsR[i] = lr; dsG[i] = lg; dsB[i] = lb

            val y = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
            lumaSamples[i] = y
        }

        val sortedSamples = lumaSamples.copyOf()
        sortedSamples.sort()
        val p01 = sortedSamples[(dn * 0.01f).toInt().coerceIn(0, dn - 1)]
        val blackFloor = (p01 * 0.75f).coerceIn(0f, 0.035f)

        for (i in 0 until dn) {
            val y = (lumaSamples[i] - blackFloor).coerceAtLeast(0f)
            if (y > 0.001f && y < 4.0f) {
                logLumaSum += ln(y.toDouble())
                lumaCount++
            }
        }

        val avgLogLuma = if (lumaCount > 64) exp(logLumaSum / lumaCount).toFloat() else 0.12f
        val autoGain = (0.16f / avgLogLuma.coerceIn(0.015f, 0.45f)).coerceIn(0.45f, 8.0f)
        val totalExposure = postRawBoost * autoGain * 2.0f.pow(style.tone * 0.28f)
        val scaledBlackFloor = blackFloor * autoGain * 2.0f.pow(style.tone * 0.28f)

        val haloMap: FloatArray? = if (settings.halationStrength > 0.02f) {
            val hiMask = FloatArray(dn)
            val threshold = 1.25f
            val dsGain = autoGain * 2.0f.pow(style.tone * 0.28f)
            for (i in 0 until dn) {
                val y = ((0.2126f * dsR[i] + 0.7152f * dsG[i] + 0.0722f * dsB[i]) - blackFloor).coerceAtLeast(0f) * dsGain
                val excess = (y - threshold).coerceAtLeast(0f)
                hiMask[i] = excess / (1f + 0.45f * excess)
            }
            val rTight = (min(dw, dh) * 0.012f).toInt().coerceIn(3, 16)
            val rWide = (min(dw, dh) * 0.032f).toInt().coerceIn(7, 34)
            val tight = separableFloatBlur(separableFloatBlur(hiMask, dw, dh, rTight), dw, dh, rTight)
            val wide = separableFloatBlur(separableFloatBlur(hiMask, dw, dh, rWide), dw, dh, rWide)
            val gain = settings.halationStrength * 0.34f
            FloatArray(dn) { i -> (tight[i] * 0.65f + wide[i] * 0.35f) * gain }
        } else null

        val warmthShift = look.warmth + style.warmth * 0.08f
        val warmRMul = if (abs(warmthShift) > 0.001f) 1f + warmthShift * 1.4f else 1f
        val warmBMul = if (abs(warmthShift) > 0.001f) 1f - warmthShift * 1.25f else 1f
        val contrastBoost = (1.0f + (look.contrast - 1.0f) * 0.45f + style.tone * 0.22f).coerceIn(0.75f, 1.45f)
        val isMono = look.monochrome
        val vigStrength = if (look.vignette > 0.01f) look.vignette * 0.75f else 0.08f
        val grainAmp = settings.grainStrength * 0.055f

        val gpuBitmap = FilmRawGpuProcessor.render(
            FilmRawGpuParams(
                rawShorts = rawShorts,
                rawWidth = rawWidth,
                rawHeight = rawHeight,
                rowStrideShorts = rowStrideShorts,
                cfa = cfa,
                rRow = rRow,
                rCol = rCol,
                bRow = bRow,
                bCol = bCol,
                blackLevels = blackLevels,
                invRanges = invRanges,
                cropX = cropX,
                cropY = cropY,
                outW = cropW,
                outH = cropH,
                use2x2Binning = false,
                shGains = shGains,
                shCols = shCols,
                shRows = shRows,
                wbGains = wb,
                camToLinearSrgb = camToLinearSrgb,
                totalExposure = totalExposure,
                scaledBlackFloor = scaledBlackFloor,
                haloMap = haloMap,
                haloW = dw,
                haloH = dh,
                warmRMul = warmRMul,
                warmBMul = warmBMul,
                contrastBoost = contrastBoost,
                isMono = isMono,
                vigStrength = vigStrength,
                grainAmp = grainAmp,
                customLut = customLut,
                lutStrength = lutStrength,
                rotationDegrees = rotationDegrees,
                mirrorHorizontal = mirrorHorizontal
            )
        )
        if (gpuBitmap != null) {
            Log.i(TAG, "Developed Film RAW (GPU) ${rawWidth}x${rawHeight} -> ${gpuBitmap.width}x${gpuBitmap.height} in ${System.currentTimeMillis() - t0}ms")
            return gpuBitmap
        }

        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val invOutW = 1f / max(1, outW - 1)
        val invOutH = 1f / max(1, outH - 1)
        val haloScaleX = (dw - 1).toFloat() / max(1, outW - 1)
        val haloScaleY = (dh - 1).toFloat() / max(1, outH - 1)

        val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        val rowsPerWorker = (outH + workerCount - 1) / workerCount
        val pool = Executors.newFixedThreadPool(workerCount)
        val latch = CountDownLatch(workerCount)
        val bitmapLock = Any()

        try {
            for (wIdx in 0 until workerCount) {
                val yFrom = wIdx * rowsPerWorker
                val yTo = min(outH, yFrom + rowsPerWorker)
                pool.execute {
                    try {
                        if (yFrom < yTo) {
                            val stripRows = 64
                            val stripPixels = IntArray(outW * stripRows)
                            val agxOut = FloatArray(3)
                            var rng = (0x9E3779B9.toInt() xor (wIdx * 0x45D9F3B))
                            val ringW = cropW + 4
                            val bayerRing = Array(5) { FloatArray(ringW) }
                            var ringFilledUpTo = -999

                            fun fillBayerRow(targetSy: Int, dst: FloatArray) {
                                val cy = targetSy.coerceIn(0, rawHeight - 1)
                                for (rx in 0 until ringW) {
                                    dst[rx] = sampleBayer(cropX + rx - 2, cy)
                                }
                            }

                            var yStart = yFrom
                            while (yStart < yTo) {
                                val hChunk = min(stripRows, yTo - yStart)
                                for (ly in 0 until hChunk) {
                                    val y = yStart + ly
                                    val dy = (y * invOutH) - 0.5f
                                    val dy2 = dy * dy
                                    val stripRowOff = ly * outW

                                    val hy = y * haloScaleY
                                    val hy0 = hy.toInt().coerceIn(0, dh - 2)
                                    val hwy = hy - hy0
                                    val hr0 = hy0 * dw
                                    val hr1 = (hy0 + 1) * dw

                                    if (!use2x2Binning) {
                                        val sy = cropY + y
                                        if (ringFilledUpTo != sy - 1) {
                                            for (k in -2..2) {
                                                fillBayerRow(sy + k, bayerRing[((sy + k) % 5 + 5) % 5])
                                            }
                                        } else {
                                            fillBayerRow(sy + 2, bayerRing[((sy + 2) % 5 + 5) % 5])
                                        }
                                        ringFilledUpTo = sy
                                    }

                                    val syCur = cropY + y
                                    val rM2 = bayerRing[((syCur - 2) % 5 + 5) % 5]
                                    val rM1 = bayerRing[((syCur - 1) % 5 + 5) % 5]
                                    val r0  = bayerRing[((syCur) % 5 + 5) % 5]
                                    val rP1 = bayerRing[((syCur + 1) % 5 + 5) % 5]
                                    val rP2 = bayerRing[((syCur + 2) % 5 + 5) % 5]
                                    val yMod = syCur and 1

                                    for (x in 0 until outW) {
                                        var sr: Float
                                        var sg: Float
                                        var sb: Float

                                        if (use2x2Binning) {
                                            val bx = (cropX + x * 2) and 0xFFFE
                                            val by = (cropY + y * 2) and 0xFFFE
                                            val q00 = sampleBayer(bx, by)
                                            val q01 = sampleBayer(bx + 1, by)
                                            val q10 = sampleBayer(bx, by + 1)
                                            val q11 = sampleBayer(bx + 1, by + 1)
                                            sr = when { rRow == 0 && rCol == 0 -> q00; rRow == 0 -> q01; rCol == 0 -> q10; else -> q11 }
                                            sb = when { bRow == 0 && bCol == 0 -> q00; bRow == 0 -> q01; bCol == 0 -> q10; else -> q11 }
                                            sg = (q00 + q01 + q10 + q11 - sr - sb) * 0.5f
                                        } else {
                                            val rx = x + 2
                                            val xMod = (cropX + x) and 1
                                            val c = r0[rx]
                                            if (yMod == rRow && xMod == rCol) {
                                                sr = c
                                                sg = ((4f * c + 2f * (rM1[rx] + rP1[rx] + r0[rx - 1] + r0[rx + 1])
                                                    - (rM2[rx] + rP2[rx] + r0[rx - 2] + r0[rx + 2])) * 0.125f).coerceAtLeast(0f)
                                                sb = ((6f * c + 2f * (rM1[rx - 1] + rM1[rx + 1] + rP1[rx - 1] + rP1[rx + 1])
                                                    - 1.5f * (rM2[rx] + rP2[rx] + r0[rx - 2] + r0[rx + 2])) * 0.125f).coerceAtLeast(0f)
                                            } else if (yMod == bRow && xMod == bCol) {
                                                sb = c
                                                sg = ((4f * c + 2f * (rM1[rx] + rP1[rx] + r0[rx - 1] + r0[rx + 1])
                                                    - (rM2[rx] + rP2[rx] + r0[rx - 2] + r0[rx + 2])) * 0.125f).coerceAtLeast(0f)
                                                sr = ((6f * c + 2f * (rM1[rx - 1] + rM1[rx + 1] + rP1[rx - 1] + rP1[rx + 1])
                                                    - 1.5f * (rM2[rx] + rP2[rx] + r0[rx - 2] + r0[rx + 2])) * 0.125f).coerceAtLeast(0f)
                                            } else if (yMod == rRow) {
                                                sg = c
                                                sr = ((5f * c + 4f * (r0[rx - 1] + r0[rx + 1])
                                                    - (rM1[rx - 1] + rM1[rx + 1] + rP1[rx - 1] + rP1[rx + 1] + r0[rx - 2] + r0[rx + 2])
                                                    + 0.5f * (rM2[rx] + rP2[rx])) * 0.125f).coerceAtLeast(0f)
                                                sb = ((5f * c + 4f * (rM1[rx] + rP1[rx])
                                                    - (rM1[rx - 1] + rM1[rx + 1] + rP1[rx - 1] + rP1[rx + 1] + rM2[rx] + rP2[rx])
                                                    + 0.5f * (r0[rx - 2] + r0[rx + 2])) * 0.125f).coerceAtLeast(0f)
                                            } else {
                                                sg = c
                                                sb = ((5f * c + 4f * (r0[rx - 1] + r0[rx + 1])
                                                    - (rM1[rx - 1] + rM1[rx + 1] + rP1[rx - 1] + rP1[rx + 1] + r0[rx - 2] + r0[rx + 2])
                                                    + 0.5f * (rM2[rx] + rP2[rx])) * 0.125f).coerceAtLeast(0f)
                                                sr = ((5f * c + 4f * (rM1[rx] + rP1[rx])
                                                    - (rM1[rx - 1] + rM1[rx + 1] + rP1[rx - 1] + rP1[rx + 1] + rM2[rx] + rP2[rx])
                                                    + 0.5f * (r0[rx - 2] + r0[rx + 2])) * 0.125f).coerceAtLeast(0f)
                                            }
                                        }

                                        sr *= wbR; sg *= wbG; sb *= wbB
                                        var lr = ((m00 * sr + m01 * sg + m02 * sb).coerceAtLeast(0f) * totalExposure - scaledBlackFloor).coerceAtLeast(0f)
                                        var lg = ((m10 * sr + m11 * sg + m12 * sb).coerceAtLeast(0f) * totalExposure - scaledBlackFloor).coerceAtLeast(0f)
                                        var lb = ((m20 * sr + m21 * sg + m22 * sb).coerceAtLeast(0f) * totalExposure - scaledBlackFloor).coerceAtLeast(0f)

                                        if (haloMap != null) {
                                            val hx = x * haloScaleX
                                            val hx0 = hx.toInt().coerceIn(0, dw - 2)
                                            val hwx = hx - hx0
                                            val halo = (haloMap[hr0 + hx0] * (1f - hwx) + haloMap[hr0 + hx0 + 1] * hwx) * (1f - hwy) +
                                                (haloMap[hr1 + hx0] * (1f - hwx) + haloMap[hr1 + hx0 + 1] * hwx) * hwy
                                            if (halo > 0.0005f) {
                                                lr += halo
                                                lg += halo * 0.26f
                                                lb += halo * 0.05f
                                            }
                                        }

                                        lr *= warmRMul
                                        lb *= warmBMul
                                        applyAgxTransform(lr, lg, lb, contrastBoost, agxOut)
                                        var dr = agxOut[0]
                                        var dg = agxOut[1]
                                        var db = agxOut[2]

                                        val luma = (0.2126f * dr + 0.7152f * dg + 0.0722f * db).coerceIn(0f, 1f)
                                        if (isMono) {
                                            val mono = (0.35f * dr + 0.55f * dg + 0.10f * db).coerceIn(0f, 1f)
                                            dr = mono; dg = mono; db = mono
                                        } else {
                                            val shW = (1f - luma) * (1f - luma)
                                            val hiW = luma * luma
                                            dr += -0.010f * shW + 0.016f * hiW
                                            dg += -0.004f * shW + 0.009f * hiW
                                            db +=  0.012f * shW - 0.014f * hiW

                                            if (customLut != null) {
                                                val mapped = customLut.sample(dr, dg, db)
                                                val blend = (lutStrength * 0.70f).coerceIn(0f, 1f)
                                                dr += (mapped[0] - dr) * blend
                                                dg += (mapped[1] - dg) * blend
                                                db += (mapped[2] - db) * blend
                                            }
                                        }

                                        val dx = (x * invOutW) - 0.5f
                                        val vig = (1f - (dx * dx + dy2) * 1.85f * vigStrength).coerceIn(0.55f, 1f)
                                        dr *= vig; dg *= vig; db *= vig

                                        if (grainAmp > 0.0005f) {
                                            rng = rng xor (rng shl 13); rng = rng xor (rng ushr 17); rng = rng xor (rng shl 5)
                                            val n1 = ((rng and 0xFFFF) / 32768f) - 1f
                                            rng = rng xor (rng shl 13); rng = rng xor (rng ushr 17); rng = rng xor (rng shl 5)
                                            val n2 = ((rng and 0xFFFF) / 32768f) - 1f
                                            val gVal = ((n1 + n2) * 0.5f) * grainAmp * (4f * luma * (1f - luma)).coerceIn(0.08f, 1f)
                                            dr += gVal; dg += gVal * 0.96f; db += gVal * 1.04f
                                        }

                                        val ir = (dr.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                                        val ig = (dg.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                                        val ib = (db.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                                        stripPixels[stripRowOff + x] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
                                    }
                                }

                                synchronized(bitmapLock) {
                                    bitmap.setPixels(stripPixels, 0, outW, 0, yStart, outW, hChunk)
                                }
                                yStart += hChunk
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } finally {
            pool.shutdown()
        }

        val finalBitmap = rotateAndMirror(bitmap, rotationDegrees, mirrorHorizontal)
        Log.i(TAG, "Developed Film RAW (CPU) ${rawWidth}x${rawHeight} -> ${finalBitmap.width}x${finalBitmap.height} in ${System.currentTimeMillis() - t0}ms")
        return finalBitmap
    }

    private fun applyAgxTransform(
        rIn: Float,
        gIn: Float,
        bIn: Float,
        contrastBoost: Float,
        out: FloatArray
    ) {
        val r = rIn.coerceAtLeast(1e-6f)
        val g = gIn.coerceAtLeast(1e-6f)
        val b = bIn.coerceAtLeast(1e-6f)

        val ir = 0.84247906f * r + 0.07843360f * g + 0.07922375f * b
        val ig = 0.04232824f * r + 0.87846864f * g + 0.07916613f * b
        val ib = 0.04237565f * r + 0.07843360f * g + 0.87914297f * b

        val minEv = -8.674f
        val invSpan = 1f / 11.0f
        val invLn2 = 1.44269504f

        val lr = ((ln(ir.coerceAtLeast(1e-6f)) * invLn2 - minEv) * invSpan).coerceIn(0f, 1f)
        val lg = ((ln(ig.coerceAtLeast(1e-6f)) * invLn2 - minEv) * invSpan).coerceIn(0f, 1f)
        val lb = ((ln(ib.coerceAtLeast(1e-6f)) * invLn2 - minEv) * invSpan).coerceIn(0f, 1f)

        val sr = agxSigmoid(lr)
        val sg = agxSigmoid(lg)
        val sb = agxSigmoid(lb)

        var or_ = ( 1.19687900f * sr - 0.09802088f * sg - 0.09902974f * sb).coerceIn(0f, 1f)
        var og  = (-0.05289685f * sr + 1.15190313f * sg - 0.09896118f * sb).coerceIn(0f, 1f)
        var ob  = (-0.05297163f * sr - 0.09804345f * sg + 1.15107367f * sb).coerceIn(0f, 1f)

        val punchPow = (1.15f * contrastBoost).coerceIn(0.90f, 1.55f)
        or_ = ((or_ - 0.015f) / 0.965f).coerceIn(0f, 1f).pow(punchPow)
        og  = ((og  - 0.015f) / 0.965f).coerceIn(0f, 1f).pow(punchPow)
        ob  = ((ob  - 0.015f) / 0.965f).coerceIn(0f, 1f).pow(punchPow)

        val l = (0.2126f * or_ + 0.7152f * og + 0.0722f * ob).coerceIn(0f, 1f)
        val satMul = (1.20f + (contrastBoost - 1.0f) * 0.30f).coerceIn(0.90f, 1.50f)
        or_ = (l + (or_ - l) * satMul).coerceIn(0f, 1f)
        og  = (l + (og  - l) * satMul).coerceIn(0f, 1f)
        ob  = (l + (ob  - l) * satMul).coerceIn(0f, 1f)

        out[0] = or_
        out[1] = og
        out[2] = ob
    }

    private fun agxSigmoid(x: Float): Float {
        val x2 = x * x
        val x4 = x2 * x2
        return (15.5f * x4 * x2
            - 40.14f * x4 * x
            + 31.96f * x4
            - 6.868f * x2 * x
            + 0.4298f * x2
            + 0.1191f * x
            - 0.00232f).coerceIn(0f, 1f)
    }

    private fun separableFloatBlur(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceIn(1, min(w, h) / 3)
        val invDiv = 1f / (r * 2 + 1)
        val temp = FloatArray(w * h)
        val out = FloatArray(w * h)

        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (dx in -r..r) sum += src[row + dx.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                temp[row + x] = sum * invDiv
                sum += src[row + (x + r + 1).coerceAtMost(w - 1)] - src[row + (x - r).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (dy in -r..r) sum += temp[dy.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum * invDiv
                sum += temp[(y + r + 1).coerceAtMost(h - 1) * w + x] - temp[(y - r).coerceAtLeast(0) * w + x]
            }
        }
        return out
    }

    private fun extractBlackLevels(chars: CameraCharacteristics, result: TotalCaptureResult?): FloatArray {
        val dyn = result?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
        if (dyn != null && dyn.size == 4) return dyn
        val pat = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        if (pat != null) {
            return floatArrayOf(
                pat.getOffsetForIndex(0, 0).toFloat(),
                pat.getOffsetForIndex(1, 0).toFloat(),
                pat.getOffsetForIndex(0, 1).toFloat(),
                pat.getOffsetForIndex(1, 1).toFloat()
            )
        }
        return floatArrayOf(64f, 64f, 64f, 64f)
    }

    private fun cfaToRggbChannel(cfa: Int, py: Int, px: Int): Int {
        return when (cfa) {
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> (py shl 1) or px
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> when ((py shl 1) or px) {
                0 -> 1; 1 -> 0; 2 -> 3; else -> 2
            }
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> when ((py shl 1) or px) {
                0 -> 1; 1 -> 3; 2 -> 0; else -> 2
            }
            CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> when ((py shl 1) or px) {
                0 -> 3; 1 -> 1; 2 -> 2; else -> 0
            }
            else -> (py shl 1) or px
        }
    }

    private fun computeWhiteBalanceGains(
        result: TotalCaptureResult?,
        sumR: Double,
        sumG: Double,
        sumB: Double
    ): FloatArray {
        val neutral: Array<Rational>? = result?.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)
        if (neutral != null && neutral.size >= 3) {
            val nr = neutral[0].toFloat()
            val ng = neutral[1].toFloat()
            val nb = neutral[2].toFloat()
            if (nr > 0.05f && ng > 0.05f && nb > 0.05f) {
                val gg = (1f / ng).coerceAtLeast(1e-4f)
                val gr = (1f / nr) / gg
                val gb = (1f / nb) / gg
                return floatArrayOf(gr.coerceIn(0.6f, 4.5f), 1.0f, gb.coerceIn(0.6f, 4.5f))
            }
        }

        val ccGains: RggbChannelVector? = result?.get(CaptureResult.COLOR_CORRECTION_GAINS)
        if (ccGains != null && ccGains.red > 0.2f && ccGains.blue > 0.2f) {
            val g = ((ccGains.greenEven + ccGains.greenOdd) * 0.5f).coerceAtLeast(0.1f)
            return floatArrayOf(
                (ccGains.red / g).coerceIn(0.6f, 4.5f),
                1.0f,
                (ccGains.blue / g).coerceIn(0.6f, 4.5f)
            )
        }

        val gr = (sumG / sumR.coerceAtLeast(1e-4)).toFloat().coerceIn(0.7f, 3.5f)
        val gb = (sumG / sumB.coerceAtLeast(1e-4)).toFloat().coerceIn(0.7f, 3.5f)
        return floatArrayOf(gr, 1.0f, gb)
    }

    private fun computeCameraToLinearSrgbMatrix(chars: CameraCharacteristics): FloatArray {
        val xyzD50ToSrgb = floatArrayOf(
             3.1338561f, -1.6168667f, -0.4906146f,
            -0.9787684f,  1.9161415f,  0.0334540f,
             0.0719453f, -0.2289914f,  1.4052427f
        )

        val fm = chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2)
            ?: chars.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)
        if (fm != null) {
            val combined = matMul3x3(xyzD50ToSrgb, colorSpaceTransformToFloat9(fm))
            normalizeMatrixRows(combined)
            return combined
        }

        val ct = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)
            ?: chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)
        if (ct != null) {
            val inv = invert3x3(colorSpaceTransformToFloat9(ct))
            if (inv != null) {
                val combined = matMul3x3(xyzD50ToSrgb, inv)
                normalizeMatrixRows(combined)
                return combined
            }
        }

        return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    }

    private fun colorSpaceTransformToFloat9(t: ColorSpaceTransform): FloatArray {
        val out = FloatArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                out[row * 3 + col] = t.getElement(col, row).toFloat()
            }
        }
        return out
    }

    private fun matMul3x3(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (r in 0..2) {
            for (c in 0..2) {
                out[r * 3 + c] =
                    a[r * 3 + 0] * b[0 * 3 + c] +
                    a[r * 3 + 1] * b[1 * 3 + c] +
                    a[r * 3 + 2] * b[2 * 3 + c]
            }
        }
        return out
    }

    private fun normalizeMatrixRows(m: FloatArray) {
        for (r in 0..2) {
            val sum = m[r * 3] + m[r * 3 + 1] + m[r * 3 + 2]
            if (abs(sum) > 0.1f) {
                m[r * 3] /= sum
                m[r * 3 + 1] /= sum
                m[r * 3 + 2] /= sum
            }
        }
    }

    private fun invert3x3(m: FloatArray): FloatArray? {
        val a = m[0]; val b = m[1]; val c = m[2]
        val d = m[3]; val e = m[4]; val f = m[5]
        val g = m[6]; val h = m[7]; val i = m[8]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (abs(det) < 1e-6f) return null
        val invDet = 1f / det
        return floatArrayOf(
            (e * i - f * h) * invDet, (c * h - b * i) * invDet, (b * f - c * e) * invDet,
            (f * g - d * i) * invDet, (a * i - c * g) * invDet, (c * d - a * f) * invDet,
            (d * h - e * g) * invDet, (b * g - a * h) * invDet, (a * e - b * d) * invDet
        )
    }

    private fun rotateAndMirror(src: Bitmap, rotationDegrees: Int, mirrorHorizontal: Boolean): Bitmap {
        val m = Matrix()
        val norm = ((rotationDegrees % 360) + 360) % 360
        if (norm != 0) m.postRotate(norm.toFloat())
        if (mirrorHorizontal) m.postScale(-1f, 1f)
        if (m.isIdentity) return src
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out !== src) src.recycle()
        return out
    }
}
