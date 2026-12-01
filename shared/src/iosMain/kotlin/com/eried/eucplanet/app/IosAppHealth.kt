package com.eried.eucplanet.app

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
import org.jetbrains.compose.resources.getString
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

/** What the iPhone's "Needs attention" list is decided from. */
internal data class IosHealthState(
    val location: LocationAccess = LocationAccess.NOT_ASKED,
    val locationServicesOn: Boolean = true,
    /** Auto-record starts trips on motion, often with the app in the background. */
    val autoRecordOnMotion: Boolean = false,
    val radio: BluetoothRadio = BluetoothRadio.UNKNOWN,
    /** A wheel is remembered, so the app means to connect to one. */
    val hasWheel: Boolean = false,
    val notificationsDenied: Boolean = false,
    val chargeAlertsOn: Boolean = false,
    val hasTrips: Boolean = false,
    val dropboxLinked: Boolean = false,
    /** A backup folder is picked (Files app), as Android's syncFolderUri. */
    val hasFolder: Boolean = false,
)

/** The iPhone's own warnings, in the order the list shows them. */
internal enum class IosWarning(val id: String) {
    // The ids Android's AppHealthRepository uses where the warning is the same.
    LOCATION_SERVICES_OFF("location.services-off"),
    LOCATION_DENIED("perm.location"),
    LOCATION_NOT_ALWAYS("location.not-always"),
    BLUETOOTH_NOT_ALLOWED("bluetooth.not-allowed"),
    BLUETOOTH_OFF("bluetooth.off"),
    NOTIFICATIONS_OFF("perm.notifications"),
    NO_BACKUP("backup.folder"),
}

/**
 * Which warnings [s] raises. Android's rules where the iPhone has the same
 * thing (location, the trips with no backup), and the ones only the iPhone
 * needs: CoreBluetooth asks for its own permission, location has an "Always"
 * that background auto-record depends on, and notifications are asked for
 * only by the charge alerts, so only those make a refusal worth naming.
 */
internal fun iosWarnings(s: IosHealthState): List<IosWarning> = buildList {
    // One location warning at a time: with Location Services off the app's
    // own grant reads as refused, and the switch is the thing to fix.
    if (!s.locationServicesOn) add(IosWarning.LOCATION_SERVICES_OFF)
    else if (s.location == LocationAccess.DENIED) add(IosWarning.LOCATION_DENIED)
    else if (s.location == LocationAccess.WHILE_IN_USE && s.autoRecordOnMotion) add(IosWarning.LOCATION_NOT_ALWAYS)
    // Not allowed outranks off: switching the radio on would not help.
    if (s.radio == BluetoothRadio.NOT_ALLOWED) add(IosWarning.BLUETOOTH_NOT_ALLOWED)
    else if (s.radio == BluetoothRadio.OFF && s.hasWheel) add(IosWarning.BLUETOOTH_OFF)
    if (s.notificationsDenied && s.chargeAlertsOn) add(IosWarning.NOTIFICATIONS_OFF)
    // Android's no-backup-folder warning. On the iPhone Dropbox needs no
    // folder, so either one is a backup.
    if (s.hasTrips && !s.hasFolder && !s.dropboxLinked) add(IosWarning.NO_BACKUP)
}

/**
 * The "Needs attention" list on the iPhone, Android's AppHealthRepository:
 * the same upsert / dismiss list the shared dashboard reads (its own
 * warnings, like the backup conflicts and the paused automations, go in it
 * too), with the platform checks re-read at launch, on every return to the
 * front and whenever a grant, the radio or a setting they depend on changes.
 */
internal object IosAppHealth : AppHealth {
    /** "Backups and leaderboards" in the settings tab order, as on Android. */
    private const val SETTINGS_TAB_BACKUPS = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val list = MutableStateFlow<List<AppWarning>>(emptyList())
    override val warnings: StateFlow<List<AppWarning>> = list.asStateFlow()

    private val state = MutableStateFlow(IosHealthState())
    private var started = false

    override fun upsert(warning: AppWarning) {
        val current = list.value
        val idx = current.indexOfFirst { it.id == warning.id }
        // In place, so a warning keeps its slot across refreshes, as on Android.
        list.value = if (idx == -1) current + warning else current.toMutableList().also { it[idx] = warning }
    }

    override fun dismiss(id: String) {
        list.value = list.value.filterNot { it.id == id }
    }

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

    /**
     * The phone is out of storage: a trip recording stopped, or something
     * could not be saved, as Android's AppHealthRepository.noteStorageFull. It
     * stays until the phone has room again, see [refreshStorageWarning]. iOS
     * has no link to its storage page, so the entry opens the app's settings,
     * the same fallback Android uses. Raised from the recording's thread, so
     * the list is changed on the main thread.
     */
    fun noteStorageFull() {
        scope.launch {
            upsert(
                AppWarning(STORAGE_FULL_ID, Res.string.warnings_storage_full_title, Res.string.warnings_storage_full_body, fix = ::openAppSettings)
            )
        }
        // Said out loud as well, wherever the rider is, as on Android. The card
        // alone is a small triangle on the dashboard: a recording that stopped,
        // or an alarm that was not saved, went by without a word. Not once per
        // failed write though, a full phone fails many in a row.
        val last = lastStorageNotice
        if (last != null && last.elapsedNow() < STORAGE_NOTICE_GAP) return
        lastStorageNotice = TimeSource.Monotonic.markNow()
        scope.launch { IosAppGraph.notices.post(getString(Res.string.warnings_storage_full_title)) }
    }

    /**
     * The settings file could not be read and the app started from the
     * defaults, as on Android. Said once, and kept as a card that leads to
     * Backups, where a settings backup is restored. It goes when the rider
     * has followed it, or with the app: the next start reads a sound file.
     */
    fun noteSettingsReset() {
        scope.launch {
            upsert(
                AppWarning(
                    SETTINGS_RESET_ID,
                    Res.string.warnings_settings_reset_title,
                    Res.string.warnings_settings_reset_body,
                    fix = { dismiss(SETTINGS_RESET_ID) },
                    settingsTab = SETTINGS_TAB_BACKUPS,
                )
            )
            IosAppGraph.notices.postForStart(getString(Res.string.warnings_settings_reset_title))
        }
    }

    /**
     * A write failed. Raises the storage warning when the cause is a phone out
     * of room, and says whether it was; any other failure is the caller's.
     */
    fun noteWriteFailed(e: Throwable): Boolean {
        if (!e.isOutOfStorage()) return false
        noteStorageFull()
        return true
    }

    /**
     * A setting could not be saved, as on Android: said on screen as well,
     * since the rider is usually in Settings then, but not once per keystroke
     * of a text field.
     */
    fun noteSettingNotSaved(e: Throwable) {
        noteWriteFailed(e)
    }

    @kotlin.concurrent.Volatile private var lastStorageNotice: TimeMark? = null

    /**
     * Clears the storage warning once the phone has room again. Free space is
     * the test, not a write that happened to succeed: a full phone can still
     * take a few bytes. On the main thread, where the list changes.
     */
    fun refreshStorageWarning() {
        scope.launch {
            if (list.value.none { it.id == STORAGE_FULL_ID }) return@launch
            if (freeBytes() >= STORAGE_OK_BYTES) dismiss(STORAGE_FULL_ID)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun freeBytes(): Long {
        val attrs = NSFileManager.defaultManager.attributesOfFileSystemForPath(IosAppGraph.documents, null)
        return (attrs?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0L
    }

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
        fun applyTo(s: IosHealthState) = s.copy(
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
    private fun readNotifications() {
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
            val denied = settings?.authorizationStatus == UNAuthorizationStatusDenied
            dispatch_async(dispatch_get_main_queue()) {
                state.value = state.value.copy(notificationsDenied = denied)
            }
        }
    }

    private fun apply(s: IosHealthState) {
        val raised = iosWarnings(s).toSet()
        for (w in IosWarning.entries) {
            if (w in raised) upsert(warningFor(w)) else dismiss(w.id)
        }
    }

    private fun warningFor(w: IosWarning): AppWarning = when (w) {
        IosWarning.LOCATION_SERVICES_OFF -> AppWarning(
            w.id, Res.string.warnings_location_services_title, Res.string.warnings_location_services_body,
            fix = ::openAppSettings,
        )
        IosWarning.LOCATION_DENIED -> AppWarning(
            w.id, Res.string.warnings_perm_location_title, Res.string.warnings_perm_location_body,
            fix = ::openAppSettings,
        )
        IosWarning.LOCATION_NOT_ALWAYS -> AppWarning(
            w.id, Res.string.warnings_location_always_title, Res.string.warnings_location_always_body,
            fix = ::askForAlways,
        )
        IosWarning.BLUETOOTH_NOT_ALLOWED -> AppWarning(
            w.id, Res.string.warnings_bluetooth_denied_title, Res.string.warnings_bluetooth_denied_body,
            fix = ::openAppSettings,
        )
        // No public way to open the Bluetooth switch: iOS's own turn-on alert
        // goes there, and Control Center is named when iOS will not show it.
        IosWarning.BLUETOOTH_OFF -> AppWarning(
            w.id, Res.string.scan_bluetooth_off_title, Res.string.warnings_bluetooth_off_body,
            fix = IosBluetoothPrompt::askToTurnOn,
        )
        IosWarning.NOTIFICATIONS_OFF -> AppWarning(
            w.id, Res.string.warnings_perm_notifications_title, Res.string.warnings_perm_notifications_alerts_body,
            fix = ::openAppSettings,
        )
        IosWarning.NO_BACKUP -> AppWarning(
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

    /** Android's id for the same entry (AppHealthRepository.STORAGE_FULL_ID). */
    private const val STORAGE_FULL_ID = "storage.full"
    private const val SETTINGS_RESET_ID = "settings.reset"

    /** Room for hours of trip rows; below this the warning stays (Android's value). */
    private const val STORAGE_OK_BYTES = 10L * 1024 * 1024
    private val STORAGE_NOTICE_GAP = 5.seconds

    /** The app's own page in the iPhone's Settings. */
    fun openSettings() = openAppSettings()

    private fun openAppSettings() {
        val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return
        UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any>(), null)
    }
}
