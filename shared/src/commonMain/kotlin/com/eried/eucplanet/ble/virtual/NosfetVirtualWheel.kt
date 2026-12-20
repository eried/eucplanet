package com.eried.eucplanet.ble.virtual

import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.platform.crc32
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.sin

/**
 * Software fake of a NOSFET wheel, built on the Aeon 503.0.02 owner capture
 * (the 75-byte frame in VeteranLockTest) and on the firmware findings in
 * issues #41, #43 and #45:
 *
 *  - Telemetry is that frame with speed, current, PWM, trip and the alarm
 *    threshold rewritten each tick, mVer set to the model, and a fresh CRC32.
 *    It goes out in 20-byte notifications as a real wheel's does.
 *  - The alarm speed changes only through the `LdAp` bank 2 frame
 *    (`01 02 80*7 <km/h>`), the one Aeon, Aero and Xeno firmware accepts.
 *    The generic 17-byte `LkAp` alarm frame is ignored, as the Xeno 504.0.05
 *    replay showed. The value shows up at bytes 24..25 (0.1 km/h) and at
 *    Page 8 byte 54, where the app reads it back.
 *  - The 25-byte `LdAp` lock frame lands in the clock handler on these
 *    wheels, so it changes nothing; [clockWrites] counts it, and a log line
 *    says so, which is how a test sees that the app still sent one.
 *
 * [bleName] picks the identification path: the Aeon advertises a generic
 * LeaperKim-style name and is identified from mVer in telemetry, the Xeno
 * advertises its model name.
 */
class NosfetVirtualWheel private constructor(
    override val id: String,
    override val displayName: String,
    override val bleName: String,
    private val mVer: Int,
    private val voltageCv: Int,
    private val initialAlarmKmh: Int,
) : VirtualWheel {

    @Volatile var alarmKmh = initialAlarmKmh
        private set
    @Volatile var clockWrites = 0
        private set
    @Volatile var ignoredWrites = 0
        private set

    private val pending = ArrayList<Byte>(32)
    private var tripMeters = 0.0
    private var lastTickMs = 0L

    override fun reset() {
        // Settings live in the wheel's flash, so the alarm survives a reconnect.
        pending.clear()
        tripMeters = 0.0
        lastTickMs = 0L
    }

    override fun onWrite(data: ByteArray): List<ByteArray> {
        // The app splits long frames at the 20-byte ATT boundary (the lock
        // goes out as 20 + 5), so collect until a whole frame is in.
        for (b in data) pending.add(b)
        while (pending.size >= 5) {
            if (!startsWithVendorMagic()) { pending.removeAt(0); continue }
            val len = pending[4].toInt() and 0xFF
            if (len < 9) { pending.removeAt(0); continue }
            if (pending.size < len) break
            val frame = ByteArray(len) { pending[it] }
            pending.subList(0, len).clear()
            handleFrame(frame)
        }
        return emptyList()
    }

    private fun startsWithVendorMagic(): Boolean =
        pending[0] == 0x4C.toByte() && (pending[1] == 0x64.toByte() || pending[1] == 0x6B.toByte()) &&
            pending[2] == 0x41.toByte() && pending[3] == 0x70.toByte()

    private fun handleFrame(frame: ByteArray) {
        val len = frame.size
        val crc = crc32(frame, 0, len - 4)
        val sent = ((frame[len - 4].toLong() and 0xFF) shl 24) or ((frame[len - 3].toLong() and 0xFF) shl 16) or
            ((frame[len - 2].toLong() and 0xFF) shl 8) or (frame[len - 1].toLong() and 0xFF)
        if (crc != sent) { ignoredWrites++; Log.w(TAG, "$id: bad CRC, ignored"); return }
        val ldap = frame[1] == 0x64.toByte()
        when {
            ldap && len == 19 && frame[5] == 0x01.toByte() && frame[6] == 0x02.toByte() -> {
                alarmKmh = frame[14].toInt() and 0xFF
                Log.i(TAG, "$id: alarm speed set to $alarmKmh km/h (LdAp bank 2)")
            }
            ldap && len == 25 -> {
                clockWrites++
                Log.w(TAG, "$id: lock frame reached the clock handler ($clockWrites so far)")
            }
            else -> {
                ignoredWrites++
                Log.i(TAG, "$id: ignored ${if (ldap) "LdAp" else "LkAp"} frame, $len bytes")
            }
        }
    }

    override fun onTick(elapsedMs: Long): List<ByteArray> {
        val dtMs = (elapsedMs - lastTickMs).coerceIn(0L, 1_000L)
        lastTickMs = elapsedMs
        // 20 s sine between 0 and 24 km/h.
        val kmh = 12.0 * (1.0 + sin(elapsedMs / 1000.0 * 2 * PI / 20))
        tripMeters += kmh / 3.6 * dtMs / 1000.0
        val f = TEMPLATE.copyOf()
        put16(f, 4, voltageCv)
        put16(f, 6, (kmh * 10).toInt())
        val trip = tripMeters.toLong()
        // Trip is a word-swapped u32: low word first.
        put16(f, 8, (trip and 0xFFFF).toInt())
        put16(f, 10, ((trip shr 16) and 0xFFFF).toInt())
        put16(f, 16, (kmh * 8).toInt()) // phase current, 0.1 A
        put16(f, 24, alarmKmh * 10)
        put16(f, 28, mVer * 1000 + 250)
        put16(f, 34, (kmh * 150).toInt()) // PWM, 0.01 %
        f[54] = alarmKmh.toByte()
        val crc = crc32(f, 0, FRAME_LEN)
        for (i in 0..3) f[FRAME_LEN + i] = (crc shr (24 - 8 * i)).toByte()
        return f.toList().chunked(20).map { it.toByteArray() }
    }

    companion object {
        private const val TAG = "NosfetVirtual"
        private const val FRAME_LEN = 71

        /** Generic name, identified from mVer 44 in telemetry; alarm 35 km/h as captured. */
        fun aeon() = NosfetVirtualWheel(
            id = "NOSFET_AEON", displayName = "Virtual NOSFET Aeon", bleName = "LK7445",
            mVer = 44, voltageCv = 13296, initialAlarmKmh = 35,
        )

        /** Named "NOSFET Xeno"; alarm 64 km/h, the value the #43 replay started from. */
        fun xeno() = NosfetVirtualWheel(
            id = "NOSFET_XENO", displayName = "Virtual NOSFET Xeno", bleName = "NOSFET Xeno",
            mVer = 45, voltageCv = 11650, initialAlarmKmh = 64,
        )

        private fun put16(f: ByteArray, at: Int, v: Int) {
            f[at] = (v shr 8).toByte(); f[at + 1] = v.toByte()
        }

        /** Aeon 503.0.02 owner capture, a Page 8 frame; CRC rewritten each tick. */
        private val TEMPLATE = ("dc5a5c4733f00000d4b20001d69e0001" +
            "00000d22046b0000015e0190acda07b41f140000" +
            "80c800008080808080800800008050002841231e" +
            "00000000808028003e91328000808049e9cee1")
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
