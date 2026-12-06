package com.eried.eucplanet.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.ic_launcher_foreground
import com.eried.eucplanet.ui.dashboard.DashboardHost
import com.eried.eucplanet.ui.dashboard.DashboardNavigation
import com.eried.eucplanet.ui.dashboard.DashboardRadarMiniForSide
import com.eried.eucplanet.ui.dashboard.ExperimentalBannerFlag
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.Foundation.NSURL
import platform.UIKit.UIApplication

/**
 * The iOS [DashboardHost]. docs/IOS_PARITY.md lists what is missing.
 */
internal class IosDashboardHost : DashboardHost {
    private val info = NSBundle.mainBundle.infoDictionary

    override val versionName: String = info?.get("CFBundleShortVersionString") as? String ?: "?"
    override val versionCode: Int = (info?.get("CFBundleVersion") as? String)?.toIntOrNull() ?: 0
    // Stamped into Info.plist at build time (iosApp/stamp-version.sh), as
    // Android's BuildConfig.GIT_BRANCH, BUILD_STAMP and DEBUG.
    override val gitBranch: String = info?.get("EUCGitBranch") as? String ?: ""
    override val buildStamp: String = info?.get("EUCBuildStamp") as? String ?: ""
    override val isDebugBuild: Boolean = info?.get("EUCDebugBuild") as? String == "YES"
    // As Android: a debug build off main is a dev build; a release (TestFlight) never is.
    override val isDevBuild: Boolean = isDebugBuild && gitBranch.isNotEmpty() && gitBranch != "main" && gitBranch != "HEAD"
    // Spoken commands run on iOS too (IosVoiceCommands).
    override val supportsVoiceCommands: Boolean = true
    // No watch has an iPhone side (SettingsHost.hiddenSections, docs/IOS_PARITY.md).
    override val supportsWatches: Boolean = false

    // The phone app's res/raw/license.txt, copied into the iOS resources (generateIosAppArt).
    override fun licenseText(): String = runCatching {
        kotlinx.coroutines.runBlocking {
            com.eried.eucplanet.resources.Res.readBytes("files/license.txt").decodeToString()
        }
    }.getOrDefault("")

    override fun openUrl(url: String) {
        val target = NSURL.URLWithString(url) ?: return
        UIApplication.sharedApplication.openURL(target, emptyMap<Any?, Any>(), null)
    }

    // The studio saves to the photo library; iOS opens the Photos app, not one album of it.
    override fun openGallery(video: Boolean): Boolean {
        val target = NSURL.URLWithString("photos-redirect://") ?: return false
        UIApplication.sharedApplication.openURL(target, emptyMap<Any?, Any>(), null)
        return true
    }

    // iOS apps do not quit themselves; stopEverything already dropped the wheel.
    override fun exitApp() = Unit
    override fun moveToBackground() = Unit

    override fun linkDropbox() = IosDropboxSync.link()

    // No system back on iOS: the dashboard is the root screen.
    @Composable
    override fun BackHandler(onBack: () -> Unit) = Unit

    // The Files app's folder picker, as Settings opens it (the welcome tour's folder step).
    @Composable
    override fun rememberFolderPicker(onPicked: (String) -> Unit): () -> Unit {
        val callback = androidx.compose.runtime.rememberUpdatedState(onPicked)
        return remember { { IosBackupFolders.pick { uri -> callback.value(uri) } } }
    }

    @Composable
    override fun rememberNavigation(): DashboardNavigation = rememberIosDashboardNavigation()

    @Composable
    override fun ExperimentalBanner(state: ExperimentalBannerFlag, detectedWheelName: String?, detectedFirmware: String?) =
        com.eried.eucplanet.ui.common.ExperimentalBanner(state, detectedWheelName, detectedFirmware, versionName)

    @Composable
    override fun RadarMini(targetSide: String, modifier: Modifier, onOpenSettings: () -> Unit) =
        DashboardRadarMiniForSide(
            targetSide = targetSide,
            modifier = modifier,
            onOpenSettings = onOpenSettings,
            viewModel = rememberViewModel { IosAppGraph.radarOverlayViewModel() },
        )

    @Composable
    override fun VoiceVocabularyDialog(onDismiss: () -> Unit, languageTag: String) {
        val strings = remember(languageTag) { IosLanguageStrings.forTag(languageTag) }
        com.eried.eucplanet.ui.settings.VoiceVocabularyList(onDismiss = onDismiss, strings = strings)
    }

    override fun hasCrashLog(): Boolean = IosCrashLog.list().isNotEmpty()

    override fun shareCrashLog() {
        IosCrashLog.shareLatest()
    }

    /** Service Mode: the shared dialog, its log shared through the share sheet. */
    @Composable
    override fun DiagnosticsDialog(onDismiss: () -> Unit) {
        val vm = rememberViewModel { IosDiagnostics.viewModel() }
        com.eried.eucplanet.diagnostics.WheelDiagnosticsDialog(
            onDismiss = onDismiss,
            vm = vm,
            onShare = { name, text -> IosDiagnostics.share(name, text) },
        )
    }

    @Composable
    override fun QrCode(content: String, sizeDp: Int) =
        com.eried.eucplanet.ui.dashboard.QrCodeCanvas(content = content, sizeDp = sizeDp)

    @Composable
    override fun AppLogo(modifier: Modifier) = androidx.compose.foundation.Image(
        // The phone app's launcher foreground, copied in by generateIosAppArt.
        painter = org.jetbrains.compose.resources.painterResource(Res.drawable.ic_launcher_foreground),
        contentDescription = null,
        modifier = modifier,
    )

    // The launcher icon's own backdrop (Android's ic_launcher_background), the
    // same on every theme as the icon on the home screen is.
    @Composable
    override fun appLogoBackground(): Color = Color(0xFF0D0D0D)

    /**
     * The shared sheet, as Android's host draws it. A scripted run
     * (SIMCTL_CHILD_EUC_SOURCES=WHEEL:RACEBOX:calibrate=20) opens it on a tab
     * or a comparison and can ask the calibration question by itself.
     */
    @Composable
    override fun DataSourcesSheet(speedUnit: String, onDismiss: () -> Unit) {
        com.eried.eucplanet.ui.dashboard.sources.DataSourcesSheet(
            speedUnit = speedUnit,
            onDismiss = onDismiss,
            viewModel = rememberViewModel { IosAppGraph.dataSourcesViewModel() },
            scripted = IosLaunchHooks.sources,
        )
    }
}
