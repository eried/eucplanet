package com.eried.eucplanet.ble

import com.eried.eucplanet.ble.VeteranControlProfile.AlarmWrite
import com.eried.eucplanet.ble.VeteranControlProfile.LightWrite

/** NOSFET model mappings for the shared Veteran packet builders. */
internal class NosfetControlProfile private constructor(
    alarmWrite: AlarmWrite,
) : VeteranControlProfile(
    lightWrite = LightWrite.ASCII,
    measuresHeadlight = true,
    alarmWrite = alarmWrite,
    capabilities = nosfetCapabilities,
) {
    companion object {
        private val nosfetCapabilities = WheelCapabilities.VETERAN.copy(hasLock = false)
        private val legacyAlarm = NosfetControlProfile(AlarmWrite.LEGACY)
        private val bank2Alarm = NosfetControlProfile(AlarmWrite.BANK_2)

        fun forModel(model: VeteranModel?): NosfetControlProfile? = when (model) {
            VeteranModel.NOSFET_APEX -> legacyAlarm
            VeteranModel.NOSFET_AERO, VeteranModel.NOSFET_AEON, VeteranModel.NOSFET_XENO -> bank2Alarm
            else -> null
        }
    }
}
