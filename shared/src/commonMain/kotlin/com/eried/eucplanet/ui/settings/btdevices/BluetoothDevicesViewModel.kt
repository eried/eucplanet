package com.eried.eucplanet.ui.settings.btdevices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.eried.eucplanet.ble.ConnectionState
import com.eried.eucplanet.ble.WheelFamily
import com.eried.eucplanet.ble.WheelLink
import com.eried.eucplanet.ble.gps.ExternalGpsLink
import com.eried.eucplanet.ble.radar.RadarLink
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.service.hud.engo.EngoGlasses
import com.eried.eucplanet.tpms.TpmsRepository
import com.eried.eucplanet.ui.scan.ScanPlatform
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Bluetooth devices in Advanced: the wheels this phone connected and the
 * accessories it links, with their live state, and the wheel actions
 * (Connect, Connect as, Forget).
 */
class BluetoothDevicesViewModel(
    private val settingsRepository: SettingsRepository,
    private val wheelLink: WheelLink,
    private val scanPlatform: ScanPlatform,
    private val tpms: TpmsRepository,
    radar: RadarLink,
    gps: ExternalGpsLink,
    engo: EngoGlasses,
    private val nearbyBluetooth: NearbyBluetooth,
    private val wheelAdapter: com.eried.eucplanet.ble.WheelAdapter,
    private val radarRepository: com.eried.eucplanet.data.repository.RadarRepository,
    private val gpsRepository: com.eried.eucplanet.data.repository.ExternalGpsRepository,
    private val flicPairing: com.eried.eucplanet.flic.FlicPairing,
    private val tripDao: com.eried.eucplanet.data.db.TripDao,
    private val wheelProfileDao: com.eried.eucplanet.data.db.WheelProfileDao,
) : ViewModel() {

    /** Live tyre cap readings, for a cap's details. */
    val tyreSensors: StateFlow<List<TpmsRepository.SensorState>> = tpms.sensors

    /** The radar's own battery, when it reports one. */
    val radarBattery: StateFlow<Int?> = radarRepository.currentFrame
        .map { it?.batteryPercent }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** The GPS box's accuracy in metres, while it sends fixes. */
    val gpsAccuracyM: StateFlow<Float?> = gpsRepository.currentSample
        .map { s -> s?.accuracyMeters?.takeIf { it > 0f } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** A wheel's ride history from the saved trips, and its profile (cells, capacity). */
    suspend fun wheelInfo(address: String, name: String?): Pair<BtWheelHistory, com.eried.eucplanet.data.model.WheelProfile?> {
        val history = wheelHistory(tripDao.observeAll().first(), address, name)
        val profile = name?.let { runCatching { wheelProfileDao.getByName(it) }.getOrNull() }
        return history to profile
    }

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    /** Each listed wheel's model as its saved trips recorded it, by address. */
    val wheelModels: StateFlow<Map<String, String>> = combine(tripDao.observeAll(), settings) { trips, s ->
        knownWheelsOf(s).mapNotNull { w -> wheelHistory(trips, w.address, w.name).model?.let { w.address to it } }.toMap()
    }
        .distinctUntilChanged()
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val links: StateFlow<BtLinks> = combine(
        combine(wheelLink.connectionState, wheelLink.connectedAddress) { st, a ->
            a.takeIf { st == ConnectionState.CONNECTED }
        },
        radar.connectionState,
        gps.connectionState,
        engo.state,
        tpms.sensors,
    ) { wheel, r, g, e, caps ->
        val now = com.eried.eucplanet.platform.System.currentTimeMillis()
        BtLinks(
            wheelAddress = wheel,
            radarConnected = r == ConnectionState.CONNECTED,
            gpsConnected = g == ConnectionState.CONNECTED,
            engoConnected = e == EngoGlasses.State.CONNECTED,
            capsHeard = caps.filter { now - it.atMs < CAP_FRESH_MS }
                .associate { it.address to (it.batteryPercent?.let { p -> "$p%" } ?: "") },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BtLinks())

    val nearby: StateFlow<Set<String>> = nearbyBluetooth.seen

    /** Listen for nearby devices while the section is on screen. */
    fun startNearby() = nearbyBluetooth.start()
    fun stopNearby() = nearbyBluetooth.stop()

    fun connect(address: String, name: String?) {
        if (!scanPlatform.mayConnect()) return
        if (wheelLink.connectedAddressOrNull() != null) wheelLink.disconnect()
        scanPlatform.connect(address, name.orEmpty())
        name?.let { settingsRepository.updateLastDeviceAsync(address, it) }
    }

    /** Remembers [family] (null for Auto) for this wheel; it applies from the next connect. */
    fun setProtocol(address: String, name: String?, family: WheelFamily?) {
        viewModelScope.launch {
            settingsRepository.setWheelProtocol(address, name, family?.name)
            applyProtocolNow(wheelAdapter, name, family)
        }
    }

    /** What a Flic button reports now, read when its details open. */
    fun flicDetails(address: String): com.eried.eucplanet.flic.FlicButtonInfo? =
        runCatching { flicPairing.details(address) }.getOrNull()

    /** Remembers [family] (null for Auto) for this wheel, then connects with it. */
    fun connectAs(address: String, name: String?, family: WheelFamily?) {
        viewModelScope.launch {
            settingsRepository.setWheelProtocol(address, name, family?.name)
            applyProtocolNow(wheelAdapter, name, family)
            connect(address, name)
        }
    }

    fun forget(address: String) {
        viewModelScope.launch {
            if (wheelLink.connectedAddressOrNull().equals(address, ignoreCase = true)) wheelLink.disconnect()
            settingsRepository.forgetWheel(address)
        }
    }

    /** Radar or GPS: connect the paired one, or drop the link. */
    fun connectAccessory(kind: BtKind) {
        viewModelScope.launch {
            when (kind) {
                BtKind.RADAR -> radarRepository.connectPaired()
                BtKind.GPS -> gpsRepository.connectPaired()
                else -> Unit
            }
        }
    }

    fun disconnectAccessory(kind: BtKind) {
        when (kind) {
            BtKind.WHEEL -> wheelLink.disconnect()
            BtKind.RADAR -> radarRepository.disconnect()
            BtKind.GPS -> gpsRepository.disconnect()
            else -> Unit
        }
    }

    /** Forgets any row, the way its own settings screen does. */
    fun forget(row: BtRow) {
        when (row.kind) {
            BtKind.WHEEL -> forget(row.address)
            BtKind.TYRE_SENSOR -> tpms.forget(row.address)
            BtKind.RADAR -> viewModelScope.launch { radarRepository.clearPairing() }
            BtKind.GPS -> viewModelScope.launch { gpsRepository.clearPairing() }
            BtKind.GLASSES -> viewModelScope.launch {
                settingsRepository.update { s ->
                    s.copy(engoHud = s.engoHud.copy(enabled = false, pairedAddress = null, pairedName = null))
                }
            }
            BtKind.FLIC -> {
                flicPairing.forget(row.address)
                // The Flic library may not know a button left over in settings; free its slot anyway.
                viewModelScope.launch {
                    settingsRepository.update { s ->
                        s.copy(
                            flic1Address = s.flic1Address.takeUnless { it == row.address },
                            flic2Address = s.flic2Address.takeUnless { it == row.address },
                            flic3Address = s.flic3Address.takeUnless { it == row.address },
                            flic4Address = s.flic4Address.takeUnless { it == row.address },
                        )
                    }
                }
            }
        }
    }

    override fun onCleared() {
        nearbyBluetooth.stop()
    }

    private companion object {
        /** A cap is sending when it was heard within this long. */
        const val CAP_FRESH_MS = 60_000L
    }
}
