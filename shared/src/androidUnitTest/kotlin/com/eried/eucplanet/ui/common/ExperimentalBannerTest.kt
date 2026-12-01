package com.eried.eucplanet.ui.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which connected wheels show the "Preliminary supported wheel" banner. */
class ExperimentalBannerTest {

    @Test fun `the Begode Master is rider-tested, the Master Pro is not`() {
        assertFalse(isPreliminaryWheel("Master"))
        assertFalse(isPreliminaryWheel("Begode Master"))
        assertFalse(isPreliminaryWheel("Master_4400"))
        assertTrue(isPreliminaryWheel("Begode Master Pro"))
        assertTrue(isPreliminaryWheel("Master Pro"))
    }

    @Test fun `the other tested wheels still pass and untested ones still warn`() {
        assertFalse(isPreliminaryWheel("V14 50GB"))
        assertFalse(isPreliminaryWheel("Mten3"))
        assertFalse(isPreliminaryWheel("KS-18L"))
        assertFalse(isPreliminaryWheel("InMotion V6"))
        assertTrue(isPreliminaryWheel("InMotion V8F"))
        assertTrue(isPreliminaryWheel("Begode T4"))
        assertTrue(isPreliminaryWheel("KS-S22"))
        assertFalse(isPreliminaryWheel(null))
    }

    @Test fun `the report link prefills the version, the wheel and the firmware`() {
        val url = issueFormUrl("0.25.0", "InMotion V12 HS", "1.2 beta")
        org.junit.Assert.assertEquals(
            "https://github.com/eried/eucplanet/issues/new?template=wheel_report.yml&app_version=0.25.0" +
                "&wheel=InMotion%20V12%20HS&firmware=1.2%20beta",
            url,
        )
        // A wheel the template does not list leaves the field to the rider.
        assertFalse(issueFormUrl("0.25.0", "Mystery Wheel", null).contains("wheel="))
    }
}
