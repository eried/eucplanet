"""Phone checks: the dashboard, wheels, alarms, trips, navigation, sharing,
settings, audio and voice, each driven like a rider would and photographed."""
from __future__ import annotations

import json
import math
import re
import time
import urllib.parse
import urllib.request
from pathlib import Path

from lib import PKG, Device, Report, Skipped, expect

PERMS = ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS",
         "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "RECORD_AUDIO")
HOME = (59.9139, 10.7522)


def fresh(ph: Device, wait=8):
    """The app started cold on the dashboard, tour and dialogs out of the way."""
    ph.stop()
    ph.start()
    time.sleep(wait)
    for _ in range(3):
        if ph.tap_text(r"^Skip$", timeout=1):
            time.sleep(1)
        if ph.tap_text(r"^(Cancel|Not now|Later)$", timeout=1):
            time.sleep(1)
        if ph.find(r"Weather forecast|Open navigator"):
            break
        ph.key("BACK")
        time.sleep(1)


def disconnect(ph: Device):
    ph.broadcast("DISCONNECT")
    time.sleep(3)


def connect(ph: Device, wheel: str, wait=10):
    disconnect(ph)
    ph.broadcast("CONNECT_VIRTUAL", wheel_id=wheel)
    time.sleep(wait)
    # The V14 simulates charging, which opens the battery monitor.
    if ph.find(r"^Battery monitor$"):
        ph.tap_text(r"^Back$", timeout=2)
        time.sleep(2)


def tile(ph: Device, label: str) -> str | None:
    return ph.value_below(label)


def run(r: Report, ph: Device, ctx: dict):
    ph.grant(PKG, *PERMS)

    # --- start ---------------------------------------------------------------
    with r.check("App starts", "phone", "Cold start: no crash, the Amazfit server listens, voice initializes.") as c:
        ph.stop()
        ph.log_clear()
        ph.start()
        expect(ph.wait_log(r"AmazfitBridge: listening on", 25), "the Amazfit server never started")
        expect(ph.wait_log(r"TTS initialized", 25), "voice never initialized")
        expect(not re.search(r"FATAL EXCEPTION|StackOverflowError", ph.log()), "a crash at start")
        r.shot(c, ph, "dashboard after a cold start")

    # --- welcome tour (first run) -------------------------------------------------
    with r.check("Welcome tour Back steps back", "phone",
                 "On the welcome tour, Back goes to the previous step instead of the exit dialog.") as c:
        if not ctx.get("tour"):
            raise Skipped("the tour only shows after the suite clears app data (run without --keep-data)")
        n = ph.wait_text(r"^\d+ / \d+$", 6)
        expect(n, "the tour is not on screen")
        ph.tap_text(r"^Next$")
        time.sleep(1.5)
        expect(ph.find(r"^2 / "), "Next did not reach step 2")
        r.shot(c, ph, "tour step 2")
        ph.key("BACK")
        time.sleep(1.5)
        expect(ph.find(r"^1 / ") and not ph.find(r"Exit EUC Planet"), "Back did not return to step 1")
        r.shot(c, ph, "Back returned to step 1, no exit dialog")
        ph.tap_text(r"^Skip$")
        time.sleep(1)

    fresh(ph)

    # --- weather -----------------------------------------------------------------
    with r.check("Weather panel: Back closes it", "phone",
                 "Back on the open weather panel closes the panel; Back on the dashboard still asks to exit.") as c:
        expect(ph.tap_text(r"^Weather forecast$"), "no weather button")
        expect(ph.wait_text(r"Is it EUC time|Details", 15), "the panel did not open")
        ph.tap_text(r"^Details$", timeout=3)
        time.sleep(1.5)
        r.shot(c, ph, "weather panel open")
        ph.key("BACK")
        time.sleep(1.5)
        expect(not ph.find(r"Is it EUC time") and not ph.find(r"Exit EUC Planet"), "Back did not just close the panel")
        ph.key("BACK")
        expect(ph.wait_text(r"Exit EUC Planet", 4), "Back on the dashboard no longer asks to exit")
        r.shot(c, ph, "second Back: the exit dialog")
        ph.tap_text(r"^Cancel$")

    with r.check("Weather panel: swap to destination", "phone",
                 "With a route running, switching the expanded forecast to the destination does not crash.") as c:
        ph.broadcast("START_NAV")
        time.sleep(3)
        pid = ph.pid()
        ph.tap_text(r"^Weather forecast$")
        expect(ph.wait_text(r"Details", 15), "the panel did not open")
        ph.tap_text(r"^Details$", timeout=3)
        time.sleep(1)
        expect(ph.tap_text(r"^Swap location$", timeout=8), "no swap button with a route running")
        time.sleep(5)
        expect(ph.pid() == pid and not re.search(r"FATAL EXCEPTION", ph.log()), "the app crashed on the swap")
        r.shot(c, ph, "forecast for the destination, no crash")
        ph.key("BACK")
        stop_nav(ph)

    # --- wheels --------------------------------------------------------------------
    for wheel, label in (("V14", "InMotion V14"), ("P6", "InMotion P6"), ("KS18XL", "KingSong 18XL"),
                         ("MASTER_SAG", "Begode Master")):
        with r.check(f"Virtual wheel: {label}", "phone",
                     "The virtual wheel connects and its battery and voltage reach the dashboard.") as c:
            connect(ph, wheel, wait=12)
            fresh_tiles = {k: tile(ph, k) for k in ("BATTERY", "VOLTAGE")}
            c.notes.append(f"tiles: {fresh_tiles}")
            expect(all(v and v != "--" for v in fresh_tiles.values()), "no telemetry on the dashboard")
            r.shot(c, ph, f"{label} connected")

    # --- alarms ----------------------------------------------------------------------
    with r.check("Alarm fires on its cooldown", "phone",
                 "A speed alarm (cooldown 5 s, repeat) fires every 5 s on the virtual Begode, on the clock that never jumps.") as c:
        with ph.database(write=True) as db:
            db.execute("delete from alarm_rules where name='E2E speed'")
            db.execute("""insert into alarm_rules(name,enabled,sortOrder,metric,comparator,threshold,beepEnabled,beepFrequency,
                beepDurationMs,beepCount,beepModulation,beepGapMs,beepTransitionPct,beepWaveform,beepEffect,beepVolume,
                beepVolumeModulation,beepModulationReachPct,beepVolumeReachPct,voiceEnabled,voiceText,vibrateEnabled,
                vibrateDurationMs,vibrateTarget,cooldownSeconds,repeatWhileActive,leadTimeMs,wheelAddress,wheelName)
                values('E2E speed',1,0,'SPEED','GREATER_EQUAL',3.0,1,1000,120,1,0,100,50,0,0,20,0,100,100,0,'',1,200,
                'BOTH',5,1,0,NULL,NULL)""")
        fresh(ph)
        ph.log_clear()
        connect(ph, "MASTER_SAG", wait=4)
        time.sleep(22)
        times = [m for m in re.findall(r"(\d\d:\d\d:\d\d\.\d+) .*Alarm fired: 'E2E speed'", ph.log())]
        c.notes.append(f"fired {len(times)} times")
        expect(len(times) >= 3, "the alarm did not repeat")
        secs = [int(t[0:2]) * 3600 + int(t[3:5]) * 60 + float(t[6:]) for t in times]
        gaps = [round(b - a, 1) for a, b in zip(secs, secs[1:])]
        c.notes.append(f"gaps {gaps}")
        expect(all(4.0 <= g <= 7.5 for g in gaps), "gaps are not the 5 s cooldown")
        r.shot(c, ph, "riding with the alarm firing")

    # --- trips -----------------------------------------------------------------------
    with r.check("Stop All saves the trip", "phone",
                 "Stop All during a recording leaves a finished trip (end time, distance, samples) before the app restarts.") as c:
        # The alarm check above connected the wheel, which already started a
        # recording: look for it in the log it left, do not clear it first.
        if not ph.wait_log(r"Recording started", 12):
            ph.tap_text(r"^Recorder")
            time.sleep(2)
            ph.tap_text(r"^(Start|Record)$", timeout=3)
            expect(ph.wait_log(r"Recording started", 10), "no recording to stop")
            ph.key("BACK")
        time.sleep(15)
        ph.key("BACK")
        expect(ph.wait_text(r"Exit EUC Planet", 5), "no exit dialog")
        r.shot(c, ph, "the exit dialog before Stop all")
        ph.tap_text(r"^Stop all$")
        time.sleep(8)
        expect(not ph.pid(), "the app is still running after Stop all")
        with ph.database() as db:
            row = db.execute("select fileName,endTime,distanceKm,sampleCount from trips order by id desc limit 1").fetchone()
        c.notes.append(f"last trip {row}")
        expect(row and row[1] and row[3] and row[3] > 0, "the trip was left unfinished")

    with ph.database(write=True) as db:  # the alarm would beep through every later check
        db.execute("delete from alarm_rules where name='E2E speed'")

    fresh(ph)
    # --- navigation ------------------------------------------------------------------------
    with r.check("Route arrives at its end", "phone",
                 "A 330 m route ridden end to end says Arrived at the end, not before.") as c:
        if not ph.is_emulator:
            raise Skipped("needs simulated GPS (emulator only)")
        ph.geo_fix(*HOME)
        connect(ph, "MASTER_SAG", wait=6)
        ph.log_clear()
        ph.broadcast("START_NAV", geometry="59.9139,10.7522;59.9154,10.7522;59.9169,10.7522")
        time.sleep(3)
        arrived_at = None
        for i in range(35):
            ph.geo_fix(HOME[0] + i * 0.00009, HOME[1])
            time.sleep(1)
            if arrived_at is None and re.search(r"HANDLE-ARRIVAL", ph.log()):
                arrived_at = i
        c.notes.append(f"arrived at fix {arrived_at} of 35")
        expect(arrived_at is not None and arrived_at >= 28, "arrival missing or early")
        r.shot(c, ph, "arrived")
        stop_nav(ph)

    if ctx.get("network") and ph.is_emulator:
        roundabout(r, ph)
        round_trip(r, ph)
    else:
        with r.check("Roundabout cue", "phone", "Needs the network and simulated GPS for a real route."):
            raise Skipped("run on an emulator with --network")

    with r.check("Shared address is searched", "phone",
                 "A geo: link whose query is an address opens a search, not a pin at the numbers in it.") as c:
        stop_nav(ph)
        ph.sh("am start -a android.intent.action.VIEW -d 'geo:0,0?q=Karl%20Johans%20gate%2022,%200026%20Oslo' " + PKG)
        time.sleep(4)
        ph.tap_text(r"^New route$", timeout=2)
        n = ph.wait_text(r"Karl Johans gate 22, 0026 Oslo", 10)
        expect(n, "the address did not reach the search")
        r.shot(c, ph, "the address in the search box")
        ph.key("BACK")
        ph.tap_text(r"^Back to dashboard$", timeout=2)

    # --- settings ------------------------------------------------------------------------------
    fresh(ph)
    with r.check("Settings toggle is atomic", "phone",
                 "Long-press on the current tile flips watts and amps in the saved settings, and back.") as c:
        def mode():
            m = re.search(r'"currentDisplayMode":"(\w+)"', ph.settings_json())
            return m.group(1) if m else None
        def flip(frm):
            # Long-press the tile, then wait (up to 6 s) for the saved mode to change.
            n = ph.find(r"^(AMPS|WATTS)$")
            expect(n, "no current tile on the dashboard")
            ph.long_press(n.x, n.y)
            for _ in range(12):
                time.sleep(0.5)
                m = mode()
                if m and m != frm:
                    return m
            return mode()
        # The tile shows the saved mode once the dashboard has settled.
        ph.wait_text(r"^(AMPS|WATTS)$", 10)
        time.sleep(2)
        before = mode()
        mid = flip(before)
        after = flip(mid)
        c.notes.append(f"{before} -> {mid} -> {after}")
        expect(before and mid and before != mid and after == before, "the setting did not flip and flip back")
        r.shot(c, ph, "dashboard after two flips")

    with r.check("Picture-in-picture keeps the screen", "phone",
                 "Leaving the app from Settings floats the PIP window; coming back lands on the same screen.") as c:
        expect(open_settings_section(ph, "General", r"^Picture-in-picture$"), "no PIP section")
        ph.tap_text(r"^Picture-in-picture$")
        time.sleep(1)
        expect(ph.tap_text(r"^Simple$"), "no PIP mode choice")
        time.sleep(1)
        ph.key("HOME")
        time.sleep(4)
        pinned = "mode=pinned" in ph.sh("dumpsys activity activities")
        r.shot(c, ph, "the PIP window over the home screen")
        ph.start()
        time.sleep(4)
        back = ph.find(r"^PIP mode$")
        r.shot(c, ph, "back in the app")
        ph.tap_text(r"^Off$", timeout=2)
        expect(pinned, "the app did not go into PIP")
        expect(back, "coming back did not land on the same Settings screen")

    with r.check("Engine previews play one at a time", "phone",
                 "Two engine-sound Tests tapped quickly play one engine track, and none afterwards.") as c:
        ph.key("BACK")
        time.sleep(1)
        expect(open_settings_section(ph, "Motor sound", r"^Play engine sounds$"), "no motor sound section")
        sw = ph.find(r"^Play engine sounds$")
        was_on = '"engineSoundEnabled":true' in ph.settings_json()
        if not was_on:
            ph.tap(ph_width(ph) - 150, sw.y)
            time.sleep(2)
        ph.swipe(540, 1800, 540, 1000)
        time.sleep(1)
        nodes = ph.ui()
        tests = [n for n in nodes if n.text == "Test"]
        expect(len(tests) >= 2, "no preview Test buttons")
        pid = ph.pid()

        def music():
            return sum(1 for l in ph.sh("dumpsys audio").splitlines()
                       if "AudioPlaybackConfiguration" in l and f"/{pid} " in l and "state:started" in l
                       and "CONTENT_TYPE_MUSIC" in l)
        ph.tap(tests[0].x, tests[0].y)
        time.sleep(0.6)
        ph.tap(tests[1].x, tests[1].y)
        time.sleep(1)
        during = music()
        r.shot(c, ph, "two previews tapped")
        time.sleep(6)
        after = music()
        c.notes.append(f"engine tracks during {during}, after {after}")
        if not was_on:
            sw = ph.find(r"^Play engine sounds$")
            if sw:
                ph.tap(ph_width(ph) - 150, sw.y)
        expect(during <= 1, "two engine tracks played at once")
        expect(after == 0, "an engine track kept playing with no wheel")

    with r.check("Voice retries a failed start", "phone",
                 "With the speech engine off at start, voice comes back on its own once the engine returns.") as c:
        if not ph.is_emulator:
            raise Skipped("turns a system package off; emulator only")
        tts = "com.google.android.tts"
        ph.sh(f"pm disable-user --user 0 {tts}")
        try:
            ph.stop()
            ph.log_clear()
            ph.start()
            failed = ph.wait_log(r"TTS initialization failed", 20)
        finally:
            ph.sh(f"pm enable {tts}")
        expect(failed, "the start did not fail with the engine off (nothing tested)")
        expect(ph.wait_log(r"TTS initialized", 40), "voice did not come back")
        c.notes.append("failed, retried, initialized")
        r.shot(c, ph, "app running with voice back")


def stop_nav(ph: Device):
    n = ph.find(r"^Open navigator$")
    if n:
        ph.long_press(n.x, n.y)
        time.sleep(1.5)
        if not ph.tap_text(r"^Stop navigation$", timeout=2):
            ph.key("BACK")
    else:
        ph.tap_text(r"^Stop navigation$", timeout=2)
    time.sleep(1)


def ph_width(ph: Device) -> int:
    m = re.search(r"(\d+)x(\d+)", ph.sh("wm size"))
    return int(m.group(1)) if m else 1080


def open_settings_section(ph: Device, section: str, target: str) -> bool:
    fresh(ph, wait=5)
    if not ph.tap_text(r"^Settings$"):
        return False
    time.sleep(2)
    if not ph.tap_text(rf"^{section}$"):
        return False
    time.sleep(2)
    for _ in range(8):
        if ph.find(target):
            return True
        ph.swipe(540, 1900, 540, 900)
        time.sleep(1)
    return False


def valhalla_fixes(start, end, costing="auto", step_m=12):
    q = json.dumps({"locations": [{"lat": start[0], "lon": start[1]}, {"lat": end[0], "lon": end[1]}],
                    "costing": costing})
    req = urllib.request.Request("https://valhalla1.openstreetmap.de/route?json=" + urllib.parse.quote(q),
                                 headers={"User-Agent": "eucplanet-e2e"})
    leg = json.load(urllib.request.urlopen(req, timeout=30))["trip"]["legs"][0]
    s, pts, i, lat, lng = leg["shape"], [], 0, 0, 0
    while i < len(s):
        vals = []
        for _ in range(2):
            r = sh = 0
            while True:
                b = ord(s[i]) - 63
                i += 1
                r |= (b & 0x1f) << sh
                sh += 5
                if b < 0x20:
                    break
            vals.append(~(r >> 1) if r & 1 else r >> 1)
        lat += vals[0]
        lng += vals[1]
        pts.append((lat / 1e6, lng / 1e6))

    def d(a, b):
        p1, p2 = math.radians(a[0]), math.radians(b[0])
        return 2 * 6371000 * math.asin(math.sqrt(math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2)
                                                 * math.sin(math.radians(b[1] - a[1]) / 2) ** 2))
    out = [pts[0]]
    for a, b in zip(pts, pts[1:]):
        n = max(1, int(d(a, b) // step_m))
        out += [(a[0] + (b[0] - a[0]) * k / n, a[1] + (b[1] - a[1]) * k / n) for k in range(1, n + 1)]
    return out, leg["maneuvers"]


def route_to(ph: Device, dest, mode: str):
    ph.sh(f"am start -a android.intent.action.VIEW -d 'geo:{dest[0]},{dest[1]}' {PKG}")
    time.sleep(4)
    ph.tap_text(r"^New route$", timeout=2)
    time.sleep(2)
    ph.tap_text(rf"^{mode}$")
    time.sleep(8)
    ph.tap_text(r"^Start navigation$")
    time.sleep(3)
    ph.tap_text(r"^Start anyway$", timeout=2)
    time.sleep(4)


def roundabout(r: Report, ph: Device):
    with r.check("Roundabout cue", "phone",
                 "Riding a real car route through Carl Berners plass (Oslo): the cue names the exit, and no "
                 "'continue' follows the roundabout.") as c:
        start, dest = (59.9266, 10.7720), (59.9243, 10.7810)
        fixes, mans = valhalla_fixes(start, dest)
        expect(any(m["type"] == 26 for m in mans), "the route no longer passes a roundabout")
        stop_nav(ph)
        ph.geo_fix(*start)
        connect(ph, "MASTER_SAG", wait=5)
        route_to(ph, dest, "Car")
        seen, after = None, None
        for i, (lat, lng) in enumerate(fixes[:34]):
            ph.geo_fix(lat, lng)
            time.sleep(1)
            if i >= 12 and i % 3 == 0:
                top = " | ".join(n.text for n in ph.ui() if n.y < 260)
                if seen is None and "roundabout" in top:
                    seen = top
                    r.shot(c, ph, "approaching the roundabout")
                elif seen and "roundabout" not in top and after is None:
                    after = top
                    r.shot(c, ph, "after the roundabout")
        c.notes.append(f"cue: {seen}")
        c.notes.append(f"next: {after}")
        expect(seen and re.search(r"Take exit \d+ at the roundabout", seen), "no exit in the roundabout cue")
        expect(after and "Continue" not in after.split("|")[1], "a 'continue' cue followed the roundabout")
        stop_nav(ph)
        ph.tap_text(r"^Back to dashboard$", timeout=2)


def round_trip(r: Report, ph: Device):
    with r.check("Round trip does not arrive at home", "phone",
                 "Home, a stop 550 m north, back home (Bike, routed): starting at home does not count as arrived.") as c:
        stop_nav(ph)
        ph.geo_fix(*HOME)
        connect(ph, "MASTER_SAG", wait=5)
        ph.sh(f"am start -a android.intent.action.VIEW -d 'geo:59.9189,10.7522' {PKG}")
        time.sleep(4)
        ph.tap_text(r"^New route$", timeout=2)
        time.sleep(2)
        ph.sh(f"am start -a android.intent.action.VIEW -d 'geo:59.91392,10.75221' {PKG}")
        time.sleep(4)
        ph.tap_text(r"^Add as next$", timeout=3)
        time.sleep(2)
        ph.tap_text(r"^Bike$")
        time.sleep(8)
        ph.log_clear()
        ph.tap_text(r"^Start navigation$")
        time.sleep(3)
        ph.tap_text(r"^Start anyway$", timeout=2)
        time.sleep(4)
        for lat in (59.91392, 59.91386, 59.91380, 59.91390, 59.91400, 59.91410):
            ph.geo_fix(lat, 10.7522)
            time.sleep(2)
        log = ph.log()
        along = re.findall(r"TBT offBy=\d+m along=(\d+)", log)
        c.notes.append(f"along at home: {along[:4]}")
        r.shot(c, ph, "guiding out from home")
        expect("Navigation started, mode=TURN_BY_TURN, 3 stops" in log, "the round trip did not start")
        expect("HANDLE-ARRIVAL" not in log, "it arrived at the start")
        stop_nav(ph)
        ph.tap_text(r"^Back to dashboard$", timeout=2)
