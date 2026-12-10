package com.potret.app.raw

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.potret.app.color.CubeLut
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min

internal data class FilmRawGpuParams(
    val rawShorts: ShortArray,
    val rawWidth: Int,
    val rawHeight: Int,
    val rowStrideShorts: Int,
    val cfa: Int,
    val rRow: Int,
    val rCol: Int,
    val bRow: Int,
    val bCol: Int,
    val blackLevels: FloatArray,
    val invRanges: FloatArray,
    val cropX: Int,
    val cropY: Int,
    val outW: Int,
    val outH: Int,
    val use2x2Binning: Boolean,
    val shGains: FloatArray?,
    val shCols: Int,
    val shRows: Int,
    val wbGains: FloatArray,
    val camToLinearSrgb: FloatArray,
    val totalExposure: Float,
    val scaledBlackFloor: Float,
    val haloMap: FloatArray?,
    val haloW: Int,
    val haloH: Int,
    val warmRMul: Float,
    val warmBMul: Float,
    val contrastBoost: Float,
    val isMono: Boolean,
    val vigStrength: Float,
    val grainAmp: Float,
    val customLut: CubeLut?,
    val lutStrength: Float,
    val rotationDegrees: Int,
    val mirrorHorizontal: Boolean
)

internal object FilmRawGpuProcessor {
    private const val TAG = "FilmRawGpuProcessor"
    private const val TILE_ROWS = 512

    private val gpuThread = HandlerThread("PotretRawGpu").apply { start() }
    private val gpuHandler = Handler(gpuThread.looper)

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var programId = 0
    private var quadVerts: FloatBuffer? = null

    fun render(params: FilmRawGpuParams): Bitmap? {
        var result: Bitmap? = null
        val latch = CountDownLatch(1)
        gpuHandler.post {
            result = runCatching { renderOnGpuThread(params) }
                .onFailure { Log.w(TAG, "GPU Film RAW failed; falling back to CPU", it) }
                .getOrNull()
            latch.countDown()
        }
        latch.await(15, TimeUnit.SECONDS)
        return result
    }

    private fun ensureContext(): Boolean {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglContext != EGL14.EGL_NO_CONTEXT && programId != 0) {
            return EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
        }
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (dpy == EGL14.EGL_NO_DISPLAY) return false
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return false

        val attrs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(dpy, attrs, 0, configs, 0, 1, num, 0) || num[0] <= 0) return false
        val cfg = configs[0] ?: return false

        val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
        if (ctx == EGL14.EGL_NO_CONTEXT) return false

        val pbuf = EGL14.eglCreatePbufferSurface(
            dpy,
            cfg,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0
        )
        if (pbuf == EGL14.EGL_NO_SURFACE) return false
        if (!EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)) return false

        val vs = compileShader(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(prog)
            GLES30.glDeleteProgram(prog)
            error("RAW GPU program link failed: $log")
        }

        val verts = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        quadVerts = ByteBuffer.allocateDirect(verts.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(verts); position(0) }

        eglDisplay = dpy
        eglContext = ctx
        pbufferSurface = pbuf
        programId = prog
        return true
    }

    private fun compileShader(type: Int, src: String): Int {
        val id = GLES30.glCreateShader(type)
        GLES30.glShaderSource(id, src)
        GLES30.glCompileShader(id)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val info = GLES30.glGetShaderInfoLog(id)
            GLES30.glDeleteShader(id)
            error("RAW GPU shader compile failed: $info")
        }
        return id
    }

    private fun renderOnGpuThread(p: FilmRawGpuParams): Bitmap? {
        if (!ensureContext()) return null

        val maxTex = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        if (p.rawWidth > maxTex[0] || p.rawHeight > maxTex[0]) return null

        val normRot = ((p.rotationDegrees % 360) + 360) % 360
        val finalW = if (normRot == 90 || normRot == 270) p.outH else p.outW
        val finalH = if (normRot == 90 || normRot == 270) p.outW else p.outH
        val tileHMax = min(TILE_ROWS, finalH)

        val texIds = IntArray(5)
        val fboIds = IntArray(1)
        GLES30.glGenTextures(5, texIds, 0)
        GLES30.glGenFramebuffers(1, fboIds, 0)

        val rawTex = texIds[0]
        val shTex = texIds[1]
        val haloTex = texIds[2]
        val lutTex = texIds[3]
        val outTex = texIds[4]
        val fbo = fboIds[0]

        try {
            val rawByteBuf = ByteBuffer.allocateDirect(p.rawShorts.size * 2).order(ByteOrder.nativeOrder())
            rawByteBuf.asShortBuffer().put(p.rawShorts)
            rawByteBuf.position(0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, p.rowStrideShorts)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_R16UI,
                p.rawWidth,
                p.rawHeight,
                0,
                GLES30.GL_RED_INTEGER,
                GLES30.GL_UNSIGNED_SHORT,
                rawByteBuf
            )
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)

            val hasShading = p.shGains != null && p.shCols > 1 && p.shRows > 1
            val shW = if (hasShading) p.shCols else 1
            val shH = if (hasShading) p.shRows else 1
            val shFloats = if (hasShading) p.shGains!! else floatArrayOf(1f, 1f, 1f, 1f)
            val shBuf = ByteBuffer.allocateDirect(shFloats.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer().apply { put(shFloats); position(0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA16F,
                shW,
                shH,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_FLOAT,
                shBuf
            )

            val hasHalo = p.haloMap != null && p.haloW > 1 && p.haloH > 1
            val hW = if (hasHalo) p.haloW else 1
            val hH = if (hasHalo) p.haloH else 1
            val hFloats = if (hasHalo) p.haloMap!! else floatArrayOf(0f)
            val hBuf = ByteBuffer.allocateDirect(hFloats.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer().apply { put(hFloats); position(0) }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, haloTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_R16F,
                hW,
                hH,
                0,
                GLES30.GL_RED,
                GLES30.GL_FLOAT,
                hBuf
            )

            val lut = p.customLut
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            if (lut != null) {
                val count = lut.size * lut.size * lut.size * 3
                val bytes = ByteArray(count) { i -> (lut.data[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte() }
                val bb = ByteBuffer.allocateDirect(count).put(bytes).apply { position(0) }
                GLES30.glTexImage3D(
                    GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8,
                    lut.size, lut.size, lut.size, 0, GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, bb
                )
            } else {
                val idBytes = byteArrayOf(
                    0, 0, 0, -1, 0, 0, 0, -1, 0, -1, -1, 0,
                    0, 0, -1, -1, 0, -1, 0, -1, -1, -1, -1, -1
                )
                val bb = ByteBuffer.allocateDirect(idBytes.size).put(idBytes).apply { position(0) }
                GLES30.glTexImage3D(
                    GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8,
                    2, 2, 2, 0, GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, bb
                )
            }
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)

            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, outTex)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D,
                0,
                GLES30.GL_RGBA8,
                finalW,
                tileHMax,
                0,
                GLES30.GL_RGBA,
                GLES30.GL_UNSIGNED_BYTE,
                null
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                outTex,
                0
            )
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                return null
            }

            GLES30.glUseProgram(programId)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uRawTex"), 0)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uShadingTex"), 1)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, haloTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uHaloTex"), 2)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uLutTex"), 3)

            GLES30.glUniform2i(GLES30.glGetUniformLocation(programId, "uRawSize"), p.rawWidth, p.rawHeight)
            GLES30.glUniform2i(GLES30.glGetUniformLocation(programId, "uCropOrigin"), p.cropX, p.cropY)
            GLES30.glUniform2i(GLES30.glGetUniformLocation(programId, "uOutSize"), p.outW, p.outH)
            GLES30.glUniform2i(GLES30.glGetUniformLocation(programId, "uFinalSize"), finalW, finalH)
            GLES30.glUniform4i(GLES30.glGetUniformLocation(programId, "uCfaInfo"), p.cfa, p.rRow, p.rCol, p.bRow)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uBCol"), p.bCol)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uUse2x2"), if (p.use2x2Binning) 1 else 0)
            GLES30.glUniform4fv(GLES30.glGetUniformLocation(programId, "uBlackLevels"), 1, p.blackLevels, 0)
            GLES30.glUniform4fv(GLES30.glGetUniformLocation(programId, "uInvRanges"), 1, p.invRanges, 0)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uHasShading"), if (hasShading) 1 else 0)
            GLES30.glUniform2i(GLES30.glGetUniformLocation(programId, "uShadingSize"), shW, shH)
            GLES30.glUniform3fv(GLES30.glGetUniformLocation(programId, "uWbGains"), 1, p.wbGains, 0)
            GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(programId, "uCamToSrgb"), 1, true, p.camToLinearSrgb, 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uTotalExposure"), p.totalExposure)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uScaledBlackFloor"), p.scaledBlackFloor)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uHasHalo"), if (hasHalo) 1 else 0)
            GLES30.glUniform2i(GLES30.glGetUniformLocation(programId, "uHaloSize"), hW, hH)
            GLES30.glUniform2f(GLES30.glGetUniformLocation(programId, "uWarmMul"), p.warmRMul, p.warmBMul)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uContrastBoost"), p.contrastBoost)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uIsMono"), if (p.isMono) 1 else 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uVigStrength"), p.vigStrength)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uGrainAmp"), p.grainAmp)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uUseLut"), if (lut != null && !p.isMono) 1 else 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(programId, "uLutBlend"), (p.lutStrength * 0.70f).coerceIn(0f, 1f))
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uRotDeg"), normRot)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programId, "uMirrorH"), if (p.mirrorHorizontal) 1 else 0)

            val uTileYLoc = GLES30.glGetUniformLocation(programId, "uTileY")

            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quadVerts)

            val totalPixels = finalW.toLong() * finalH.toLong()
            val bitmap = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)

            if (totalPixels <= 18_000_000L) {
                val fullBuf = ByteBuffer.allocateDirect((totalPixels * 4L).toInt()).order(ByteOrder.nativeOrder())
                var tileY = 0
                while (tileY < finalH) {
                    val hChunk = min(tileHMax, finalH - tileY)
                    GLES30.glViewport(0, 0, finalW, hChunk)
                    GLES30.glUniform1i(uTileYLoc, tileY)
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                    fullBuf.position(tileY * finalW * 4)
                    GLES30.glReadPixels(0, 0, finalW, hChunk, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fullBuf)
                    tileY += hChunk
                }
                fullBuf.position(0)
                bitmap.copyPixelsFromBuffer(fullBuf)
            } else {
                val tileBytes = ByteBuffer.allocateDirect(finalW * tileHMax * 4).order(ByteOrder.nativeOrder())
                val rowBytes = ByteArray(finalW * 4)
                val rowInts = IntArray(finalW)
                var tileY = 0
                while (tileY < finalH) {
                    val hChunk = min(tileHMax, finalH - tileY)
                    GLES30.glViewport(0, 0, finalW, hChunk)
                    GLES30.glUniform1i(uTileYLoc, tileY)
                    GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                    tileBytes.position(0)
                    GLES30.glReadPixels(0, 0, finalW, hChunk, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, tileBytes)
                    tileBytes.position(0)
                    for (r in 0 until hChunk) {
                        tileBytes.get(rowBytes)
                        var bi = 0
                        for (x in 0 until finalW) {
                            val cr = rowBytes[bi].toInt() and 0xFF
                            val cg = rowBytes[bi + 1].toInt() and 0xFF
                            val cb = rowBytes[bi + 2].toInt() and 0xFF
                            rowInts[x] = (0xFF shl 24) or (cr shl 16) or (cg shl 8) or cb
                            bi += 4
                        }
                        bitmap.setPixels(rowInts, 0, finalW, 0, tileY + r, finalW, 1)
                    }
                    tileY += hChunk
                }
            }

            GLES30.glDisableVertexAttribArray(0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

            val glErr = GLES30.glGetError()
            if (glErr != GLES30.GL_NO_ERROR) {
                Log.w(TAG, "GL error during RAW pass: 0x${Integer.toHexString(glErr)}")
                bitmap.recycle()
                return null
            }
            return bitmap
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glDeleteFramebuffers(1, fboIds, 0)
            GLES30.glDeleteTextures(5, texIds, 0)
        }
    }

    private const val VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPos;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    private const val FRAGMENT_SHADER = """#version 300 es
precision highp float;
precision highp int;
precision highp usampler2D;

uniform usampler2D uRawTex;
uniform sampler2D uShadingTex;
uniform sampler2D uHaloTex;
uniform highp sampler3D uLutTex;

uniform ivec2 uRawSize;
uniform ivec2 uCropOrigin;
uniform ivec2 uOutSize;
uniform ivec2 uFinalSize;
uniform ivec4 uCfaInfo;
uniform int uBCol;
uniform int uUse2x2;
uniform vec4 uBlackLevels;
uniform vec4 uInvRanges;
uniform int uHasShading;
uniform ivec2 uShadingSize;
uniform vec3 uWbGains;
uniform mat3 uCamToSrgb;
uniform float uTotalExposure;
uniform float uScaledBlackFloor;
uniform int uHasHalo;
uniform ivec2 uHaloSize;
uniform vec2 uWarmMul;
uniform float uContrastBoost;
uniform int uIsMono;
uniform float uVigStrength;
uniform float uGrainAmp;
uniform int uUseLut;
uniform float uLutBlend;
uniform int uRotDeg;
uniform int uMirrorH;
uniform int uTileY;

out vec4 fragColor;

float sampleBayer(int sx, int sy) {
    int cx = clamp(sx, 0, uRawSize.x - 1);
    int cy = clamp(sy, 0, uRawSize.y - 1);
    float rawVal = float(texelFetch(uRawTex, ivec2(cx, cy), 0).r);
    int py = cy & 1;
    int px = cx & 1;
    int pIdx = (py << 1) | px;
    float v = (rawVal - uBlackLevels[pIdx]) * uInvRanges[pIdx];
    if (v <= 0.0) return 0.0;

    if (uHasShading == 1) {
        vec2 norm = vec2(
            float(cx) / max(1.0, float(uRawSize.x - 1)),
            float(cy) / max(1.0, float(uRawSize.y - 1))
        );
        vec2 shF = vec2(float(uShadingSize.x), float(uShadingSize.y));
        vec2 uv = (norm * (shF - vec2(1.0)) + vec2(0.5)) / shF;
        vec4 gains = texture(uShadingTex, uv);
        int cfa = uCfaInfo.x;
        int ch = pIdx;
        if (cfa == 1) {
            ch = (pIdx == 0) ? 1 : ((pIdx == 1) ? 0 : ((pIdx == 2) ? 3 : 2));
        } else if (cfa == 2) {
            ch = (pIdx == 0) ? 1 : ((pIdx == 1) ? 3 : ((pIdx == 2) ? 0 : 2));
        } else if (cfa == 3) {
            ch = (pIdx == 0) ? 3 : ((pIdx == 1) ? 1 : ((pIdx == 2) ? 2 : 0));
        }
        v *= clamp(gains[ch], 0.8, 3.5);
    }
    return v;
}

vec3 agxSigmoid(vec3 x) {
    vec3 x2 = x * x;
    vec3 x4 = x2 * x2;
    return clamp(
        15.5 * x4 * x2
        - 40.14 * x4 * x
        + 31.96 * x4
        - 6.868 * x2 * x
        + 0.4298 * x2
        + 0.1191 * x
        - 0.00232,
        0.0,
        1.0
    );
}

vec3 applyAgx(vec3 rgb, float contrastBoost) {
    vec3 c = max(rgb, vec3(1e-6));
    vec3 inset = vec3(
        0.84247906 * c.r + 0.07843360 * c.g + 0.07922375 * c.b,
        0.04232824 * c.r + 0.87846864 * c.g + 0.07916613 * c.b,
        0.04237565 * c.r + 0.07843360 * c.g + 0.87914297 * c.b
    );
    vec3 ev = clamp((log2(max(inset, vec3(1e-6))) + 8.674) / 11.0, 0.0, 1.0);
    vec3 s = agxSigmoid(ev);
    vec3 o = clamp(vec3(
         1.19687900 * s.r - 0.09802088 * s.g - 0.09902974 * s.b,
        -0.05289685 * s.r + 1.15190313 * s.g - 0.09896118 * s.b,
        -0.05297163 * s.r - 0.09804345 * s.g + 1.15107367 * s.b
    ), 0.0, 1.0);
    float punchPow = clamp(1.15 * contrastBoost, 0.90, 1.55);
    o = pow(clamp((o - vec3(0.015)) / 0.965, 0.0, 1.0), vec3(punchPow));
    float l = clamp(dot(o, vec3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);
    float satMul = clamp(1.20 + (contrastBoost - 1.0) * 0.30, 0.90, 1.50);
    return clamp(mix(vec3(l), o, satMul), 0.0, 1.0);
}

float hashNoise(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z) * 2.0 - 1.0;
}

void main() {
    int fx = int(gl_FragCoord.x);
    int fy = uTileY + int(gl_FragCoord.y);
    int rx = (uMirrorH == 1) ? (uFinalSize.x - 1 - fx) : fx;
    int ry = fy;

    int ox = rx;
    int oy = ry;
    if (uRotDeg == 90) {
        ox = ry;
        oy = (uOutSize.y - 1) - rx;
    } else if (uRotDeg == 180) {
        ox = (uOutSize.x - 1) - rx;
        oy = (uOutSize.y - 1) - ry;
    } else if (uRotDeg == 270) {
        ox = (uOutSize.x - 1) - ry;
        oy = rx;
    }

    int rRow = uCfaInfo.y;
    int rCol = uCfaInfo.z;
    int bRow = uCfaInfo.w;
    int bCol = uBCol;

    float sr = 0.0;
    float sg = 0.0;
    float sb = 0.0;

    if (uUse2x2 == 1) {
        int bx = (uCropOrigin.x + ox * 2) & (~1);
        int by = (uCropOrigin.y + oy * 2) & (~1);
        float q00 = sampleBayer(bx, by);
        float q01 = sampleBayer(bx + 1, by);
        float q10 = sampleBayer(bx, by + 1);
        float q11 = sampleBayer(bx + 1, by + 1);
        sr = (rRow == 0 && rCol == 0) ? q00 : ((rRow == 0) ? q01 : ((rCol == 0) ? q10 : q11));
        sb = (bRow == 0 && bCol == 0) ? q00 : ((bRow == 0) ? q01 : ((bCol == 0) ? q10 : q11));
        sg = (q00 + q01 + q10 + q11 - sr - sb) * 0.5;
    } else {
        int sx = uCropOrigin.x + ox;
        int sy = uCropOrigin.y + oy;
        int xMod = sx & 1;
        int yMod = sy & 1;

        float c   = sampleBayer(sx, sy);
        float n1  = sampleBayer(sx, sy - 1);
        float s1  = sampleBayer(sx, sy + 1);
        float w1  = sampleBayer(sx - 1, sy);
        float e1  = sampleBayer(sx + 1, sy);
        float n2  = sampleBayer(sx, sy - 2);
        float s2  = sampleBayer(sx, sy + 2);
        float w2  = sampleBayer(sx - 2, sy);
        float e2  = sampleBayer(sx + 2, sy);
        float nw  = sampleBayer(sx - 1, sy - 1);
        float ne  = sampleBayer(sx + 1, sy - 1);
        float sw  = sampleBayer(sx - 1, sy + 1);
        float se  = sampleBayer(sx + 1, sy + 1);

        if (yMod == rRow && xMod == rCol) {
            sr = c;
            sg = max(0.0, (4.0 * c + 2.0 * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125);
            sb = max(0.0, (6.0 * c + 2.0 * (nw + ne + sw + se) - 1.5 * (n2 + s2 + w2 + e2)) * 0.125);
        } else if (yMod == bRow && xMod == bCol) {
            sb = c;
            sg = max(0.0, (4.0 * c + 2.0 * (n1 + s1 + w1 + e1) - (n2 + s2 + w2 + e2)) * 0.125);
            sr = max(0.0, (6.0 * c + 2.0 * (nw + ne + sw + se) - 1.5 * (n2 + s2 + w2 + e2)) * 0.125);
        } else if (yMod == rRow) {
            sg = c;
            sr = max(0.0, (5.0 * c + 4.0 * (w1 + e1) - (nw + ne + sw + se + w2 + e2) + 0.5 * (n2 + s2)) * 0.125);
            sb = max(0.0, (5.0 * c + 4.0 * (n1 + s1) - (nw + ne + sw + se + n2 + s2) + 0.5 * (w2 + e2)) * 0.125);
        } else {
            sg = c;
            sb = max(0.0, (5.0 * c + 4.0 * (w1 + e1) - (nw + ne + sw + se + w2 + e2) + 0.5 * (n2 + s2)) * 0.125);
            sr = max(0.0, (5.0 * c + 4.0 * (n1 + s1) - (nw + ne + sw + se + n2 + s2) + 0.5 * (w2 + e2)) * 0.125);
        }
    }

    vec3 camRgb = vec3(sr, sg, sb) * uWbGains;
    vec3 lin = max(max(uCamToSrgb * camRgb, vec3(0.0)) * uTotalExposure - vec3(uScaledBlackFloor), vec3(0.0));

    if (uHasHalo == 1) {
        vec2 normOut = vec2(
            float(ox) / max(1.0, float(uOutSize.x - 1)),
            float(oy) / max(1.0, float(uOutSize.y - 1))
        );
        vec2 hF = vec2(float(uHaloSize.x), float(uHaloSize.y));
        vec2 hUv = (normOut * (hF - vec2(1.0)) + vec2(0.5)) / hF;
        float halo = texture(uHaloTex, hUv).r;
        if (halo > 0.0005) {
            lin += vec3(halo, halo * 0.26, halo * 0.05);
        }
    }

    lin.r *= uWarmMul.x;
    lin.b *= uWarmMul.y;
    vec3 d = applyAgx(lin, uContrastBoost);

    float luma = clamp(dot(d, vec3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);
    if (uIsMono == 1) {
        float mono = clamp(dot(d, vec3(0.35, 0.55, 0.10)), 0.0, 1.0);
        d = vec3(mono);
    } else {
        float shW = (1.0 - luma) * (1.0 - luma);
        float hiW = luma * luma;
        d += vec3(
            -0.010 * shW + 0.016 * hiW,
            -0.004 * shW + 0.009 * hiW,
             0.012 * shW - 0.014 * hiW
        );
        if (uUseLut == 1) {
            vec3 mapped = texture(uLutTex, clamp(d, 0.0, 1.0)).rgb;
            d = mix(d, mapped, uLutBlend);
        }
    }

    vec2 dv = vec2(
        float(ox) / max(1.0, float(uOutSize.x - 1)) - 0.5,
        float(oy) / max(1.0, float(uOutSize.y - 1)) - 0.5
    );
    float vig = clamp(1.0 - dot(dv, dv) * 1.85 * uVigStrength, 0.55, 1.0);
    d *= vig;

    if (uGrainAmp > 0.0005) {
        float n1 = hashNoise(vec2(float(ox), float(oy)));
        float n2 = hashNoise(vec2(float(ox) + 17.3, float(oy) + 31.7));
        float gVal = ((n1 + n2) * 0.5) * uGrainAmp * clamp(4.0 * luma * (1.0 - luma), 0.08, 1.0);
        d += vec3(gVal, gVal * 0.96, gVal * 1.04);
    }

    fragColor = vec4(clamp(d, 0.0, 1.0), 1.0);
}
"""
}
