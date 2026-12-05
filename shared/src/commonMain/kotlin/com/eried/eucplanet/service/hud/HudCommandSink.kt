package com.eried.eucplanet.service.hud

import com.eried.eucplanet.data.repository.SettingsRepository
import com.eried.eucplanet.data.repository.WheelRepository
import com.eried.eucplanet.hud.protocol.HudAppPush
import com.eried.eucplanet.hud.protocol.HudCommand
import com.eried.eucplanet.hud.protocol.VersionCompat
import com.eried.eucplanet.nav.NavigationEngine
import com.eried.eucplanet.platform.Log
import com.eried.eucplanet.ui.dashboard.ActionDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Routes the small set of commands the HUD remote can issue into the same
 * repositories the phone UI uses. Lives in its own class so [HudServer]
 * doesn't reach across the dependency graph; everything that touches state
 * goes through here.
 *
 * Also captures the HUD's reported protocol version (delivered as the first
 * [HudCommand.Pair] after each WebSocket open) and exposes a flow the
 * Settings UI subscribes to so it can show an "update HUD" hint when the
 * HUD is behind, or "update phone" when WE are.
 */
class HudCommandSink(
    private val wheelRepository: WheelRepository,
    private val navigationEngine: NavigationEngine,
    private val settingsRepository: SettingsRepository,
    /** The dispatch every surface shares (Flic, volume keys, the watch). */
    private val actions: ActionDispatcher,
) {
    companion object { private const val TAG = "HudCommandSink" }

    // Reading the rider's joystick bindings is a suspend call (settings live in
    // DataStore), so HudCommand.Action handling hops onto a main-thread
    // coroutine. Commands arrive on the socket's reader thread.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _hudVersionCompat = MutableStateFlow(VersionCompat.EXACT)
    /** Phone's classification of the connected HUD's protocol version
     *  against ours. EXACT until a HUD has paired. Reset to EXACT by
     *  [HudServer] when the link drops so the UI doesn't show a stale
     *  hint after the HUD goes away. */
    val hudVersionCompat: StateFlow<VersionCompat> = _hudVersionCompat.asStateFlow()

    /** True once a HUD has paired at least once this session. Stays true
     *  through disconnects so the "Need the HUD app?" install hint
     *  doesn't blink back on every time the WebSocket bounces -- the
     *  rider has already proved they have the HUD installed. */
    private val _hudEverConnected = MutableStateFlow(false)
    val hudEverConnected: StateFlow<Boolean> = _hudEverConnected.asStateFlow()

    private val _hudVersion = MutableStateFlow<String?>(null)
    /** APK version string the HUD reported in its Pair message, e.g.
     *  "0.1.6". Null until paired. Used in the UI hint copy and in
     *  diagnostics. */
    val hudVersion: StateFlow<String?> = _hudVersion.asStateFlow()

    private val _hudVersionCode = MutableStateFlow(0)
    /** The linked HUD app's version code, 0 when it did not say or none is
     *  linked. Compared with the HUD app this phone carries. */
    val hudVersionCode: StateFlow<Int> = _hudVersionCode.asStateFlow()

    private val _hudBuild = MutableStateFlow("")
    /** Which build of its version the linked HUD runs, "" when unknown. */
    val hudBuild: StateFlow<String> = _hudBuild.asStateFlow()

    private val _hudTakesApp = MutableStateFlow(false)
    /** Whether the linked HUD can be sent its app, or asked to remove it. */
    val hudTakesApp: StateFlow<Boolean> = _hudTakesApp.asStateFlow()

    /** Called by [HudServer] when the WebSocket closes or fails, so the UI
     *  hint doesn't linger after the HUD has disconnected. */
    fun onHudDisconnected() {
        _hudVersionCompat.value = VersionCompat.EXACT
        _hudVersion.value = null
        _hudVersionCode.value = 0
        _hudBuild.value = ""
        _hudTakesApp.value = false
        hudProtocolMinor = 0
    }

    /** The linked HUD's protocol minor, 0 until its greeting arrives and
     *  again once it is gone. The send loop reads it to decide what an older
     *  HUD must still be sent in full. */
    @kotlin.concurrent.Volatile
    var hudProtocolMinor: Int = 0
        private set

    fun dispatch(cmd: HudCommand) {
        when (cmd) {
            is HudCommand.Pair -> {
                Log.i(TAG, "HUD paired: id=${cmd.hudId} v=${cmd.hudVersion} " +
                    "proto=${cmd.hudProtocolMajor}.${cmd.hudProtocolMinor}")
                // Older HUD APKs sent Pair without protocol fields; the
                // defaults are 0/0, which we treat as "pre-split 1.0".
                val major = if (cmd.hudProtocolMajor == 0) 1 else cmd.hudProtocolMajor
                _hudVersionCompat.value = VersionCompat.classify(major, cmd.hudProtocolMinor)
                _hudVersion.value = cmd.hudVersion.ifBlank { null }
                _hudVersionCode.value = cmd.hudVersionCode
                _hudBuild.value = cmd.hudBuild
                _hudTakesApp.value = HudAppPush.canReceive(major, cmd.hudProtocolMinor)
                hudProtocolMinor = cmd.hudProtocolMinor
                _hudEverConnected.value = true
                // Also record the HUD's reported version in the shareable Service
                // Mode log (not just logcat) so a tester's .txt shows which HUD
                // build was connected -- the protocol version alone won't reveal a
                // behaviour-only HUD change (e.g. the WiFi-lock fix).
                com.eried.eucplanet.diagnostics.DiagnosticsLogger.note(
                    "HUD paired: v=${cmd.hudVersion.ifBlank { "?" }} " +
                        "proto=$major.${cmd.hudProtocolMinor} (${_hudVersionCompat.value})"
                )
                // The HUD threads its most recent WiFi self-heal summary back on
                // the Pair (protocol minor 9+). Surface it in the shareable log
                // so an out-of-range drop+recovery shows WHAT the HUD did, not
                // just that it reconnected. Empty for a clean first pair.
                if (cmd.recoveryNote.isNotBlank()) {
                    Log.i(TAG, "HUD recovery: ${cmd.recoveryNote}")
                    com.eried.eucplanet.diagnostics.DiagnosticsLogger.note(
                        "HUD self-heal: ${cmd.recoveryNote}"
                    )
                }
            }
            HudCommand.ToggleLight -> {
                Log.i(TAG, "HUD command: ToggleLight")
                // The same path as the dashboard and Flic light buttons: auto-lights
                // steps aside for the session instead of switching it straight back.
                actions.dispatchActionByName("LIGHT_TOGGLE")
            }
            HudCommand.Horn -> {
                Log.i(TAG, "HUD command: Horn")
                wheelRepository.sendHorn()
            }
            HudCommand.StopNavigation -> {
                Log.i(TAG, "HUD command: StopNavigation")
                navigationEngine.stop()
            }
            is HudCommand.Note -> {
                Log.i(TAG, "HUD note: ${cmd.text}")
                com.eried.eucplanet.diagnostics.DiagnosticsLogger.note("HUD auto-open: ${cmd.text}")
            }
            is HudCommand.Action -> {
                // The slot ("UP"/"DOWN"/"LEFT"/"RIGHT") maps to a rider-configured
                // ActionCatalog key stored on the phone, just like Flic / Volume /
                // Wear. We read the binding and fire it eyes-free through the shared
                // dispatch, which already handles "" / "NONE" as no-ops.
                scope.launch {
                    val settings = settingsRepository.get()
                    val key = when (cmd.slot) {
                        "UP" -> settings.hudActionUp
                        "DOWN" -> settings.hudActionDown
                        "LEFT" -> settings.hudActionLeft
                        "RIGHT" -> settings.hudActionRight
                        else -> {
                            Log.w(TAG, "HUD command: Action unknown slot=${cmd.slot}")
                            return@launch
                        }
                    }
                    Log.i(TAG, "HUD command: Action slot=${cmd.slot} -> $key")
                    actions.dispatchActionByName(key)
                }
            }
        }
    }
}
