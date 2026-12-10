package com.potret.app.raw

import android.util.Log
import com.potret.app.util.PotretWorkerPool
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class BurstRawFrameInput(
    val rawShorts: ShortArray,
    val width: Int,
    val height: Int,
    val rowStrideShorts: Int,
    val iso: Int?,
    val exposureNs: Long?
)

data class BurstMergeResult(
    val mergedShorts: ShortArray,
    val referenceIndex: Int,
    val framesUsed: Int
)

object BurstRawMerger {
    private const val TAG = "BurstRawMerger"
    private const val TILE_SIZE = 64

    fun merge(
        frames: List<BurstRawFrameInput>,
        blackLevel: Float,
        whiteLevel: Float
    ): BurstMergeResult {
        if (frames.isEmpty()) error("Empty burst")
        if (frames.size == 1) {
            return BurstMergeResult(frames[0].rawShorts, referenceIndex = 0, framesUsed = 1)
        }

        val t0 = System.currentTimeMillis()
        val w = frames[0].width
        val h = frames[0].height
        val validFrames = frames.filter { it.width == w && it.height == h && it.rawShorts.isNotEmpty() }
        if (validFrames.size <= 1) {
            val f0 = validFrames.firstOrNull() ?: frames[0]
            return BurstMergeResult(f0.rawShorts, referenceIndex = 0, framesUsed = 1)
        }

        val refIdx = selectSharpestFrameIndex(validFrames)
        val ref = validFrames[refIdx]
        val alts = validFrames.indices.filter { it != refIdx }.map { validFrames[it] }

        val refProduct = ((ref.iso ?: 100).toDouble() * (ref.exposureNs ?: 10_000_000L).toDouble()).coerceAtLeast(1.0)
        val expScales = FloatArray(alts.size) { idx ->
            val alt = alts[idx]
            val altProduct = ((alt.iso ?: ref.iso ?: 100).toDouble() * (alt.exposureNs ?: ref.exposureNs ?: 10_000_000L).toDouble()).coerceAtLeast(1.0)
            (refProduct / altProduct).toFloat().coerceIn(0.5f, 2.0f)
        }

        val tilesX = (w + TILE_SIZE - 1) / TILE_SIZE
        val tilesY = (h + TILE_SIZE - 1) / TILE_SIZE
        val tileCount = tilesX * tilesY
        val altDx = Array(alts.size) { IntArray(tileCount) }
        val altDy = Array(alts.size) { IntArray(tileCount) }

        val refPyrW = w / 4
        val refPyrH = h / 4
        val refPyr = buildGreenPyramid4x(ref, refPyrW, refPyrH)

        for (aIdx in alts.indices) {
            val alt = alts[aIdx]
            val altPyr = buildGreenPyramid4x(alt, refPyrW, refPyrH)
            val (gx, gy) = findGlobalShiftEven(refPyr, altPyr, refPyrW, refPyrH)
            val dxArr = altDx[aIdx]
            val dyArr = altDy[aIdx]
            val scale = expScales[aIdx]
            PotretWorkerPool.parallelRange(tilesY, minChunk = 4) { tyStart, tyEnd ->
                for (ty in tyStart until tyEnd) {
                    val y0 = ty * TILE_SIZE
                    val y1 = min(h - 2, y0 + TILE_SIZE)
                    val rowBase = ty * tilesX
                    for (tx in 0 until tilesX) {
                        val x0 = tx * TILE_SIZE
                        val x1 = min(w - 2, x0 + TILE_SIZE)
                        val (bdx, bdy) = refineTileShiftEven(
                            ref = ref,
                            alt = alt,
                            expScale = scale,
                            blackLevel = blackLevel,
                            x0 = x0,
                            y0 = y0,
                            x1 = x1,
                            y1 = y1,
                            initDx = gx,
                            initDy = gy
                        )
                        val tid = rowBase + tx
                        dxArr[tid] = bdx
                        dyArr[tid] = bdy
                    }
                }
            }
        }

        val outShorts = ShortArray(ref.rawShorts.size)
        val readNoise = (whiteLevel * 0.0024f).coerceAtLeast(4.0f)
        val readNoiseSq = readNoise * readNoise
        val shotK = (whiteLevel / 1023f).coerceIn(1f, 16f) * 0.42f
        val invThreshMul = 1f / 2.65f
        val invSigmaLut = FloatArray(1024) { bin ->
            val v = bin * 64f
            val sig = sqrt(readNoiseSq + shotK * max(0f, v - blackLevel))
            invThreshMul / sig.coerceAtLeast(2f)
        }

        val refBuf = ref.rawShorts
        val refStride = ref.rowStrideShorts
        val altCount = alts.size
        val altBufs = Array(altCount) { alts[it].rawShorts }
        val altStrides = IntArray(altCount) { alts[it].rowStrideShorts }

        PotretWorkerPool.parallelRange(tilesY, minChunk = 2) { tyStart, tyEnd ->
            val tileDx = IntArray(altCount)
            val tileDy = IntArray(altCount)
            for (ty in tyStart until tyEnd) {
                val y0 = ty * TILE_SIZE
                val y1 = min(h, y0 + TILE_SIZE)
                val tileRowOff = ty * tilesX
                for (tx in 0 until tilesX) {
                    val x0 = tx * TILE_SIZE
                    val x1 = min(w, x0 + TILE_SIZE)
                    val tid = tileRowOff + tx
                    for (a in 0 until altCount) {
                        tileDx[a] = altDx[a][tid]
                        tileDy[a] = altDy[a][tid]
                    }
                    for (y in y0 until y1) {
                        val refRowOff = y * refStride
                        for (x in x0 until x1) {
                            val refIdxPx = refRowOff + x
                            if (refIdxPx >= refBuf.size) continue
                            val baseInt = refBuf[refIdxPx].toInt() and 0xFFFF
                            val baseVal = baseInt.toFloat()
                            val invSig = invSigmaLut[(baseInt shr 6).coerceIn(0, 1023)]

                            var sumW = 1.0f
                            var sumV = baseVal

                            for (a in 0 until altCount) {
                                val sx = x + tileDx[a]
                                val sy = y + tileDy[a]
                                if (sx < 0 || sx >= w || sy < 0 || sy >= h) continue
                                val altBuf = altBufs[a]
                                val altIdxPx = sy * altStrides[a] + sx
                                if (altIdxPx < 0 || altIdxPx >= altBuf.size) continue
                                val rawAlt = (altBuf[altIdxPx].toInt() and 0xFFFF).toFloat()
                                val normAlt = blackLevel + (rawAlt - blackLevel) * expScales[a]
                                val u = abs(normAlt - baseVal) * invSig
                                val u2 = u * u
                                val weight = 1.0f / (1.0f + u2 * u2)
                                sumW += weight
                                sumV += normAlt * weight
                            }

                            outShorts[refIdxPx] = (sumV / sumW).roundToInt().coerceIn(0, 65535).toShort()
                        }
                    }
                }
            }
        }

        val dt = System.currentTimeMillis() - t0
        Log.i(TAG, "Merged ${validFrames.size} RAW frames (ref=#$refIdx) in ${dt}ms")
        return BurstMergeResult(
            mergedShorts = outShorts,
            referenceIndex = refIdx,
            framesUsed = validFrames.size
        )
    }

    private fun selectSharpestFrameIndex(frames: List<BurstRawFrameInput>): Int {
        var bestIdx = 0
        var bestScore = -1.0
        for (i in frames.indices) {
            val f = frames[i]
            val buf = f.rawShorts
            val stride = f.rowStrideShorts
            val x0 = (f.width / 4) and 0xFFFE
            val x1 = ((f.width * 3) / 4) and 0xFFFE
            val y0 = (f.height / 4) and 0xFFFE
            val y1 = ((f.height * 3) / 4) and 0xFFFE
            var score = 0.0
            var y = y0 + 2
            while (y < y1 - 2) {
                val rowOff = y * stride
                val upOff = (y - 2) * stride
                val dnOff = (y + 2) * stride
                var x = x0 + 3
                while (x < x1 - 3) {
                    val c = buf[rowOff + x].toInt() and 0xFFFF
                    val l = buf[rowOff + x - 2].toInt() and 0xFFFF
                    val r = buf[rowOff + x + 2].toInt() and 0xFFFF
                    val u = buf[upOff + x].toInt() and 0xFFFF
                    val d = buf[dnOff + x].toInt() and 0xFFFF
                    val lap = abs(4 * c - l - r - u - d)
                    score += lap
                    x += 8
                }
                y += 8
            }
            if (score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun buildGreenPyramid4x(frame: BurstRawFrameInput, pw: Int, ph: Int): IntArray {
        val out = IntArray(pw * ph)
        val buf = frame.rawShorts
        val stride = frame.rowStrideShorts
        for (py in 0 until ph) {
            val sy = py * 4
            val rowOff = sy * stride
            val dstOff = py * pw
            for (px in 0 until pw) {
                val sx = px * 4 + 1
                val idx = rowOff + sx
                out[dstOff + px] = if (idx < buf.size) (buf[idx].toInt() and 0xFFFF) else 0
            }
        }
        return out
    }

    private fun findGlobalShiftEven(refPyr: IntArray, altPyr: IntArray, pw: Int, ph: Int): Pair<Int, Int> {
        val marginX = max(8, pw / 5)
        val marginY = max(8, ph / 5)
        val xEnd = pw - marginX
        val yEnd = ph - marginY
        var bestDx = 0
        var bestDy = 0
        var bestSad = Long.MAX_VALUE

        for (dy in -6..6) {
            for (dx in -6..6) {
                var sad = 0L
                var y = marginY
                while (y < yEnd) {
                    val rRow = y * pw
                    val aRow = (y + dy) * pw
                    var x = marginX
                    while (x < xEnd) {
                        sad += abs(refPyr[rRow + x] - altPyr[aRow + x + dx])
                        x += 2
                    }
                    y += 2
                }
                if (sad < bestSad) {
                    bestSad = sad
                    bestDx = dx
                    bestDy = dy
                }
            }
        }
        return (bestDx * 4) to (bestDy * 4)
    }

    private fun refineTileShiftEven(
        ref: BurstRawFrameInput,
        alt: BurstRawFrameInput,
        expScale: Float,
        blackLevel: Float,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        initDx: Int,
        initDy: Int
    ): Pair<Int, Int> {
        val refBuf = ref.rawShorts
        val altBuf = alt.rawShorts
        val refStride = ref.rowStrideShorts
        val altStride = alt.rowStrideShorts
        val w = ref.width
        val h = ref.height

        var bestDx = initDx
        var bestDy = initDy
        var bestSad = Float.MAX_VALUE

        var dyOff = -6
        while (dyOff <= 6) {
            val candDy = initDy + dyOff
            var dxOff = -6
            while (dxOff <= 6) {
                val candDx = initDx + dxOff
                var sad = 0f
                var samples = 0
                var y = y0
                while (y < y1) {
                    val sy = y + candDy
                    if (sy in 0 until h) {
                        val rRow = y * refStride
                        val aRow = sy * altStride
                        var x = x0 + 1
                        while (x < x1) {
                            val sx = x + candDx
                            if (sx in 0 until w) {
                                val rIdx = rRow + x
                                val aIdx = aRow + sx
                                if (rIdx < refBuf.size && aIdx < altBuf.size) {
                                    val rv = (refBuf[rIdx].toInt() and 0xFFFF).toFloat()
                                    val av = blackLevel + ((altBuf[aIdx].toInt() and 0xFFFF).toFloat() - blackLevel) * expScale
                                    sad += abs(rv - av)
                                    samples++
                                }
                            }
                            x += 4
                        }
                    }
                    y += 4
                }
                if (samples > 16) {
                    val meanSad = sad / samples
                    if (meanSad < bestSad) {
                        bestSad = meanSad
                        bestDx = candDx
                        bestDy = candDy
                    }
                }
                dxOff += 2
            }
            dyOff += 2
        }
        return bestDx to bestDy
    }
}
