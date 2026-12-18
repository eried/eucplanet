package com.eried.eucplanet.data.repository

import com.eried.eucplanet.ble.BluetoothRadio
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The "Needs attention" rules both phones decide from (Android's
 * AppHealthRepository, the iPhone's IosAppHealth). The iPhone cases are the
 * ones IosHealthRulesTest held; the Android ones are what
 * AppHealthRepository did before it used these.
 */
class HealthRulesTest {

    private val iphone = HealthPhone.IPHONE
    private val android = HealthPhone.ANDROID

    private val fine = HealthState(
        location = LocationAccess.ALWAYS, locationServicesOn = true, autoRecordOnMotion = true,
        radio = BluetoothRadio.ON, hasWheel = true, notificationsDenied = false, chargeAlertsOn = true,
        hasTrips = true, dropboxLinked = true,
    )

    private fun ios(s: HealthState) = HealthRules.warnings(s, iphone)

    @Test fun nothingToSayWhenAllIsGranted() {
        assertEquals(emptyList(), ios(fine))
    }

    @Test fun oneLocationWarningAtATimeOnTheIphone() {
        assertEquals(
            listOf(HealthWarning.LOCATION_SERVICES_OFF),
            ios(fine.copy(locationServicesOn = false, location = LocationAccess.DENIED)),
        )
        assertEquals(listOf(HealthWarning.LOCATION_DENIED), ios(fine.copy(location = LocationAccess.DENIED)))
        // Not asked yet: the prompt is on its way, nothing to warn about.
        assertEquals(emptyList(), ios(fine.copy(location = LocationAccess.NOT_ASKED)))
    }

    @Test fun androidNamesThePermissionBeforeTheSwitch() {
        val off = fine.copy(locationServicesOn = false)
        assertEquals(HealthWarning.LOCATION_DENIED, HealthRules.location(off.copy(location = LocationAccess.DENIED), android))
        assertEquals(HealthWarning.LOCATION_SERVICES_OFF, HealthRules.location(off, android))
        assertEquals(HealthWarning.LOCATION_DENIED, HealthRules.location(fine.copy(location = LocationAccess.DENIED), android))
        assertNull(HealthRules.location(fine, android))
    }

    @Test fun whileInUseMattersOnlyForAutoRecord() {
        val whileInUse = fine.copy(location = LocationAccess.WHILE_IN_USE)
        assertEquals(listOf(HealthWarning.LOCATION_NOT_ALWAYS), ios(whileInUse))
        assertEquals(emptyList(), ios(whileInUse.copy(autoRecordOnMotion = false)))
    }

    @Test fun bluetooth() {
        assertEquals(listOf(HealthWarning.BLUETOOTH_NOT_ALLOWED), ios(fine.copy(radio = BluetoothRadio.NOT_ALLOWED)))
        assertEquals(listOf(HealthWarning.BLUETOOTH_OFF), ios(fine.copy(radio = BluetoothRadio.OFF)))
        // Off with no wheel to reach, or a phone with no radio (the simulator): quiet.
        assertEquals(emptyList(), ios(fine.copy(radio = BluetoothRadio.OFF, hasWheel = false)))
        assertEquals(emptyList(), ios(fine.copy(radio = BluetoothRadio.UNSUPPORTED)))
    }

    @Test fun notificationsOnTheIphoneOnlyWhenAChargeAlertWantsThem() {
        assertEquals(listOf(HealthWarning.NOTIFICATIONS_OFF), ios(fine.copy(notificationsDenied = true)))
        assertEquals(emptyList(), ios(fine.copy(notificationsDenied = true, chargeAlertsOn = false)))
    }

    @Test fun notificationsOnAndroidAlways() {
        assertTrue(HealthRules.notificationsOff(fine.copy(notificationsDenied = true, chargeAlertsOn = false), android))
        assertFalse(HealthRules.notificationsOff(fine, android))
    }

    @Test fun tripsWithNoBackup() {
        assertEquals(listOf(HealthWarning.NO_BACKUP), ios(fine.copy(dropboxLinked = false)))
        assertEquals(emptyList(), ios(fine.copy(dropboxLinked = false, hasTrips = false)))
        // A backup folder is a backup too, with no Dropbox.
        assertEquals(emptyList(), ios(fine.copy(dropboxLinked = false, hasFolder = true)))
        // On Android only the folder counts.
        assertTrue(HealthRules.noBackup(fine, android))
        assertFalse(HealthRules.noBackup(fine.copy(hasFolder = true), android))
        assertFalse(HealthRules.noBackup(fine.copy(hasTrips = false), android))
    }

    @Test fun theIdsAreTheOnesBothPhonesUse() {
        assertEquals("perm.location", HealthWarning.LOCATION_DENIED.id)
        assertEquals("location.services-off", HealthWarning.LOCATION_SERVICES_OFF.id)
        assertEquals("perm.notifications", HealthWarning.NOTIFICATIONS_OFF.id)
        assertEquals("backup.folder", HealthWarning.NO_BACKUP.id)
        assertEquals(HealthWarning.entries.size, HealthWarning.entries.map { it.id }.toSet().size)
    }
}
