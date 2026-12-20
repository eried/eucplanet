package com.eried.eucplanet.tpms

import com.eried.eucplanet.platform.System
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A cap's last reading outlives an app restart.
 *
 * A parked Wicarlink cap stayed quiet for about three minutes after every
 * launch, so the app showed "waiting" and the voice said nothing about the
 * tyre, although the cap had reported a minute before the app closed.
 */
class TpmsReadingCacheTest {

    private val now = System.currentTimeMillis()
    private val cap = "31:8E:AB:11:11:11"
    private val other = "5B:F4:63:22:22:22"

    private class FakePairing(val saved: List<String>) : TpmsPairingStore {
        override fun load(onLoaded: (List<String>) -> Unit) = onLoaded(saved)
        override fun saveAll(addresses: List<String>) = Unit
    }

    private class FakeCache(var saved: List<TpmsRepository.SensorState> = emptyList()) : TpmsReadingCache {
        override fun load(onLoaded: (List<TpmsRepository.SensorState>) -> Unit) = onLoaded(saved)
        override fun save(readings: List<TpmsRepository.SensorState>) { saved = readings }
    }

    private fun reading(address: String = cap, ageMs: Long = 60_000L, kpa: Float = 248f) =
        TpmsRepository.SensorState(
            address = address, kpa = kpa, tempC = 16f, volts = 2.74f, batteryPercent = 75,
            state = LyTpmsDecoder.State.LEAKAGE, atMs = now - ageMs,
        )

    @Test fun `a recent reading comes back with its temperature and battery`() {
        val repo = TpmsRepository(FakePairing(listOf(cap)), FakeCache(listOf(reading())))
        val s = repo.sensors.value.single()
        assertEquals(248f, s.kpa)
        assertEquals(16f, s.tempC)
        assertEquals(2.74f, s.volts)
        assertEquals(75, s.batteryPercent)
        assertEquals(now - 60_000L, s.atMs, "the age is the reading's, not the launch's")
        assertEquals(248f, repo.pressureKpa.value, "the restored reading is what every surface reads")
    }

    @Test fun `the cap's momentary state is not brought back`() {
        val repo = TpmsRepository(FakePairing(listOf(cap)), FakeCache(listOf(reading())))
        assertNull(repo.sensors.value.single().state, "a leak warning from before the restart is not news")
    }

    @Test fun `a reading too old to have been kept in memory stays gone`() {
        val old = reading(ageMs = TpmsPolicy.PAIRED_STALE_AFTER_MS)
        val repo = TpmsRepository(FakePairing(listOf(cap)), FakeCache(listOf(old)))
        assertNull(repo.sensors.value.single().kpa)
        assertEquals(0f, repo.pressureKpa.value)
    }

    @Test fun `a reading from the future is not trusted`() {
        val repo = TpmsRepository(FakePairing(listOf(cap)), FakeCache(listOf(reading(ageMs = -60_000L))))
        assertNull(repo.sensors.value.single().kpa)
    }

    @Test fun `a forgotten cap does not come back through its reading`() {
        val repo = TpmsRepository(FakePairing(listOf(other)), FakeCache(listOf(reading())))
        assertEquals(listOf(other), repo.sensors.value.map { it.address })
    }

    @Test fun `a reading heard since launch beats the saved one`() {
        val repo = TpmsRepository(FakePairing(listOf(cap)), FakeCache())
        repo.submitPaired(230f, cap, now)
        repo.restore(listOf(reading()), now)
        assertEquals(230f, repo.sensors.value.single().kpa)
    }

    @Test fun `every new reading is handed to the cache and a deleted cap leaves it`() {
        val cache = FakeCache()
        val repo = TpmsRepository(FakePairing(emptyList()), cache)
        repo.submitPaired(240f, cap, now)
        repo.submitPairedTemp(cap, 12f)
        assertEquals(listOf(cap), cache.saved.map { it.address })
        assertEquals(12f, cache.saved.single().tempC)
        repo.forget(cap)
        assertTrue(cache.saved.isEmpty())
    }

    @Test fun `the saved file reads back what was written`() {
        val back = DataStoreTpmsReadingCache.fromJson(
            DataStoreTpmsReadingCache.toJson(listOf(reading(), TpmsRepository.SensorState(other)))
        )
        assertEquals(1, back.size, "a cap with no reading is not saved")
        val s = back.single()
        assertEquals(cap, s.address)
        assertEquals(248f, s.kpa)
        assertEquals(16f, s.tempC)
        assertEquals(2.74f, s.volts!!, 0.001f)
        assertEquals(75, s.batteryPercent)
        assertEquals(now - 60_000L, s.atMs)
    }

    @Test fun `a damaged file brings back nothing`() {
        assertTrue(DataStoreTpmsReadingCache.fromJson("{not json").isEmpty())
    }

    @Test fun `the background scan listens for every decoded family`() {
        assertTrue(LyTpmsDecoder.COMPANY_ID in TpmsFamilies.companyIds)
        assertTrue(ZeepinTpmsDecoder.COMPANY_ID in TpmsFamilies.companyIds)
        assertTrue(TpmsSignature.COMPANY_ID in TpmsFamilies.companyIds)
        assertTrue(PechamTpmsDecoder.SERVICE in TpmsFamilies.serviceUuids16)
    }
}
