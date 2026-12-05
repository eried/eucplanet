package com.eried.eucplanet.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingShareParseTest {

    @Test
    fun geoQueryNameInBracketsLabelsTheStop() {
        val p = IncomingShareRepository.parse("geo:0,0?q=59.9139,10.7522(Oslo)")!!
        assertEquals(59.9139, p.lat!!, 1e-9)
        assertEquals(10.7522, p.lng!!, 1e-9)
        assertEquals("Oslo", p.label)
    }

    @Test
    fun encodedNameWithSpacesIsDecoded() {
        val p = IncomingShareRepository.parse("geo:59.9,10.7?q=59.9,10.7%20(Oslo%20Sentrum)")!!
        assertEquals("Oslo Sentrum", p.label)
    }

    @Test
    fun geoWithoutNameHasNoLabel() {
        val p = IncomingShareRepository.parse("geo:0,0?q=59.9139,10.7522")!!
        assertNull(p.label)
        assertNull(IncomingShareRepository.parse("geo:59.9139,10.7522")!!.label)
    }

    @Test
    fun emptyBracketsHaveNoLabel() {
        assertNull(IncomingShareRepository.parse("geo:0,0?q=59.9139,10.7522()")!!.label)
    }

    @Test
    fun geoQueryWithOnlyANameIsASearch() {
        val p = IncomingShareRepository.parse("geo:0,0?q=Oslo+Sentralstasjon")!!
        assertNull(p.lat)
        assertEquals("Oslo Sentralstasjon", p.query)
    }

    @org.junit.Test
    fun anAddressInAGeoQueryIsSearchedNotPinned() {
        val p = IncomingShareRepository.parse("geo:0,0?q=Karl%20Johans%20gate%2022,%200026%20Oslo")!!
        assertNull(p.lat)
        org.junit.Assert.assertEquals("Karl Johans gate 22, 0026 Oslo", p.query)
    }

    @org.junit.Test
    fun wholeNumbersInAMessageAreNotAPosition() {
        val p = IncomingShareRepository.parse("Cafe opens 9/17, see you there")
        org.junit.Assert.assertTrue(p == null || p.lat == null)
        val q = IncomingShareRepository.parse("Meet at 12,30 by the fountain")
        org.junit.Assert.assertTrue(q == null || q.lat == null)
    }

    @org.junit.Test
    fun realPositionsStillParse() {
        org.junit.Assert.assertEquals(59.9139, IncomingShareRepository.parse("geo:59.9139,10.7522")!!.lat!!, 1e-6)
        org.junit.Assert.assertEquals(60.0, IncomingShareRepository.parse("geo:60,10")!!.lat!!, 1e-6)
        org.junit.Assert.assertEquals(59.9, IncomingShareRepository.parse("geo:59.9,10.7,120;u=35")!!.lat!!, 1e-6)
        org.junit.Assert.assertEquals(59.9139, IncomingShareRepository.parse("https://maps.example/@59.9139,10.7522,15z")!!.lat!!, 1e-6)
        org.junit.Assert.assertEquals(59.9139, IncomingShareRepository.parse("geo:0,0?q=59.9139,10.7522(Oslo)")!!.lat!!, 1e-6)
    }
}
