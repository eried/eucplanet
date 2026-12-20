package com.eried.eucplanet.hud.update

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import com.eried.eucplanet.hud.HudActivity
import com.eried.eucplanet.hud.net.HudDiag
import com.eried.eucplanet.hud.net.HudWifi
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The rider's "open the HUD app when the HUD starts" choice, kept on the HUD.
 * It comes from the phone with every state frame, but the HUD starts before
 * any phone links, so the last value seen is what counts at start-up. On
 * until the phone says otherwise.
 *
 * A MotoEye shows its own start screen a few seconds into its boot, on top
 * of an app opened right away. So the first look waits until that is past.
 * From there the app opens once the remote and Wi-Fi are in, see
 * [HudAutoStartGate], and later opens follow in case the MotoEye's own
 * screen came back, each only when the app is not in front. Until the rider
 * presses a key, the app also comes back each time another screen takes
 * over, which covers a remote that connects after the app opened.
 *
 * Every step is noted, and the notes go to the phone once it links, so they
 * land in the rider's Service Mode log.
 */
object HudAutoStart {
    private const val PREFS = "hud_autostart"
    private const val KEY_ON = "on"
    private const val KEY_REMOTE_ID = "remote_id"
    private const val KEY_REMOTE_NAME = "remote_name"
    private const val MAX_NOTES = 40
    private const val DEVICES_NOTED = 12
    private const val DEVICE_NAME_CHARS = 24

    private const val EXTRA_KIND = "kind"
    private const val EXTRA_START = "start"
    private const val EXTRA_MISSING = "missing"
    private const val EXTRA_WAITED = "waited"
    private const val KIND_CHECK = 1
    private const val KIND_REOPEN = 2

    /** Seconds after the app opened to open it again, each time only if it
     *  is not in front and the rider did not leave it. They catch a slow
     *  start screen. */
    val REOPEN_SECONDS = listOf(10, 25)

    /** The alarm slot of a return, past the ones of [REOPEN_SECONDS]. */
    private val RETURN_SLOT = REOPEN_SECONDS.size + 1

    /** True while [HudActivity] is resumed. */
    @Volatile
    var inFront: Boolean = false
        private set

    /** While the boot opens run, the app coming and going is noted too,
     *  which shows when the HUD's own screen took over. */
    @Volatile private var watchStart = 0L
    @Volatile private var watchUntil = 0L

    /** The input device the last remote key came from, so a held key costs
     *  one compare and not a look-up per event. */
    @Volatile private var lastKeyDevice = Int.MIN_VALUE
    @Volatile private var virtualNoted = false

    /** This start opened the app itself, see [HudAutoStartGate.comesBack]. */
    @Volatile private var openedItself = false
    @Volatile private var riderActed = false
    @Volatile private var returns = 0

    /** The input devices as last noted, so only a change is noted again. */
    @Volatile private var devicesNoted = ""

    private val notes = ConcurrentLinkedQueue<String>()

    fun isOn(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ON, true)

    /** Stores [on] when it differs from what is kept, so frames cost nothing. */
    fun remember(context: Context, on: Boolean) {
        val prefs = prefs(context)
        if (prefs.getBoolean(KEY_ON, true) != on) prefs.edit().putBoolean(KEY_ON, on).apply()
    }

    /** Plans the first look. Called at boot. */
    fun scheduleAtBoot(context: Context) {
        val start = SystemClock.elapsedRealtime()
        watchStart = start
        openedItself = false
        riderActed = false
        returns = 0
        devicesNoted = ""
        note("HUD started ${start / 1000} s ago, first look in ${HudAutoStartGate.CHECK_SECONDS} s")
        scheduleCheck(context, start, missing = 0, waited = false)
    }

    /** A planned look or open fired. */
    fun onAlarm(context: Context, intent: Intent) {
        if (!isOn(context)) return
        val start = intent.getLongExtra(EXTRA_START, 0L)
        // Android may have ended the app between two looks.
        if (start > 0L) watchStart = start
        if (intent.getIntExtra(EXTRA_KIND, KIND_REOPEN) == KIND_CHECK) {
            check(
                context,
                start,
                missingBefore = intent.getIntExtra(EXTRA_MISSING, 0),
                waited = intent.getBooleanExtra(EXTRA_WAITED, false),
            )
        } else {
            noteDevices()
            if (inFront) {
                note("app in front, nothing to do")
            } else if (riderActed) {
                note("the rider left the app, nothing to do")
            } else {
                note("opening the app")
                open(context)
            }
        }
    }

    /** The rider steered or left the app, or answers one of its prompts.
     *  From here the app no longer comes back by itself. */
    fun riderActed() {
        riderActed = true
    }

    /**
     * [HudActivity] is no longer on screen. If this start opened the app and
     * the rider did nothing since, another screen took over, on a MotoEye
     * its own when the remote connects. The app then comes back one look
     * later, when that jump is over.
     */
    fun onHidden(context: Context, leftByRider: Boolean) {
        if (leftByRider) riderActed = true
        if (!openedItself || riderActed) return
        val screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive != false
        if (!HudAutoStartGate.comesBack(openedItself, riderActed, returns, screenOn) || !isOn(context)) return
        returns++
        watchUntil = SystemClock.elapsedRealtime() + (HudAutoStartGate.CHECK_SECONDS + 30) * 1000L
        note("another screen took over, opening the app again in ${HudAutoStartGate.CHECK_SECONDS} s")
        schedule(context, HudAutoStartGate.CHECK_SECONDS, slot = RETURN_SLOT, kind = KIND_REOPEN, start = watchStart)
    }

    /**
     * A key of the remote came in from input device [deviceId]. Which device
     * that is gets kept, so the next start can wait for it. The MotoEye says
     * nowhere which of its input devices the remote is; the one the rider
     * steers the app with is it.
     */
    fun noteRemoteKey(context: Context, deviceId: Int) {
        riderActed = true
        if (deviceId == lastKeyDevice) return
        lastKeyDevice = deviceId
        val device = InputDevice.getDevice(deviceId)
        if (device == null || device.isVirtual) {
            // Keys the MotoEye passes on itself. Such a device is always
            // there, so it says nothing about the remote.
            if (!virtualNoted) {
                virtualNoted = true
                val kind = if (device == null) "an unknown" else "a virtual"
                note("keys come from $kind device, the remote cannot be waited for")
            }
            return
        }
        val id = device.descriptor.orEmpty()
        val name = device.name.orEmpty()
        if (id.isEmpty() && name.isEmpty()) return
        val prefs = prefs(context)
        if (prefs.getString(KEY_REMOTE_ID, null) == id && prefs.getString(KEY_REMOTE_NAME, null) == name) return
        prefs.edit().putString(KEY_REMOTE_ID, id).putString(KEY_REMOTE_NAME, name).apply()
        note("the remote is \"$name\"")
    }

    /** Called from [HudActivity] when it comes to the front or leaves it. */
    fun setInFront(front: Boolean) {
        inFront = front
        if (SystemClock.elapsedRealtime() < watchUntil) {
            note(if (front) "app came to the front" else "app left the front")
        }
    }

    /** The notes not yet sent to the phone, oldest first. */
    fun drainNotes(): List<String> {
        val out = mutableListOf<String>()
        while (true) out += notes.poll() ?: break
        return out
    }

    private fun check(context: Context, start: Long, missingBefore: Int, waited: Boolean) {
        val now = SystemClock.elapsedRealtime()
        watchUntil = now + (HudAutoStartGate.CHECK_SECONDS + 30) * 1000L
        if (inFront) {
            note("app in front, nothing to do")
            return
        }
        val since = (now - start) / 1000
        val prefs = prefs(context)
        val remoteId = prefs.getString(KEY_REMOTE_ID, null).orEmpty()
        val remoteName = prefs.getString(KEY_REMOTE_NAME, null).orEmpty()
        val remoteKnown = remoteId.isNotEmpty() || remoteName.isNotEmpty()
        val remoteIn = remoteKnown && remoteIn(remoteId, remoteName)
        val wifiIn = HudWifi.joined(context)
        val missing = HudAutoStartGate.missing(since, remoteKnown, remoteIn, wifiIn)
        if (!waited) {
            val remote = when {
                !remoteKnown -> "no remote known yet"
                remoteIn -> "remote \"$remoteName\" in"
                else -> "remote \"$remoteName\" out"
            }
            note("$remote, Wi-Fi ${if (wifiIn) "in" else "out"}")
        }
        noteDevices()

        val remoteGivenUp = missingBefore and HudAutoStartGate.REMOTE != 0 &&
            missing and HudAutoStartGate.REMOTE == 0 && !remoteIn
        if (remoteGivenUp) note("no remote after ${HudAutoStartGate.REMOTE_WAIT_SECONDS} s, going on without it")

        when (HudAutoStartGate.step(since, missing, missingBefore, waited)) {
            HudAutoStartGate.Step.OPEN -> {
                note("opening the app")
                watchUntil = now + (REOPEN_SECONDS.last() + 30) * 1000L
                openedItself = true
                riderActed = false
                open(context)
                REOPEN_SECONDS.forEachIndexed { i, s ->
                    schedule(context, s, slot = i + 1, kind = KIND_REOPEN, start = start)
                }
            }
            HudAutoStartGate.Step.SETTLE -> {
                note("opening the app in ${HudAutoStartGate.CHECK_SECONDS} s")
                scheduleCheck(context, start, missing, waited = true)
            }
            HudAutoStartGate.Step.WAIT -> {
                if (missing != missingBefore) note("waiting for ${missingText(missing, remoteName)}")
                scheduleCheck(context, start, missing, waited = true)
            }
            HudAutoStartGate.Step.STOP ->
                note("no Wi-Fi after ${HudAutoStartGate.WIFI_WAIT_SECONDS} s, the app stays closed")
        }
    }

    private fun missingText(missing: Int, remoteName: String): String {
        val parts = mutableListOf<String>()
        if (missing and HudAutoStartGate.REMOTE != 0) parts += "the remote \"$remoteName\""
        if (missing and HudAutoStartGate.WIFI != 0) parts += "Wi-Fi"
        return parts.joinToString(" and ")
    }

    /** Whether the kept remote is among the input devices right now. The
     *  name stands in where a HUD gives a device no lasting id. */
    private fun remoteIn(id: String, name: String): Boolean = runCatching {
        InputDevice.getDeviceIds().any { deviceId ->
            val device = InputDevice.getDevice(deviceId) ?: return@any false
            !device.isVirtual &&
                ((id.isNotEmpty() && device.descriptor == id) || (name.isNotEmpty() && device.name == name))
        }
    }.getOrDefault(false)

    /** Notes the input devices when they changed. With the remote off and
     *  then on, the log shows whether this HUD lists its remote at all. */
    private fun noteDevices() {
        val now = runCatching {
            InputDevice.getDeviceIds().toList()
                .mapNotNull { InputDevice.getDevice(it) }
                .filter { !it.isVirtual }
                .map { "\"${it.name.orEmpty().take(DEVICE_NAME_CHARS)}\"" }
                .distinct()
                .sorted()
                .take(DEVICES_NOTED)
                .joinToString(", ")
                .ifEmpty { "none" }
        }.getOrDefault("unknown")
        if (now == devicesNoted) return
        devicesNoted = now
        note("input devices: $now")
    }

    private fun note(msg: String) {
        val at = (SystemClock.elapsedRealtime() - watchStart) / 1000
        val line = "boot +$at s: $msg"
        HudDiag.log("autostart", line)
        if (notes.size < MAX_NOTES) notes.add(line)
    }

    private fun open(context: Context) {
        runCatching {
            context.startActivity(
                Intent(context, HudActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        }.onFailure { note("open refused: ${it.message}") }
    }

    private fun scheduleCheck(context: Context, start: Long, missing: Int, waited: Boolean) {
        schedule(
            context, HudAutoStartGate.CHECK_SECONDS, slot = 0, kind = KIND_CHECK, start = start,
            missing = missing, waited = waited,
        )
    }

    private fun schedule(
        context: Context,
        seconds: Int,
        slot: Int,
        kind: Int,
        start: Long,
        missing: Int = 0,
        waited: Boolean = false,
    ) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            context,
            slot,
            Intent(context, HudRetryReceiver::class.java)
                .putExtra(EXTRA_KIND, kind)
                .putExtra(EXTRA_START, start)
                .putExtra(EXTRA_MISSING, missing)
                .putExtra(EXTRA_WAITED, waited),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + seconds * 1000L, pi)
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
