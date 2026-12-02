package com.eried.eucplanet.data.repository

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.Test

class IncomingShareParseTest {

    @Test
    fun geoQueryNameInBracketsLabelsTheStop() {
        val p = IncomingShareRepository.parse("geo:0,0?q=59.9139,10.7522(Oslo)")!!
        assertEquals(59.9139, p.lat!!, absoluteTolerance = 1e-9)
        assertEquals(10.7522, p.lng!!, absoluteTolerance = 1e-9)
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

    @Test
    fun appleMapsLinkWithLlAndName() {
        val p = IncomingShareRepository.parse(
            "https://maps.apple.com/?address=Karl%20Johans%20gate%201,%200154%20Oslo&auid=123&ll=59.9111,10.7528&lsp=9902&q=Oslo%20S"
        )!!
        assertEquals(59.9111, p.lat!!, absoluteTolerance = 1e-9)
        assertEquals(10.7528, p.lng!!, absoluteTolerance = 1e-9)
        assertEquals("Oslo S", p.label)
    }

    @Test
    fun appleMapsPlaceLinkWithCoordinate() {
        val p = IncomingShareRepository.parse(
            "Oslo S\nhttps://maps.apple.com/place?address=Jernbanetorget%201&coordinate=59.9111%2C10.7528&name=Oslo+S&place-id=I1"
        )!!
        assertEquals(59.9111, p.lat!!, absoluteTolerance = 1e-9)
        assertEquals(10.7528, p.lng!!, absoluteTolerance = 1e-9)
        assertEquals("Oslo S", p.label)
    }

    @Test
    fun appleMapsDroppedPinHasNoLabel() {
        val p = IncomingShareRepository.parse("https://maps.apple.com/?ll=-33.4372,-70.6506&q=-33.4372,-70.6506")!!
        assertEquals(-33.4372, p.lat!!, absoluteTolerance = 1e-9)
        assertNull(p.label)
    }

    @Test
    fun appleMapsShortLinkIsResolvedLater() {
        val p = IncomingShareRepository.parse("https://maps.apple/p/AbCdEf.123")!!
        assertNull(p.lat)
        assertEquals("https://maps.apple/p/AbCdEf.123", p.query)
    }
}
