package com.morbee.galaxyphotoinspector.domain.analysis

import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceOriginClassifierTest {
    private val current = DeviceIdentity("samsung", "SM-S938B")

    @Test
    fun sameNormalizedMakeAndModelAreCurrentDevice() {
        assertEquals(
            DeviceOrigin.CURRENT_DEVICE,
            DeviceOriginClassifier.classify("SAMSUNG", "SM-S938B", current),
        )
    }

    @Test
    fun differentCameraIsOtherDevice() {
        assertEquals(
            DeviceOrigin.OTHER_DEVICE,
            DeviceOriginClassifier.classify("SONY", "ILCE-7M4", current),
        )
    }

    @Test
    fun missingMakeOrModelIsUnknown() {
        assertEquals(DeviceOrigin.UNKNOWN, DeviceOriginClassifier.classify(null, "SM-S938B", current))
        assertEquals(DeviceOrigin.UNKNOWN, DeviceOriginClassifier.classify("samsung", null, current))
    }
}
