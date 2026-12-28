package com.eried.eucplanet.hud.update

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import com.eried.eucplanet.hud.HudActivity
import com.eried.eucplanet.hud.net.HudDiag
import com.eried.eucplanet.hud.net.HudWifi
import com.eried.eucplanet.hud.protocol.HudDebug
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
 * Which device the remote is gets kept on the HUD: the one the rider steers
 * the app with, or before that one seen connected that looks like a remote.
 *
 * Every step is noted, and the notes go to the phone once it links, so they
 * land in the rider's Service Mode log.
 */
object HudAutoStart {
    private const val PREFS = "hud_autostart"
    private const val KEY_ON = "on"
    private const val KEY_REMOTE_ID = "remote_id"
    private const val KEY_REMOTE_NAME = "remote_name"
    private const val KEY_REMOTE_MISSES = "remote_misses"

    /** Test harness: `setprop debug.eucplanet.hud.builtinsteer 0` makes the
     *  emulator a HUD with nothing of its own to steer it, like a MotoEye. */
    private const val DEBUG_BUILTIN_STEER = "debug.eucplanet.hud.builtinsteer"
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
    @Volatile private var slowNoted = false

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
        slowNoted = false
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
            // A remote that connected since the app opened is seen here.
            remoteNow(context)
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
        keepRemote(context, device, seenOnly = false)
    }

    /**
     * The app came to the front. A remote connected right now is kept when
     * none is known yet, so the next start waits for it without the rider
     * having pressed a key first.
     */
    fun noteRemoteSeen(context: Context) {
        remoteNow(context)
    }

    /** Keeps [device] as the remote. One in use is not one that stays away. */
    private fun keepRemote(context: Context, device: InputDevice, seenOnly: Boolean) {
        val id = device.descriptor.orEmpty()
        val name = device.name.orEmpty()
        if (id.isEmpty() && name.isEmpty()) return
        val prefs = prefs(context)
        val same = prefs.getString(KEY_REMOTE_ID, null) == id && prefs.getString(KEY_REMOTE_NAME, null) == name
        if (same && prefs.getInt(KEY_REMOTE_MISSES, 0) == 0) return
        prefs.edit().putString(KEY_REMOTE_ID, id).putString(KEY_REMOTE_NAME, name).remove(KEY_REMOTE_MISSES).apply()
        if (!same) note("the remote is \"$name\"" + if (seenOnly) ", seen connected" else "")
    }

    /** What a look knows about the remote. */
    private class Remote(
        val name: String,
        val known: Boolean,
        val there: Boolean,
        val misses: Int,
    ) {
        val expected get() = HudAutoStartGate.expectsRemote(misses)
    }

    /**
     * The remote as it stands. With none known, one that is connected and
     * looks like a remote is kept. Seeing it ends the count of starts
     * without it.
     */
    private fun remoteNow(context: Context): Remote {
        val prefs = prefs(context)
        val devices = devices()
        var id = prefs.getString(KEY_REMOTE_ID, null).orEmpty()
        var name = prefs.getString(KEY_REMOTE_NAME, null).orEmpty()
        if (id.isEmpty() && name.isEmpty()) {
            devices.firstOrNull {
                HudAutoStartGate.looksLikeRemote(it.isVirtual, detachable(it), arrowKeys(it))
            }?.let {
                keepRemote(context, it, seenOnly = true)
                id = it.descriptor.orEmpty()
                name = it.name.orEmpty()
            }
        }
        val known = id.isNotEmpty() || name.isNotEmpty()
        val knownIn = known && devices.any {
            !it.isVirtual && ((id.isNotEmpty() && it.descriptor == id) || (name.isNotEmpty() && it.name == name))
        }
        val builtInSteers = HudDebug.read(DEBUG_BUILTIN_STEER) != "0"
        val canSteer = devices.any {
            HudAutoStartGate.steers(it.isVirtual, arrowKeys(it), touch(it)) && (builtInSteers || detachable(it))
        }
        val there = HudAutoStartGate.remoteThere(known, knownIn, canSteer)
        var misses = prefs.getInt(KEY_REMOTE_MISSES, 0)
        if (there && misses != 0) {
            prefs.edit().remove(KEY_REMOTE_MISSES).apply()
            misses = 0
        }
        return Remote(name, known, there, misses)
    }

    /** The app opens. A start without the remote counts against waiting
     *  for it on the next ones. */
    private fun countStart(context: Context, remote: Remote) {
        if (remote.there || !remote.expected) return
        val misses = remote.misses + 1
        prefs(context).edit().putInt(KEY_REMOTE_MISSES, misses).apply()
        if (!HudAutoStartGate.expectsRemote(misses)) {
            note("no remote on $misses starts in a row, not waited for until one is back")
        }
    }

    private fun devices(): List<InputDevice> = runCatching {
        InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
    }.getOrDefault(emptyList())

    /** Whether Android says the device can be taken away (Bluetooth, USB).
     *  Android 10 made the call public; older ones have it all the same,
     *  and where one does not the answer is no. */
    @SuppressLint("NewApi")
    private fun detachable(device: InputDevice): Boolean =
        runCatching { device.isExternal }.getOrDefault(false)

    private fun arrowKeys(device: InputDevice): Boolean = runCatching {
        device.hasKeys(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        ).all { it }
    }.getOrDefault(false)

    private fun touch(device: InputDevice): Boolean =
        device.sources and InputDevice.SOURCE_TOUCHSCREEN == InputDevice.SOURCE_TOUCHSCREEN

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
        val remote = remoteNow(context)
        val wifiIn = HudWifi.joined(context)
        val missing = HudAutoStartGate.missing(since, remote.expected, remote.there, wifiIn)
        if (!waited) {
            val text = when {
                remote.known -> "remote \"${remote.name}\" ${if (remote.there) "in" else "out"}"
                remote.there -> "no remote known, the HUD can be steered without one"
                else -> "no remote known, nothing to steer the HUD with yet"
            }
            val waitedFor = if (remote.expected) "" else ", not waited for"
            note("$text$waitedFor, Wi-Fi ${if (wifiIn) "in" else "out"}")
        }
        noteDevices()

        val remoteGivenUp = missingBefore and HudAutoStartGate.REMOTE != 0 &&
            missing and HudAutoStartGate.REMOTE == 0 && !remote.there
        if (remoteGivenUp) note("no remote after ${HudAutoStartGate.REMOTE_WAIT_SECONDS} s, going on without it")

        val step = HudAutoStartGate.step(missing, missingBefore, waited)
        when (step) {
            HudAutoStartGate.Step.OPEN -> {
                countStart(context, remote)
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
                if (missing != missingBefore) note("waiting for ${missingText(missing, remote.name)}")
                val pace = HudAutoStartGate.lookSeconds(step, since)
                if (pace != HudAutoStartGate.CHECK_SECONDS && !slowNoted) {
                    slowNoted = true
                    note("no Wi-Fi after ${HudAutoStartGate.WIFI_WAIT_SECONDS} s, looking every $pace s from here")
                }
                scheduleCheck(context, start, missing, waited = true, seconds = pace)
            }
        }
    }

    private fun missingText(missing: Int, remoteName: String): String {
        val parts = mutableListOf<String>()
        if (missing and HudAutoStartGate.REMOTE != 0) {
            parts += if (remoteName.isEmpty()) "a remote" else "the remote \"$remoteName\""
        }
        if (missing and HudAutoStartGate.WIFI != 0) parts += "Wi-Fi"
        return parts.joinToString(" and ")
    }

    /** Notes the input devices when they changed. With the remote off and
     *  then on, the log shows whether this HUD lists its remote at all. */
    private fun noteDevices() {
        val now = runCatching {
            devices()
                .filter { !it.isVirtual }
                .map {
                    val what = when {
                        HudAutoStartGate.looksLikeRemote(false, detachable(it), arrowKeys(it)) -> " (remote)"
                        HudAutoStartGate.steers(false, arrowKeys(it), touch(it)) -> " (steers)"
                        else -> ""
                    }
                    "\"${it.name.orEmpty().take(DEVICE_NAME_CHARS)}\"$what"
                }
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

    private fun scheduleCheck(
        context: Context,
        start: Long,
        missing: Int,
        waited: Boolean,
        seconds: Int = HudAutoStartGate.CHECK_SECONDS,
    ) {
        schedule(context, seconds, slot = 0, kind = KIND_CHECK, start = start, missing = missing, waited = waited)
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
