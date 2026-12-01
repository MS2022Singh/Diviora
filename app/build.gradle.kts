import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val appId = providers.gradleProperty("diviora.applicationId").get()
// Read from -P or from the environment (CI passes secrets as env vars, so special characters stay intact).
val devPass = (providers.gradleProperty("diviora.devPassphrase").orNull?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("DIVIORA_DEV_PASSPHRASE").orNull).orEmpty().trim()
val catalogUrl = (providers.gradleProperty("diviora.catalogUrl").orNull?.takeIf { it.isNotBlank() }
    ?: providers.environmentVariable("DIVIORA_CATALOG_URL").orNull).orEmpty().trim()
val devHash = if (devPass.isBlank()) "" else MessageDigest.getInstance("SHA-256")
    .digest("diviora-dev-v1:$devPass".toByteArray()).joinToString("") { b -> "%02x".format(b) }

android {
    namespace = "com.diviora.music"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = appId
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("diviora.versionCode").get().toInt()
        versionName = providers.gradleProperty("diviora.versionName").get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Developer content server: the catalog every install loads (empty = bundled demo catalog). See docs/catalog.md.
        // Developer options unlock: SHA-256 of "diviora-dev-v1:" + passphrase (diviora.devPassphrase / CI secret). Empty = locked.
        buildConfigField("String", "DEV_UNLOCK_HASH", "\"$devHash\"")
        // Where installed apps look for new versions. CI sets DIVIORA_UPDATE_URL to the repo it publishes to.
        val updateUrl = (providers.gradleProperty("diviora.updateUrl").orNull?.takeIf { it.isNotBlank() }
            ?: providers.environmentVariable("DIVIORA_UPDATE_URL").orNull?.takeIf { it.isNotBlank() }
            ?: "https://github.com/MS2022Singh/Diviora/releases/latest/download/version.json").trim()
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
        // Protected content server: key the app sends as X-Diviora-Key (env DIVIORA_CONTENT_KEY / CI secret). Empty = none.
        val contentKey = (providers.gradleProperty("diviora.contentKey").orNull?.takeIf { it.isNotBlank() }
            ?: providers.environmentVariable("DIVIORA_CONTENT_KEY").orNull).orEmpty().trim()
        buildConfigField("String", "CONTENT_KEY", "\"$contentKey\"")
        // Master switch for offline downloads. false = the app never offers or keeps downloads, whatever any catalog says.
        buildConfigField("boolean", "OFFLINE_DOWNLOADS", providers.gradleProperty("diviora.offlineDownloads").getOrElse("false"))
        // Block screenshots/screen recording of the app (FLAG_SECURE). Default on.
        buildConfigField("boolean", "SECURE_MODE", providers.gradleProperty("diviora.secureMode").getOrElse("true"))
        buildConfigField("String", "CATALOG_URL", "\"$catalogUrl\"")
    }
    signingConfigs {
        // Stable, intentionally public key for APKs downloaded from GitHub Releases, so updates install over
        // older versions. Google Play builds use the private release.jks (CI secret) instead.
        create("sideload") {
            storeFile = file("sideload.keystore")
            storePassword = "diviora-sideload"
            keyAlias = "diviora"
            keyPassword = "diviora-sideload"
        }
        create("release") {
            val ks = rootProject.file("release.jks")
            if (ks.exists()) {
                storeFile = ks
                storePassword = System.getenv("DIVIORA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("DIVIORA_KEY_ALIAS")
                keyPassword = System.getenv("DIVIORA_KEY_PASSWORD")
            }
        }
    }
    // Two distributions: "github" (Releases page, self-updating) and "play" (Google Play: no self-update, AAB upload).
    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            buildConfigField("boolean", "SELF_UPDATE", "true")
            // Private key if present, else the public sideload key (so GitHub APKs update over each other).
            signingConfig = signingConfigs.getByName(if (rootProject.file("release.jks").exists()) "release" else "sideload")
        }
        create("play") {
            dimension = "distribution"
            // Only your PRIVATE upload key; without release.jks the Play bundle is left unsigned (Play rejects it).
            if (rootProject.file("release.jks").exists()) signingConfig = signingConfigs.getByName("release")
            // Google Play forbids apps that update themselves; Play updates the app instead.
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signing is chosen per distribution flavor below.
        }
        debug { applicationIdSuffix = ".debug"; signingConfig = signingConfigs.getByName("sideload") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = false
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "ObsoleteSdkInt")
    }
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:catalog"))
    implementation(project(":scheduler:recurrence"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.session)
    implementation(libs.media3.cast)
    implementation(libs.media3.ui.compose)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.work.runtime)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.youtube.player)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

