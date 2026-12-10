package com.potret.app.color

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.floor
import kotlin.math.min

data class CubeLut(
    val id: String,
    val name: String,
    val size: Int,
    val data: FloatArray,
    val filePath: String
) {
    fun sample(rIn: Float, gIn: Float, bIn: Float): FloatArray {
        val out = FloatArray(3)
        sampleInto(rIn, gIn, bIn, out)
        return out
    }

    fun sampleInto(rIn: Float, gIn: Float, bIn: Float, out: FloatArray) {
        val s = size
        val maxIdx = (s - 1).toFloat()
        val r = rIn.coerceIn(0f, 1f) * maxIdx
        val g = gIn.coerceIn(0f, 1f) * maxIdx
        val b = bIn.coerceIn(0f, 1f) * maxIdx

        val r0 = r.toInt().coerceIn(0, s - 1)
        val g0 = g.toInt().coerceIn(0, s - 1)
        val b0 = b.toInt().coerceIn(0, s - 1)
        val r1 = min(r0 + 1, s - 1)
        val g1 = min(g0 + 1, s - 1)
        val b1 = min(b0 + 1, s - 1)

        val dr = r - r0
        val dg = g - g0
        val db = b - b0

        val d = data
        val i000 = ((b0 * s + g0) * s + r0) * 3
        val i100 = ((b0 * s + g0) * s + r1) * 3
        val i010 = ((b0 * s + g1) * s + r0) * 3
        val i110 = ((b0 * s + g1) * s + r1) * 3
        val i001 = ((b1 * s + g0) * s + r0) * 3
        val i101 = ((b1 * s + g0) * s + r1) * 3
        val i011 = ((b1 * s + g1) * s + r0) * 3
        val i111 = ((b1 * s + g1) * s + r1) * 3

        for (c in 0..2) {
            val c00 = d[i000 + c] + (d[i100 + c] - d[i000 + c]) * dr
            val c10 = d[i010 + c] + (d[i110 + c] - d[i010 + c]) * dr
            val c01 = d[i001 + c] + (d[i101 + c] - d[i001 + c]) * dr
            val c11 = d[i011 + c] + (d[i111 + c] - d[i011 + c]) * dr
            val c0 = c00 + (c10 - c00) * dg
            val c1 = c01 + (c11 - c01) * dg
            out[c] = (c0 + (c1 - c0) * db).coerceIn(0f, 1f)
        }
    }
}

object CubeLutStore {
    private const val TAG = "CubeLutStore"

    private fun lutDir(context: Context): File = File(context.filesDir, "luts").apply { mkdirs() }

    suspend fun importFromUri(context: Context, uri: Uri): Result<CubeLut> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = resolveDisplayName(context, uri)
                .removeSuffix(".cube")
                .removeSuffix(".CUBE")
                .trim()
                .ifEmpty { "Custom LUT" }

            val safeFileName = "${System.currentTimeMillis()}_${displayName.replace(Regex("[^A-Za-z0-9_\\-]"), "_")}.cube"
            val dest = File(lutDir(context), safeFileName)

            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            } ?: error("Cannot read selected file")

            dest.inputStream().use { parse(it, id = safeFileName, fallbackName = displayName, filePath = dest.absolutePath) }
        }
    }

    suspend fun loadAll(context: Context): List<CubeLut> = withContext(Dispatchers.IO) {
        val dir = lutDir(context)
        seedBundledLuts(context, dir)

        val files = dir.listFiles { f -> f.isFile && f.extension.equals("cube", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: return@withContext emptyList()

        files.mapNotNull { file ->
            runCatching {
                file.inputStream().use {
                    parse(
                        input = it,
                        id = file.name,
                        fallbackName = file.nameWithoutExtension.substringAfter("_", file.nameWithoutExtension),
                        filePath = file.absolutePath
                    )
                }
            }.onFailure {
                Log.w(TAG, "Skipping invalid LUT ${file.name}", it)
            }.getOrNull()
        }
    }

    private fun seedBundledLuts(context: Context, dir: File) {
        runCatching {
            val assetFiles = context.assets.list("luts") ?: return
            for (name in assetFiles) {
                if (!name.endsWith(".cube", ignoreCase = true)) continue
                val dest = File(dir, name)
                if (!dest.exists()) {
                    context.assets.open("luts/$name").use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to seed bundled LUTs", it)
        }
    }

    fun deleteLut(lut: CubeLut) {
        runCatching { File(lut.filePath).delete() }
    }

    fun parse(input: InputStream, id: String, fallbackName: String, filePath: String): CubeLut {
        var title = fallbackName
        var size = -1
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var floats: FloatArray? = null
        var idx = 0

        BufferedReader(InputStreamReader(input)).use { reader ->
            while (true) {
                val rawLine = reader.readLine() ?: break
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue

                when {
                    line.startsWith("TITLE", ignoreCase = true) -> {
                        val parsed = line.substringAfter(" ").trim().trim('"')
                        if (parsed.isNotEmpty()) title = parsed
                    }
                    line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                        size = line.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull()
                            ?: error("Invalid LUT_3D_SIZE")
                        if (size !in 2..65) error("Unsupported 3D LUT size: $size")
                        floats = FloatArray(size * size * size * 3)
                    }
                    line.startsWith("DOMAIN_MIN", ignoreCase = true) -> {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 4) {
                            domainMin = floatArrayOf(
                                parts[1].toFloatOrNull() ?: 0f,
                                parts[2].toFloatOrNull() ?: 0f,
                                parts[3].toFloatOrNull() ?: 0f
                            )
                        }
                    }
                    line.startsWith("DOMAIN_MAX", ignoreCase = true) -> {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 4) {
                            domainMax = floatArrayOf(
                                parts[1].toFloatOrNull() ?: 1f,
                                parts[2].toFloatOrNull() ?: 1f,
                                parts[3].toFloatOrNull() ?: 1f
                            )
                        }
                    }
                    line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> {
                        error("1D LUTs are not supported; please import a 3D .cube LUT")
                    }
                    else -> {
                        val arr = floats ?: continue
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 3 && idx + 2 < arr.size) {
                            val r = parts[0].toFloatOrNull() ?: continue
                            val g = parts[1].toFloatOrNull() ?: continue
                            val b = parts[2].toFloatOrNull() ?: continue
                            val spanR = (domainMax[0] - domainMin[0]).coerceAtLeast(1e-5f)
                            val spanG = (domainMax[1] - domainMin[1]).coerceAtLeast(1e-5f)
                            val spanB = (domainMax[2] - domainMin[2]).coerceAtLeast(1e-5f)
                            arr[idx++] = ((r - domainMin[0]) / spanR).coerceIn(0f, 1f)
                            arr[idx++] = ((g - domainMin[1]) / spanG).coerceIn(0f, 1f)
                            arr[idx++] = ((b - domainMin[2]) / spanB).coerceIn(0f, 1f)
                        }
                    }
                }
            }
        }

        val data = floats ?: error("Missing LUT_3D_SIZE header in .cube file")
        if (idx < data.size) {
            error("Incomplete .cube LUT data (expected ${size * size * size} entries, got ${idx / 3})")
        }
        return CubeLut(id = id, name = title.take(24), size = size, data = data, filePath = filePath)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Custom LUT"
    }
}
