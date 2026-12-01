package com.eried.eucplanet.rating

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The rating card needs Google's review flow and an Activity, so it cannot
 * run in a unit test. These checks keep the pieces that make it quiet in place.
 */
class RatingPromptWiringTest {
    private val prompt = File("src/main/java/com/eried/eucplanet/rating/RatingPrompt.kt").readText()
    private val activity = File("src/main/java/com/eried/eucplanet/MainActivity.kt").readText()

    @Test fun `only a Play install qualifies`() {
        assertTrue(prompt.contains("\"com.android.vending\""))
    }

    @Test fun `the decision goes through the rules and is stored as asked`() {
        assertTrue(prompt.contains("RatingRules.mayAsk("))
        val take = prompt.substringAfter("suspend fun takeIfDue(").substringBefore("\n    }")
        assertTrue("asked is not stored before the card is requested", take.contains("asked = true"))
    }

    @Test fun `it waits for the end of a ride`() {
        assertTrue(prompt.contains("tripRepository.recording"))
    }

    @Test fun `the card shows on screen, never during a ride`() {
        val block = activity.substringAfter("// The Play rating card").substringBefore("askForPlayRating()")
        assertTrue("the card is not tied to a resumed screen", block.contains("Lifecycle.State.RESUMED"))
        assertTrue("the card does not wait for the end of a ride", block.contains("ratingPrompt.rideEnded"))
        assertTrue("the card can show during a recording", block.contains("tripRepository.recording.value"))
        assertTrue("the rules are not checked first", block.contains("ratingPrompt.takeIfDue()"))
        assertTrue(activity.contains("launchReviewFlow("))
    }

    @Test fun `long rides are counted by the database`() {
        val dao = File("../shared/src/commonMain/kotlin/com/eried/eucplanet/data/db/TripDao.kt").readText()
        assertTrue(dao.contains("fun countFinishedRides(minKm: Float): Int"))
    }
}
