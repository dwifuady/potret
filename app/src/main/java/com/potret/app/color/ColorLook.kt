package com.potret.app.color

import android.graphics.Bitmap
import com.potret.app.util.PotretWorkerPool
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class StyleAdjustment(
    val tone: Float = 0f,
    val warmth: Float = 0f
) {
    val isNeutral: Boolean get() = kotlin.math.abs(tone) < 0.01f && kotlin.math.abs(warmth) < 0.01f
}

enum class ColorLook(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val badgeColorHex: Long,
    val contrast: Float,
    val saturation: Float,
    val warmth: Float,
    val tint: Float,
    val shadowLift: Float,
    val highlightRoll: Float,
    val shadowTintR: Float,
    val shadowTintG: Float,
    val shadowTintB: Float,
    val highTintR: Float,
    val highTintG: Float,
    val highTintB: Float,
    val vignette: Float,
    val monochrome: Boolean = false,
    val isLogCurve: Boolean = false
) {
    AUTHENTIC(
        id = "authentic",
        displayName = "Authentic",
        subtitle = "Leica classic contrast & gentle vignette",
        badgeColorHex = 0xFFE20613,
        contrast = 1.18f,
        saturation = 0.92f,
        warmth = 0.025f,
        tint = 0.005f,
        shadowLift = 0.015f,
        highlightRoll = 0.18f,
        shadowTintR = -0.01f, shadowTintG = -0.005f, shadowTintB = 0.015f,
        highTintR = 0.025f, highTintG = 0.012f, highTintB = -0.01f,
        vignette = 0.24f
    ),
    VIVO_CINE(
        id = "vivo_cine",
        displayName = "Cine Grade",
        subtitle = "Vivo/ZEISS filmic teal-amber rolloff",
        badgeColorHex = 0xFFD99B52,
        contrast = 1.12f,
        saturation = 1.04f,
        warmth = 0.04f,
        tint = -0.008f,
        shadowLift = 0.032f,
        highlightRoll = 0.26f,
        shadowTintR = -0.035f, shadowTintG = 0.008f, shadowTintB = 0.038f,
        highTintR = 0.042f, highTintG = 0.018f, highTintB = -0.028f,
        vignette = 0.14f
    ),
    VIBRANT(
        id = "vibrant",
        displayName = "Vibrant",
        subtitle = "Luminous modern color & clean skin tones",
        badgeColorHex = 0xFF3E9BFF,
        contrast = 1.08f,
        saturation = 1.14f,
        warmth = 0.015f,
        tint = 0.006f,
        shadowLift = 0.008f,
        highlightRoll = 0.12f,
        shadowTintR = 0.0f, shadowTintG = 0.0f, shadowTintB = 0.01f,
        highTintR = 0.012f, highTintG = 0.008f, highTintB = 0.0f,
        vignette = 0.06f
    ),
    NATURAL(
        id = "natural",
        displayName = "Natural",
        subtitle = "True-to-life balanced tone",
        badgeColorHex = 0xFFE5E2DC,
        contrast = 1.02f,
        saturation = 1.00f,
        warmth = 0.0f,
        tint = 0.0f,
        shadowLift = 0.0f,
        highlightRoll = 0.06f,
        shadowTintR = 0.0f, shadowTintG = 0.0f, shadowTintB = 0.0f,
        highTintR = 0.0f, highTintG = 0.0f, highTintB = 0.0f,
        vignette = 0.0f
    ),
    NOIR_HC(
        id = "noir_hc",
        displayName = "Monochrom",
        subtitle = "High-contrast Leica silver B&W",
        badgeColorHex = 0xFF9A9A9E,
        contrast = 1.32f,
        saturation = 0.0f,
        warmth = 0.0f,
        tint = 0.0f,
        shadowLift = 0.012f,
        highlightRoll = 0.16f,
        shadowTintR = 0.0f, shadowTintG = 0.0f, shadowTintB = 0.006f,
        highTintR = 0.006f, highTintG = 0.004f, highTintB = 0.0f,
        vignette = 0.28f,
        monochrome = true
    ),
    FLAT_LOG(
        id = "flat_log",
        displayName = "Flat Log",
        subtitle = "Low-contrast curve ready for grading",
        badgeColorHex = 0xFF7D8C7A,
        contrast = 0.72f,
        saturation = 0.68f,
        warmth = 0.0f,
        tint = 0.0f,
        shadowLift = 0.085f,
        highlightRoll = 0.34f,
        shadowTintR = 0.0f, shadowTintG = 0.0f, shadowTintB = 0.0f,
        highTintR = 0.0f, highTintG = 0.0f, highTintB = 0.0f,
        vignette = 0.0f,
        isLogCurve = true
    );

    companion object {
        fun fromId(id: String?): ColorLook = entries.firstOrNull { it.id == id } ?: AUTHENTIC
    }
}

object PhotoColorGrader {

    fun applyLook(
        source: Bitmap,
        look: ColorLook,
        style: StyleAdjustment = StyleAdjustment(),
        customLut: CubeLut? = null,
        lutStrength: Float = 0.85f
    ): Bitmap {
        if (look == ColorLook.NATURAL && style.isNeutral && customLut == null) return source

        val width = source.width
        val height = source.height
        val out = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, 0, 0, width, height)

        val effContrast = (look.contrast + style.tone * 0.28f).coerceIn(0.55f, 1.65f)
        val effWarmth = look.warmth + style.warmth * 0.085f
        val effSat = if (look.monochrome) 0f else (look.saturation + style.warmth * 0.08f).coerceIn(0.2f, 1.5f)
        val effLift = (look.shadowLift - style.tone * 0.025f).coerceIn(0f, 0.14f)

        val curveLut = FloatArray(256)
        for (i in 0..255) {
            var v = i / 255f
            if (look.isLogCurve) {
                v = (kotlin.math.ln(1f + v * 12f) / kotlin.math.ln(13f)).coerceIn(0f, 1f)
                v = effLift + v * (1f - effLift - 0.07f)
            } else {
                if (look.highlightRoll > 0f && v > 0.65f) {
                    val t = (v - 0.65f) / 0.35f
                    val soft = t / (1f + look.highlightRoll * t)
                    v = 0.65f + soft * 0.35f
                }
                v = ((v - 0.5f) * effContrast + 0.5f).coerceIn(0f, 1f)
                v = effLift + v * (1f - effLift)
            }
            curveLut[i] = v.coerceIn(0f, 1f)
        }

        val shWLut = FloatArray(256) { i -> (1f - i / 255f).pow(1.6f) }
        val hiWLut = FloatArray(256) { i -> (i / 255f).pow(1.6f) }

        val invW = 1f / max(1, width - 1)
        val invH = 1f / max(1, height - 1)
        val hasVig = look.vignette > 0.001f
        val vigMul = 2.1f * look.vignette
        val styleContrast = 1f + style.tone * 0.25f
        val styleWarmR = style.warmth * 0.08f
        val styleWarmB = style.warmth * 0.07f
        val effWarmB = effWarmth * 0.85f
        val tint = look.tint
        val isMono = look.monochrome
        val shR = look.shadowTintR; val shG = look.shadowTintG; val shB = look.shadowTintB
        val hiR = look.highTintR; val hiG = look.highTintG; val hiB = look.highTintB

        PotretWorkerPool.parallelRange(height, minChunk = 32) { yStart, yEnd ->
            val lutScratch = FloatArray(3)
            for (y in yStart until yEnd) {
                val dy = (y * invH) - 0.5f
                val dy2 = dy * dy
                var idx = y * width
                for (x in 0 until width) {
                    val px = pixels[idx]
                    var r: Float
                    var g: Float
                    var b: Float

                    if (customLut != null) {
                        val sr = ((px shr 16) and 0xFF) * (1f / 255f)
                        val sg = ((px shr 8) and 0xFF) * (1f / 255f)
                        val sb = (px and 0xFF) * (1f / 255f)
                        customLut.sampleInto(sr, sg, sb, lutScratch)
                        r = sr + (lutScratch[0] - sr) * lutStrength
                        g = sg + (lutScratch[1] - sg) * lutStrength
                        b = sb + (lutScratch[2] - sb) * lutStrength
                        r = ((r - 0.5f) * styleContrast + 0.5f + styleWarmR).coerceIn(0f, 1f)
                        g = ((g - 0.5f) * styleContrast + 0.5f).coerceIn(0f, 1f)
                        b = ((b - 0.5f) * styleContrast + 0.5f - styleWarmB).coerceIn(0f, 1f)
                    } else {
                        r = curveLut[(px shr 16) and 0xFF] + effWarmth
                        g = curveLut[(px shr 8) and 0xFF] + tint
                        b = curveLut[px and 0xFF] - effWarmB

                        val luma = if (isMono) {
                            (0.36f * r + 0.54f * g + 0.10f * b).coerceIn(0f, 1f)
                        } else {
                            (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
                        }

                        if (isMono) {
                            r = luma; g = luma; b = luma
                        } else {
                            r = luma + (r - luma) * effSat
                            g = luma + (g - luma) * effSat
                            b = luma + (b - luma) * effSat
                        }

                        val lIdx = (luma * 255f + 0.5f).toInt().coerceIn(0, 255)
                        val shW = shWLut[lIdx]
                        val hiW = hiWLut[lIdx]
                        r += shR * shW + hiR * hiW
                        g += shG * shW + hiG * hiW
                        b += shB * shW + hiB * hiW

                        if (hasVig) {
                            val dx = (x * invW) - 0.5f
                            val dist2 = dx * dx + dy2
                            val vig = (1f - dist2 * vigMul).coerceIn(0.45f, 1f)
                            r *= vig; g *= vig; b *= vig
                        }
                    }

                    val ir = (min(1f, max(0f, r)) * 255f + 0.5f).toInt()
                    val ig = (min(1f, max(0f, g)) * 255f + 0.5f).toInt()
                    val ib = (min(1f, max(0f, b)) * 255f + 0.5f).toInt()
                    pixels[idx] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
                    idx++
                }
            }
        }

        out.setPixels(pixels, 0, width, 0, 0, width, height)
        return out
    }
}
