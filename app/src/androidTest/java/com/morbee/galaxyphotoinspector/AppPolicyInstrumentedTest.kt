package com.morbee.galaxyphotoinspector

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppPolicyInstrumentedTest {
    @Test
    fun packageNameIsCorrect() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext

        assertEquals("com.morbee.galaxyphotoinspector", appContext.packageName)
    }

    @Test
    fun appDoesNotRequestNetworkPermissions() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val packageInfo = appContext.packageManager.getPackageInfo(
            appContext.packageName,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
        )
        val forbiddenPermissions = setOf(
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.ACCESS_WIFI_STATE",
            "android.permission.CHANGE_WIFI_STATE",
            "android.permission.NEARBY_WIFI_DEVICES",
        )

        assertTrue(
            packageInfo.requestedPermissions.orEmpty().none(forbiddenPermissions::contains)
        )
    }
}
