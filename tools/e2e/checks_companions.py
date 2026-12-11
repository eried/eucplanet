"""Companion checks: the Amazfit bridge (a scripted watch), the HUD glasses
app, the Wear OS watch, and a Garmin watch in the Connect IQ simulator."""
from __future__ import annotations

import json
import os
import re
import subprocess
import time
import urllib.request
from pathlib import Path

from checks_phone import connect, disconnect, fresh
from lib import HUD_PKG, PKG, Device, Report, Skipped, expect

AMAZFIT_PORT = 28193


def amazfit_get(path="/state"):
    with urllib.request.urlopen(f"http://127.0.0.1:{AMAZFIT_PORT}{path}", timeout=8) as r:
        return r.status, r.read().decode()


def amazfit_post(cmd: str):
    req = urllib.request.Request(f"http://127.0.0.1:{AMAZFIT_PORT}/control", data=json.dumps({"cmd": cmd}).encode(),
                                 headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=8) as r:
        return r.status


def run_amazfit(r: Report, ph: Device, ctx: dict):
    with r.check("Amazfit: live data to the watch", "amazfit",
                 "A scripted watch polls /state like the Zepp side service and gets the wheel's live frame.") as c:
        fresh(ph)
        connect(ph, "MASTER_SAG", wait=8)
        ph.forward(AMAZFIT_PORT, AMAZFIT_PORT)
        status, body = amazfit_get()
        frame = json.loads(body)
        c.notes.append(f"keys: {sorted(frame)[:12]}  connected={frame.get('c')} speed={frame.get('s')}")
        expect(status == 200 and frame.get("c") in (True, 1), "the frame does not say connected")
        r.shot(c, ph, "phone serving the Amazfit frame")

    with r.check("Amazfit: only the watch's own buttons reach the wheel", "amazfit",
                 "Another app posting safety off, lock or custom frames is refused; the horn and light on the "
                 "watch's buttons go through, and the light makes auto-lights step aside.") as c:
        ph.log_clear()
        for cmd in ("action:SAFETY_OFF", "action:LOCK_TOGGLE", "action:B:0f1e2d3c", "horn", "light_on"):
            amazfit_post(cmd)
        time.sleep(3)
        log = ph.log()
        refused = re.findall(r"Amazfit control refused, not on a watch button: (\S+)", log)
        c.notes.append(f"refused: {refused}")
        expect(set(refused) == {"action:SAFETY_OFF", "action:LOCK_TOGGLE", "action:B:0f1e2d3c"}, "wrong refusals")
        expect("Auto-lights suspended" in log or "auto-lights" in log.lower(), "the light did not go through the shared action")

    with r.check("Amazfit: no buzz storm", "amazfit",
                 "Vibrate hints queue only while a watch polls (or polled in the last 15 s), at most two; a watch "
                 "back after a long gap gets at most those two, not one per alarm.") as c:
        with ph.database(write=True) as db:
            db.execute("delete from alarm_rules where name='E2E vibe'")
            db.execute("""insert into alarm_rules(name,enabled,sortOrder,metric,comparator,threshold,beepEnabled,beepFrequency,
                beepDurationMs,beepCount,beepModulation,beepGapMs,beepTransitionPct,beepWaveform,beepEffect,beepVolume,
                beepVolumeModulation,beepModulationReachPct,beepVolumeReachPct,voiceEnabled,voiceText,vibrateEnabled,
                vibrateDurationMs,vibrateTarget,cooldownSeconds,repeatWhileActive,leadTimeMs,wheelAddress,wheelName)
                values('E2E vibe',1,0,'SPEED','GREATER_EQUAL',3.0,0,1000,120,1,0,100,50,0,0,10,0,100,100,0,'',1,200,
                'WATCH',3,1,0,NULL,NULL)""")
        try:
            fresh(ph)
            connect(ph, "MASTER_SAG", wait=4)
            amazfit_get()                       # the watch is there
            time.sleep(14)                      # several alarms fire
            ev = json.loads(amazfit_get()[1]).get("ev", [])
            c.notes.append(f"queued while polling: {len(ev)}")
            expect(1 <= len(ev) <= 2, "the queue is not capped at two")
            # The watch goes quiet while alarms keep firing. The phone keeps
            # queueing for 15 s after the last poll (a watch polls every second,
            # so a short gap is not "gone"), capped at two; after that nothing
            # more is queued, so a watch back after 40 s gets at most the two.
            time.sleep(40)
            ev2 = json.loads(amazfit_get()[1]).get("ev", [])
            c.notes.append(f"queued while away: {len(ev2)}")
            expect(len(ev2) <= 2, "hints piled up with no watch polling")
        finally:
            with ph.database(write=True) as db:
                db.execute("delete from alarm_rules where name='E2E vibe'")
            ph.forward_remove(AMAZFIT_PORT)


def run_hud(r: Report, ph: Device, ctx: dict):
    apk = ctx.get("hud_apk")
    with r.check("HUD: forged install status ignored", "hud",
                 "Another app sending the HUD an install status is ignored (it would launch intents with the HUD's rights).") as c:
        if not apk:
            raise Skipped("no --hud-apk")
        ph.install(apk)
        ph.start(HUD_PKG, ".HudActivity")
        time.sleep(5)
        ph.log_clear()
        ph.sh(f"am start -n {HUD_PKG}/.HudActivity -a com.eried.eucplanet.hud.INSTALL_STATUS "
              "--ei android.content.pm.extra.STATUS -1 --es android.content.pm.extra.STATUS_MESSAGE forged")
        expect(ph.wait_log(r"install status without our token, ignored", 8), "the forged status was acted on")
        r.shot(c, ph, "HUD app")

    with r.check("HUD: no late presses", "hud",
                 "A press with no phone linked is dropped; linked, it reaches the phone's light action.") as c:
        if not apk:
            raise Skipped("no --hud-apk")
        ph.log_clear()
        ph.key("DPAD_CENTER")
        expect(ph.wait_log(r"command dropped, no phone linked", 6), "an unlinked press was queued")
        ph.stop(HUD_PKG)
        ph.setprop("debug.eucplanet.hud.force", "true")
        ph.setprop("debug.eucplanet.hud.peer", "127.0.0.1:28080")
        try:
            fresh(ph)
            ph.start(HUD_PKG, ".HudActivity")
            time.sleep(20)
            ph.log_clear()
            ph.key("DPAD_CENTER")
            expect(ph.wait_log(r"HUD command: ToggleLight", 8), "a linked press did not reach the phone")
            expect(ph.wait_log(r"executeAction key=LIGHT_TOGGLE", 5), "the press did not use the shared light action")
            r.shot(c, ph, "HUD linked to the phone")
        finally:
            ph.setprop("debug.eucplanet.hud.force", "")
            ph.setprop("debug.eucplanet.hud.peer", "")
            ph.stop(HUD_PKG)


def run_wear(r: Report, ph: Device, w: Device | None, ctx: dict):
    with r.check("Wear OS: watch app version", "wear",
                 "Which watch app is installed and where it came from (the Play Store or a local build).") as c:
        if w is None:
            raise Skipped("no --watch")
        if ctx.get("wear_apk") and not ctx.get("wear_from_play"):
            w.install(ctx["wear_apk"])
        name, code, installer = w.installed_version(PKG)
        c.notes.append(f"watch: {name} ({code}) installer={installer or 'none (sideloaded)'}")
        pname, pcode, pinst = ph.installed_version(PKG)
        c.notes.append(f"phone: {pname} ({pcode}) installer={pinst or 'none (sideloaded)'}")
        expect(code, "the watch app is not installed")
        if ctx.get("wear_from_play"):
            expect(installer == "com.android.vending", "the watch app did not come from the Play Store")

    with r.check("Wear OS: dial shows the wheel", "wear",
                 "With the virtual wheel on the phone, the watch app shows live speed and battery.") as c:
        if w is None:
            raise Skipped("no --watch")
        if "com.google.android.wearable.app" not in ph.sh("pm list packages com.google.android.wearable.app"):
            raise Skipped("the phone has no Wear OS app, so it cannot pair with the watch emulator")
        ph.forward(5601, 5601)
        fresh(ph)
        connect(ph, "MASTER_SAG", wait=6)
        w.stop()
        w.start(PKG, "com.eried.eucplanet.wear.MainActivity")
        time.sleep(12)
        texts = w.texts()
        c.notes.append(f"watch shows: {texts[:14]}")
        r.shot(c, w, "watch dial")
        r.shot(c, ph, "phone with the wheel")
        expect(any(re.fullmatch(r"\d{1,3}", t) for t in texts) or any("%" in t for t in texts),
               "no live numbers on the watch")
        # The watch's own battery ("100") shows even with no phone: the wheel
        # values must have replaced their "--" placeholders too.
        expect(texts.count("--") < 2, "the watch shows placeholders, no wheel data from the phone")

    with r.check("Wear OS: light from the watch", "wear",
                 "The watch's light button goes through the phone's shared light action (auto-lights steps aside).") as c:
        if w is None:
            raise Skipped("no --watch")
        if "com.google.android.wearable.app" not in ph.sh("pm list packages com.google.android.wearable.app"):
            raise Skipped("the phone has no Wear OS app, so it cannot pair with the watch emulator")
        n = w.find(r"(?i)^light|light$|flashlight")
        if not n:
            raise Skipped(f"no light button on this dial layout: {w.texts()[:10]}")
        ph.log_clear()
        w.tap(n.x, n.y)
        expect(ph.wait_log(r"executeAction key=LIGHT_TOGGLE", 8), "the watch press did not reach the shared action")
        r.shot(c, w, "after the light press")


def screenshot_window(process: str, out: Path) -> bool:
    """A Windows desktop window (the Garmin simulator) to PNG, by process name."""
    if os.name != "nt":
        return False
    ps = f"""
Add-Type -AssemblyName System.Drawing
Add-Type @'
using System; using System.Runtime.InteropServices;
public class W {{ [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
 [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
 public struct RECT {{ public int L, T, R, B; }} }}
'@
$p = Get-Process {process} -ErrorAction SilentlyContinue | ? {{ $_.MainWindowHandle -ne 0 }} | Select -First 1
if (-not $p) {{ exit 2 }}
[W]::SetForegroundWindow($p.MainWindowHandle) | Out-Null; Start-Sleep -Milliseconds 600
$r = New-Object W+RECT; [W]::GetWindowRect($p.MainWindowHandle, [ref]$r) | Out-Null
$b = New-Object System.Drawing.Bitmap ($r.R-$r.L), ($r.B-$r.T)
$g = [System.Drawing.Graphics]::FromImage($b); $g.CopyFromScreen($r.L, $r.T, 0, 0, $b.Size)
$b.Save('{out}'); $g.Dispose(); $b.Dispose()
"""
    subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True, timeout=60)
    return out.exists()


def run_garmin(r: Report, ph: Device, ctx: dict):
    sdk = ctx.get("garmin_sdk")
    key = ctx.get("garmin_key")
    device = ctx.get("garmin_device", "fenix7")
    with r.check("Garmin: dial in the simulator shows the wheel", "garmin",
                 f"The watch app built for {device} runs in the Connect IQ simulator and receives the phone's live frames.") as c:
        if not ph.is_emulator:
            raise Skipped("the simulator link (TETHERED) works only with the Android emulator")
        if not (sdk and key and Path(key).exists()):
            raise Skipped("needs --garmin-sdk and --garmin-key (the store key, never a generated one)")
        key = str(Path(key).resolve())  # monkeyc runs in garmin-watch-app, so a relative key would miss
        bindir = Path(sdk) / "bin"
        app_dir = Path(ctx["repo"]) / "garmin-watch-app"
        prg = app_dir / "build" / f"e2e-{device}.prg"
        prg.parent.mkdir(exist_ok=True)
        b = subprocess.run([str(bindir / "monkeyc.bat"), "-f", "monkey.jungle", "-o", str(prg), "-y", key, "-d", device, "-w"],
                           cwd=app_dir, capture_output=True, text=True, timeout=600, shell=False)
        expect(prg.exists(), f"monkeyc failed: {(b.stdout + b.stderr)[-400:]}")
        if not any("simulator" in l.lower() for l in subprocess.run(["tasklist"], capture_output=True, text=True).stdout.splitlines()):
            subprocess.Popen([str(bindir / "simulator.exe")], cwd=bindir)
            time.sleep(8)
        subprocess.Popen([str(bindir / "monkeydo.bat"), str(prg), device], cwd=bindir)
        time.sleep(10)
        ph.forward(7381, 7381)
        ph.log_clear()
        fresh(ph)
        connect(ph, "MASTER_SAG", wait=15)
        log = ph.log()
        c.notes.append(" / ".join(re.findall(r"GarminBridge: ([^\n]{0,80})", log)[:6]))
        expect("Connect IQ SDK ready" in log, "the phone never reached the Connect IQ simulator")
        png = r.shots / f"garmin_{device}.png"
        if screenshot_window("simulator", png):
            r.shot_file(c, png, f"{device} in the simulator")
        r.shot(c, ph, "phone with the wheel")
