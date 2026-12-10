package com.potret.app.video

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

enum class VideoQuality(
    val label: String,
    val shortLabel: String,
    val shortEdge: Int,
    val longEdge: Int,
    val fps: Int,
    val bitrate: Int,
    val isOpenGate: Boolean = false,
    val isSlowMo: Boolean = false
) {
    UHD_30("4K 30", "4K 30", 2160, 3840, 30, 42_000_000),
    UHD_60("4K 60", "4K 60", 2160, 3840, 60, 62_000_000),
    OPEN_GATE_30("4:3 Open Gate", "4:3 30", 2160, 2880, 30, 52_000_000, isOpenGate = true),
    FHD_60("1080p 60", "1080p 60", 1080, 1920, 60, 24_000_000),
    FHD_24("1080p 24 Cine", "24 Cine", 1080, 1920, 24, 20_000_000),
    SLOW_MO_120("Slow-Mo 2.5×", "2.5× Slow", 1080, 1920, 60, 32_000_000, isSlowMo = true)
}

enum class VideoStabilizationMode(val label: String, val subtitle: String) {
    SMOOTH("Smooth", "EIS + Optical stabilization"),
    HORIZON_LOCK("Horizon Lock", "Hardware EIS + level horizon"),
    OPTICAL("Optical", "Zero-crop OIS for clean pans"),
    OFF("Off", "Best for tripod shots")
}

enum class CinemaFrameMode(val label: String, val subtitle: String) {
    OFF("Full", "Standard full frame"),
    GUIDES("2.39 Guides", "Widescreen framing lines only"),
    CINEMA_BARS("2.39 Bars", "Bake widescreen bars into video")
}

enum class DualViewLayout(val label: String) {
    OFF("Off"),
    PIP("PiP"),
    SPLIT("Split")
}

enum class AudioMicMode(val label: String, val subtitle: String) {
    STANDARD("Standard", "Stereo ambient & directional mic"),
    VOICE("Voice", "Noise & wind reduced speech"),
    RAW("Raw Mic", "Unprocessed high-headroom audio"),
    MUTED("Muted", "Silent video (no mic)")
}

data class RecorderSurfaceSpec(
    val surface: Surface,
    val width: Int,
    val height: Int,
    val rotationDeg: Float,
    val orientationHint: Int,
    val is10BitHlg: Boolean
)

class VideoRecorder(private val context: Context) {

    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var muxer: MediaMuxer? = null
    private var outputUri: Uri? = null
    private var pfd: android.os.ParcelFileDescriptor? = null

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private var videoFramesWritten = 0
    private val muxerLock = Any()

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private var videoDrainThread: Thread? = null
    private var audioThread: Thread? = null

    private var hasAudio = false
    private var audioIsStereo = true
    @Volatile
    private var onAudioLevelsCallback: ((Float, Float) -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun start(
        quality: VideoQuality,
        includeAudio: Boolean,
        micMode: AudioMicMode = AudioMicMode.STANDARD,
        useHlg10: Boolean,
        deviceRotationDegrees: Int,
        overrideShortEdge: Int? = null,
        overrideLongEdge: Int? = null,
        playbackFps: Int = quality.fps,
        fileTag: String? = null,
        onAudioLevels: ((Float, Float) -> Unit)? = null
    ): RecorderSurfaceSpec {
        stop()

        val mime = MediaFormat.MIMETYPE_VIDEO_HEVC
        val isLandscapeHold = deviceRotationDegrees == 90 || deviceRotationDegrees == 270

        val (targetShort, targetLong) = resolveSupportedDimensions(
            mime = mime,
            preferredShort = overrideShortEdge ?: quality.shortEdge,
            preferredLong = overrideLongEdge ?: quality.longEdge,
            isOpenGate = quality.isOpenGate
        )
        val supportsPortrait = isSizeSupportedByHevc(mime, targetShort, targetLong)

        val encW: Int
        val encH: Int
        val glRotationDeg: Float
        val orientationHint: Int

        if (isLandscapeHold) {
            encW = targetLong
            encH = targetShort
            glRotationDeg = if (deviceRotationDegrees == 270) 90f else 270f
            orientationHint = 0
        } else if (supportsPortrait) {
            encW = targetShort
            encH = targetLong
            glRotationDeg = if (deviceRotationDegrees == 180) 180f else 0f
            orientationHint = 0
        } else {
            encW = targetLong
            encH = targetShort
            glRotationDeg = if (deviceRotationDegrees == 180) 90f else 270f
            orientationHint = 90
        }

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val suffixParts = buildList {
            if (!fileTag.isNullOrBlank()) add(fileTag)
            if (quality.isOpenGate) add("4x3")
            if (quality.isSlowMo) add("SLOWMO")
            if (useHlg10) add("HLG10")
        }
        val suffix = if (suffixParts.isEmpty()) "" else "_" + suffixParts.joinToString("_")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "POTRET_${timestamp}${suffix}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Potret")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Unable to create MediaStore video entry")
        outputUri = uri
        val parcelFd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: error("Unable to open video FileDescriptor")
        pfd = parcelFd
        val fd: FileDescriptor = parcelFd.fileDescriptor

        muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
            setOrientationHint(orientationHint)
        }

        val targetBitrate = if (useHlg10) (quality.bitrate * 1.25).toInt() else quality.bitrate
        val videoFormat = MediaFormat.createVideoFormat(mime, encW, encH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, playbackFps.coerceIn(24, 60))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            if (useHlg10) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            } else {
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            }
        }

        val vCodec = MediaCodec.createEncoderByType(mime)
        vCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = vCodec.createInputSurface()
        vCodec.start()
        videoCodec = vCodec

        onAudioLevelsCallback = onAudioLevels
        val wantAudio = includeAudio && !quality.isSlowMo && micMode != AudioMicMode.MUTED
        hasAudio = wantAudio && setupAudioEncoder(micMode)

        videoTrackIndex = -1
        audioTrackIndex = -1
        muxerStarted = false
        videoFramesWritten = 0
        paused.set(false)
        running.set(true)

        videoDrainThread = Thread({ drainVideoLoop() }, "PotretVideoDrain").apply { start() }
        if (hasAudio) {
            audioThread = Thread({ recordAudioLoop() }, "PotretAudioRec").apply { start() }
        }

        return RecorderSurfaceSpec(
            surface = inputSurface,
            width = encW,
            height = encH,
            rotationDeg = glRotationDeg,
            orientationHint = orientationHint,
            is10BitHlg = useHlg10
        )
    }

    fun setPaused(isPaused: Boolean) {
        if (!running.get()) return
        paused.set(isPaused)
        if (isPaused) {
            onAudioLevelsCallback?.invoke(0f, 0f)
        }
    }

    fun stop(): Uri? {
        paused.set(false)
        onAudioLevelsCallback?.invoke(0f, 0f)
        onAudioLevelsCallback = null
        if (!running.getAndSet(false)) {
            return null
        }

        runCatching { videoCodec?.signalEndOfInputStream() }
        runCatching { videoDrainThread?.join(2500) }
        runCatching { audioThread?.join(1500) }
        videoDrainThread = null
        audioThread = null

        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null

        runCatching {
            audioCodec?.stop()
            audioCodec?.release()
        }
        audioCodec = null

        runCatching {
            videoCodec?.stop()
            videoCodec?.release()
        }
        videoCodec = null

        val savedUri = outputUri
        val hadVideoFrames = videoFramesWritten > 0
        synchronized(muxerLock) {
            runCatching {
                if (muxerStarted) {
                    muxer?.stop()
                }
                muxer?.release()
            }
            muxer = null
            muxerStarted = false
        }

        runCatching { pfd?.close() }
        pfd = null

        if (savedUri != null) {
            if (hadVideoFrames) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                runCatching { context.contentResolver.update(savedUri, doneValues, null, null) }
            } else {
                runCatching { context.contentResolver.delete(savedUri, null, null) }
                outputUri = null
                return null
            }
        }
        outputUri = null
        return savedUri
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioEncoder(micMode: AudioMicMode): Boolean {
        return try {
            val sampleRate = 48000
            val preferredSource = when (micMode) {
                AudioMicMode.VOICE -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                AudioMicMode.RAW -> MediaRecorder.AudioSource.UNPROCESSED
                else -> MediaRecorder.AudioSource.CAMCORDER
            }
            val preferStereo = micMode != AudioMicMode.VOICE

            var rec: AudioRecord? = createAudioRecordOrNull(preferredSource, sampleRate, preferStereo)
            var isStereo = preferStereo
            if (rec == null && preferredSource != MediaRecorder.AudioSource.CAMCORDER) {
                rec = createAudioRecordOrNull(MediaRecorder.AudioSource.CAMCORDER, sampleRate, true)
                isStereo = true
            }
            if (rec == null) {
                rec = createAudioRecordOrNull(MediaRecorder.AudioSource.MIC, sampleRate, false)
                isStereo = false
            }
            if (rec == null) return false

            val channels = if (isStereo) 2 else 1
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                if (isStereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, if (isStereo) 192_000 else 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minBuf * 2)
            }
            val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aCodec.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aCodec.start()

            audioRecord = rec
            audioCodec = aCodec
            audioIsStereo = isStereo
            true
        } catch (e: Exception) {
            Log.w(TAG, "Audio setup failed; recording video without audio", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordOrNull(source: Int, sampleRate: Int, stereo: Boolean): AudioRecord? {
        return try {
            val channelConfig = if (stereo) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) return null
            val rec = AudioRecord(source, sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT, minBuf * 4)
            if (rec.state == AudioRecord.STATE_INITIALIZED) rec else {
                rec.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun drainVideoLoop() {
        val codec = videoCodec ?: return
        val info = MediaCodec.BufferInfo()
        var firstPtsUs = -1L

        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 20_000)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!running.get()) break
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (videoTrackIndex == -1) {
                            videoTrackIndex = muxer?.addTrack(codec.outputFormat) ?: -1
                            tryStartMuxerLocked()
                        }
                    }
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (firstPtsUs < 0) firstPtsUs = info.presentationTimeUs
                        info.presentationTimeUs = (info.presentationTimeUs - firstPtsUs).coerceAtLeast(0L)
                        synchronized(muxerLock) {
                            if (muxerStarted && videoTrackIndex >= 0) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                muxer?.writeSampleData(videoTrackIndex, buf, info)
                                videoFramesWritten++
                            }
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
    }

    private fun recordAudioLoop() {
        val rec = audioRecord ?: return
        val codec = audioCodec ?: return
        val info = MediaCodec.BufferInfo()
        val tempBuf = ByteArray(4096)
        val startNs = System.nanoTime()
        var totalPausedNs = 0L
        var pauseStartNs = 0L
        var wasPaused = false
        var lastAudioPtsUs = -1L
        var lastLevelEmitMs = 0L

        rec.startRecording()
        while (running.get()) {
            val read = rec.read(tempBuf, 0, tempBuf.size)
            val isNowPaused = paused.get()
            if (isNowPaused) {
                if (!wasPaused) {
                    pauseStartNs = System.nanoTime()
                    wasPaused = true
                    onAudioLevelsCallback?.invoke(0f, 0f)
                }
                drainAudioOnce(codec, info)
                continue
            } else if (wasPaused) {
                totalPausedNs += (System.nanoTime() - pauseStartNs).coerceAtLeast(0L)
                wasPaused = false
            }

            if (read > 0) {
                val nowMs = SystemClock.uptimeMillis()
                val cb = onAudioLevelsCallback
                if (cb != null && nowMs - lastLevelEmitMs >= 65L) {
                    lastLevelEmitMs = nowMs
                    emitStereoLevels(tempBuf, read, audioIsStereo, cb)
                }
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val inBuf: ByteBuffer? = codec.getInputBuffer(inIdx)
                    inBuf?.clear()
                    inBuf?.put(tempBuf, 0, read)
                    val rawPtsUs = ((System.nanoTime() - startNs - totalPausedNs) / 1000L).coerceAtLeast(0L)
                    val ptsUs = if (lastAudioPtsUs >= 0L) rawPtsUs.coerceAtLeast(lastAudioPtsUs + 1000L) else rawPtsUs
                    lastAudioPtsUs = ptsUs
                    codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                }
            }
            drainAudioOnce(codec, info)
        }

        if (wasPaused) {
            totalPausedNs += (System.nanoTime() - pauseStartNs).coerceAtLeast(0L)
        }
        val eosIdx = codec.dequeueInputBuffer(10_000)
        if (eosIdx >= 0) {
            val rawEosUs = ((System.nanoTime() - startNs - totalPausedNs) / 1000L).coerceAtLeast(0L)
            val ptsUs = if (lastAudioPtsUs >= 0L) rawEosUs.coerceAtLeast(lastAudioPtsUs + 1000L) else rawEosUs
            codec.queueInputBuffer(eosIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        repeat(20) {
            if (!drainAudioOnce(codec, info)) return
        }
    }

    private fun drainAudioOnce(codec: MediaCodec, info: MediaCodec.BufferInfo): Boolean {
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return true
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex == -1) {
                            audioTrackIndex = muxer?.addTrack(codec.outputFormat) ?: -1
                            tryStartMuxerLocked()
                        }
                    }
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    if (buf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        synchronized(muxerLock) {
                            if (muxerStarted && audioTrackIndex >= 0) {
                                buf.position(info.offset)
                                buf.limit(info.offset + info.size)
                                muxer?.writeSampleData(audioTrackIndex, buf, info)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return false
                }
            }
        }
    }

    private fun tryStartMuxerLocked() {
        if (muxerStarted) return
        val ready = videoTrackIndex >= 0 && (!hasAudio || audioTrackIndex >= 0)
        if (ready) {
            muxer?.start()
            muxerStarted = true
        }
    }

    private fun emitStereoLevels(pcm: ByteArray, bytesRead: Int, isStereo: Boolean, cb: (Float, Float) -> Unit) {
        var sumSqL = 0.0
        var sumSqR = 0.0
        var countL = 0
        var countR = 0
        val step = if (isStereo) 4 else 2
        var i = 0
        while (i + step <= bytesRead) {
            val sL = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toDouble() / 32768.0
            sumSqL += sL * sL
            countL++
            if (isStereo) {
                val sR = ((pcm[i + 3].toInt() shl 8) or (pcm[i + 2].toInt() and 0xFF)).toShort().toDouble() / 32768.0
                sumSqR += sR * sR
                countR++
            }
            i += step
        }
        fun rmsToNorm(sumSq: Double, count: Int): Float {
            if (count <= 0) return 0f
            val rms = sqrt(sumSq / count)
            if (rms <= 1e-5) return 0f
            val db = 20.0 * log10(rms)
            return ((db + 52.0) / 50.0).toFloat().coerceIn(0f, 1f)
        }
        val normL = rmsToNorm(sumSqL, countL)
        val normR = if (isStereo) rmsToNorm(sumSqR, countR) else normL
        cb(normL, normR)
    }

    private fun resolveSupportedDimensions(
        mime: String,
        preferredShort: Int,
        preferredLong: Int,
        isOpenGate: Boolean
    ): Pair<Int, Int> {
        val candidates = if (isOpenGate) {
            listOf(
                preferredShort to preferredLong,
                2880 to 3840,
                2160 to 2880,
                1440 to 1920
            )
        } else {
            listOf(
                preferredShort to preferredLong,
                1080 to 1920,
                720 to 1280
            )
        }
        for ((s, l) in candidates) {
            if (isSizeSupportedByHevc(mime, l, s) || isSizeSupportedByHevc(mime, s, l)) {
                return s to l
            }
        }
        return preferredShort to preferredLong
    }

    private fun isSizeSupportedByHevc(mime: String, width: Int, height: Int): Boolean {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    runCatching {
                        info.getCapabilitiesForType(mime).videoCapabilities.isSizeSupported(width, height)
                    }.getOrDefault(false)
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val TAG = "VideoRecorder"
    }
}
