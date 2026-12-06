package com.eried.eucplanet.amazfit

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.eried.eucplanet.data.model.AppSettings
import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.flic.FlicManager
import com.eried.eucplanet.nav.NavigationEngine

/**
 * Android's side of the Amazfit bridge (AmazfitBridgeCore, shared with the
 * iPhone): the java.net loopback server, the battery level, the dashboard's
 * GPS extra speed and the Flic action dispatch. Everything else, the
 * snapshot, the controls, presence and the quit hand-off, is the core's.
 *
 * Inject-and-forget: `EucPlanetApp.onCreate()` calls [start] once and the
 * bridge lives for the whole process.
 */
class AmazfitBridge(
    private val context: Context,
    wheelRepository: WheelRepository,
    settingsRepository: SettingsRepository,
    cheatState: com.eried.eucplanet.cheats.CheatState,
    private val externalGpsRepository: com.eried.eucplanet.data.repository.ExternalGpsRepository,
    private val tripRepository: com.eried.eucplanet.data.repository.TripRepository,
    navigationEngine: NavigationEngine,
    private val flicManager: FlicManager,
    themeController: com.eried.eucplanet.ui.theme.ThemeController,
    inbox: AmazfitInbox,
) : AmazfitBridgeCore(
    wheelRepository, settingsRepository, cheatState, navigationEngine, themeController, inbox,
    ports = Ports(context, externalGpsRepository, tripRepository, flicManager),
) {
    private class Ports(
        private val context: Context,
        private val externalGpsRepository: com.eried.eucplanet.data.repository.ExternalGpsRepository,
        private val tripRepository: com.eried.eucplanet.data.repository.TripRepository,
        private val flicManager: FlicManager,
    ) : AmazfitPorts {
        override fun startServer(port: Int, handler: (AmazfitRequest) -> AmazfitResponse, log: (String) -> Unit): Int? {
            val server = AmazfitLocalServer(port, { req ->
                val r = handler(AmazfitRequest(req.method, req.path, req.body))
                AmazfitLocalServer.Response(r.status, r.body)
            }, log)
            return if (server.start()) server.boundPort else null
        }

        override fun gpsExtraSpeed(settings: AppSettings): Pair<Float, String>? =
            com.eried.eucplanet.util.GpsExtraSpeed.pick(
                settings,
                externalGpsRepository.currentSample.value,
                tripRepository.currentLocation.value?.takeIf { it.hasSpeed() }?.speed,
                System.currentTimeMillis(),
            )

        override fun dispatchActionByName(name: String) = flicManager.dispatchActionByName(name)

        override fun phoneBatteryPercent(): Int {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.let { lvl ->
                if (lvl in 0..100) return lvl
            }
            val intent: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            return if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 0
        }
    }
}
