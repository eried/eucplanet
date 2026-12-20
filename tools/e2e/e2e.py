"""EUC Planet end-to-end suite: one command runs every surface an emulator can
reach (phone, Wear OS watch, HUD app, Amazfit bridge, Garmin simulator) and
writes report.html with a screenshot for each check.

    python tools/e2e/e2e.py --phone emulator-5564 --watch emulator-5566 \\
        --apk app/build/outputs/apk/debug/phone-debug.apk \\
        --hud-apk hud/build/outputs/apk/debug/hud-debug.apk \\
        --wear-apk wear/build/outputs/apk/debug/wear-debug.apk \\
        --garmin-sdk "%APPDATA%/Garmin/ConnectIQ/Sdks/connectiq-sdk-win-9.1.0-..." \\
        --garmin-key garmin-watch-app/developer_key.der --network --out e2e-out

See tools/e2e/README.md. Debug builds only: the checks use the debug-only
test hooks (virtual wheels, test routes) and read the app's own data.
"""
from __future__ import annotations

import argparse
import datetime
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

import checks_companions  # noqa: E402
import checks_phone  # noqa: E402
from lib import PKG, Device, Report  # noqa: E402

SUITES = ("phone", "amazfit", "hud", "wear", "garmin")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--phone", required=True, help="adb serial of the phone or phone emulator")
    ap.add_argument("--watch", help="adb serial of the Wear OS emulator, paired with the phone")
    ap.add_argument("--apk", help="phone debug APK to install first")
    ap.add_argument("--hud-apk", help="HUD debug APK")
    ap.add_argument("--wear-apk", help="watch debug APK (same debug key as the phone)")
    ap.add_argument("--wear-from-play", action="store_true", help="the watch app was installed from the Play Store")
    ap.add_argument("--garmin-sdk", help="Connect IQ SDK folder (has bin/monkeyc.bat, simulator.exe)")
    ap.add_argument("--garmin-key", help="the EUC Planet Connect IQ developer key (.der)")
    ap.add_argument("--garmin-device", default="fenix7")
    ap.add_argument("--network", action="store_true", help="checks that need a real route from the internet")
    ap.add_argument("--keep-data", action="store_true", help="do not clear the app's data first (no welcome tour check)")
    ap.add_argument("--only", help="comma list of suites: " + ",".join(SUITES))
    ap.add_argument("--out", default="e2e-out")
    a = ap.parse_args()

    repo = Path(__file__).resolve().parents[2]
    ph = Device(a.phone)
    w = Device(a.watch) if a.watch else None
    only = set(a.only.split(",")) if a.only else set(SUITES)
    if a.apk:
        ph.install(a.apk)
    if not a.keep_data:
        ph.sh(f"pm clear {PKG}")
    sha = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=repo, capture_output=True, text=True).stdout.strip()
    branch = subprocess.run(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=repo, capture_output=True, text=True).stdout.strip()
    name, code, _ = ph.installed_version()
    out = Path(a.out)
    r = Report(out, "EUC Planet end-to-end run", {
        "When": datetime.datetime.now().strftime("%Y-%m-%d %H:%M"),
        "Code": f"{branch} @ {sha}",
        "Phone": f"{a.phone}, app {name} ({code})",
        "Watch": a.watch or "none",
        "Suites": ", ".join(s for s in SUITES if s in only),
    })
    ctx = dict(repo=str(repo), tour=not a.keep_data, network=a.network, hud_apk=a.hud_apk, wear_apk=a.wear_apk,
               wear_from_play=a.wear_from_play, garmin_sdk=a.garmin_sdk, garmin_key=a.garmin_key,
               garmin_device=a.garmin_device)
    try:
        if "phone" in only:
            checks_phone.run(r, ph, ctx)
        if "amazfit" in only:
            checks_companions.run_amazfit(r, ph, ctx)
        if "hud" in only:
            checks_companions.run_hud(r, ph, ctx)
        if "wear" in only:
            checks_companions.run_wear(r, ph, w, ctx)
        if "garmin" in only:
            checks_companions.run_garmin(r, ph, ctx)
    finally:
        r.write()
    fails = [c.name for c in r.checks if c.status == "fail"]
    print(f"\n{len(r.checks)} checks, {len(fails)} failed. Report: {out / 'report.html'}")
    for f in fails:
        print("  FAIL", f)
    sys.exit(1 if fails else 0)


if __name__ == "__main__":
    main()
