package com.potret.app.depth

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.potret.app.util.PotretWorkerPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class DepthMap(
    val width: Int,
    val height: Int,
    val values: FloatArray
) {
    fun sample(normX: Float, normY: Float): Float {
        val cx = (normX.coerceIn(0f, 1f) * (width - 1)).toInt()
        val cy = (normY.coerceIn(0f, 1f) * (height - 1)).toInt()
        var sum = 0f
        var count = 0
        for (dy in -2..2) {
            val y = (cy + dy).coerceIn(0, height - 1)
            for (dx in -2..2) {
                val x = (cx + dx).coerceIn(0, width - 1)
                sum += values[y * width + x]
                count++
            }
        }
        return if (count > 0) sum / count else 0.5f
    }

    fun detectSubjectFocusPoint(): Pair<Float, Float> {
        val xStart = (width * 0.24f).toInt().coerceIn(0, width - 1)
        val xEnd = (width * 0.76f).toInt().coerceIn(xStart + 1, width)
        val yStart = (height * 0.16f).toInt().coerceIn(0, height - 1)
        val yEnd = (height * 0.72f).toInt().coerceIn(yStart + 1, height)

        val samples = ArrayList<Float>((xEnd - xStart) * (yEnd - yStart) / 4)
        for (y in yStart until yEnd step 2) {
            val row = y * width
            for (x in xStart until xEnd step 2) {
                samples.add(values[row + x])
            }
        }
        if (samples.isEmpty()) return 0.5f to 0.42f
        samples.sort()
        val targetDepth = samples[(samples.size * 0.88f).toInt().coerceIn(0, samples.size - 1)]

        var sumX = 0.0
        var sumY = 0.0
        var count = 0
        for (y in yStart until yEnd step 2) {
            val row = y * width
            for (x in xStart until xEnd step 2) {
                if (abs(values[row + x] - targetDepth) <= 0.06f) {
                    sumX += x
                    sumY += y
                    count++
                }
            }
        }
        return if (count > 0) {
            ((sumX / count) / width).toFloat().coerceIn(0.15f, 0.85f) to
                ((sumY / count) / height).toFloat().coerceIn(0.15f, 0.80f)
        } else {
            0.5f to 0.42f
        }
    }
}

class DepthEngine(private val context: Context) {

    private val modelDir = File(context.filesDir, "models")
    private val modelFile = File(modelDir, MODEL_FILENAME)

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null

    fun isModelReady(): Boolean = modelFile.exists() && modelFile.length() > 5_000_000L

    suspend fun downloadModel(onProgress: (Float) -> Unit): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            modelDir.mkdirs()
            val tmpFile = File(modelDir, "$MODEL_FILENAME.tmp")
            var currentUrl = MODEL_URL
            var conn: HttpURLConnection
            var redirects = 0
            while (true) {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", "Potret/1.0")
                }
                val code = conn.responseCode
                if (code in 301..308 && redirects < 6) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirect missing Location")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    conn.disconnect()
                    redirects++
                } else if (code == HttpURLConnection.HTTP_OK) {
                    break
                } else {
                    conn.disconnect()
                    error("Download failed (HTTP $code)")
                }
            }

            val total = conn.contentLengthLong.coerceAtLeast(1L)
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var downloaded = 0L
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                }
            }
            conn.disconnect()

            if (modelFile.exists()) modelFile.delete()
            if (!tmpFile.renameTo(modelFile)) {
                error("Could not finalize depth model file")
            }
            onProgress(1f)
        }
    }

    suspend fun estimateDepth(source: Bitmap): DepthMap = withContext(Dispatchers.Default) {
        ensureSessionLoaded()
        val env = ortEnv ?: error("ORT environment missing")
        val session = ortSession ?: error("ORT session missing")

        val inputW = INPUT_SIZE
        val inputH = INPUT_SIZE
        val resized = Bitmap.createScaledBitmap(source, inputW, inputH, true)

        val intPixels = IntArray(inputW * inputH)
        resized.getPixels(intPixels, 0, inputW, 0, 0, inputW, inputH)
        if (resized !== source) resized.recycle()

        val planeSize = inputW * inputH
        val floatBuf = FloatBuffer.allocate(3 * planeSize)
        val meanR = 0.485f; val meanG = 0.456f; val meanB = 0.406f
        val stdR = 0.229f; val stdG = 0.224f; val stdB = 0.225f

        for (i in 0 until planeSize) {
            val px = intPixels[i]
            val r = ((px shr 16) and 0xFF) / 255f
            val g = ((px shr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            floatBuf.put(i, (r - meanR) / stdR)
            floatBuf.put(planeSize + i, (g - meanG) / stdG)
            floatBuf.put(2 * planeSize + i, (b - meanB) / stdB)
        }
        floatBuf.rewind()

        val inputName = session.inputNames.first()
        val shape = longArrayOf(1L, 3L, inputH.toLong(), inputW.toLong())
        val inputTensor = OnnxTensor.createTensor(env, floatBuf, shape)

        val result = session.run(mapOf(inputName to inputTensor))
        inputTensor.close()

        val outputTensor = result[0] as OnnxTensor
        val outShape = outputTensor.info.shape
        val outH = outShape[outShape.size - 2].toInt()
        val outW = outShape[outShape.size - 1].toInt()
        val rawBuf = outputTensor.floatBuffer
        val raw = FloatArray(outW * outH)
        rawBuf.get(raw)
        result.close()

        var minVal = Float.POSITIVE_INFINITY
        var maxVal = Float.NEGATIVE_INFINITY
        for (v in raw) {
            if (v < minVal) minVal = v
            if (v > maxVal) maxVal = v
        }
        val span = (maxVal - minVal).coerceAtLeast(1e-5f)
        for (i in raw.indices) {
            raw[i] = ((raw[i] - minVal) / span).coerceIn(0f, 1f)
        }

        val refined = refineDepthWithGuidedFilter(source, raw, outW, outH)
        DepthMap(width = refined.first, height = refined.second, values = refined.third)
    }

    suspend fun renderDepthOfField(
        source: Bitmap,
        depthMap: DepthMap,
        focusNormX: Float,
        focusNormY: Float,
        fStop: Float
    ): Bitmap = withContext(Dispatchers.Default) {
        if (fStop >= 15.5f) {
            return@withContext source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val t0 = System.currentTimeMillis()
        val w = source.width
        val h = source.height
        val focusDepth = depthMap.sample(focusNormX, focusNormY)

        val apertureStrength = ((1.4f / fStop.coerceIn(1.4f, 16.0f)) - (1.4f / 16.0f)) / (1f - 1.4f / 16.0f)
        val clampedStrength = apertureStrength.coerceIn(0f, 1f)

        val maxBokehEdge = 960
        val longest = max(w, h)
        val scale = if (longest > maxBokehEdge) maxBokehEdge.toFloat() / longest.toFloat() else 1f
        val bw = (w * scale).toInt().coerceAtLeast(64)
        val bh = (h * scale).toInt().coerceAtLeast(64)
        val bn = bw * bh

        val workBmp = if (bw != w || bh != h) Bitmap.createScaledBitmap(source, bw, bh, true) else source
        val workPixels = IntArray(bn)
        workBmp.getPixels(workPixels, 0, bw, 0, 0, bw, bh)
        if (workBmp !== source) workBmp.recycle()

        val linR = FloatArray(bn)
        val linG = FloatArray(bn)
        val linB = FloatArray(bn)
        val bDepth = FloatArray(bn)
        val bCoc = FloatArray(bn)

        val dw = depthMap.width
        val dh = depthMap.height
        val dVals = depthMap.values

        val deadZone = 0.065f + (1f - clampedStrength) * 0.08f
        val rampRange = 0.36f
        val maxRadiusPx = (min(bw, bh) * 0.032f * clampedStrength).coerceIn(2f, 28f)

        PotretWorkerPool.parallelRange(bh, minChunk = 16) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val fy = (y.toFloat() / max(1, bh - 1)) * (dh - 1)
                val dy0 = fy.toInt().coerceIn(0, dh - 2)
                val wy = fy - dy0
                val r0 = dy0 * dw
                val r1 = (dy0 + 1) * dw
                val rowOff = y * bw
                for (x in 0 until bw) {
                    val idx = rowOff + x
                    val px = workPixels[idx]
                    val r = ((px shr 16) and 0xFF) * (1f / 255f)
                    val g = ((px shr 8) and 0xFF) * (1f / 255f)
                    val b = (px and 0xFF) * (1f / 255f)
                    linR[idx] = r * r
                    linG[idx] = g * g
                    linB[idx] = b * b

                    val fx = (x.toFloat() / max(1, bw - 1)) * (dw - 1)
                    val dx0 = fx.toInt().coerceIn(0, dw - 2)
                    val wx = fx - dx0
                    val d = (dVals[r0 + dx0] * (1f - wx) + dVals[r0 + dx0 + 1] * wx) * (1f - wy) +
                        (dVals[r1 + dx0] * (1f - wx) + dVals[r1 + dx0 + 1] * wx) * wy
                    bDepth[idx] = d

                    val dist = (abs(d - focusDepth) - deadZone).coerceAtLeast(0f)
                    val normCoc = (dist / rampRange).coerceIn(0f, 1f)
                    val fgScale = if (d > focusDepth) 0.72f else 1.0f
                    bCoc[idx] = (normCoc * (0.65f + 0.35f * normCoc)) * fgScale
                }
            }
        }

        val tapCount = DISC_TAPS
        val tapX = DISC_TAP_X
        val tapY = DISC_TAP_Y
        val tapW = DISC_TAP_W

        val bokehR = FloatArray(bn)
        val bokehG = FloatArray(bn)
        val bokehB = FloatArray(bn)

        PotretWorkerPool.parallelRange(bh, minChunk = 16) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val rowOff = y * bw
                for (x in 0 until bw) {
                    val idx = rowOff + x
                    val centerCoc = bCoc[idx]
                    val centerDepth = bDepth[idx]

                    if (centerCoc < 0.02f) {
                        bokehR[idx] = sqrt(linR[idx])
                        bokehG[idx] = sqrt(linG[idx])
                        bokehB[idx] = sqrt(linB[idx])
                        continue
                    }

                    val radius = centerCoc * maxRadiusPx
                    var sumR = linR[idx] * 0.25f
                    var sumG = linG[idx] * 0.25f
                    var sumB = linB[idx] * 0.25f
                    var sumW = 0.25f
                    val invCenterCoc = 1f / centerCoc.coerceAtLeast(0.05f)
                    val fgDepthThresh = centerDepth + 0.06f
                    val fgCocThresh = centerCoc * 0.75f

                    for (t in 0 until tapCount) {
                        val sx = (x + tapX[t] * radius).toInt().coerceIn(0, bw - 1)
                        val sy = (y + tapY[t] * radius).toInt().coerceIn(0, bh - 1)
                        val sIdx = sy * bw + sx
                        val sampleDepth = bDepth[sIdx]
                        val sampleCoc = bCoc[sIdx]

                        if (sampleDepth > fgDepthThresh && sampleCoc < fgCocThresh) continue
                        val cocWeight = (sampleCoc * invCenterCoc).coerceIn(0.15f, 1.0f)
                        val weight = tapW[t] * cocWeight
                        if (weight > 0.001f) {
                            sumR += linR[sIdx] * weight
                            sumG += linG[sIdx] * weight
                            sumB += linB[sIdx] * weight
                            sumW += weight
                        }
                    }

                    val invW = 1f / sumW.coerceAtLeast(1e-4f)
                    bokehR[idx] = sqrt((sumR * invW).coerceIn(0f, 1f))
                    bokehG[idx] = sqrt((sumG * invW).coerceIn(0f, 1f))
                    bokehB[idx] = sqrt((sumB * invW).coerceIn(0f, 1f))
                }
            }
        }

        val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val fullPixels = IntArray(w * h)
        source.getPixels(fullPixels, 0, w, 0, 0, w, h)

        val dScaleX = (dw - 1).toFloat() / max(1, w - 1)
        val dScaleY = (dh - 1).toFloat() / max(1, h - 1)
        val bScaleX = (bw - 1).toFloat() / max(1, w - 1)
        val bScaleY = (bh - 1).toFloat() / max(1, h - 1)

        PotretWorkerPool.parallelRange(h, minChunk = 32) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val rowOff = y * w

                val fyD = y * dScaleY
                val dy0 = fyD.toInt().coerceIn(0, dh - 2)
                val wyD = fyD - dy0
                val dr0 = dy0 * dw
                val dr1 = (dy0 + 1) * dw

                val fyB = y * bScaleY
                val by0 = fyB.toInt().coerceIn(0, bh - 2)
                val wyB = fyB - by0
                val br0 = by0 * bw
                val br1 = (by0 + 1) * bw

                for (x in 0 until w) {
                    val fxD = x * dScaleX
                    val dx0 = fxD.toInt().coerceIn(0, dw - 2)
                    val wxD = fxD - dx0
                    val depth = (dVals[dr0 + dx0] * (1f - wxD) + dVals[dr0 + dx0 + 1] * wxD) * (1f - wyD) +
                        (dVals[dr1 + dx0] * (1f - wxD) + dVals[dr1 + dx0 + 1] * wxD) * wyD

                    val dist = (abs(depth - focusDepth) - deadZone).coerceAtLeast(0f)
                    val normCoc = (dist / rampRange).coerceIn(0f, 1f)
                    val blend = (normCoc * normCoc * (3f - 2f * normCoc)).coerceIn(0f, 1f)

                    if (blend > 0.008f) {
                        val pIdx = rowOff + x
                        val origPx = fullPixels[pIdx]
                        val fxB = x * bScaleX
                        val bx0 = fxB.toInt().coerceIn(0, bw - 2)
                        val wxB = fxB - bx0

                        val bkr = (bokehR[br0 + bx0] * (1f - wxB) + bokehR[br0 + bx0 + 1] * wxB) * (1f - wyB) +
                            (bokehR[br1 + bx0] * (1f - wxB) + bokehR[br1 + bx0 + 1] * wxB) * wyB
                        val bkg = (bokehG[br0 + bx0] * (1f - wxB) + bokehG[br0 + bx0 + 1] * wxB) * (1f - wyB) +
                            (bokehG[br1 + bx0] * (1f - wxB) + bokehG[br1 + bx0 + 1] * wxB) * wyB
                        val bkb = (bokehB[br0 + bx0] * (1f - wxB) + bokehB[br0 + bx0 + 1] * wxB) * (1f - wyB) +
                            (bokehB[br1 + bx0] * (1f - wxB) + bokehB[br1 + bx0 + 1] * wxB) * wyB

                        val or_ = ((origPx shr 16) and 0xFF) * (1f / 255f)
                        val og = ((origPx shr 8) and 0xFF) * (1f / 255f)
                        val ob = (origPx and 0xFF) * (1f / 255f)

                        val fr = ((or_ + (bkr - or_) * blend).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                        val fg = ((og + (bkg - og) * blend).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                        val fb = ((ob + (bkb - ob) * blend).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                        fullPixels[pIdx] = (0xFF shl 24) or (fr shl 16) or (fg shl 8) or fb
                    }
                }
            }
        }
        outBmp.setPixels(fullPixels, 0, w, 0, 0, w, h)

        Log.i(TAG, "Optical Portrait rendered ${w}x${h} (f/${"%.1f".format(fStop)}) in ${System.currentTimeMillis() - t0}ms")
        outBmp
    }

    private fun refineDepthWithGuidedFilter(
        source: Bitmap,
        rawDepth: FloatArray,
        rawW: Int,
        rawH: Int
    ): Triple<Int, Int, FloatArray> {
        val targetMax = 640
        val longest = max(source.width, source.height)
        val scale = if (longest > targetMax) targetMax.toFloat() / longest.toFloat() else 1f
        val gw = (source.width * scale).toInt().coerceAtLeast(64)
        val gh = (source.height * scale).toInt().coerceAtLeast(64)
        val gn = gw * gh

        val guideBmp = Bitmap.createScaledBitmap(source, gw, gh, true)
        val gPixels = IntArray(gn)
        guideBmp.getPixels(gPixels, 0, gw, 0, 0, gw, gh)
        if (guideBmp !== source) guideBmp.recycle()

        val I = FloatArray(gn)
        val p = FloatArray(gn)
        val sx = (rawW - 1).toFloat() / max(1, gw - 1)
        val sy = (rawH - 1).toFloat() / max(1, gh - 1)

        for (y in 0 until gh) {
            val fy = y * sy
            val y0 = fy.toInt().coerceIn(0, rawH - 2)
            val wy = fy - y0
            val r0 = y0 * rawW
            val r1 = (y0 + 1) * rawW
            val dstRow = y * gw
            for (x in 0 until gw) {
                val idx = dstRow + x
                val px = gPixels[idx]
                I[idx] = (0.299f * ((px shr 16) and 0xFF) + 0.587f * ((px shr 8) and 0xFF) + 0.114f * (px and 0xFF)) / 255f

                val fx = x * sx
                val x0 = fx.toInt().coerceIn(0, rawW - 2)
                val wx = fx - x0
                p[idx] = (rawDepth[r0 + x0] * (1f - wx) + rawDepth[r0 + x0 + 1] * wx) * (1f - wy) +
                    (rawDepth[r1 + x0] * (1f - wx) + rawDepth[r1 + x0 + 1] * wx) * wy
            }
        }

        val radius = 7
        val eps = 0.0025f

        val meanI = boxBlurFloat(I, gw, gh, radius)
        val meanP = boxBlurFloat(p, gw, gh, radius)
        val ii = FloatArray(gn) { i -> I[i] * I[i] }
        val ip = FloatArray(gn) { i -> I[i] * p[i] }
        val corrI = boxBlurFloat(ii, gw, gh, radius)
        val corrIp = boxBlurFloat(ip, gw, gh, radius)

        val a = FloatArray(gn)
        val b = FloatArray(gn)
        for (i in 0 until gn) {
            val varI = (corrI[i] - meanI[i] * meanI[i]).coerceAtLeast(0f)
            val covIp = corrIp[i] - meanI[i] * meanP[i]
            val ai = covIp / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * meanI[i]
        }

        val meanA = boxBlurFloat(a, gw, gh, radius)
        val meanB = boxBlurFloat(b, gw, gh, radius)

        val refined = FloatArray(gn) { i -> (meanA[i] * I[i] + meanB[i]).coerceIn(0f, 1f) }
        return Triple(gw, gh, refined)
    }

    private fun boxBlurFloat(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceIn(1, min(w, h) / 4)
        val invDiv = 1f / (r * 2 + 1)
        val temp = FloatArray(w * h)
        val out = FloatArray(w * h)

        PotretWorkerPool.parallelRange(h, minChunk = 32) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val row = y * w
                var sum = 0f
                for (dx in -r..r) sum += src[row + dx.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    temp[row + x] = sum * invDiv
                    sum += src[row + (x + r + 1).coerceAtMost(w - 1)] - src[row + (x - r).coerceAtLeast(0)]
                }
            }
        }
        PotretWorkerPool.parallelRange(w, minChunk = 32) { xStart, xEnd ->
            for (x in xStart until xEnd) {
                var sum = 0f
                for (dy in -r..r) sum += temp[dy.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    out[y * w + x] = sum * invDiv
                    sum += temp[(y + r + 1).coerceAtMost(h - 1) * w + x] - temp[(y - r).coerceAtLeast(0) * w + x]
                }
            }
        }
        return out
    }

    suspend fun loadBitmapForPreview(uri: Uri, maxEdge: Int = 1280): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val longest = max(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (longest / sample > maxEdge) sample *= 2

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (e: Exception) {
            Log.e(TAG, "loadBitmapForPreview failed", e)
            null
        }
    }

    suspend fun saveEditedCopy(bitmap: Bitmap, sourceUri: Uri? = null, fStop: Float? = null): Uri? = withContext(Dispatchers.IO) {
        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "POTRET_${timestamp}_portrait.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Potret")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            context.contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }

            if (sourceUri != null) {
                runCatching {
                    val srcExif = context.contentResolver.openInputStream(sourceUri)?.use { ExifInterface(it) }
                    if (srcExif != null) {
                        context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                            val dst = ExifInterface(pfd.fileDescriptor)
                            val tags = listOf(
                                ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
                                ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME,
                                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH,
                                ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_DATETIME_ORIGINAL,
                                ExifInterface.TAG_DATETIME, ExifInterface.TAG_WHITE_BALANCE,
                                ExifInterface.TAG_EXPOSURE_BIAS_VALUE
                            )
                            for (t in tags) {
                                srcExif.getAttribute(t)?.let { dst.setAttribute(t, it) }
                            }
                            if (fStop != null) {
                                dst.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.1f", fStop))
                            }
                            dst.setAttribute(ExifInterface.TAG_SOFTWARE, "Potret • Optical Portrait")
                            dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                            dst.saveAttributes()
                        }
                    }
                }
            }

            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
            uri
        } catch (e: Exception) {
            Log.e(TAG, "saveEditedCopy failed", e)
            null
        }
    }

    fun close() {
        runCatching { ortSession?.close() }
        ortSession = null
    }

    suspend fun prewarmIfReady() = withContext(Dispatchers.Default) {
        if (isModelReady()) {
            runCatching { ensureSessionLoaded() }
        }
    }

    @Synchronized
    private fun ensureSessionLoaded() {
        if (ortSession != null) return
        if (!isModelReady()) error("AI Depth model is not downloaded yet")
        val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(PotretWorkerPool.threadCount.coerceAtMost(6))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            runCatching { addXnnpack(emptyMap()) }
        }
        ortSession = env.createSession(modelFile.absolutePath, opts)
    }

    companion object {
        private const val TAG = "DepthEngine"
        private const val INPUT_SIZE = 364
        private const val MODEL_FILENAME = "depth_anything_v2_small_q8.onnx"
        private const val MODEL_URL =
            "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_quantized.onnx"

        private const val DISC_TAPS = 28
        private val DISC_TAP_X = FloatArray(DISC_TAPS)
        private val DISC_TAP_Y = FloatArray(DISC_TAPS)
        private val DISC_TAP_W = FloatArray(DISC_TAPS)

        init {
            val goldenAngle = 2.39996323
            for (i in 0 until DISC_TAPS) {
                val r = sqrt((i + 0.5) / DISC_TAPS.toDouble())
                val theta = i * goldenAngle
                DISC_TAP_X[i] = (r * cos(theta)).toFloat()
                DISC_TAP_Y[i] = (r * sin(theta)).toFloat()
                DISC_TAP_W[i] = (0.85 + 0.30 * r).toFloat()
            }
        }
    }
}
