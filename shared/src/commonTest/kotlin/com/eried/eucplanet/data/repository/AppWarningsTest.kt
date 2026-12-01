package com.eried.eucplanet.data.repository

import com.eried.eucplanet.resources.Res
import com.eried.eucplanet.resources.warnings_storage_full_body
import com.eried.eucplanet.resources.warnings_storage_full_title
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.compose.resources.StringResource

/** The "Needs attention" list both phones share. */
class AppWarningsTest {

    private class Phone : AppWarnings(
        monotonicMs = { now },
        freeBytes = { free },
        isOutOfStorage = { it.message == "full" },
        say = { said += it },
        sayAtStart = { saidAtStart += it },
    ) {
        var opened = 0
        override fun openStorage() { opened++ }

        companion object {
            var now = 0L
            var free = 0L
            val said = mutableListOf<StringResource>()
            val saidAtStart = mutableListOf<StringResource>()
        }
    }

    private fun fresh(): Phone {
        Phone.now = 1_000L
        Phone.free = 0L
        Phone.said.clear()
        Phone.saidAtStart.clear()
        return Phone()
    }

    private fun warning(id: String) = AppWarning(id, Res.string.warnings_storage_full_title, Res.string.warnings_storage_full_body)

    @Test
    fun aWarningKeepsItsSlotWhenRaisedAgain() {
        val p = fresh()
        p.upsert(warning("a"))
        p.upsert(warning("b"))
        p.upsert(warning("a"))
        assertEquals(listOf("a", "b"), p.warnings.value.map { it.id })
        p.dismiss("a")
        assertEquals(listOf("b"), p.warnings.value.map { it.id })
    }

    @Test
    fun aFullPhoneIsSaidOnceInFiveSeconds() {
        val p = fresh()
        p.noteStorageFull()
        Phone.now += 4_000L
        p.noteStorageFull()
        assertEquals(1, Phone.said.size)
        Phone.now += 1_000L
        p.noteStorageFull()
        assertEquals(2, Phone.said.size)
        assertEquals(1, p.warnings.value.count { it.id == AppWarnings.STORAGE_FULL_ID })
        p.warnings.value.single().fix()
        assertEquals(1, p.opened)
    }

    @Test
    fun theFullCardGoesOnlyWithRoomAgain() {
        val p = fresh()
        p.noteStorageFull()
        p.refreshStorageWarning()
        assertTrue(p.has(AppWarnings.STORAGE_FULL_ID))
        Phone.free = AppWarnings.STORAGE_OK_BYTES
        p.refreshStorageWarning()
        assertFalse(p.has(AppWarnings.STORAGE_FULL_ID))
    }

    @Test
    fun onlyAFullPhoneRaisesTheCardOnAFailedWrite() {
        val p = fresh()
        assertFalse(p.noteWriteFailed(RuntimeException("locked")))
        assertTrue(p.warnings.value.isEmpty())
        assertTrue(p.noteWriteFailed(RuntimeException("full")))
        assertTrue(p.has(AppWarnings.STORAGE_FULL_ID))
    }

    @Test
    fun aSettingsResetIsSaidAtStartAndLeadsToBackups() {
        val p = fresh()
        p.noteSettingsReset()
        assertEquals(1, Phone.saidAtStart.size)
        val card = p.warnings.value.single()
        assertEquals(AppWarnings.SETTINGS_TAB_BACKUPS, card.settingsTab)
        card.fix()
        assertTrue(p.warnings.value.isEmpty())
    }
}
