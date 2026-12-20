package com.eried.eucplanet.service

import com.eried.eucplanet.ble.ConnectionState
import kotlin.test.Test
import kotlin.test.assertEquals

/** The ride notification (Android) and the Live Activity (iPhone) read the same. */
class RideNotificationTextTest {

    private fun text(
        navigating: Boolean = false,
        primary: String = "",
        distance: String = "",
        moving: Boolean = false,
        state: ConnectionState = ConnectionState.CONNECTED,
    ) = RideNotificationText.text(
        navigating, primary, distance, navTitle = "Navigation",
        moving = moving, telemetry = { "25.0 km/h | 80% | 84.0 V" }, state = state,
    )

    @Test fun theTitleIsTheWheelThenTheLastWheelThenTheApp() {
        assertEquals("V14", RideNotificationText.title("V14", "P6", "EUC Planet"))
        assertEquals("P6", RideNotificationText.title(null, "P6", "EUC Planet"))
        assertEquals("EUC Planet", RideNotificationText.title(null, null, "EUC Planet"))
    }

    @Test fun navigatingShowsTheNextMoveOverEverythingElse() {
        assertEquals("Turn left  ·  200 m", text(navigating = true, primary = "Turn left", distance = "200 m", moving = true))
        assertEquals("Turn left", text(navigating = true, primary = "Turn left"))
        assertEquals("Navigation", text(navigating = true))
    }

    @Test fun ridingShowsTheTelemetry() {
        assertEquals("25.0 km/h | 80% | 84.0 V", text(moving = true))
    }

    @Test fun standingShowsTheConnection() {
        assertEquals("Connected", text())
        assertEquals("Connecting", text(state = ConnectionState.CONNECTING))
    }

    @Test fun telemetryIsOnlyBuiltWhileMoving() {
        var built = 0
        RideNotificationText.text(false, "", "", "Navigation", moving = false, telemetry = { built++; "" }, state = ConnectionState.CONNECTED)
        assertEquals(0, built)
    }
}
