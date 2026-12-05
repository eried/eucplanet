package com.eried.eucplanet.ble.virtual

import com.eried.eucplanet.ble.DecodeResult
import com.eried.eucplanet.ble.InMotionV2Adapter
import org.junit.Assert.assertTrue
import org.junit.Test

/** The virtual V14 and P6 answer the adapter's own polls with telemetry. */
class InMotionVirtualWheelsDecodeTest {

    private fun telemetryFrom(id: String): Int {
        val wheel = VirtualWheelRegistry.create(id)!!
        val adapter = InMotionV2Adapter()
        adapter.notifyConnectingTo(wheel.bleName)
        var count = 0
        val replies = wheel.onConnect() + adapter.initSequence().flatMap { wheel.onWrite(it) }
        for (r in replies) count += adapter.onRawNotification(r).count { it is DecodeResult.Telemetry }
        repeat(20) {
            for (r in wheel.onWrite(adapter.pollRealtime())) count += adapter.onRawNotification(r).count { it is DecodeResult.Telemetry }
            for (r in wheel.onTick(100L * it)) count += adapter.onRawNotification(r).count { it is DecodeResult.Telemetry }
        }
        return count
    }

    @Test fun `the virtual V14 decodes`() = assertTrue(telemetryFrom("V14") > 0)
    @Test fun `the virtual P6 decodes`() = assertTrue(telemetryFrom("P6") > 0)
}
