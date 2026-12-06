// The wire types the phone, the HUD app and the watch share. Multiplatform so
// the shared module (and with it the iPhone) can read the overlay layout, the
// HUD state and Web Mercator; the rest (watch map protocol, link watchdog,
// map layers, debug properties) stays Android-only in androidMain,
// as :hud and :wear use it. The phone link's pure rules (stale link, Wi-Fi
// interference, held heading, route window, app push) are common, for the iPhone.

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    // AGP 9 refuses com.android.library next to Kotlin Multiplatform.
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    android {
        namespace = "com.eried.eucplanet.hud.protocol"
        compileSdk = 36
        // Pure data classes - no API surface that requires anything newer.
        // Keep low so :hud (which targets Android 7 to cover aftermarket
        // HUDs) can depend on us without lifting its own minSdk.
        minSdk = 21
        // The JVM tests, still in src/androidUnitTest (see sourceSets below).
        withHostTest {}
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    // iOS only compiles on a Mac; elsewhere the targets are skipped
    // (kotlin.native.ignoreDisabledTargets in gradle.properties).
    iosArm64()
    iosSimulatorArm64()

    compilerOptions {
        // OverlayElement ids come from kotlin.uuid.Uuid.
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
            implementation(libs.coroutines.core)
            // Locks that hold on the iPhone too (@Synchronized does nothing there).
            implementation(libs.atomicfu)
        }
        // AGP 9 names the JVM test set androidHostTest; the files stay in
        // src/androidUnitTest so merges from next-experimental line up.
        getByName("androidHostTest") {
            kotlin.srcDir("src/androidUnitTest/kotlin")
            dependencies {
                implementation(libs.junit)
            }
        }
    }
}
