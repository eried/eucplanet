package com.eried.eucplanet.share

import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.data.eucstats.RiderProfile
import com.eried.eucplanet.data.model.WheelData
import com.eried.eucplanet.data.repository.PhoneLocation
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.platform.JSONObject
import com.eried.eucplanet.platform.System
import com.eried.eucplanet.platform.distanceAndBearing
import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The leaderboard rider linked on this phone. [storeId] is a secret: on its
 * own it changes, exports and deletes the profile, so it never leaves the
 * phone for anyone but the leaderboard.
 */
class LinkedRider(private val storeId: String, val profile: RiderProfile) {
    /**
     * The picture address other riders may get: none when it holds the rider's
     * id. Until December 2026 the only address was /riders/<id>/avatar, and
     * every group ride handed the id to everyone in it. Without a picture the
     * group shows the rider's initial on their colour.
     */
    val pictureForOthers: String? =
        profile.avatarUrl?.takeUnless { storeId.isBlank() || it.contains(storeId, ignoreCase = true) }
}

/**
 * The live location share, one room protocol for both phones: the relay's
 * WebSocket ([ShareSocket], whatever the phone opens it with), each position
 * sealed with [ShareCipher], published every 3 s or 10 m, peers aged and
 * coloured in arrival order. An iPhone and an Android phone ride in one group.
 *
 * Android's ShareSession and the iPhone's IosShareSession only hand in what
 * differs: the socket, the GPS fix, the linked profile, what joining wakes up
 * ([onJoin]: the foreground service, or the iPhone's GPS) and the dispatcher.
 * [clock], [sleep] and [distanceM] are there for the tests.
 */
open class LiveShareSession(
    private val settingsRepository: SettingsRepository,
    private val connectionState: StateFlow<ConnectionState>,
    private val wheelData: StateFlow<WheelData>,
    private val sockets: ShareSocket.Factory,
    /** The phone's own fix, or null while it has none. */
    private val location: () -> PhoneLocation?,
    /** The linked leaderboard rider, or null when none is linked or it cannot be read. */
    private val loadRider: suspend () -> LinkedRider?,
    /** Runs on every join, before the choice is saved. */
    private val onJoin: () -> Unit,
    dispatcher: CoroutineDispatcher,
    /** Runs when a current socket opens, before the state says connected. */
    private val onConnected: () -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val distanceM: (Double, Double, Double, Double) -> Double =
        { a, b, c, d -> distanceAndBearing(a, b, c, d)[0].toDouble() },
) : LiveShare {

    /** Ordinal of the group dialog's last tab, kept for the process lifetime
     *  only (a UI convenience the navigator reads back on reopen). */
    @Volatile override var groupTabOrdinal: Int = 0

    protected val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** The trail length in ms, mirrored from settings so the once-a-second age
     *  tick never blocks on a settings read. Starts at the setting's default. */
    @Volatile private var trailMsCached: Long = 5 * 60_000L

    init {
        scope.launch {
            settingsRepository.settings
                .map { it.share.trailMinutes }
                .distinctUntilChanged()
                .collect { trailMsCached = it * 60_000L }
        }
    }

    private val _state = MutableStateFlow<ShareState>(ShareState.Idle)
    override val state: StateFlow<ShareState> = _state.asStateFlow()

    /**
     * True while the rider is in a group, as a plain boolean the rest of the
     * app can watch without knowing what a [ShareState] is.
     *
     * The GPS tier reads this to stay at 1 Hz while sharing. It is a separate
     * flow rather than a mapped [state] on purpose: [state] re-emits every
     * second (the age tick) and carries peer maps, and the tier only ever
     * cares whether the room is joined. The stateIn conflates that down to
     * the two transitions that matter.
     */
    val sharing: StateFlow<Boolean> = _state
        .map { it is ShareState.Joined }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * The stats block this rider is publishing right now, or null when nothing
     * real is going out: the toggle is off, no wheel is connected, or there is
     * no room to publish into. Exactly what [publishTick] would put on the wire,
     * from the same two sources, so the rider's own row in the group view shows
     * what the group is being told rather than a hopeful copy of it.
     *
     * WhileSubscribed rather than Eagerly: wheelData ticks several times a
     * second while riding, and the only reader is inside the group dialog, so
     * the combine runs while that dialog is on screen and not before.
     */
    override val myStats: StateFlow<ShareStats?> = combine(
        _state, connectionState, wheelData,
    ) { st, connection, wheel ->
        val me = (st as? ShareState.Joined)?.me ?: return@combine null
        shareStatsOf(
            shareStats = me.shareStats,
            wheelConnected = connection == ConnectionState.CONNECTED,
            wheel = wheel,
        )
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private var socket: ShareSocket? = null
    private var key: ByteArray? = null
    /** This phone's sender id in the current room: HMAC(deviceSecret, roomId),
     *  so a rejoin from the same phone replaces its own ghost, and no two rooms
     *  share an id. Set on every join; the random start is only a placeholder. */
    @Volatile private var myId: String = ShareCipher.b64u(ShareCipher.randomBytes(8))
    private var lastPubMs = 0L
    private var lastLat = Double.NaN
    private var lastLng = Double.NaN
    /** Written from the socket's thread as peers arrive and cleared from
     *  whatever thread calls [leave] (the UI's), so it is only touched under
     *  [colorLock]. */
    private val colorByPeer = HashMap<String, String>()
    private val colorLock = SynchronizedObject()
    private val publishLock = SynchronizedObject()
    private var closing = false
    /** Bumped on every connect and on leave. A socket whose generation is no
     *  longer the current one is a leftover: its callbacks are ignored, so a
     *  dying socket from the room the rider just left cannot take over
     *  [socket] and send this rider's position to the wrong room. */
    private var connectGen = 0
    /** Heartbeat that keeps publishing while joined. See [startHeartbeat]. */
    private var heartbeat: Job? = null

    private suspend fun senderIdFor(roomId: String): ByteArray {
        var secret = settingsRepository.get().share.deviceSecret
        if (secret.isBlank()) {
            secret = ShareCipher.b64u(ShareCipher.randomBytes(16))
            settingsRepository.update { it.copy(share = it.share.copy(deviceSecret = secret)) }
        }
        return ShareCipher.hmacSha256(ShareCipher.unb64u(secret), roomId.encodeToByteArray())
    }

    /** The identity last picked in the group dialog, as Android's ShareSession resolved it. */
    suspend fun resolveDefaultIdentity(): Identity {
        val s = settingsRepository.get()
        val mode = runCatching { IdentityMode.valueOf(s.share.lastIdentityMode) }.getOrDefault(IdentityMode.ANON)
        return identityFor(mode, s.share.lastSessionName, s.share.shareStatsDefault)
    }

    /**
     * Build the identity the group sees.
     *
     * The payload's `icon` stays null for every mode, the navigator's
     * customized rider marker included. That marker is a base64 PNG data URL
     * held on this phone, tens of kilobytes of it, and the payload is re-sent
     * every three seconds: putting it on the wire would multiply each rider's
     * traffic by orders of magnitude to redraw a dot. Friends see the palette
     * dot (or the profile avatar, a real https URL, see
     * [LinkedRider.pictureForOthers]).
     */
    override suspend fun identityFor(mode: IdentityMode, sessionName: String, shareStats: Boolean): Identity {
        // The local rider is never a peer and must not consume an index from
        // the arrival-order sequence peers are colored from (see PeerPalette).
        // It always takes the last palette entry, yellow, so peer index 0
        // never collides with "me" on this screen.
        val myColor = PeerPalette.colorFor(PeerPalette.COLORS.size - 1)
        return when (mode) {
            IdentityMode.ANON -> Identity(mode, "Rider #${(1000..9999).random()}", myColor, null, null, null, shareStats)
            IdentityMode.SESSION -> Identity(mode, sessionName.ifBlank { "Rider" }, myColor, null, null, null, shareStats)
            IdentityMode.PROFILE -> {
                val rider = loadRider()
                if (rider == null) identityFor(IdentityMode.SESSION, sessionName, shareStats)
                else with(rider.profile) {
                    Identity(mode, displayName ?: "Rider", myColor, null, rider.pictureForOthers, flag, shareStats)
                }
            }
        }
    }

    /** Create a new room and join it as the first rider. */
    override suspend fun start(identity: Identity): ShareLink {
        val link = ShareLinks.newLink()
        join(link, identity)
        return link
    }

    /** Join [link] as [identity]. */
    override suspend fun join(link: ShareLink, identity: Identity) {
        closeSocket()
        closing = false
        key = ShareCipher.deriveKey(link.key)
        val idBytes = senderIdFor(link.roomId)
        myId = ShareCipher.b64u(idBytes.copyOf(9))
        val me = if (identity.mode == IdentityMode.ANON) identity.copy(name = anonymousName(idBytes)) else identity
        onJoin()
        // How the rider chose to appear is remembered for the next group, the
        // stats toggle included: re-picking it every time was the one part of
        // the identity the dialog kept forgetting.
        settingsRepository.update {
            it.copy(share = it.share.copy(
                lastIdentityMode = identity.mode.name,
                shareStatsDefault = identity.shareStats,
                lastSessionName = if (identity.mode == IdentityMode.SESSION) identity.name else it.share.lastSessionName,
            ))
        }
        _state.value = ShareState.Joined(link, me, emptyMap(), connected = false, error = null)
        connect(link)
        startHeartbeat()
    }

    private suspend fun connect(link: ShareLink) {
        val gen = ++connectGen
        val relay = settingsRepository.get().share.relayUrl.trimEnd('/')
        // A url the phone cannot read leaves the last socket where it was.
        socket = sockets.open("$relay/ws/${link.roomId}", listenerFor(gen, link)) ?: run {
            update { it.copy(connected = false, error = ERR_BAD_RELAY_URL) }
            return
        }
    }

    private fun listenerFor(gen: Int, link: ShareLink) = object : ShareSocket.Listener {
        override fun onOpen(socket: ShareSocket) {
            // A socket that opened after the rider moved on belongs to the
            // room they left. Shut it rather than let it publish there.
            if (gen != connectGen) { socket.close(NORMAL_CLOSURE, "superseded"); return }
            onConnected()
            update { it.copy(connected = true, error = null) }
            lastPubMs = 0L
            publishTick()
        }

        override fun onMessage(text: String) { if (gen == connectGen) onFrame(text) }

        /** A relay redeploy, an nginx reload, or a 1013 for a room that is already full. */
        override fun onPeerClose(code: Int) {
            if (gen != connectGen) return
            if (code == LiveShare.CLOSE_ROOM_FULL) update { it.copy(connected = false, error = LiveShare.ERR_ROOM_FULL) }
        }

        override fun onClosed() {
            if (gen != connectGen) return
            // A full room is not a transient fault: retrying every 3 s would
            // hammer the relay for a seat that is not coming free on its own.
            // The rider is told, and reconnecting is left to them.
            val roomFull = (_state.value as? ShareState.Joined)?.error == LiveShare.ERR_ROOM_FULL
            update { it.copy(connected = false) }
            if (!closing && !roomFull) scheduleReconnect(link)
        }

        override fun onFailure(message: String?) {
            if (gen != connectGen) return
            update { it.copy(connected = false, error = message) }
            scheduleReconnect(link)
        }
    }

    private fun scheduleReconnect(link: ShareLink) {
        if (closing) return
        val gen = connectGen
        scope.launch {
            sleep(RECONNECT_DELAY_MS)
            // Anything that happened in the meantime - a leave, a different room,
            // a newer socket - wins over a retry that was already in flight.
            if (closing || gen != connectGen) return@launch
            val st = _state.value as? ShareState.Joined ?: return@launch
            if (st.link.roomId != link.roomId) return@launch
            connect(link)
        }
    }

    private fun onFrame(text: String) {
        val j = runCatching { JSONObject(text) }.getOrNull() ?: return
        val now = clock()
        when {
            j.has("ct") -> {
                val from = j.optString("from")
                if (from == myId) return
                val k = key ?: return
                val roomId = (state.value as? ShareState.Joined)?.link?.roomId ?: return
                val plain = runCatching { ShareCipher.decrypt(k, roomId, ShareCipher.unb64u(j.getString("ct"))) }
                    .getOrNull() ?: return
                val p = SharePayload.fromJson(plain.decodeToString()) ?: return
                // Hoisted out of the update{} lambda: a CAS retry re-runs f, and
                // trail.add / getOrPut are not idempotent, so they must run exactly
                // once regardless of how many times the CAS loop retries.
                val prev = (_state.value as? ShareState.Joined)?.peers?.get(from)
                val trail = prev?.trail ?: Trail(trailMsCached)
                trail.add(p.lat, p.lng, p.t)
                // First foreign peer observed gets index 0 (matches the web
                // viewer), second gets 1, and so on; colorByPeer.size at the
                // moment a new "from" is inserted IS that arrival index.
                val color = synchronized(colorLock) {
                    colorByPeer.getOrPut(from) { PeerPalette.colorFor(colorByPeer.size) }
                }
                // The relay hands a client that just connected each rider's last
                // payload, which can be minutes old. A rider's FIRST frame is
                // therefore dated by their own stamp, so someone who stopped
                // riding long ago is not drawn live at a stale spot. Every later
                // frame really did just arrive, and a stamp from the future (a
                // wrong sender clock) falls back to now.
                val seenAt = if (prev == null && p.t in 1..now) p.t else now
                update { st ->
                    st.copy(peers = st.peers + (from to PeerState(
                        p.copy(color = color), seenAt, trail, Staleness.of(now - seenAt), false,
                    )))
                }
            }
            j.optString("type") == "left" -> update { st ->
                st.copy(peers = st.peers.mapValues { (id, ps) -> if (id == j.optString("from")) ps.copy(left = true) else ps })
            }
            j.optString("type") == "peers" -> {
                val seen = j.optJSONObject("seen") ?: return
                update { st ->
                    st.copy(peers = st.peers.mapValues { (id, ps) ->
                        val ageMs = if (seen.has(id)) seen.optLong(id) * 1000L else (now - ps.lastSeenMs)
                        ps.copy(freshness = Staleness.of(maxOf(ageMs, now - ps.lastSeenMs)))
                    })
                }
            }
        }
    }

    /**
     * Re-classify freshness from the local clock; call from a UI ticker every
     * second. [ShareState.Joined.nowMs] is always advanced, not just the
     * freshness: once a peer has settled into STALE the re-classified peer map
     * is equal to the old one, the CAS write is a no-op, and no collector ever
     * hears the tick. Carrying the tick's clock in the state makes every
     * second a real emission, which is what keeps "15 s ago" counting up
     * instead of freezing until the peer goes LOST.
     */
    override fun ageTick() {
        val now = clock()
        // A rider who said they left stays greyed only while their trail
        // is still fading; after that there is nothing left to show, and an
        // anonymous rider who rejoins under a new id would otherwise pile up
        // orphans for the whole ride.
        val trailMs = trailMsCached
        update { st ->
            st.copy(
                nowMs = now,
                peers = st.peers
                    // A rider who went silent stays as a greyed last known
                    // position (a fall, a dead battery): worth seeing. Only a
                    // rider who said they left fades out with their trail.
                    .filterValues { ps -> !(ps.left && now - ps.lastSeenMs > trailMs) }
                    .mapValues { (_, ps) -> ps.copy(freshness = Staleness.of(now - ps.lastSeenMs)) },
            )
        }
    }

    /**
     * Keeps the rider on the map while they are joined.
     *
     * Publishing used to ride only on the wheel's telemetry, so a rider
     * sharing without a wheel connected froze on everyone else's map and aged
     * out to "lost", while their own app still said Connected. Location
     * sharing is about the phone's position, so it gets its own beat and
     * telemetry only makes a publish sooner.
     */
    private fun startHeartbeat() {
        heartbeat?.cancel()
        heartbeat = scope.launch {
            while (true) {
                sleep(PUBLISH_INTERVAL_MS)
                publishTick()
            }
        }
    }

    /** Called on every telemetry tick and by the heartbeat. Publishes at
     *  most every 3 s or on >10 m. Locked: the wheel thread, the socket
     *  thread and the heartbeat all reach it. */
    fun publishTick() {
        synchronized(publishLock) { publishLocked() }
    }

    private fun publishLocked() {
        val st = _state.value as? ShareState.Joined ?: return
        val sock = socket ?: return
        if (!st.connected) return
        val loc = location() ?: return
        val now = clock()
        val moved = if (lastLat.isNaN()) Double.MAX_VALUE else distanceM(lastLat, lastLng, loc.latitude, loc.longitude)
        if (now - lastPubMs < PUBLISH_INTERVAL_MS && moved < PUBLISH_MOVE_M) return
        // The same connection the dashboard reads: no wheel, no stats, however
        // the rider set the toggle.
        val stats = shareStatsOf(
            shareStats = st.me.shareStats,
            wheelConnected = connectionState.value == ConnectionState.CONNECTED,
            wheel = wheelData.value,
        )
        val payload = SharePayload(
            myId, st.me.name, st.me.mode, st.me.color, st.me.icon, st.me.avatarUrl, st.me.flag,
            loc.latitude, loc.longitude, if (loc.hasBearing()) loc.bearing else null, now, stats,
        )
        val k = key ?: return
        val ct = ShareCipher.b64u(ShareCipher.encrypt(k, st.link.roomId, payload.toJson().encodeToByteArray()))
        sock.send(JSONObject().put("from", myId).put("ct", ct).toString())
        lastPubMs = now
        lastLat = loc.latitude
        lastLng = loc.longitude
    }

    /**
     * The rider walks out. Nothing is remembered: the relay drops a room a
     * short while after its last socket closes, and every member holds the
     * full link, so a rider who wants back in is handed the QR or the link by
     * someone still in the ride. There is no creator role to come back to.
     */
    override fun leave() {
        closeSocket()
    }

    /** Tear the socket down. Switching rooms goes through here too; it is the
     *  same teardown, only the rider tapping Leave is a leave. */
    private fun closeSocket() {
        closing = true
        connectGen++
        heartbeat?.cancel()
        heartbeat = null
        socket?.let { s ->
            s.send(JSONObject().put("type", "leave").put("from", myId).toString())
            s.close(NORMAL_CLOSURE, "leave")
        }
        socket = null
        key = null
        synchronized(colorLock) { colorByPeer.clear() }
        lastLat = Double.NaN
        _state.value = ShareState.Idle
    }

    /** Atomic read-modify-write on the Joined state (CAS loop). Safe from the
     *  socket's thread and the UI ticker concurrently. No-op when Idle. */
    private inline fun update(f: (ShareState.Joined) -> ShareState.Joined) {
        while (true) {
            val prev = _state.value as? ShareState.Joined ?: return
            val next = f(prev)
            if (_state.compareAndSet(prev, next)) return
        }
    }

    companion object {
        const val PUBLISH_INTERVAL_MS = 3_000L
        const val PUBLISH_MOVE_M = 10.0
        /** A dropped socket is retried after this long, every time, with no growing backoff. */
        const val RECONNECT_DELAY_MS = 3_000L
        const val NORMAL_CLOSURE = 1000
        /** [ShareState.Joined.error] when the phone cannot read the relay's url (the iPhone's check). */
        const val ERR_BAD_RELAY_URL = "bad relay url"

        /** "Rider #NNNN" from this phone's sender id in the room: the same phone keeps the same
         *  number in the same room across rejoins. */
        fun anonymousName(idBytes: ByteArray): String {
            val v = ((idBytes[0].toInt() and 0xFF) shl 8) or (idBytes[1].toInt() and 0xFF)
            return "Rider #${1000 + v % 9000}"
        }
    }
}
