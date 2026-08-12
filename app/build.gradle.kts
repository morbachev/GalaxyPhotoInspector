import com.android.build.api.artifact.SingleArtifact
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import java.util.Properties
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

abstract class VerifyOfflineManifestTask : DefaultTask() {
    @get:InputFile
    abstract val mergedManifest: RegularFileProperty

    @get:InputFile
    abstract val dataExtractionRules: RegularFileProperty

    @get:InputFile
    abstract val legacyBackupRules: RegularFileProperty

    @get:Input
    abstract val requireNonDebuggable: Property<Boolean>

    @TaskAction
    fun verify() {
        val allowedPermissions = setOf(
            "com.morbee.galaxyphotoinspector.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        val document = parseXml(mergedManifest.get().asFile)
        val permissionNodes = document.getElementsByTagName("uses-permission")
        val declaredPermissions = buildSet {
            for (index in 0 until permissionNodes.length) {
                val permission = permissionNodes.item(index).attributes
                    ?.getNamedItemNS(ANDROID_NAMESPACE, "name")
                    ?.nodeValue
                if (permission != null) add(permission)
            }
        }
        val unknownPermissions = declaredPermissions - allowedPermissions

        check(unknownPermissions.isEmpty()) {
            "Permission allow-list violation: ${unknownPermissions.sorted().joinToString()}"
        }
        verifyComponents(document)
        verifyApplicationPolicy(document)
        verifyBackupRules()
    }

    private fun verifyComponents(document: Document) {
        val allowedExportedComponents = setOf("com.morbee.galaxyphotoinspector.MainActivity")
        val forbiddenComponents = setOf(
            "androidx.compose.ui.tooling.PreviewActivity",
            "androidx.activity.ComponentActivity",
            "androidx.profileinstaller.ProfileInstallReceiver",
        )
        val componentTags = listOf("activity", "activity-alias", "service", "receiver", "provider")
        val components = componentTags.flatMap { tag ->
            val nodes = document.getElementsByTagName(tag)
            buildList {
                for (index in 0 until nodes.length) {
                    val element = nodes.item(index) as Element
                    val name = element.getAttributeNS(ANDROID_NAMESPACE, "name")
                    val exported = element.getAttributeNS(ANDROID_NAMESPACE, "exported") == "true"
                    add(Component(tag = tag, name = name, exported = exported))
                }
            }
        }

        val allowedComponents = setOf(
            "activity" to "com.morbee.galaxyphotoinspector.MainActivity",
            "provider" to "androidx.startup.InitializationProvider",
        )
        val actualComponents = components.map { it.tag to it.name }.toSet()
        check(actualComponents == allowedComponents) {
            "Component allow-list violation. Found: ${actualComponents.sortedBy { it.second }}"
        }

        val forbiddenPresent = components
            .filter { it.name in forbiddenComponents || it.name.endsWith("FileProvider") }
            .map(Component::name)
            .toSet()
        check(forbiddenPresent.isEmpty()) {
            "Forbidden component present: ${forbiddenPresent.sorted().joinToString()}"
        }

        val exportedComponents = components.filter(Component::exported).map(Component::name).toSet()
        check(exportedComponents == allowedExportedComponents) {
            "Exported component allow-list violation. Found: ${exportedComponents.sorted().joinToString()}"
        }

        check(document.getElementsByTagName("queries").length == 0) {
            "Package visibility <queries> must not be present."
        }
        val forbiddenIntentActions = setOf(
            "android.intent.action.SEND",
            "android.intent.action.SEND_MULTIPLE",
        )
        val actions = document.getElementsByTagName("action")
        val declaredActions = buildSet {
            for (index in 0 until actions.length) {
                val name = actions.item(index).attributes
                    ?.getNamedItemNS(ANDROID_NAMESPACE, "name")
                    ?.nodeValue
                if (name != null) add(name)
            }
        }
        check(declaredActions.intersect(forbiddenIntentActions).isEmpty()) {
            "Sharing intent action present: ${declaredActions.intersect(forbiddenIntentActions)}"
        }

        val initializerNodes = document.getElementsByTagName("meta-data")
        val initializerNames = buildSet {
            for (index in 0 until initializerNodes.length) {
                val name = initializerNodes.item(index).attributes
                    ?.getNamedItemNS(ANDROID_NAMESPACE, "name")
                    ?.nodeValue
                if (name != null) add(name)
            }
        }
        check("androidx.emoji2.text.EmojiCompatInitializer" !in initializerNames) {
            "EmojiCompatInitializer must not be present in the merged manifest."
        }
    }

    private fun verifyApplicationPolicy(document: Document) {
        val application = document.getElementsByTagName("application").item(0) as Element
        check(application.getAttributeNS(ANDROID_NAMESPACE, "allowBackup") == "false") {
            "android:allowBackup must be false."
        }
        check(application.getAttributeNS(ANDROID_NAMESPACE, "dataExtractionRules") == "@xml/data_extraction_rules") {
            "android:dataExtractionRules must reference @xml/data_extraction_rules."
        }
        check(application.getAttributeNS(ANDROID_NAMESPACE, "fullBackupContent") == "@xml/backup_rules") {
            "android:fullBackupContent must reference @xml/backup_rules."
        }
        check(application.getAttributeNS(ANDROID_NAMESPACE, "usesCleartextTraffic") == "false") {
            "android:usesCleartextTraffic must be false."
        }
        if (requireNonDebuggable.get()) {
            check(application.getAttributeNS(ANDROID_NAMESPACE, "debuggable") != "true") {
                "The final candidate variant must not be debuggable."
            }
        }
    }

    private fun verifyBackupRules() {
        val dataExtractionDocument = parseXml(dataExtractionRules.get().asFile)
        check(dataExtractionDocument.documentElement.tagName == "data-extraction-rules")
        check(dataExtractionDocument.getElementsByTagName("include").length == 0) {
            "Data extraction rules must not include app data."
        }
        check(dataExtractionDocument.getElementsByTagName("cross-platform-transfer").length == 0) {
            "Cross-platform transfer must remain unconfigured."
        }
        verifyAllDomainsExcluded(dataExtractionDocument, "cloud-backup")
        verifyAllDomainsExcluded(dataExtractionDocument, "device-transfer")

        val legacyDocument = parseXml(legacyBackupRules.get().asFile)
        check(legacyDocument.documentElement.tagName == "full-backup-content")
        check(legacyDocument.getElementsByTagName("include").length == 0) {
            "Legacy backup rules must not include app data."
        }
        verifyExclusions(legacyDocument.documentElement)
    }

    private fun verifyAllDomainsExcluded(document: Document, sectionName: String) {
        val sections = document.getElementsByTagName(sectionName)
        check(sections.length == 1) { "Exactly one <$sectionName> section is required." }
        verifyExclusions(sections.item(0) as Element)
    }

    private fun verifyExclusions(parent: Element) {
        val exclusions = parent.getElementsByTagName("exclude")
        val actual = buildSet {
            for (index in 0 until exclusions.length) {
                val element = exclusions.item(index) as Element
                add(element.getAttribute("domain") to element.getAttribute("path"))
            }
        }
        val expected = BACKUP_DOMAINS.mapTo(mutableSetOf()) { it to "." }
        check(actual == expected) {
            "Backup exclusions must cover every app-data domain at path '.'. Found: $actual"
        }
    }

    private fun parseXml(file: File): Document = DocumentBuilderFactory.newInstance()
        .apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }
        .newDocumentBuilder()
        .parse(file)

    private data class Component(
        val tag: String,
        val name: String,
        val exported: Boolean,
    )

    companion object {
        private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
        private val BACKUP_DOMAINS = setOf(
            "root",
            "file",
            "database",
            "sharedpref",
            "external",
            "device_root",
            "device_file",
            "device_database",
            "device_sharedpref",
        )
    }
}

abstract class VerifyPhotoSafetySourcesTask : DefaultTask() {
    @get:InputDirectory
    abstract val sourceDirectory: DirectoryProperty

    @TaskAction
    fun verify() {
        val forbiddenTokens = setOf(
            "DocumentsContract.renameDocument",
            "DocumentsContract.moveDocument",
            "DocumentsContract.removeDocument",
            "DocumentsContract.copyDocument",
            "contentResolver.openOutputStream",
            "contentResolver.insert(",
            "contentResolver.update(",
            "contentResolver.delete(",
            "File.delete(",
            "Files.delete(",
            "ExifInterface.saveAttributes",
            "Intent.ACTION_SEND",
            "Intent.ACTION_SEND_MULTIPLE",
            "getInstalledApplications(",
            "getInstalledPackages(",
            "java.net.",
            "javax.net.",
            "android.net.http.",
            "android.webkit.WebView",
            "androidx.core.content.FileProvider",
            "okhttp3.",
            "retrofit2.",
            "io.ktor.client.",
            "com.google.firebase.",
            "io.sentry.",
        )
        val sourceFiles = sourceDirectory.get().asFile.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
        val violations = sourceFiles.asSequence()
            .flatMap { file ->
                val text = file.readText()
                forbiddenTokens.asSequence()
                    .filter(text::contains)
                    .map { token -> "${file.relativeTo(project.projectDir)}: $token" }
            }
            .toList()
        check(violations.isEmpty()) {
            "Photo safety source policy violation:\n${violations.joinToString("\n")}"
        }

        val copyFile =
            "src/main/java/com/morbee/galaxyphotoinspector/data/copy/PhotoCopyCoordinator.kt"
        val destinationWriteApis = listOf(
            "DocumentsContract.createDocument",
            "DocumentsContract.deleteDocument",
            "ParcelFileDescriptor.AutoCloseOutputStream",
        )
        destinationWriteApis.forEach { api ->
            val usages = sourceFiles.filter { api in it.readText() }
            check(usages.size == 1 &&
                "src/main/java/" + usages.single()
                    .relativeTo(sourceDirectory.get().asFile).invariantSeparatorsPath == copyFile &&
                usages.single().readText().split(api).size - 1 == 1
            ) {
                "$api must have exactly one call site in the isolated destination copy coordinator."
            }
        }

        val writeDescriptorUsages = sourceFiles.filter { file ->
            WRITE_FILE_DESCRIPTOR.find(file.readText()) != null
        }
        check(writeDescriptorUsages.size == 1 &&
            "src/main/java/" + writeDescriptorUsages.single()
                .relativeTo(sourceDirectory.get().asFile).invariantSeparatorsPath == copyFile
        ) {
            "A writable file descriptor is allowed only in the destination copy coordinator."
        }

        val deletionFile = "src/main/java/com/morbee/galaxyphotoinspector/data/deletion/PhotoDeletionCoordinator.kt"
        val deleteUriResolverFile =
            "src/main/java/com/morbee/galaxyphotoinspector/data/deletion/AndroidMediaStoreDeleteUriResolver.kt"
        val diagnosticFile =
            "src/main/java/com/morbee/galaxyphotoinspector/data/metadata/AndroidDiagnosticEvidenceSource.kt"
        val mediaStoreUsages = sourceFiles.flatMap { file ->
            val path = "src/main/java/" +
                file.relativeTo(sourceDirectory.get().asFile).invariantSeparatorsPath
            MEDIA_STORE_MEMBER.findAll(file.readText()).map { match ->
                MediaStoreUsage(path, match.groupValues[1])
            }.toList()
        }
        val unexpectedMediaStoreUsages = mediaStoreUsages.filterNot { usage ->
            (usage.path == deletionFile && usage.member in DELETION_MEDIA_STORE_MEMBERS) ||
                (usage.path == deleteUriResolverFile &&
                    usage.member in DELETE_URI_RESOLVER_MEDIA_STORE_MEMBERS) ||
                (usage.path == diagnosticFile && usage.member in DIAGNOSTIC_MEDIA_STORE_MEMBERS)
        }
        check(unexpectedMediaStoreUsages.isEmpty()) {
            "MediaStore usage escaped the deletion or read-only diagnostic boundary: " +
                unexpectedMediaStoreUsages.joinToString { "${it.path}: MediaStore.${it.member}" }
        }
        check(mediaStoreUsages.count { it.member == "getMediaUri" } == 2) {
            "Exactly two MediaStore.getMediaUri calls are required: deletion validation and diagnosis."
        }
        check(mediaStoreUsages.count { it.member == "createDeleteRequest" } == 1) {
            "Exactly one MediaStore.createDeleteRequest call is required."
        }

        val gallerySource = sourceFiles.single {
            it.invariantSeparatorsPath.endsWith("/ui/gallery/GalleryScreen.kt")
        }.readText()
        check("navigationIcon =" !in gallerySource) {
            "TopAppBar must not expose a separate header Back action."
        }

        val thumbnailFile = sourceFiles.single {
            it.invariantSeparatorsPath.endsWith(
                "/ui/thumbnail/AndroidPhotoThumbnailLoader.kt"
            )
        }.readText()
        check(thumbnailFile.split("resolver.loadThumbnail(").size - 1 == 1) {
            "The bounded Android thumbnail API must have exactly one isolated call site."
        }
        val forbiddenThumbnailIo = setOf(
            "openInputStream",
            "openOutputStream",
            "openFileDescriptor",
            "openAssetFileDescriptor",
            "openTypedAssetFileDescriptor",
            "DocumentsContract.createDocument",
            "DocumentsContract.deleteDocument",
        )
        check(forbiddenThumbnailIo.none(thumbnailFile::contains)) {
            "Thumbnail loading must use only ContentResolver.loadThumbnail and metadata query."
        }

        val playbackFile = sourceFiles.single {
            it.invariantSeparatorsPath.endsWith(
                "/data/playback/MotionPhotoPlaybackCoordinator.kt"
            )
        }.readText()
        check(playbackFile.split("player.setDataSource(").size - 1 == 1) {
            "The read-only FD range player data source must have exactly one isolated call site."
        }
        check(playbackFile.split("resolver.openFileDescriptor(documentUri, \"r\", signal)").size - 1 == 1) {
            "Motion playback must open exactly one read-only source descriptor."
        }
        val forbiddenPlaybackIo = setOf(
            "openOutputStream",
            "DocumentsContract.createDocument",
            "DocumentsContract.deleteDocument",
            "MediaStore.",
            "File(",
        )
        check(forbiddenPlaybackIo.none(playbackFile::contains)) {
            "Motion playback must not create, mutate, delete, or globally query media."
        }
    }

    private data class MediaStoreUsage(val path: String, val member: String)

    companion object {
        private val MEDIA_STORE_MEMBER = Regex("""MediaStore\.([A-Za-z0-9_]+)""")
        private val WRITE_FILE_DESCRIPTOR = Regex(
            """openDescriptor\s*\([\s\S]{0,200}?\"w\"\s*\)"""
        )
        private val DELETION_MEDIA_STORE_MEMBERS =
            setOf("createDeleteRequest", "AUTHORITY")
        private val DELETE_URI_RESOLVER_MEDIA_STORE_MEMBERS =
            setOf(
                "getMediaUri",
                "AUTHORITY",
                "Images",
                "MediaColumns",
                "VOLUME_EXTERNAL_PRIMARY",
            )
        private val DIAGNOSTIC_MEDIA_STORE_MEMBERS =
            setOf("getMediaUri", "MediaColumns", "AUTHORITY")
    }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val gitCommitSha = providers.exec {
    commandLine("git", "rev-parse", "--verify", "HEAD")
}.standardOutput.asText.get().trim()

val releaseSigningPropertiesFile = File(
    gradle.gradleUserHomeDir,
    "galaxy-photo-inspector-signing.properties",
)
val releaseSigningProperties = Properties().apply {
    if (releaseSigningPropertiesFile.isFile) {
        releaseSigningPropertiesFile.inputStream().use(::load)
    }
}

val verifyPhotoSafetySources = tasks.register<VerifyPhotoSafetySourcesTask>(
    "verifyPhotoSafetySources"
) {
    group = "verification"
    description = "Rejects source APIs that can mutate, share, globally scan, or transmit photos."
    sourceDirectory.set(layout.projectDirectory.dir("src/main/java"))
}

androidComponents {
    onVariants { variant ->
        val capitalizedVariantName = variant.name.replaceFirstChar { it.uppercase() }
        val verifyTask = tasks.register<VerifyOfflineManifestTask>(
            "verify${capitalizedVariantName}OfflineManifest"
        ) {
            group = "verification"
            description = "Verifies the offline, component, backup, and final-candidate policies."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            dataExtractionRules.set(layout.projectDirectory.file("src/main/res/xml/data_extraction_rules.xml"))
            legacyBackupRules.set(layout.projectDirectory.file("src/main/res/xml/backup_rules.xml"))
            requireNonDebuggable.set(variant.buildType == "release")
        }

        tasks.matching {
            it.name == "assemble$capitalizedVariantName" || it.name == "check"
        }.configureEach {
            dependsOn(verifyTask)
            dependsOn(verifyPhotoSafetySources)
        }
    }
}

android {
    namespace = "com.morbee.galaxyphotoinspector"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.morbee.galaxyphotoinspector"
        minSdk = 36
        targetSdk = 37
        versionCode = 14
        versionName = "2.2.1"

        buildConfigField("String", "GIT_COMMIT_SHA", "\"$gitCommitSha\"")
        resValue("string", "git_commit_sha", gitCommitSha)

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("localRelease") {
            if (releaseSigningPropertiesFile.isFile) {
                storeFile = file(requireNotNull(releaseSigningProperties.getProperty("storeFile")))
                storePassword = requireNotNull(releaseSigningProperties.getProperty("storePassword"))
                keyAlias = requireNotNull(releaseSigningProperties.getProperty("keyAlias"))
                keyPassword = requireNotNull(releaseSigningProperties.getProperty("keyPassword"))
            }
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("localRelease")
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
    doFirst {
        check(releaseSigningPropertiesFile.isFile) {
            "Release signing properties are required at ${releaseSigningPropertiesFile.path}"
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    compileOnly(libs.androidx.startup.runtime)
    compileOnly(libs.androidx.profileinstaller)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
