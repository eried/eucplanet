package com.eried.eucplanet.app

import com.eried.eucplanet.data.repository.HealthWarning
import com.eried.eucplanet.data.repository.HealthState
import com.eried.eucplanet.data.repository.HealthRules
import com.eried.eucplanet.data.repository.HealthPhone
import com.eried.eucplanet.data.repository.AppWarnings
import com.eried.eucplanet.ble.BluetoothRadio
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.repository.AppWarning
import com.eried.eucplanet.resources.*
import com.eried.eucplanet.ui.dashboard.AppHealth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * The "Needs attention" list on the iPhone, Android's AppHealthRepository:
 * the same upsert / dismiss list the shared dashboard reads (its own
 * warnings, like the backup conflicts and the paused automations, go in it
 * too), with the platform checks re-read at launch, on every return to the
 * front and whenever a grant, the radio or a setting they depend on changes.
 */
/** Free space in Documents, where the trips and settings live. */
@OptIn(ExperimentalForeignApi::class)
internal fun documentsFreeBytes(): Long {
    val attrs = NSFileManager.defaultManager.attributesOfFileSystemForPath(IosAppGraph.documents, null)
    return (attrs?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0L
}

/** The spoken notices, resolved off the caller's thread (a recording's, often). */
private val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

internal object IosAppHealth : AppWarnings(
    monotonicMs = { kotlin.time.TimeSource.Monotonic.markNow().let { (it - healthClockStart).inWholeMilliseconds } },
    freeBytes = ::documentsFreeBytes,
    isOutOfStorage = { it.isOutOfStorage() },
    say = { res -> noticeScope.launch { IosAppGraph.notices.post(getString(res)) } },
    sayAtStart = { res -> noticeScope.launch { IosAppGraph.notices.postForStart(getString(res)) } },
), AppHealth {
    /** "Backups and leaderboards" in the settings tab order, as on Android. */

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val state = MutableStateFlow(HealthState())
    private var started = false

    /**
     * Listening was refused for want of the microphone or speech recognition,
     * as Android's AppHealthRepository.noteMicrophoneNeeded: the entry leads
     * to the app's page in Settings, where both are switched on.
     */
    fun noteMicrophoneNeeded() = upsert(
        AppWarning(MIC_ID, Res.string.warnings_perm_mic_title, Res.string.warnings_perm_mic_body, fix = ::openAppSettings)
    )

    /** Both are allowed now; the entry has nothing left to say. */
    fun microphoneGranted() = dismiss(MIC_ID)

    // iOS has no link to its storage page, so the full phone card opens the
    // app's settings, the fallback Android uses too.
    override fun openStorage() = openAppSettings()

    // Android's no-backup warning, from the dashboard; the Dropbox half is read here.
    override fun refreshBackupWarning(hasFolder: Boolean, hasTrips: Boolean) {
        state.value = state.value.copy(hasTrips = hasTrips, hasFolder = hasFolder)
    }

    fun start() {
        if (started) return
        started = true
        scope.launch {
            combine(IosLocation.access, IosLocation.servicesOn) { a, on -> a to on }.collect { (a, on) ->
                state.value = state.value.copy(location = a, locationServicesOn = on)
            }
        }
        scope.launch {
            IosAppGraph.link.radio.collect { state.value = state.value.copy(radio = it) }
        }
        scope.launch {
            IosAppGraph.settings.settings.map(::fromSettings).distinctUntilChanged().collect { f ->
                state.value = f.applyTo(state.value)
                // A charge alert just switched on asks for notifications; read the answer.
                readNotifications()
            }
        }
        scope.launch {
            IosTrips.newestTripId.map { it != null }.distinctUntilChanged().collect {
                state.value = state.value.copy(hasTrips = it)
            }
        }
        scope.launch { state.collect(::apply) }
        NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue,
        ) { _ ->
            readNotifications()
            // Room made while away: the storage entry goes, as on Android's resume.
            refreshStorageWarning()
            // Back from Settings with the microphone allowed: the entry goes, as on Android.
            if (IosSpeechListener.permitted()) microphoneGranted()
        }
        readNotifications()
    }

    /** The settings the checks read, as one comparable value. */
    private data class FromSettings(
        val autoRecordOnMotion: Boolean, val hasWheel: Boolean,
        val chargeAlertsOn: Boolean, val dropboxLinked: Boolean, val hasFolder: Boolean,
    ) {
        fun applyTo(s: HealthState) = s.copy(
            autoRecordOnMotion = autoRecordOnMotion, hasWheel = hasWheel,
            chargeAlertsOn = chargeAlertsOn, dropboxLinked = dropboxLinked, hasFolder = hasFolder,
        )
    }

    private fun fromSettings(s: AppSettings) = FromSettings(
        autoRecordOnMotion = s.autoRecord && s.autoRecordStartInMotion,
        hasWheel = !s.lastDeviceAddress.isNullOrBlank(),
        chargeAlertsOn = s.chargingNotify80 || s.chargingNotifyFull || s.chargingNotifyCustom,
        dropboxLinked = s.dropboxAccessToken.isNotBlank(),
        hasFolder = !s.syncFolderUri.isNullOrBlank(),
    )

    /** UNUserNotificationCenter answers off the main thread; the state is set on it. */
    /** The rider just answered the notifications prompt (IosChargeAlerts). */
    fun notificationsAnswered() = readNotifications()

    private fun readNotifications() {
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            val denied = settings?.authorizationStatus == UNAuthorizationStatusDenied
            dispatch_async(dispatch_get_main_queue()) {
                state.value = state.value.copy(notificationsDenied = denied)
            }
        }
    }

    private fun apply(s: HealthState) {
        val raised = HealthRules.warnings(s, HealthPhone.IPHONE).toSet()
        for (w in HealthWarning.entries) {
            if (w in raised) upsert(warningFor(w)) else dismiss(w.id)
        }
    }

    private fun warningFor(w: HealthWarning): AppWarning = when (w) {
        HealthWarning.LOCATION_SERVICES_OFF -> AppWarning(
            w.id, Res.string.warnings_location_services_title, Res.string.warnings_location_services_body,
            fix = ::openAppSettings,
        )
        HealthWarning.LOCATION_DENIED -> AppWarning(
            w.id, Res.string.warnings_perm_location_title, Res.string.warnings_perm_location_body,
            fix = ::openAppSettings,
        )
        HealthWarning.LOCATION_NOT_ALWAYS -> AppWarning(
            w.id, Res.string.warnings_location_always_title, Res.string.warnings_location_always_body,
            fix = ::askForAlways,
        )
        HealthWarning.BLUETOOTH_NOT_ALLOWED -> AppWarning(
            w.id, Res.string.warnings_bluetooth_denied_title, Res.string.warnings_bluetooth_denied_body,
            fix = ::openAppSettings,
        )
        // No public way to open the Bluetooth switch: iOS's own turn-on alert
        // goes there, and Control Center is named when iOS will not show it.
        HealthWarning.BLUETOOTH_OFF -> AppWarning(
            w.id, Res.string.scan_bluetooth_off_title, Res.string.warnings_bluetooth_off_body,
            fix = IosBluetoothPrompt::askToTurnOn,
        )
        HealthWarning.NOTIFICATIONS_OFF -> AppWarning(
            w.id, Res.string.warnings_perm_notifications_title, Res.string.warnings_perm_notifications_alerts_body,
            fix = ::openAppSettings,
        )
        HealthWarning.NO_BACKUP -> AppWarning(
            w.id, Res.string.warnings_no_backup_title, Res.string.warnings_no_backup_dropbox_body,
            settingsTab = SETTINGS_TAB_BACKUPS,
        )
    }

    /**
     * iOS offers the upgrade to Always once, as a prompt; after that only the
     * app's page in Settings can change it.
     */
    private fun askForAlways() {
        val defaults = NSUserDefaults.standardUserDefaults
        if (!defaults.boolForKey(ASKED_ALWAYS_KEY)) {
            defaults.setBool(true, forKey = ASKED_ALWAYS_KEY)
            IosLocation.requestAlways()
        } else {
            openAppSettings()
        }
    }

    private const val ASKED_ALWAYS_KEY = "health_asked_location_always"

    /** Android's id for the same entry (AppHealthRepository.PERM_MIC_ID). */
    private const val MIC_ID = "perm.microphone"

    /** The app's own page in the iPhone's Settings. */
    fun openSettings() = openAppSettings()

    private fun openAppSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
        UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
    }
}

/** Where the notice throttle's clock starts. */
private val healthClockStart = kotlin.time.TimeSource.Monotonic.markNow()
