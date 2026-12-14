package com.potret.app.hardware

import android.graphics.ImageFormat
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import kotlinx.serialization.Serializable

@Serializable
data class ExtensionCapabilities(
    val supported: Boolean = false,
    val nightAvailable: Boolean = false,
    val modes: List<String> = emptyList(),
    val nightJpegMaxSize: String? = null
)

object CameraExtensionProbe {

    fun probe(cameraManager: CameraManager, cameraId: String): ExtensionCapabilities {
        val ext = runCatching { cameraManager.getCameraExtensionCharacteristics(cameraId) }.getOrNull()
            ?: return ExtensionCapabilities()
        val modes = runCatching { ext.supportedExtensions.map { extensionModeName(it) } }
            .getOrDefault(emptyList())
        val night = CameraExtensionCharacteristics.EXTENSION_NIGHT in runCatching {
            ext.supportedExtensions
        }.getOrDefault(emptyList())
        val nightMax = if (night) nightJpegMaxSize(ext) else null
        return ExtensionCapabilities(
            supported = modes.isNotEmpty(),
            nightAvailable = night,
            modes = modes,
            nightJpegMaxSize = nightMax
        )
    }

    private fun nightJpegMaxSize(ext: CameraExtensionCharacteristics): String? {
        val sizes = runCatching {
            ext.getExtensionSupportedSizes(CameraExtensionCharacteristics.EXTENSION_NIGHT, ImageFormat.JPEG)
        }.getOrDefault(emptyList())
        return sizes.maxByOrNull { it.width * it.height }?.let { "${it.width}x${it.height}" }
    }

    private fun extensionModeName(mode: Int): String = when (mode) {
        CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> "AUTO"
        CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> "FACE_RETOUCH"
        CameraExtensionCharacteristics.EXTENSION_BOKEH -> "BOKEH"
        CameraExtensionCharacteristics.EXTENSION_HDR -> "HDR"
        CameraExtensionCharacteristics.EXTENSION_NIGHT -> "NIGHT"
        else -> "MODE_$mode"
    }
}
