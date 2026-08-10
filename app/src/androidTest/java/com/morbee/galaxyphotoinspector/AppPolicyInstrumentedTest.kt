package com.morbee.galaxyphotoinspector

import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import androidx.annotation.XmlRes
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
class AppPolicyInstrumentedTest {
    private val appContext
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun packageNameIsCorrect() {
        assertEquals("com.morbee.galaxyphotoinspector", appContext.packageName)
    }

    @Test
    fun gitCommitShaIsEmbeddedInBuildConfigAndResources() {
        assertTrue(BuildConfig.GIT_COMMIT_SHA.matches(Regex("[0-9a-f]{40}")))
        assertEquals(BuildConfig.GIT_COMMIT_SHA, appContext.getString(R.string.git_commit_sha))
    }

    @Test
    fun requestedPermissionsMatchAllowList() {
        val requestedPermissions = packageInfo().requestedPermissions.orEmpty().toSet()

        assertTrue(
            "Unexpected permissions: ${(requestedPermissions - ALLOWED_PERMISSIONS).sorted()}",
            requestedPermissions.all(ALLOWED_PERMISSIONS::contains),
        )
        assertTrue(
            "Storage or network permission must not be requested.",
            requestedPermissions.intersect(FORBIDDEN_PERMISSIONS).isEmpty(),
        )
    }

    @Test
    fun onlyMainActivityIsExportedAndForbiddenComponentsAreAbsent() {
        val components = packageInfo().allComponents()
        val forbiddenComponents = components.filter { component ->
            component.name in FORBIDDEN_COMPONENTS || component.name.endsWith("FileProvider")
        }

        assertTrue("Forbidden components: $forbiddenComponents", forbiddenComponents.isEmpty())
        assertEquals(
            EXPECTED_COMPONENTS,
            components.map { it.type to it.name }.toSet(),
        )
        assertEquals(
            setOf("com.morbee.galaxyphotoinspector.MainActivity"),
            components.filter(Component::exported).map(Component::name).toSet(),
        )
    }

    @Test
    fun emojiCompatInitializerIsAbsent() {
        val providerMetadataNames = packageInfo().providers.orEmpty()
            .flatMap { provider -> provider.metaData?.keySet().orEmpty() }

        assertFalse("androidx.emoji2.text.EmojiCompatInitializer" in providerMetadataNames)
    }

    @Test
    fun backupAndEveryTransferPathAreDisabled() {
        val applicationInfo = appContext.applicationInfo
        assertEquals(0, applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)

        val extractionRules = readRules(R.xml.data_extraction_rules)
        assertFalse(extractionRules.any { it.element == "include" })
        assertFalse(extractionRules.any { it.section == "cross-platform-transfer" })
        assertEquals(EXPECTED_EXCLUSIONS, extractionRules.exclusionsFor("cloud-backup"))
        assertEquals(EXPECTED_EXCLUSIONS, extractionRules.exclusionsFor("device-transfer"))

        val legacyRules = readRules(R.xml.backup_rules)
        assertFalse(legacyRules.any { it.element == "include" })
        assertEquals(EXPECTED_EXCLUSIONS, legacyRules.exclusionsFor("full-backup-content"))
    }

    private fun packageInfo() = appContext.packageManager.getPackageInfo(
        appContext.packageName,
        PackageManager.PackageInfoFlags.of(PACKAGE_INFO_FLAGS),
    )

    private fun android.content.pm.PackageInfo.allComponents(): List<Component> = buildList {
        activities.orEmpty().forEach { add(it.asComponent("activity")) }
        services.orEmpty().forEach { add(it.asComponent("service")) }
        receivers.orEmpty().forEach { add(it.asComponent("receiver")) }
        providers.orEmpty().forEach { add(it.asComponent("provider")) }
    }

    private fun ComponentInfo.asComponent(type: String) = Component(
        type = type,
        name = name,
        exported = exported,
    )

    private fun readRules(@XmlRes resourceId: Int): List<BackupRule> = buildList {
        appContext.resources.getXml(resourceId).use { parser ->
            var section: String? = null
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        if (parser.name in BACKUP_SECTIONS) section = parser.name
                        add(
                            BackupRule(
                                section = section,
                                element = parser.name,
                                domain = parser.getAttributeValue(null, "domain"),
                                path = parser.getAttributeValue(null, "path"),
                            )
                        )
                    }

                    XmlPullParser.END_TAG -> if (parser.name == section) section = null
                }
                parser.next()
            }
        }
    }

    private fun List<BackupRule>.exclusionsFor(section: String): Set<Pair<String, String>> =
        filter { it.section == section && it.element == "exclude" }
            .mapNotNull { rule ->
                val domain = rule.domain ?: return@mapNotNull null
                val path = rule.path ?: return@mapNotNull null
                domain to path
            }
            .toSet()

    private data class Component(
        val type: String,
        val name: String,
        val exported: Boolean,
    )

    private data class BackupRule(
        val section: String?,
        val element: String,
        val domain: String?,
        val path: String?,
    )

    companion object {
        private const val PACKAGE_INFO_FLAGS =
            PackageManager.GET_PERMISSIONS.toLong() or
                PackageManager.GET_ACTIVITIES.toLong() or
                PackageManager.GET_SERVICES.toLong() or
                PackageManager.GET_RECEIVERS.toLong() or
                PackageManager.GET_PROVIDERS.toLong() or
                PackageManager.GET_META_DATA.toLong()

        private val FORBIDDEN_PERMISSIONS = setOf(
            "android.permission.INTERNET",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_MEDIA",
            "android.permission.ACCESS_MEDIA_LOCATION",
            "android.permission.QUERY_ALL_PACKAGES",
        )
        private val ALLOWED_PERMISSIONS = setOf(
            "com.morbee.galaxyphotoinspector.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
        private val FORBIDDEN_COMPONENTS = setOf(
            "androidx.compose.ui.tooling.PreviewActivity",
            "androidx.activity.ComponentActivity",
            "androidx.profileinstaller.ProfileInstallReceiver",
        )
        private val EXPECTED_COMPONENTS = setOf(
            "activity" to "com.morbee.galaxyphotoinspector.MainActivity",
            "provider" to "androidx.startup.InitializationProvider",
        )
        private val BACKUP_SECTIONS = setOf(
            "cloud-backup",
            "device-transfer",
            "cross-platform-transfer",
            "full-backup-content",
        )
        private val EXPECTED_EXCLUSIONS = setOf(
            "root" to ".",
            "file" to ".",
            "database" to ".",
            "sharedpref" to ".",
            "external" to ".",
            "device_root" to ".",
            "device_file" to ".",
            "device_database" to ".",
            "device_sharedpref" to ".",
        )
    }
}
