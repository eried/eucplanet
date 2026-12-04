package com.eried.eucplanet.ble

import com.eried.eucplanet.ble.virtual.VirtualWheel
import com.eried.eucplanet.ble.virtual.VirtualWheelRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

/**
 * The wheel link parts both phones share (WheelLinkCore): the service
 * reroute and write type, the write drain, the virtual wheel session and the
 * no-data watchdog, on a pretend clock and a pretend radio.
 */
class WheelLinkCoreTest {

    // --- constants -----------------------------------------------------------

    @Test
    fun timingsMatchWhatBothPhonesUsedBefore() {
        assertEquals(15_000L, WheelLinkCore.NO_DATA_TIMEOUT_MS)
        assertEquals(1_500L, WheelLinkCore.WRITE_ACK_TIMEOUT_MS)
        assertEquals(200L, WheelLinkCore.WRITE_ACK_NO_RESPONSE_MS)
        assertEquals(4_000L, WheelLinkCore.CCCD_CONFIRM_TIMEOUT_MS)
        assertEquals(150L, WheelLinkCore.VIRTUAL_STEP_MS)
        assertEquals(100L, WheelLinkCore.VIRTUAL_TICK_MS)
    }

    // --- service reroute and write type --------------------------------------

    private val nordic = Uuid.parse("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    private val ffe0 = Uuid.parse("0000ffe0-0000-1000-8000-00805f9b34fb")
    private val ffe5 = Uuid.parse("0000ffe5-0000-1000-8000-00805f9b34fb")
    private val deviceInfo = Uuid.parse("0000180a-0000-1000-8000-00805f9b34fb")
    private val battery = Uuid.parse("0000180f-0000-1000-8000-00805f9b34fb")

    private fun composite() = CompositeWheelAdapter(
        InMotionV2Adapter(),
        InMotionV1Adapter(),
        KingsongAdapter(),
        BegodeAdapter(),
        VeteranAdapter(),
        NinebotAdapter(),
    )

    private class Routed(val route: ServiceRoute, val family: String, val missing: List<BleProfile>)

    private fun route(name: String?, vararg services: Uuid): Routed {
        val adapter = composite()
        adapter.notifyConnectingTo(name)
        val missing = mutableListOf<BleProfile>()
        val route = WheelLinkCore.routeByServices(adapter, services.toSet(), name) { missing += it }
        return Routed(route, adapter.familyId, missing)
    }

    @Test
    fun anInMotionV2OnNordicUartNeedsNoReroute() {
        val r = route("V14-12345678", nordic, deviceInfo)
        assertTrue(r.route.found)
        assertFalse(r.route.rerouted)
        assertEquals(BleProfile.NORDIC_UART, r.route.profile)
        assertEquals("inmotion_v2", r.family)
        assertTrue(r.missing.isEmpty())
        assertEquals(GattCharacteristic.WRITE_TYPE_DEFAULT, r.route.profile.writeType)
    }

    @Test
    fun anUnknownNameOnHm10IsReroutedToKingsong() {
        val r = route("RW", ffe0, deviceInfo)
        assertTrue(r.route.found)
        assertTrue(r.route.rerouted)
        assertEquals(BleProfile.HM10, r.route.profile)
        assertEquals("kingsong", r.family)
        // The log hears the name-picked profile, before anything changed.
        assertEquals(listOf(BleProfile.NORDIC_UART), r.missing)
        assertEquals(GattCharacteristic.WRITE_TYPE_NO_RESPONSE, r.route.profile.writeType)
    }

    @Test
    fun anUnknownNameWithTheV1WriteServiceIsReroutedToInMotionV1() {
        val r = route(null, ffe0, ffe5)
        assertTrue(r.route.found)
        assertTrue(r.route.rerouted)
        assertEquals(BleProfile.INMOTION_V1, r.route.profile)
        assertEquals("inmotion_v1", r.family)
        assertEquals(ffe5, r.route.profile.effectiveWriteServiceUuid)
        assertEquals(20, r.route.profile.writeChunkBytes)
        assertEquals(GattCharacteristic.WRITE_TYPE_DEFAULT, r.route.profile.writeType)
    }

    @Test
    fun aKingsongNameOnNordicUartIsReroutedToInMotionV2() {
        val r = route("KS-S18", nordic)
        assertTrue(r.route.found)
        assertTrue(r.route.rerouted)
        assertEquals(BleProfile.NORDIC_UART, r.route.profile)
        assertEquals("inmotion_v2", r.family)
        assertEquals(listOf(BleProfile.HM10), r.missing)
    }

    @Test
    fun namedHm10AndV1WheelsKeepTheirAdapter() {
        val begode = route("Master_1234", ffe0)
        assertFalse(begode.route.rerouted)
        assertEquals("begode", begode.family)
        assertEquals(BleProfile.HM10, begode.route.profile)

        val v8 = route("V8S-1234", ffe0, ffe5)
        assertFalse(v8.route.rerouted)
        assertEquals("inmotion_v1", v8.family)
        assertEquals(BleProfile.INMOTION_V1, v8.route.profile)
        assertTrue(v8.missing.isEmpty())
    }

    @Test
    fun noKnownServiceIsNotFound() {
        val r = route("RW", deviceInfo, battery)
        assertFalse(r.route.found)
        assertFalse(r.route.rerouted)
        assertEquals(BleProfile.NORDIC_UART, r.route.profile)
        assertEquals("inmotion_v2", r.family)
    }

    @Test
    fun aRerouteWhoseServiceIsStillMissingIsNotFound() {
        // FFE5 alone picks InMotion V1, whose notify service FFE0 is absent.
        val r = route("RW", ffe5)
        assertTrue(r.route.rerouted)
        assertFalse(r.route.found)
        assertEquals("inmotion_v1", r.family)
    }

    @Test
    fun theWriteTypeFollowsWhatTheCharacteristicCanDo() {
        val write = GattCharacteristic.PROPERTY_WRITE
        val noResp = GattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        val v2 = BleProfile.NORDIC_UART.writeType
        // The V6: Nordic UART RX that only takes no-response writes.
        assertEquals(GattCharacteristic.WRITE_TYPE_NO_RESPONSE, BleProfile.writeTypeFor(v2, noResp))
        // V11-V14 and P6 take both, the profile stands.
        assertEquals(GattCharacteristic.WRITE_TYPE_DEFAULT, BleProfile.writeTypeFor(v2, write or noResp))
        // HM-10 stays no-response even when write-with-response is offered.
        assertEquals(
            GattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            BleProfile.writeTypeFor(BleProfile.HM10.writeType, write or noResp),
        )
        assertEquals(
            GattCharacteristic.WRITE_TYPE_NO_RESPONSE,
            BleProfile.writeTypeFor(BleProfile.HM10.writeType, write),
        )
        // InMotion V1 keeps write-with-response.
        assertEquals(
            GattCharacteristic.WRITE_TYPE_DEFAULT,
            BleProfile.writeTypeFor(BleProfile.INMOTION_V1.writeType, write or noResp),
        )
        // Unknown properties: the profile's choice.
        assertEquals(v2, BleProfile.writeTypeFor(v2, 0))
    }

    // --- write drain ---------------------------------------------------------

    /** The drain went idle with nothing left; ends a test drain. */
    private class Idle : Exception()

    private class FakePort(
        val queue: BleWriteQueue = BleWriteQueue(),
        override val stopWithoutLink: Boolean = false,
        var profile: BleProfile = BleProfile.NORDIC_UART,
    ) : WheelWritePort<String> {
        var link: String? = "gatt-1"
        override var virtualWheel: VirtualWheel? = null
        val emitted = mutableListOf<ByteArray>()
        val sent = mutableListOf<Pair<String, ByteArray>>()
        val attempts = mutableListOf<ByteArray>()
        val gaveUp = mutableListOf<Pair<Int, Int>>()
        val skippedFrames = mutableListOf<Int>()

        /** What the next attempts return, in order; ACCEPTED once empty. */
        val outcomes = ArrayDeque<WheelWriteOutcome>()

        /** Runs when the drain asks for a frame's link, before answering. */
        var onFrameLink: () -> Unit = {}

        override fun take(): BleWriteQueue.Entry? = queue.take()
        override suspend fun awaitOffer() = throw Idle()
        override fun emitVirtual(bytes: ByteArray) {
            emitted += bytes
        }
        override fun frameLink(): String? {
            onFrameLink()
            if (link == null) skippedFrames += 1
            return link
        }
        override fun profile(): BleProfile = profile
        override suspend fun attempt(link: String, piece: ByteArray): WheelWriteOutcome {
            attempts += piece
            val o = outcomes.removeFirstOrNull() ?: WheelWriteOutcome.ACCEPTED
            if (o == WheelWriteOutcome.ACCEPTED) sent += link to piece
            return o
        }
        override fun gaveUp(attempts: Int, frameSize: Int) {
            gaveUp += attempts to frameSize
        }
    }

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun drain(port: FakePort, pauses: MutableList<Long> = mutableListOf()) = runBlocking {
        assertFailsWith<Idle> { WheelLinkCore.drainWrites(port) { pauses += it } }
    }

    @Test
    fun commandsGoOutBeforePollsAndInOrder() {
        val port = FakePort()
        port.queue.offer(BleWriteQueue.Kind.POLL, bytes(0x10))
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x01))
        port.queue.offer(BleWriteQueue.Kind.POLL, bytes(0x11))
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x02))
        drain(port)
        assertEquals(listOf(0x01, 0x02, 0x10, 0x11), port.sent.map { it.second[0].toInt() })
        assertTrue(port.sent.all { it.first == "gatt-1" })
    }

    @Test
    fun aChunkedProfileSendsAFrameAsItsPiecesInOrder() {
        val port = FakePort(profile = BleProfile.INMOTION_V1)
        val frame = ByteArray(44) { it.toByte() }
        port.queue.offer(BleWriteQueue.Kind.COMMAND, frame)
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x7f))
        drain(port)
        assertEquals(listOf(20, 20, 4, 1), port.sent.map { it.second.size })
        assertEquals(frame.toList(), port.sent.take(3).flatMap { it.second.toList() })
    }

    @Test
    fun aRefusedCommandIsRetriedWithTheGrowingDelays() {
        val port = FakePort()
        repeat(3) { port.outcomes.addLast(WheelWriteOutcome.REJECTED) }
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x01, 0x02))
        val pauses = mutableListOf<Long>()
        drain(port, pauses)
        assertEquals(4, port.attempts.size)
        assertEquals(1, port.sent.size)
        assertEquals(listOf(60L, 120L, 180L), pauses)
        assertTrue(port.gaveUp.isEmpty())
    }

    @Test
    fun aCommandRefusedEveryTimeGivesUpAfterEightAndDropsTheRestOfItsFrame() {
        val port = FakePort(profile = BleProfile.INMOTION_V1)
        repeat(8) { port.outcomes.addLast(WheelWriteOutcome.REJECTED) }
        port.queue.offer(BleWriteQueue.Kind.COMMAND, ByteArray(30))
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x55))
        val pauses = mutableListOf<Long>()
        drain(port, pauses)
        // Eight tries at the first piece, its second piece never, then the next frame.
        assertEquals(9, port.attempts.size)
        assertEquals(listOf(20, 20, 20, 20, 20, 20, 20, 20, 1), port.attempts.map { it.size })
        assertEquals(listOf(60L, 120L, 180L, 240L, 300L, 360L, 420L), pauses)
        assertEquals(listOf(8 to 30), port.gaveUp)
        assertEquals(listOf(0x55), port.sent.map { it.second[0].toInt() })
    }

    @Test
    fun aRefusedPollBarelyRetriesAndIsNotLogged() {
        val port = FakePort()
        repeat(2) { port.outcomes.addLast(WheelWriteOutcome.REJECTED) }
        port.queue.offer(BleWriteQueue.Kind.POLL, bytes(0x10))
        val pauses = mutableListOf<Long>()
        drain(port, pauses)
        assertEquals(2, port.attempts.size)
        assertEquals(listOf(60L), pauses)
        assertTrue(port.sent.isEmpty())
        assertTrue(port.gaveUp.isEmpty())
    }

    @Test
    fun aLostConnectionDropsTheRestOfTheFrameWithoutRetrying() {
        val port = FakePort(profile = BleProfile.INMOTION_V1)
        port.outcomes.addLast(WheelWriteOutcome.CONNECTION_LOST)
        port.queue.offer(BleWriteQueue.Kind.COMMAND, ByteArray(30))
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x55))
        val pauses = mutableListOf<Long>()
        drain(port, pauses)
        assertEquals(listOf(20, 1), port.attempts.map { it.size })
        assertTrue(pauses.isEmpty())
        assertTrue(port.gaveUp.isEmpty())
    }

    @Test
    fun withoutALinkAndroidSkipsTheFrameAndKeepsDraining() {
        val port = FakePort(stopWithoutLink = false)
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x01))
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x02))
        var asked = 0
        port.onFrameLink = { port.link = if (asked++ == 0) null else "gatt-2" }
        drain(port)
        assertEquals(1, port.skippedFrames.size)
        assertEquals(listOf("gatt-2" to 0x02), port.sent.map { it.first to it.second[0].toInt() })
    }

    @Test
    fun withoutALinkTheIphoneDrainStops() = runBlocking {
        val port = FakePort(stopWithoutLink = true)
        port.link = null
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x01))
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x02))
        // Returns, rather than going idle.
        WheelLinkCore.drainWrites(port) {}
        assertTrue(port.attempts.isEmpty())
        // The second write is still waiting for the next drain.
        assertEquals(0x02, port.queue.take()!!.data[0].toInt())
    }

    @Test
    fun theLinkIsTakenOncePerFrame() {
        val port = FakePort(profile = BleProfile.INMOTION_V1)
        var asked = 0
        port.onFrameLink = { port.link = "gatt-${++asked}" }
        port.queue.offer(BleWriteQueue.Kind.COMMAND, ByteArray(30))
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x01))
        drain(port)
        assertEquals(listOf("gatt-1", "gatt-1", "gatt-2"), port.sent.map { it.first })
    }

    // --- virtual wheel ------------------------------------------------------

    /** A recording simulator: connect frames, a reply per write, a frame per tick. */
    private class FakeWheel : VirtualWheel {
        override val displayName = "Fake"
        override val id = "FAKE"
        val ticks = mutableListOf<Long>()
        val writes = mutableListOf<ByteArray>()
        override fun onConnect() = listOf(byteArrayOf(0x0c, 1), byteArrayOf(0x0c, 2))
        override fun onWrite(data: ByteArray): List<ByteArray> {
            writes += data
            return listOf(byteArrayOf(0x0a) + data)
        }
        override fun onTick(elapsedMs: Long): List<ByteArray> {
            ticks += elapsedMs
            return listOf(byteArrayOf(0x0d, elapsedMs.toByte()))
        }
    }

    /** Pretend time for coroutines: pause() sleeps until [advanceTo] passes its wake time. */
    private class VirtualTime {
        var now = 5_000L
        private val sleepers = mutableListOf<Pair<Long, CompletableDeferred<Unit>>>()
        val pauses = mutableListOf<Long>()

        suspend fun pause(ms: Long) {
            pauses += ms
            val d = CompletableDeferred<Unit>()
            sleepers += (now + ms) to d
            d.await()
        }

        suspend fun advanceTo(t: Long) {
            repeat(3) { yield() }
            while (true) {
                val next = sleepers.filter { it.first <= t }.minByOrNull { it.first } ?: break
                sleepers.remove(next)
                now = next.first
                next.second.complete(Unit)
                repeat(3) { yield() }
            }
            now = t
        }
    }

    @Test
    fun aVirtualWheelComesUpOnTheSameStepsAndTicksEvery100Ms() = runBlocking {
        val time = VirtualTime()
        val start = time.now
        val events = mutableListOf<String>()
        val wheel = FakeWheel()
        var current: VirtualWheel? = wheel
        val job = Job()
        val session = VirtualWheelSession(CoroutineScope(coroutineContext + job), { time.now }, time::pause)
        session.start(
            wheel = wheel,
            current = { current },
            emit = { b -> events += "frame ${b[0]}:${b[1]} @${time.now - start}" },
            onInitializing = { events += "initializing @${time.now - start}" },
            onConnected = { events += "connected @${time.now - start}" },
        )
        time.advanceTo(start + 149)
        assertTrue(events.none { !it.startsWith("frame 13") }, "nothing before 150 ms: $events")
        time.advanceTo(start + 150)
        assertTrue("initializing @150" in events)
        assertTrue("frame 12:1 @150" in events && "frame 12:2 @150" in events)
        assertTrue(events.indexOf("initializing @150") < events.indexOf("frame 12:1 @150"))
        assertTrue(events.indexOf("frame 12:1 @150") < events.indexOf("frame 12:2 @150"))
        assertFalse(events.any { it.startsWith("connected") })
        time.advanceTo(start + 300)
        assertTrue("connected @300" in events)
        time.advanceTo(start + 1_000)
        // A tick every 100 ms, with the time since the session began.
        assertEquals((1..10).map { it * 100L }, wheel.ticks)
        assertEquals(
            (1..10).map { "frame 13:${(it * 100).toByte()} @${it * 100}" },
            events.filter { it.startsWith("frame 13") },
        )
        // The ticks end once the platform has no virtual wheel.
        current = null
        time.advanceTo(start + 2_000)
        assertEquals(10, wheel.ticks.size)
        assertTrue(time.pauses.all { it == 150L || it == 100L })
        job.cancel()
    }

    @Test
    fun stoppingTheSessionStopsTheTicks() = runBlocking {
        val time = VirtualTime()
        val wheel = FakeWheel()
        val job = Job()
        val session = VirtualWheelSession(CoroutineScope(coroutineContext + job), { time.now }, time::pause)
        session.start(wheel, { wheel }, {}, {}, {})
        time.advanceTo(time.now + 350)
        assertEquals(listOf(100L, 200L, 300L), wheel.ticks)
        session.stop()
        time.advanceTo(time.now + 1_000)
        assertEquals(3, wheel.ticks.size)
        job.cancel()
    }

    @Test
    fun aNewVirtualConnectReplacesTheOldTicks() = runBlocking {
        val time = VirtualTime()
        val first = FakeWheel()
        val second = FakeWheel()
        var current: VirtualWheel? = first
        val job = Job()
        val session = VirtualWheelSession(CoroutineScope(coroutineContext + job), { time.now }, time::pause)
        session.start(first, { current }, {}, {}, {})
        time.advanceTo(time.now + 250)
        current = second
        session.start(second, { current }, {}, {}, {})
        time.advanceTo(time.now + 300)
        // One tick stream only, timed from the new start.
        assertEquals(listOf(100L, 200L), first.ticks)
        assertEquals(listOf(100L, 200L, 300L), second.ticks)
        job.cancel()
    }

    @Test
    fun writesToAVirtualWheelGetItsRepliesAndNeverTouchTheRadio() {
        val port = FakePort()
        val wheel = FakeWheel()
        port.virtualWheel = wheel
        port.link = null
        port.queue.offer(BleWriteQueue.Kind.COMMAND, bytes(0x01))
        port.queue.offer(BleWriteQueue.Kind.POLL, bytes(0x02))
        drain(port)
        assertEquals(listOf(0x01, 0x02), wheel.writes.map { it[0].toInt() })
        assertEquals(listOf(listOf(0x0a, 0x01), listOf(0x0a, 0x02)), port.emitted.map { e -> e.map { it.toInt() } })
        assertTrue(port.attempts.isEmpty())
        assertTrue(port.skippedFrames.isEmpty())
    }

    @Test
    fun aRealSimulatorAnswersAWriteThroughTheDrainExactlyAsItAnswersDirectly() {
        // Pass-through: what the drain emits is exactly what the simulator returned.
        val real = VirtualWheelRegistry.create("V14")!!
        real.reset()
        val returned = mutableListOf<ByteArray>()
        val recording = object : VirtualWheel by real {
            override fun onWrite(data: ByteArray) = real.onWrite(data).also { returned += it }
        }
        val port = FakePort()
        port.virtualWheel = recording
        val poll = InMotionV2Adapter().pollRealtime()
        port.queue.offer(BleWriteQueue.Kind.POLL, poll)
        drain(port)
        assertTrue(returned.isNotEmpty(), "the V14 simulator answers a realtime poll")
        assertEquals(returned.map { it.toList() }, port.emitted.map { it.toList() })
    }

    // --- no-data watchdog ---------------------------------------------------

    private var now = 1_000_000L
    private val timers = mutableListOf<Pair<Long, suspend () -> Unit>>()
    private val timerDelays = mutableListOf<Long>()
    private val watchdog = NoDataWatchdog(clock = { now }) { delay, block ->
        timerDelays += delay
        timers += (now + delay) to block
    }

    private fun advance(ms: Long) = runBlocking {
        val end = now + ms
        while (true) {
            val next = timers.filter { it.first <= end }.minByOrNull { it.first } ?: break
            timers.remove(next)
            now = next.first
            next.second()
        }
        now = end
    }

    @Test
    fun theWatchdogFiresExactlyAt15sWhenNoFrameArrived() {
        val at = watchdog.connected()
        assertEquals(now, at)
        var fired = 0
        watchdog.arm({ true }) { fired++ }
        assertEquals(listOf(15_000L), timerDelays)
        advance(14_999)
        assertEquals(0, fired)
        advance(1)
        assertEquals(1, fired)
        advance(60_000)
        assertEquals(1, fired)
    }

    @Test
    fun anyFrameKeepsTheLink() {
        watchdog.connected()
        var fired = 0
        watchdog.arm({ true }) { fired++ }
        advance(14_000)
        watchdog.frameArrived()
        advance(1_000)
        assertEquals(0, fired)
    }

    @Test
    fun aFrameFromBeforeTheConnectionDoesNotCount() {
        watchdog.frameArrived()
        advance(500)
        watchdog.connected()
        var fired = 0
        watchdog.arm({ true }) { fired++ }
        advance(15_000)
        assertEquals(1, fired)
    }

    @Test
    fun theWatchdogStandsDownForANewerConnection() {
        // The platforms capture their link (Android's gatt, the iPhone's
        // peripheral and connect time) and compare it when the timer runs.
        var link = 1
        watchdog.connected()
        val armedFor = link
        var fired = 0
        watchdog.arm({ link == armedFor }) { fired++ }
        advance(5_000)
        link = 2
        advance(10_000)
        assertEquals(0, fired)
    }

    @Test
    fun theWatchdogStandsDownWhenNoLongerConnected() {
        var connected = true
        watchdog.connected()
        var fired = 0
        watchdog.arm({ connected }) { fired++ }
        advance(3_000)
        connected = false
        advance(12_000)
        assertEquals(0, fired)
    }

    @Test
    fun theWatchdogRecordsTheTimes() {
        assertEquals(0L, watchdog.lastDataMs)
        assertEquals(0L, watchdog.connectedAtMs)
        watchdog.frameArrived()
        assertEquals(now, watchdog.lastDataMs)
        advance(10)
        watchdog.connected()
        assertEquals(now, watchdog.connectedAtMs)
    }
}
