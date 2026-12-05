package com.eried.eucplanet.nav

import com.eried.eucplanet.data.model.ArrowDir
import com.eried.eucplanet.data.model.GeoPoint
import com.eried.eucplanet.data.model.Maneuver
import com.eried.eucplanet.data.model.NavRoute
import com.eried.eucplanet.data.model.TravelMode
import com.eried.eucplanet.data.model.TurnType
import com.eried.eucplanet.data.model.Waypoint
import com.eried.eucplanet.data.model.arrow
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A roundabout cue says which exit and points where it leads. It used to say
 * "continue" with a straight arrow, the exit thrown away by every router.
 */
class RoundaboutCueTest {

    @Test fun `Valhalla's roundabout exit step is not a second cue`() {
        assertEquals(TurnType.ROUNDABOUT, RoutingService.mapValhallaManeuver(26))
        assertEquals(TurnType.CONTINUE, RoutingService.mapValhallaManeuver(27))
    }

    @Test fun `the arrow follows the exit's direction when known`() {
        val p = GeoPoint(0.0, 0.0)
        assertEquals(ArrowDir.LEFT, Maneuver(p, TurnType.ROUNDABOUT, "", "", 0.0, 3, TurnType.LEFT).arrow())
        assertEquals(ArrowDir.STRAIGHT, Maneuver(p, TurnType.ROUNDABOUT, "", "", 0.0, 2, null).arrow())
        assertEquals(ArrowDir.RIGHT, Maneuver(p, TurnType.RIGHT, "", "", 0.0).arrow())
    }

    @Test fun `a saved route keeps the exit`() {
        val m = Maneuver(GeoPoint(59.9, 10.7), TurnType.ROUNDABOUT, "", "Ring 1", 120.0, 3, TurnType.SLIGHT_RIGHT)
        val route = NavRoute(
            name = "r",
            waypoints = listOf(Waypoint(59.9, 10.7, "a"), Waypoint(59.91, 10.71, "b")),
            travelMode = TravelMode.CYCLING,
            geometry = listOf(GeoPoint(59.9, 10.7), GeoPoint(59.91, 10.71)),
            maneuvers = listOf(m),
            totalDistanceM = 1300.0,
        )
        val back = NavRoute.fromJson(route.toJson()).maneuvers.single()
        assertEquals(3, back.roundaboutExit)
        assertEquals(TurnType.SLIGHT_RIGHT, back.exitTurn)
    }
}
