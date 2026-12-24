package com.eried.eucplanet.share

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.eucstats.RiderProfile
import com.eried.eucplanet.data.model.ShareSettings
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.repository.PhoneLocation
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.store.DefaultUnits
import com.eried.eucplanet.data.store.SettingsStore
import com.eried.eucplanet.data.sync.MemoryDataStore
import com.eried.eucplanet.platform.JSONObject
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking

/**
 * The room protocol both phones run, over a fake socket, clock and timer:
 * what goes on the wire, how peers are read, aged and coloured, and when it
 * publishes and reconnects. An Android phone and an iPhone ride in one group
 * because both send and read exactly this.
 */
class LiveShareSessionTest {

    private class FakeSocket(val url: String, val listener: ShareSocket.Listener) : ShareSocket {
        val sent = mutableListOf<String>()
        val closes = mutableListOf<Pair<Int, String?>>()
        override fun send(text: String) { sent += text }
        override fun close(code: Int, reason: String?) { closes += code to reason }
        fun open() = listener.onOpen(this)
    }

    private class FakeSockets : ShareSocket.Factory {
        val opened = mutableListOf<FakeSocket>()
        var readable = true
        override fun open(url: String, listener: ShareSocket.Listener): ShareSocket? =
            if (!readable) null else FakeSocket(url, listener).also { opened += it }
    }

    /** Every sleep waits here until the test lets the pending ones run. */
    private class FakeTimer {
        val requested = mutableListOf<Long>()
        private val pending = mutableListOf<CompletableDeferred<Unit>>()
        suspend fun sleep(ms: Long) {
            requested += ms
            val d = CompletableDeferred<Unit>()
            pending += d
            d.await()
        }
        fun fire() {
            val now = pending.toList()
            pending.clear()
            now.forEach { it.complete(Unit) }
        }
    }

    private companion object {
        const val RIDER_ID = "3f2c9a51-7d1e-4b7a-9c55-0d8e4f6a2b13"
    }

    private val settings = SettingsRepository(SettingsStore(MemoryDataStore(), startingUnits = { DefaultUnits.METRIC }))
    private val sockets = FakeSockets()
    private val timer = FakeTimer()
    private var clock = 1_700_000_000_000L
    private var fix: PhoneLocation? = PhoneLocation(latitude = 0.0, longitude = 0.0)
    private var profile: RiderProfile? = null
    private val connection = MutableStateFlow(ConnectionState.DISCONNECTED)
    private val wheel = MutableStateFlow(WheelData())
    private var joins = 0

    // The test's coordinates are flat metres, so a move of 10.0 is 10 m.
    private val session = LiveShareSession(
        settingsRepository = settings,
        connectionState = connection,
        wheelData = wheel,
        sockets = sockets,
        location = { fix },
        loadRider = { profile?.let { LinkedRider(RIDER_ID, it) } },
        onJoin = { joins++ },
        dispatcher = Dispatchers.Unconfined,
        clock = { clock },
        sleep = { timer.sleep(it) },
        distanceM = { a, b, c, d -> sqrt((c - a) * (c - a) + (d - b) * (d - b)) },
    )

    private val myColor = PeerPalette.colorFor(PeerPalette.COLORS.size - 1)
    private fun identity(mode: IdentityMode = IdentityMode.SESSION, name: String = "Erwin", stats: Boolean = false) =
        Identity(mode, name, myColor, null, null, null, stats)

    private fun joined() = session.state.value as ShareState.Joined
    private fun keys(j: JSONObject) = j.keys().asSequence().toSet()

    private suspend fun myIdBytes(roomId: String): ByteArray {
        val secret = settings.get().share.deviceSecret
        assertTrue(secret.isNotBlank(), "joining keeps a device secret")
        return ShareCipher.hmacSha256(ShareCipher.unb64u(secret), roomId.encodeToByteArray())
    }

    private fun peerFrame(link: ShareLink, from: String, lat: Double, lng: Double, t: Long, key: ByteArray = link.key): String {
        val p = SharePayload(from, "Peer", IdentityMode.SESSION, "#000000", null, null, null, lat, lng, 90f, t, null)
        val ct = ShareCipher.encrypt(ShareCipher.deriveKey(key), link.roomId, p.toJson().encodeToByteArray())
        return JSONObject().put("from", from).put("ct", ShareCipher.b64u(ct)).toString()
    }

    private fun opened(): FakeSocket = sockets.opened.last().also { it.open() }

    @Test
    fun startOpensTheRoomAndPublishesTheSealedPosition() = runBlocking<Unit> {
        connection.value = ConnectionState.CONNECTED
        wheel.value = WheelData(speed = 21.5f, batteryPercent = 80, maxTemperature = 30f)
        fix = PhoneLocation(latitude = 59.9, longitude = 10.7, bearing = 45f, bearingKnown = true)
        val link = session.start(identity(IdentityMode.ANON, "Rider #1234", stats = true))

        val relay = ShareSettings.DEFAULT_RELAY_URL.trimEnd('/')
        assertEquals("$relay/ws/${link.roomId}", sockets.opened.single().url)
        assertEquals(1, joins)
        assertEquals(false, joined().connected)
        val idBytes = myIdBytes(link.roomId)
        assertEquals(LiveShareSession.anonymousName(idBytes), joined().me.name)
        assertEquals(IdentityMode.ANON.name, settings.get().share.lastIdentityMode)
        assertEquals(true, settings.get().share.shareStatsDefault)

        val s = opened()
        assertTrue(joined().connected)
        val frame = JSONObject(s.sent.single())
        assertEquals(setOf("from", "ct"), keys(frame))
        val myId = ShareCipher.b64u(idBytes.copyOf(9))
        assertEquals(myId, frame.getString("from"))

        val plain = ShareCipher.decrypt(ShareCipher.deriveKey(link.key), link.roomId, ShareCipher.unb64u(frame.getString("ct")))
        val inner = JSONObject(plain.decodeToString())
        assertEquals(setOf("v", "id", "name", "mode", "color", "lat", "lng", "heading", "t", "stats"), keys(inner))
        assertEquals(setOf("speedKmh", "batteryPct", "tempC"), keys(inner.getJSONObject("stats")))
        val p = assertNotNull(SharePayload.fromJson(plain.decodeToString()))
        assertEquals(myId, p.id)
        assertEquals(LiveShareSession.anonymousName(idBytes), p.name)
        assertEquals(myColor, p.color)
        assertEquals(59.9, p.lat)
        assertEquals(10.7, p.lng)
        assertEquals(45f, p.heading)
        assertEquals(clock, p.t)
        assertEquals(ShareStats(21.5f, 80, 30f), p.stats)
    }

    @Test
    fun noWheelMeansNoStatsAndNoBearingMeansNoHeading() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity(stats = true))
        val s = opened()
        val link = joined().link
        val ct = JSONObject(s.sent.single()).getString("ct")
        val plain = ShareCipher.decrypt(ShareCipher.deriveKey(link.key), link.roomId, ShareCipher.unb64u(ct)).decodeToString()
        assertEquals(setOf("v", "id", "name", "mode", "color", "lat", "lng", "t"), keys(JSONObject(plain)))
    }

    @Test
    fun theSamePhoneHasTheSameIdInTheSameRoom() = runBlocking<Unit> {
        val link = ShareLinks.newLink()
        session.join(link, identity())
        val first = JSONObject(opened().sent.single()).getString("from")
        session.join(link, identity())
        val second = JSONObject(opened().sent.single()).getString("from")
        assertEquals(first, second)
        session.join(ShareLinks.newLink(), identity())
        val elsewhere = JSONObject(opened().sent.single()).getString("from")
        assertTrue(elsewhere != first)
    }

    @Test
    fun leaveSendsTheLeaveFrameAndClosesNormally() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        val myId = JSONObject(s.sent.single()).getString("from")
        session.leave()
        val leave = JSONObject(s.sent.last())
        assertEquals(setOf("type", "from"), keys(leave))
        assertEquals("leave", leave.getString("type"))
        assertEquals(myId, leave.getString("from"))
        assertEquals<List<Pair<Int, String?>>>(listOf(1000 to "leave"), s.closes)
        assertEquals(ShareState.Idle, session.state.value)
        // The relay's close after a leave is not a reason to come back.
        s.listener.onClosed()
        timer.fire()
        assertEquals(1, sockets.opened.size)
    }

    @Test
    fun aPeerFrameIsDecryptedWithTrailColourAndSeenAt() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        val link = joined().link
        // The relay's replay of a rider's last frame is dated by its own stamp.
        s.listener.onMessage(peerFrame(link, "peerA", 1.0, 2.0, clock - 30_000))
        val a = assertNotNull(joined().peers["peerA"])
        assertEquals(1.0, a.last.lat)
        assertEquals(2.0, a.last.lng)
        assertEquals(90f, a.last.heading)
        assertEquals(PeerPalette.colorFor(0), a.last.color)
        assertEquals(clock - 30_000, a.lastSeenMs)
        assertEquals(Freshness.STALE, a.freshness)
        assertEquals(false, a.left)
        assertEquals(1, a.trail.size())
        assertEquals(5 * 60_000L, a.trail.maxAgeMs)

        // Every later frame just arrived, and grows the same trail.
        clock += 1_000
        s.listener.onMessage(peerFrame(link, "peerA", 1.5, 2.5, clock - 500))
        val a2 = joined().peers.getValue("peerA")
        assertEquals(clock, a2.lastSeenMs)
        assertEquals(Freshness.FRESH, a2.freshness)
        assertEquals(2, a2.trail.size())
        assertEquals(PeerPalette.colorFor(0), a2.last.color)

        // The next rider in takes the next colour.
        s.listener.onMessage(peerFrame(link, "peerB", 3.0, 4.0, clock))
        assertEquals(PeerPalette.colorFor(1), joined().peers.getValue("peerB").last.color)
    }

    @Test
    fun aStampFromTheFutureIsDatedNow() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        s.listener.onMessage(peerFrame(joined().link, "peerA", 1.0, 2.0, clock + 60_000))
        assertEquals(clock, joined().peers.getValue("peerA").lastSeenMs)
    }

    @Test
    fun aFrameWithABadCiphertextIsIgnored() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        val link = joined().link
        val good = JSONObject(peerFrame(link, "peerA", 1.0, 2.0, clock))
        val ct = good.getString("ct")
        val flipped = ct.dropLast(1) + (if (ct.last() == 'A') 'B' else 'A')
        s.listener.onMessage(JSONObject().put("from", "peerA").put("ct", flipped).toString())
        s.listener.onMessage(JSONObject().put("from", "peerA").put("ct", "not base64 !").toString())
        s.listener.onMessage(peerFrame(link, "peerA", 1.0, 2.0, clock, key = ByteArray(16)))
        s.listener.onMessage("not json")
        assertTrue(joined().peers.isEmpty())
        // A bad frame takes no colour: the first good one is still peer 0.
        s.listener.onMessage(good.toString())
        assertEquals(PeerPalette.colorFor(0), joined().peers.getValue("peerA").last.color)
    }

    @Test
    fun ourOwnFrameEchoedBackIsIgnored() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        s.listener.onMessage(s.sent.single())
        assertTrue(joined().peers.isEmpty())
    }

    @Test
    fun leftAndPeersFramesMarkAndAgeRiders() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        val link = joined().link
        s.listener.onMessage(peerFrame(link, "peerA", 1.0, 2.0, clock))
        s.listener.onMessage(peerFrame(link, "peerB", 1.0, 2.0, clock))
        s.listener.onMessage(JSONObject().put("type", "peers").put("seen", JSONObject().put("peerA", 20)).toString())
        assertEquals(Freshness.STALE, joined().peers.getValue("peerA").freshness)
        assertEquals(Freshness.FRESH, joined().peers.getValue("peerB").freshness)
        s.listener.onMessage(JSONObject().put("type", "left").put("from", "peerB").toString())
        assertTrue(joined().peers.getValue("peerB").left)
        assertEquals(false, joined().peers.getValue("peerA").left)
    }

    @Test
    fun ageTickDropsALeftRiderOnlyOnceTheTrailHasFaded() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        val link = joined().link
        s.listener.onMessage(peerFrame(link, "gone", 1.0, 2.0, clock))
        s.listener.onMessage(peerFrame(link, "quiet", 1.0, 2.0, clock))
        s.listener.onMessage(JSONObject().put("type", "left").put("from", "gone").toString())
        val seen = clock

        clock = seen + Staleness.FRESH_MS
        session.ageTick()
        assertEquals(clock, joined().nowMs)
        assertEquals(Freshness.STALE, joined().peers.getValue("quiet").freshness)

        clock = seen + Staleness.STALE_MS
        session.ageTick()
        assertEquals(Freshness.LOST, joined().peers.getValue("quiet").freshness)

        // The default trail is 5 minutes: kept at exactly that, gone just after.
        clock = seen + 5 * 60_000L
        session.ageTick()
        assertTrue("gone" in joined().peers)
        clock += 1
        session.ageTick()
        assertTrue("gone" !in joined().peers)
        // A rider who only went silent stays, greyed.
        assertEquals(Freshness.LOST, joined().peers.getValue("quiet").freshness)
    }

    @Test
    fun publishTickSendsEveryThreeSecondsOrAfterTenMetres() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        assertEquals(1, s.sent.size)

        clock += 2_999
        session.publishTick()
        assertEquals(1, s.sent.size)
        clock += 1
        session.publishTick()
        assertEquals(2, s.sent.size)

        // 9.9 m is not enough to go early, 10 m is.
        clock += 1_000
        fix = PhoneLocation(latitude = 9.9, longitude = 0.0)
        session.publishTick()
        assertEquals(2, s.sent.size)
        fix = PhoneLocation(latitude = 10.0, longitude = 0.0)
        session.publishTick()
        assertEquals(3, s.sent.size)

        // No fix, nothing to say.
        clock += 10_000
        fix = null
        session.publishTick()
        assertEquals(3, s.sent.size)
    }

    @Test
    fun nothingIsPublishedBeforeTheSocketOpens() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        session.publishTick()
        assertTrue(sockets.opened.single().sent.isEmpty())
    }

    @Test
    fun theHeartbeatPublishesEveryThreeSeconds() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val s = opened()
        assertEquals(listOf(3_000L), timer.requested)
        clock += 3_000
        timer.fire()
        assertEquals(2, s.sent.size)
        assertEquals(listOf(3_000L, 3_000L), timer.requested)
        clock += 3_000
        timer.fire()
        assertEquals(3, s.sent.size)
        // Leaving stops the beat.
        session.leave()
        clock += 3_000
        timer.fire()
        assertEquals(3, s.sent.count { JSONObject(it).has("ct") })
    }

    @Test
    fun aSocketFailureReconnectsToTheSameRoomAfterThreeSeconds() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val first = opened()
        val myId = JSONObject(first.sent.single()).getString("from")
        val link = joined().link
        timer.requested.clear()

        first.listener.onFailure("reset by peer")
        assertEquals(false, joined().connected)
        assertEquals("reset by peer", joined().error)
        // The heartbeat's next beat and the one fixed 3 s retry, no growing backoff.
        assertEquals(listOf(3_000L), timer.requested)
        assertEquals(1, sockets.opened.size)

        timer.fire()
        assertEquals(2, sockets.opened.size)
        assertEquals(first.url, sockets.opened.last().url)
        val second = opened()
        assertTrue(joined().connected)
        assertNull(joined().error)
        assertEquals(link, joined().link)
        val frame = JSONObject(second.sent.single())
        assertEquals(myId, frame.getString("from"))

        // The old socket's late news changes nothing.
        first.listener.onFailure("late")
        first.listener.onMessage(peerFrame(link, "peerA", 1.0, 2.0, clock))
        assertTrue(joined().connected)
        assertTrue(joined().peers.isEmpty())
    }

    @Test
    fun aRelayCloseReconnectsButAFullRoomDoesNot() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val first = opened()
        first.listener.onPeerClose(1001)
        first.listener.onClosed()
        assertEquals(false, joined().connected)
        timer.fire()
        assertEquals(2, sockets.opened.size)

        val second = opened()
        second.listener.onPeerClose(LiveShare.CLOSE_ROOM_FULL)
        assertEquals(LiveShare.ERR_ROOM_FULL, joined().error)
        second.listener.onClosed()
        assertEquals(false, joined().connected)
        timer.fire()
        timer.fire()
        assertEquals(2, sockets.opened.size)
        assertEquals(LiveShare.ERR_ROOM_FULL, joined().error)
    }

    @Test
    fun aLeftoverSocketIsShutWhenItOpens() = runBlocking<Unit> {
        session.join(ShareLinks.newLink(), identity())
        val old = sockets.opened.single()
        session.join(ShareLinks.newLink(), identity())
        // Switching rooms said goodbye on the old socket; opening late it is shut, not used.
        old.open()
        assertEquals<List<Pair<Int, String?>>>(listOf(1000 to "leave", 1000 to "superseded"), old.closes)
        assertTrue(old.sent.none { JSONObject(it).has("ct") })
        assertEquals(false, joined().connected)
    }

    @Test
    fun aRelayUrlThePhoneCannotReadIsShownAsAnError() = runBlocking<Unit> {
        sockets.readable = false
        session.join(ShareLinks.newLink(), identity())
        assertEquals(LiveShareSession.ERR_BAD_RELAY_URL, joined().error)
        assertEquals(false, joined().connected)
        assertTrue(sockets.opened.isEmpty())
    }

    @Test
    fun theProfileIdentityFallsBackToTheSessionName() = runBlocking<Unit> {
        assertEquals(identity(IdentityMode.SESSION, "Crew"), session.identityFor(IdentityMode.PROFILE, "Crew", false))
        assertEquals("Rider", session.identityFor(IdentityMode.SESSION, " ", false).name)
        profile = RiderProfile("Ace", "NO", true, "https://a/b.png", null, null, null)
        assertEquals(
            Identity(IdentityMode.PROFILE, "Ace", myColor, null, "https://a/b.png", "NO", true),
            session.identityFor(IdentityMode.PROFILE, "Crew", true),
        )
        assertTrue(session.identityFor(IdentityMode.ANON, "", false).name.matches(Regex("Rider #\\d{4}")))
    }

    /**
     * The rider's id alone changes, exports and deletes their leaderboard
     * profile. The first picture address had it in the path, and every group
     * ride handed it to everyone in the group.
     */
    @Test
    fun theRiderIdNeverReachesTheGroup() = runBlocking<Unit> {
        profile = RiderProfile("Ace", "NO", true, "https://a/api/v1/riders/$RIDER_ID/avatar", null, null, null)
        val me = session.identityFor(IdentityMode.PROFILE, "Crew", false)
        assertEquals(Identity(IdentityMode.PROFILE, "Ace", myColor, null, null, "NO", false), me)

        val link = session.start(me)
        val frame = JSONObject(opened().sent.single())
        val plain = ShareCipher.decrypt(ShareCipher.deriveKey(link.key), link.roomId, ShareCipher.unb64u(frame.getString("ct")))
            .decodeToString()
        assertTrue("Ace" in plain)
        assertTrue(!plain.contains(RIDER_ID, ignoreCase = true), plain)
    }

    @Test
    fun aPublicPictureAddressStillReachesTheGroup() = runBlocking<Unit> {
        val public = "https://a/api/v1/riders/p7Qz/avatar"
        profile = RiderProfile("Ace", null, true, public, null, null, null)
        assertEquals(public, session.identityFor(IdentityMode.PROFILE, "Crew", false).avatarUrl)
    }

    @Test
    fun anonymousNameComesFromTheFirstTwoIdBytes() {
        assertEquals("Rider #1000", LiveShareSession.anonymousName(byteArrayOf(0, 0)))
        assertEquals("Rider #${1000 + 0xFFFF % 9000}", LiveShareSession.anonymousName(byteArrayOf(-1, -1)))
        assertEquals("Rider #${1000 + 0x0102 % 9000}", LiveShareSession.anonymousName(byteArrayOf(1, 2)))
    }

    @Test
    fun publishingTimingsAreUnchanged() {
        assertEquals(3_000L, LiveShareSession.PUBLISH_INTERVAL_MS)
        assertEquals(10.0, LiveShareSession.PUBLISH_MOVE_M)
        assertEquals(3_000L, LiveShareSession.RECONNECT_DELAY_MS)
        assertEquals(1000, LiveShareSession.NORMAL_CLOSURE)
    }
}
