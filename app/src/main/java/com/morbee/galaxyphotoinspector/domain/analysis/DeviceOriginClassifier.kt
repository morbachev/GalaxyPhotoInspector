package com.morbee.galaxyphotoinspector.domain.analysis

import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import java.text.Normalizer
import java.util.Locale

object DeviceOriginClassifier {
    fun classify(
        exifMake: String?,
        exifModel: String?,
        currentDevice: DeviceIdentity,
    ): DeviceOrigin {
        val make = normalize(exifMake) ?: return DeviceOrigin.UNKNOWN
        val model = normalize(exifModel) ?: return DeviceOrigin.UNKNOWN
        val currentMake = normalize(currentDevice.manufacturer) ?: return DeviceOrigin.UNKNOWN
        val currentModel = normalize(currentDevice.model) ?: return DeviceOrigin.UNKNOWN
        return if (make == currentMake && model == currentModel) {
            DeviceOrigin.CURRENT_DEVICE
        } else {
            DeviceOrigin.OTHER_DEVICE
        }
    }

    private fun normalize(value: String?): String? = value
        ?.let { Normalizer.normalize(it, Normalizer.Form.NFKC) }
        ?.lowercase(Locale.ROOT)
        ?.filter(Char::isLetterOrDigit)
        ?.takeIf(String::isNotEmpty)
}
