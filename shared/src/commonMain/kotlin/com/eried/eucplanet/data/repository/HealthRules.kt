package com.eried.eucplanet.data.repository

import com.eried.eucplanet.ble.BluetoothRadio

/** The app's location grant. Restricted (parental controls) counts as denied. */
enum class LocationAccess { NOT_ASKED, DENIED, WHILE_IN_USE, ALWAYS }

/**
 * The "Needs attention" warnings both phones decide the same way, with the
 * ids both use. Each phone keeps its own titles, bodies and fixes, and its
 * own warnings beside these (Android's battery optimiser, picture in
 * picture, the overlay; the backup conflicts and paused automations both have).
 */
enum class HealthWarning(val id: String) {
    LOCATION_SERVICES_OFF("location.services-off"),
    LOCATION_DENIED("perm.location"),
    LOCATION_NOT_ALWAYS("location.not-always"),
    BLUETOOTH_NOT_ALLOWED("bluetooth.not-allowed"),
    BLUETOOTH_OFF("bluetooth.off"),
    NOTIFICATIONS_OFF("perm.notifications"),
    NO_BACKUP("backup.folder"),
}

/** Where the two phones' rules differ, and why. Each difference is on purpose. */
enum class HealthPhone(
    /**
     * With Location Services off, iOS reads the app's own grant as refused,
     * so the switch is named first. Android reads the grant either way and
     * names the permission first: pointing a rider at the system switch while
     * the app may not even ask would send them to the wrong screen.
     */
    val servicesBeforeGrant: Boolean,
    /**
     * iOS asks for notifications only for the charge alerts, so only those
     * make a refusal worth naming. Android's ride notification needs them always.
     */
    val notificationsOnlyForChargeAlerts: Boolean,
    /** On the iPhone, Dropbox needs no backup folder, so either one is a backup. */
    val dropboxIsBackup: Boolean,
) {
    ANDROID(servicesBeforeGrant = false, notificationsOnlyForChargeAlerts = false, dropboxIsBackup = false),
    IPHONE(servicesBeforeGrant = true, notificationsOnlyForChargeAlerts = true, dropboxIsBackup = true),
}

/** What the warnings are decided from. */
data class HealthState(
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
    /** A backup folder is picked. */
    val hasFolder: Boolean = false,
)

object HealthRules {
    /** One location warning at a time: the one to fix first. */
    fun location(s: HealthState, phone: HealthPhone): HealthWarning? {
        val denied = s.location == LocationAccess.DENIED
        return when {
            phone.servicesBeforeGrant && !s.locationServicesOn -> HealthWarning.LOCATION_SERVICES_OFF
            denied -> HealthWarning.LOCATION_DENIED
            !s.locationServicesOn -> HealthWarning.LOCATION_SERVICES_OFF
            // Background auto-record needs Always; While Using is enough otherwise.
            s.location == LocationAccess.WHILE_IN_USE && s.autoRecordOnMotion -> HealthWarning.LOCATION_NOT_ALWAYS
            else -> null
        }
    }

    /** Not allowed outranks off: switching the radio on would not help. Off only matters with a wheel to reach. */
    fun bluetooth(s: HealthState): HealthWarning? = when {
        s.radio == BluetoothRadio.NOT_ALLOWED -> HealthWarning.BLUETOOTH_NOT_ALLOWED
        s.radio == BluetoothRadio.OFF && s.hasWheel -> HealthWarning.BLUETOOTH_OFF
        else -> null
    }

    fun notificationsOff(s: HealthState, phone: HealthPhone): Boolean =
        s.notificationsDenied && (s.chargeAlertsOn || !phone.notificationsOnlyForChargeAlerts)

    /**
     * Rides piling up with nowhere to go. Silent until there is something to
     * lose: a fresh install with no rides has no problem worth naming.
     */
    fun noBackup(s: HealthState, phone: HealthPhone): Boolean =
        s.hasTrips && !s.hasFolder && !(phone.dropboxIsBackup && s.dropboxLinked)

    /** Every warning [s] raises, in the order the list shows them. */
    fun warnings(s: HealthState, phone: HealthPhone): List<HealthWarning> = buildList {
        location(s, phone)?.let(::add)
        bluetooth(s)?.let(::add)
        if (notificationsOff(s, phone)) add(HealthWarning.NOTIFICATIONS_OFF)
        if (noBackup(s, phone)) add(HealthWarning.NO_BACKUP)
    }
}
