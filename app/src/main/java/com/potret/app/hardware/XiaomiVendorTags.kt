package com.potret.app.hardware

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import kotlinx.serialization.Serializable

@Serializable
data class VendorCapabilities(
    val supportsXiaomiLog: Boolean = false,
    val supportsHardwareVideoHdr: Boolean = false,
    val supportsHardwarePhotoHdr: Boolean = false,
    val supportsHorizonLock: Boolean = false,
    val supportsIdealRaw: Boolean = false
)

object XiaomiVendorTags {
    const val KEY_XIAOMI_LOG = "xiaomi.pro.video.log.enabled"
    const val KEY_VIDEO_HDR = "com.xiaomi.sessionparams.EnableVideoHDR"
    const val KEY_HORIZON_LOCK = "org.codeaurora.qcamera3.sessionParameters.HorizonLevelControl"
    const val KEY_EIS_MODE = "org.codeaurora.qcamera3.sessionParameters.EISMode"
    const val KEY_IDEAL_RAW = "org.codeaurora.qcamera3.sessionParameters.EnableIdealRAW"
    const val KEY_SHDR = "org.codeaurora.qcamera3.sessionParameters.EnableSHDR"
    const val KEY_AUTO_HDR = "org.codeaurora.qcamera3.sessionParameters.EnableAutoHDR"
    const val KEY_HDR_MODE = "org.codeaurora.qcamera3.sessionParameters.HDRMode"
    const val KEY_DCG_HDR = "org.codeaurora.qcamera3.sessionParameters.EnableHDRDCGMode"

    fun probeCapabilities(chars: CameraCharacteristics?): VendorCapabilities {
        if (chars == null) return VendorCapabilities()
        val keyNames = buildSet {
            chars.availableSessionKeys?.forEach { add(it.name) }
            chars.availableCaptureRequestKeys?.forEach { add(it.name) }
        }
        return VendorCapabilities(
            supportsXiaomiLog = KEY_XIAOMI_LOG in keyNames,
            supportsHardwareVideoHdr = KEY_VIDEO_HDR in keyNames,
            supportsHardwarePhotoHdr = (KEY_SHDR in keyNames && KEY_AUTO_HDR in keyNames && KEY_HDR_MODE in keyNames) ||
                KEY_DCG_HDR in keyNames,
            supportsHorizonLock = KEY_HORIZON_LOCK in keyNames && KEY_EIS_MODE in keyNames,
            supportsIdealRaw = KEY_IDEAL_RAW in keyNames
        )
    }
}

class VendorTagBinder(chars: CameraCharacteristics?) {
    private val keyMap: Map<String, CaptureRequest.Key<*>> = buildMap {
        chars?.availableSessionKeys?.forEach { put(it.name, it) }
        chars?.availableCaptureRequestKeys?.forEach { put(it.name, it) }
    }

    fun hasKey(name: String): Boolean = name in keyMap

    @Suppress("UNCHECKED_CAST")
    fun setByte(builder: CaptureRequest.Builder, keyName: String, value: Byte): Boolean {
        val key = keyMap[keyName] ?: return false
        val typed = key as CaptureRequest.Key<Any>
        if (runCatching { builder.set(typed, byteArrayOf(value)) }.isSuccess) return true
        if (runCatching { builder.set(typed, value) }.isSuccess) return true
        if (runCatching { builder.set(typed, intArrayOf(value.toInt() and 0xFF)) }.isSuccess) return true
        return false
    }

    @Suppress("UNCHECKED_CAST")
    fun setInt(builder: CaptureRequest.Builder, keyName: String, value: Int): Boolean {
        val key = keyMap[keyName] ?: return false
        val typed = key as CaptureRequest.Key<Any>
        if (runCatching { builder.set(typed, intArrayOf(value)) }.isSuccess) return true
        if (runCatching { builder.set(typed, value) }.isSuccess) return true
        if (runCatching { builder.set(typed, byteArrayOf(value.toByte())) }.isSuccess) return true
        return false
    }
}
