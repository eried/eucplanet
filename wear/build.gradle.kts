import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.play.publisher)
}

// The watch app ships as its own bundle next to the phone's, under the same
// applicationId, so every release uploads both. Its version follows the phone:
// the code is 100000 + the phone's code (unique in the package, and it rises
// with every phone release), the name is the phone's.
val phoneGradle = rootProject.file("app/build.gradle.kts").readText()
val phoneVersionCode = Regex("""versionCode\s*=\s*(\d+)""").find(phoneGradle)!!.groupValues[1].toInt()
val phoneVersionName = Regex("""versionName\s*=\s*"([^"]+)"""").find(phoneGradle)!!.groupValues[1]

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        FileInputStream(keystorePropsFile).use { load(it) }
    }
}

android {
    androidResources {
        // Keep only this module's own languages from library resources
        // (about 1 MB on the phone, 0.2 MB on the watch and HUD). Derived
        // from the values-* folders that hold a strings.xml, so a new
        // translation is picked up without touching this list.
        localeFilters += listOf("en") + (file("src/main/res").listFiles() ?: emptyArray())
            .filter { it.name.startsWith("values-") && it.resolve("strings.xml").exists() }
            .map { it.name.removePrefix("values-") }
    }
    namespace = "com.eried.eucplanet.wear"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.eried.eucplanet"
        minSdk = 30
        targetSdk = 36
        // Shares the phone's applicationId, so Play needs this code unique in
        // the package and above the last watch upload (100268, embedded).
        versionCode = 100000 + phoneVersionCode
        versionName = phoneVersionName
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinking cuts the wear APK from ~42 MB to ~8 MB by
            // tree-shaking Material Icons Extended and unused Compose paths.
            // proguard-rules.pro keeps the Data Layer bridge classes the
            // companion phone app sends messages to via reflection-y APIs.
            isMinifyEnabled = true
            // Drop resources the shrunk code no longer references. Nothing in
            // this module loads a resource by name (checked 2026-09-29).
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (keystoreProps.isNotEmpty()) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                // No release keystore here (a workstation, the branch build on
                // CI): sign with the debug key, as the phone and the HUD do, so
                // the shrunk watch app can be installed and updates in place.
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Output APKs as wearos-<buildtype>.apk to mirror app/'s phone-* prefix.
    // The wear-prefix lets adb / scripts / CI globs identify which artifact
    // came from which module without inspecting paths.
    applicationVariants.all {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl)
                .outputFileName = "wearos-${buildType.name}.apk"
        }
    }
}

dependencies {
    implementation(project(":hud-protocol"))

    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.material)
    implementation(libs.wear.compose.navigation)
    implementation(libs.compose.material.icons)

    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)

    implementation(libs.lifecycle.runtime)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)

    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)

    implementation(libs.play.services.wearable)
    // Same pin as the phone app: Play Services pull fragment 1.1.0, which
    // Play's SDK index flags as outdated. See gradle/libs.versions.toml.
    implementation(libs.androidx.fragment)
    testImplementation(libs.junit)
}

// kotlinOptions {} is an error since Kotlin 2.2; same JVM 17 target via compilerOptions.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Uploads go to the Wear OS form-factor tracks (wear:beta, wear:production),
// picked per run with --track. Release notes are the phone's, copied into
// src/main/play by the publish workflow (that folder is not committed).
play {
    val playCreds = rootProject.file("play-service-account.json")
    if (playCreds.exists()) {
        serviceAccountCredentials.set(playCreds)
    } else {
        useApplicationDefaultCredentials.set(true)
    }
    track.set("wear:beta")
    defaultToAppBundles.set(true)
    releaseStatus.set(com.github.triplet.gradle.androidpublisher.ReleaseStatus.COMPLETED)
}
