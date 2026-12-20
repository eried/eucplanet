package com.eried.eucplanet.ble.virtual

import com.eried.eucplanet.ble.DecodeResult
import com.eried.eucplanet.ble.VeteranAdapter
import com.eried.eucplanet.ble.VeteranCommands
import com.eried.eucplanet.ble.WheelFamily
import com.eried.eucplanet.ble.wheelFamilyForName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The virtual NOSFET wheels go through the real Veteran adapter, so an
 * emulator session exercises the same identification, lock and alarm paths a
 * rider's phone takes (PRs #42, #44, #46).
 */
class NosfetVirtualWheelTest {

    private fun ride(wheel: NosfetVirtualWheel, adapter: VeteranAdapter, ticks: Int = 10): List<DecodeResult.Telemetry> =
        (1..ticks).flatMap { t -> wheel.onTick(100L * t).flatMap { adapter.onRawNotification(it) } }
            .filterIsInstance<DecodeResult.Telemetry>()

    @Test fun `both wheels are registered and route to the Veteran adapter`() {
        for (id in listOf("NOSFET_AEON", "NOSFET_XENO")) {
            val wheel = VirtualWheelRegistry.create(id)!!
            assertEquals(id, wheel.id)
            assertEquals(WheelFamily.VETERAN, wheelFamilyForName(wheel.bleName))
        }
    }

    @Test fun `the Aeon is identified from telemetry and loses the lock control`() {
        val wheel = NosfetVirtualWheel.aeon()
        val adapter = VeteranAdapter()
        adapter.notifyConnectingTo(wheel.bleName)
        assertTrue("a generic name is not known as NOSFET yet", adapter.capabilities.hasLock)

        val frames = ride(wheel, adapter, ticks = 40)
        assertTrue(frames.isNotEmpty())
        assertFalse(adapter.capabilities.hasLock)
        assertNull(adapter.setLock(true))
        assertTrue("the speed sine moves", frames.map { it.data.speed }.distinct().size > 3)
        assertEquals(35f, frames.last().data.wheelAlarmSpeedKmh)
    }

    @Test fun `an alarm saved through the adapter comes back in telemetry`() {
        for (wheel in listOf(NosfetVirtualWheel.aeon(), NosfetVirtualWheel.xeno())) {
            val adapter = VeteranAdapter()
            adapter.notifyConnectingTo(wheel.bleName)
            ride(wheel, adapter)
            wheel.onWrite(adapter.setAlarmSpeedCommit(30f))
            assertEquals(wheel.id, 30, wheel.alarmKmh)
            assertEquals(wheel.id, 30f, ride(wheel, adapter).last().data.wheelAlarmSpeedKmh)
        }
    }

    @Test fun `the Xeno ignores the generic alarm frame the app used to send`() {
        val wheel = NosfetVirtualWheel.xeno()
        wheel.onWrite(VeteranCommands.setAlarmSpeed(30, model = null))
        assertEquals(64, wheel.alarmKmh)
        assertEquals(1, wheel.ignoredWrites)
    }

    @Test fun `a lock frame split at 20 bytes reaches the clock handler`() {
        val wheel = NosfetVirtualWheel.aeon()
        val lock = VeteranCommands.setLock(true)
        wheel.onWrite(lock.copyOfRange(0, 20))
        assertEquals(0, wheel.clockWrites)
        wheel.onWrite(lock.copyOfRange(20, lock.size))
        assertEquals(1, wheel.clockWrites)
    }
}
