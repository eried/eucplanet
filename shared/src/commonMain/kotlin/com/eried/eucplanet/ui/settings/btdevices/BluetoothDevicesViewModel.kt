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
    tpms: TpmsRepository,
    radar: RadarLink,
    gps: ExternalGpsLink,
    engo: EngoGlasses,
    private val nearbyBluetooth: NearbyBluetooth,
    private val wheelAdapter: com.eried.eucplanet.ble.WheelAdapter,
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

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

    override fun onCleared() {
        nearbyBluetooth.stop()
    }

    private companion object {
        /** A cap is sending when it was heard within this long. */
        const val CAP_FRESH_MS = 60_000L
    }
}
