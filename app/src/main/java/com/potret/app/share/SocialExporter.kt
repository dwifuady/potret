package com.potret.app.share

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.potret.app.util.PotretWorkerPool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class SocialSharePreset(
    val title: String,
    val subtitle: String,
    val isForVideo: Boolean
) {
    IG_CRISP(
        title = "Instagram / TikTok Crisp",
        subtitle = "1080px sRGB + micro-sharpening (skips muddy app resize)",
        isForVideo = false
    ),
    WA_HD(
        title = "WhatsApp HD Photo",
        subtitle = "2048px sRGB high-detail JPEG tuned for WhatsApp",
        isForVideo = false
    ),
    PHOTO_DOCUMENT(
        title = "Original Uncompressed",
        subtitle = "Share exact file as Document (0% WhatsApp/Telegram loss)",
        isForVideo = false
    ),
    VIDEO_SOCIAL_1080P(
        title = "Reels / TikTok / WA 1080p",
        subtitle = "Hardware Rec.709 H.264 14 Mbps • crisp & color-safe",
        isForVideo = true
    ),
    VIDEO_DOCUMENT(
        title = "Original Uncompressed",
        subtitle = "Share untouched original MP4 as Document (0% loss)",
        isForVideo = true
    )
}

data class SocialExportResult(
    val file: File,
    val mimeType: String,
    val summary: String
)

object SocialExporter {
    private const val TAG = "SocialExporter"
    private const val EGL_RECORDABLE_ANDROID = 0x3142

    suspend fun export(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        preset: SocialSharePreset,
        onProgress: (Float) -> Unit
    ): Result<SocialExportResult> = withContext(Dispatchers.Default) {
        runCatching {
            val outDir = File(context.cacheDir, "social").apply { mkdirs() }
            cleanupOldCache(outDir)

            when (preset) {
                SocialSharePreset.IG_CRISP -> exportPhoto(context, sourceUri, outDir, targetWidth = 1080, targetMaxEdge = 1920, sharpenAmount = 0.36f, quality = 93, tag = "IG", onProgress = onProgress)
                SocialSharePreset.WA_HD -> exportPhoto(context, sourceUri, outDir, targetWidth = null, targetMaxEdge = 2048, sharpenAmount = 0.26f, quality = 92, tag = "WAHD", onProgress = onProgress)
                SocialSharePreset.PHOTO_DOCUMENT -> exportRawDocument(context, sourceUri, displayName, outDir, fallbackExt = "jpg", onProgress = onProgress)
                SocialSharePreset.VIDEO_SOCIAL_1080P -> exportSocialVideo1080p(context, sourceUri, displayName, outDir, onProgress = onProgress)
                SocialSharePreset.VIDEO_DOCUMENT -> exportRawDocument(context, sourceUri, displayName, outDir, fallbackExt = "mp4", onProgress = onProgress)
            }
        }
    }

    fun launchShareSheet(context: Context, exported: SocialExportResult) {
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            exported.file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = exported.mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_TITLE, exported.file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share (${exported.summary})").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    private fun cleanupOldCache(dir: File) {
        val cutoff = System.currentTimeMillis() - 3_600_000L
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) {
                runCatching { f.delete() }
            }
        }
    }

    private fun exportRawDocument(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        outDir: File,
        fallbackExt: String,
        onProgress: (Float) -> Unit
    ): SocialExportResult {
        onProgress(0.1f)
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._\\-]"), "_").ifBlank {
            "POTRET_${timestampStr()}.$fallbackExt"
        }
        val outFile = File(outDir, safeName)
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            FileOutputStream(outFile).use { output ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                }
            }
        } ?: error("Cannot read source file")
        onProgress(1f)
        val sizeMb = outFile.length() / (1024f * 1024f)
        return SocialExportResult(
            file = outFile,
            mimeType = "application/octet-stream",
            summary = "Original • ${"%.1f".format(sizeMb)} MB"
        )
    }

    private fun exportPhoto(
        context: Context,
        sourceUri: Uri,
        outDir: File,
        targetWidth: Int?,
        targetMaxEdge: Int,
        sharpenAmount: Float,
        quality: Int,
        tag: String,
        onProgress: (Float) -> Unit
    ): SocialExportResult {
        onProgress(0.1f)
        val orientation = runCatching {
            context.contentResolver.openInputStream(sourceUri)?.use { s ->
                ExifInterface(s).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcLongest = max(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (srcLongest / (sample * 2) >= targetMaxEdge * 2) sample *= 2

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val decoded = context.contentResolver.openInputStream(sourceUri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: error("Failed to decode photo")

        val oriented = applyOrientation(decoded, orientation)
        if (oriented !== decoded) decoded.recycle()
        onProgress(0.35f)

        val (dstW, dstH) = if (targetWidth != null) {
            if (oriented.width > targetWidth) {
                val scale = targetWidth.toFloat() / oriented.width.toFloat()
                targetWidth to (oriented.height * scale).roundToInt().coerceAtLeast(64)
            } else {
                oriented.width to oriented.height
            }
        } else {
            val longest = max(oriented.width, oriented.height)
            if (longest > targetMaxEdge) {
                val scale = targetMaxEdge.toFloat() / longest.toFloat()
                (oriented.width * scale).roundToInt().coerceAtLeast(64) to
                    (oriented.height * scale).roundToInt().coerceAtLeast(64)
            } else {
                oriented.width to oriented.height
            }
        }

        val scaled = if (dstW != oriented.width || dstH != oriented.height) {
            Bitmap.createScaledBitmap(oriented, dstW, dstH, true).also { oriented.recycle() }
        } else {
            oriented
        }
        onProgress(0.6f)

        val sharpened = applyMicroSharpen(scaled, sharpenAmount)
        if (sharpened !== scaled) scaled.recycle()
        onProgress(0.85f)

        val outFile = File(outDir, "POTRET_${timestampStr()}_$tag.jpg")
        FileOutputStream(outFile).use { fos ->
            sharpened.compress(Bitmap.CompressFormat.JPEG, quality, fos)
        }
        sharpened.recycle()

        runCatching {
            val srcExif = context.contentResolver.openInputStream(sourceUri)?.use { ExifInterface(it) }
            if (srcExif != null) {
                val dstExif = ExifInterface(outFile.absolutePath)
                val copyTags = listOf(
                    ExifInterface.TAG_MAKE,
                    ExifInterface.TAG_MODEL,
                    ExifInterface.TAG_F_NUMBER,
                    ExifInterface.TAG_EXPOSURE_TIME,
                    ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                    ExifInterface.TAG_FOCAL_LENGTH,
                    ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
                    ExifInterface.TAG_DATETIME_ORIGINAL
                )
                for (t in copyTags) {
                    srcExif.getAttribute(t)?.let { dstExif.setAttribute(t, it) }
                }
                dstExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                dstExif.setAttribute(ExifInterface.TAG_COLOR_SPACE, "1")
                dstExif.saveAttributes()
            }
        }

        onProgress(1f)
        val kb = (outFile.length() / 1024L).coerceAtLeast(1L)
        return SocialExportResult(
            file = outFile,
            mimeType = "image/jpeg",
            summary = "${dstW}×${dstH} • ${kb} KB"
        )
    }

    private fun applyMicroSharpen(src: Bitmap, amount: Float): Bitmap {
        val w = src.width
        val h = src.height
        val inPx = IntArray(w * h)
        src.getPixels(inPx, 0, w, 0, 0, w, h)
        val outPx = inPx.copyOf()
        val threshold = 6f

        PotretWorkerPool.parallelRange(h - 2, minChunk = 32) { ys, ye ->
            for (y in (ys + 1) until (ye + 1)) {
                val rUp = (y - 1) * w
                val rMid = y * w
                val rDn = (y + 1) * w
                for (x in 1 until (w - 1)) {
                    val idx = rMid + x
                    val c = inPx[idx]
                    val cr = (c shr 16) and 0xFF
                    val cg = (c shr 8) and 0xFF
                    val cb = c and 0xFF

                    val pU = inPx[rUp + x]
                    val pD = inPx[rDn + x]
                    val pL = inPx[idx - 1]
                    val pR = inPx[idx + 1]

                    val blurR = (cr * 4 + ((pU shr 16) and 0xFF) + ((pD shr 16) and 0xFF) + ((pL shr 16) and 0xFF) + ((pR shr 16) and 0xFF)) * 0.125f
                    val blurG = (cg * 4 + ((pU shr 8) and 0xFF) + ((pD shr 8) and 0xFF) + ((pL shr 8) and 0xFF) + ((pR shr 8) and 0xFF)) * 0.125f
                    val blurB = (cb * 4 + (pU and 0xFF) + (pD and 0xFF) + (pL and 0xFF) + (pR and 0xFF)) * 0.125f

                    val lumaDiff = 0.299f * (cr - blurR) + 0.587f * (cg - blurG) + 0.114f * (cb - blurB)
                    if (abs(lumaDiff) > threshold) {
                        val delta = lumaDiff * amount
                        val nr = (cr + delta).roundToInt().coerceIn(0, 255)
                        val ng = (cg + delta).roundToInt().coerceIn(0, 255)
                        val nb = (cb + delta).roundToInt().coerceIn(0, 255)
                        outPx[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        out.setPixels(outPx, 0, w, 0, 0, w, h)
        return out
    }

    private fun applyOrientation(src: Bitmap, orientation: Int): Bitmap {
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
        if (m.isIdentity) return src
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun exportSocialVideo1080p(
        context: Context,
        sourceUri: Uri,
        displayName: String,
        outDir: File,
        onProgress: (Float) -> Unit
    ): SocialExportResult {
        val retriever = MediaMetadataRetriever()
        var rotation = 0
        var durationUs = 1_000_000L
        try {
            retriever.setDataSource(context, sourceUri)
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1000L
            durationUs = (durMs * 1000L).coerceAtLeast(100_000L)
        } finally {
            retriever.release()
        }

        val extractor = MediaExtractor()
        extractor.setDataSource(context, sourceUri, null)
        var videoTrack = -1
        var audioTrack = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (videoTrack < 0 && mime.startsWith("video/")) {
                videoTrack = i
                videoFormat = fmt
            } else if (audioTrack < 0 && mime.startsWith("audio/")) {
                audioTrack = i
                audioFormat = fmt
            }
        }
        val inVideoFmt = videoFormat ?: error("No video track found")
        val srcW = inVideoFmt.getInteger(MediaFormat.KEY_WIDTH)
        val srcH = inVideoFmt.getInteger(MediaFormat.KEY_HEIGHT)
        val srcMime = inVideoFmt.getString(MediaFormat.KEY_MIME) ?: "video/hevc"
        val srcTransfer = if (inVideoFmt.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
            inVideoFmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
        } else {
            0
        }
        val isHlgSource = srcTransfer == MediaFormat.COLOR_TRANSFER_HLG ||
            displayName.contains("HLG10", ignoreCase = true)

        val shortEdge = min(srcW, srcH)
        val scale = if (shortEdge > 1080) 1080f / shortEdge.toFloat() else 1f
        val dstW = (((srcW * scale) / 16f).roundToInt() * 16).coerceIn(256, 1920)
        val dstH = (((srcH * scale) / 16f).roundToInt() * 16).coerceIn(256, 1920)

        val outFile = File(outDir, "POTRET_${timestampStr()}_SOCIAL_1080p.mp4")

        val encFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, dstW, dstH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 14_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel42)
        }

        var encoder: MediaCodec? = null
        var decoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var encoderSurface: Surface? = null
        var decoderSurface: Surface? = null
        var glTranscoder: GlVideoScaler? = null
        var frameThread: HandlerThread? = null

        try {
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (_: Exception) {
                encFmt.removeKey(MediaFormat.KEY_PROFILE)
                encFmt.removeKey(MediaFormat.KEY_LEVEL)
                encoder.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            encoderSurface = encoder.createInputSurface()
            encoder.start()

            frameThread = HandlerThread("PotretSocialFrame").apply { start() }
            val frameHandler = Handler(frameThread.looper)

            glTranscoder = GlVideoScaler(encoderSurface, dstW, dstH, isHlgSource, frameHandler)
            decoderSurface = glTranscoder.inputSurface

            decoder = MediaCodec.createDecoderByType(srcMime)
            decoder.configure(inVideoFmt, decoderSurface, null, 0)
            decoder.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(rotation)

            var muxVideoTrack = -1
            var muxAudioTrack = -1
            var muxerStarted = false

            extractor.selectTrack(videoTrack)
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            val timeoutUs = 10_000L

            while (!encoderDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(timeoutUs)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)
                        val sampleSize = if (buf != null) extractor.readSampleData(buf, 0) else -1
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decoderDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, timeoutUs)
                    if (outIdx >= 0) {
                        val doRender = decInfo.size > 0 && (decInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                        if (doRender) {
                            glTranscoder.prepareForFrame()
                        }
                        decoder.releaseOutputBuffer(outIdx, doRender)
                        if (doRender) {
                            glTranscoder.awaitAndRenderFrame(decInfo.presentationTimeUs * 1000L)
                            val prog = (decInfo.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.92f)
                            onProgress(prog)
                        }
                        if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decoderDone = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }

                while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(encInfo, if (decoderDone) timeoutUs else 0L)
                    if (encIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        muxVideoTrack = muxer.addTrack(encoder.outputFormat)
                        if (audioFormat != null) {
                            muxAudioTrack = muxer.addTrack(audioFormat)
                        }
                        muxer.start()
                        muxerStarted = true
                    } else if (encIdx >= 0) {
                        val encBuf = encoder.getOutputBuffer(encIdx)
                        if (encBuf != null && encInfo.size > 0 && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                            encBuf.position(encInfo.offset)
                            encBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxVideoTrack, encBuf, encInfo)
                        }
                        encoder.releaseOutputBuffer(encIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoderDone = true
                            break
                        }
                    }
                }
            }

            if (muxerStarted && audioTrack >= 0 && muxAudioTrack >= 0) {
                extractor.unselectTrack(videoTrack)
                extractor.selectTrack(audioTrack)
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val audioBuf = ByteBuffer.allocate(262_144)
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    val n = extractor.readSampleData(audioBuf, 0)
                    if (n < 0) break
                    audioInfo.offset = 0
                    audioInfo.size = n
                    audioInfo.presentationTimeUs = extractor.sampleTime
                    audioInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxAudioTrack, audioBuf, audioInfo)
                    extractor.advance()
                }
            }

            onProgress(1f)
            val sizeMb = outFile.length() / (1024f * 1024f)
            return SocialExportResult(
                file = outFile,
                mimeType = "video/mp4",
                summary = "${dstW}×${dstH} H.264 • ${"%.1f".format(sizeMb)} MB"
            )
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            runCatching { glTranscoder?.release() }
            runCatching { decoderSurface?.release() }
            runCatching { encoderSurface?.release() }
            runCatching { frameThread?.quitSafely() }
        }
    }

    private fun timestampStr(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private class GlVideoScaler(
        encoderSurface: Surface,
        private val width: Int,
        private val height: Int,
        isHlgSource: Boolean,
        frameHandler: Handler
    ) {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var programId = 0
        private var texId = 0
        private var uTexMatLoc = 0
        private var uHlgModeLoc = 0
        private val stMatrix = FloatArray(16)
        private val surfaceTexture: SurfaceTexture
        val inputSurface: Surface

        @Volatile
        private var frameLatch: CountDownLatch? = null

        private val quadBuf: FloatBuffer = ByteBuffer.allocateDirect(16 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                    1f, -1f, 1f, 0f,
                    -1f, 1f, 0f, 1f,
                    1f, 1f, 1f, 1f
                )
            ).apply { position(0) }

        init {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            EGL14.eglInitialize(display, ver, 0, ver, 1)
            val cfgAttrs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(display, cfgAttrs, 0, cfgs, 0, 1, num, 0)
            val cfg = cfgs[0] ?: error("No EGL config for social video export")

            val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, cfg, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
            eglSurface = EGL14.eglCreateWindowSurface(display, cfg, encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)

            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            texId = tex[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            programId = buildProgram()
            uTexMatLoc = GLES30.glGetUniformLocation(programId, "uTexMat")
            uHlgModeLoc = GLES30.glGetUniformLocation(programId, "uHlgToSdr")
            GLES30.glUseProgram(programId)
            GLES30.glUniform1i(uHlgModeLoc, if (isHlgSource) 1 else 0)

            surfaceTexture = SurfaceTexture(texId)
            surfaceTexture.setOnFrameAvailableListener({
                frameLatch?.countDown()
            }, frameHandler)
            inputSurface = Surface(surfaceTexture)
        }

        fun prepareForFrame() {
            frameLatch = CountDownLatch(1)
        }

        fun awaitAndRenderFrame(presentationTimeNs: Long) {
            frameLatch?.await(1200, TimeUnit.MILLISECONDS)
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(stMatrix)

            GLES30.glViewport(0, 0, width, height)
            GLES30.glUseProgram(programId)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES30.glUniformMatrix4fv(uTexMatLoc, 1, false, stMatrix, 0)

            quadBuf.position(0)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuf)
            quadBuf.position(2)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuf)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, presentationTimeNs)
            EGL14.eglSwapBuffers(display, eglSurface)
        }

        fun release() {
            runCatching { surfaceTexture.release() }
            if (programId != 0) GLES30.glDeleteProgram(programId)
            if (texId != 0) GLES30.glDeleteTextures(1, intArrayOf(texId), 0)
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
            display = EGL14.EGL_NO_DISPLAY
        }

        private fun buildProgram(): Int {
            val vSrc = """
                #version 300 es
                layout(location = 0) in vec2 aPos;
                layout(location = 1) in vec2 aUv;
                uniform mat4 uTexMat;
                out vec2 vUv;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vUv = (uTexMat * vec4(aUv, 0.0, 1.0)).xy;
                }
            """.trimIndent()
            val fSrc = """
                #version 300 es
                #extension GL_OES_EGL_image_external_essl3 : require
                precision mediump float;
                in vec2 vUv;
                uniform samplerExternalOES uTex;
                uniform int uHlgToSdr;
                out vec4 fragColor;
                void main() {
                    vec3 c = texture(uTex, vUv).rgb;
                    if (uHlgToSdr == 1) {
                        vec3 lin = pow(max(c, vec3(0.0)), vec3(1.22));
                        vec3 mapped = (lin * 1.18) / (vec3(1.0) + lin * 0.24);
                        c = clamp(mapped, 0.0, 1.0);
                    }
                    fragColor = vec4(c, 1.0);
                }
            """.trimIndent()
            val vs = compileShader(GLES30.GL_VERTEX_SHADER, vSrc)
            val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fSrc)
            val prog = GLES30.glCreateProgram()
            GLES30.glAttachShader(prog, vs)
            GLES30.glAttachShader(prog, fs)
            GLES30.glLinkProgram(prog)
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            return prog
        }

        private fun compileShader(type: Int, src: String): Int {
            val id = GLES30.glCreateShader(type)
            GLES30.glShaderSource(id, src)
            GLES30.glCompileShader(id)
            return id
        }
    }
}
