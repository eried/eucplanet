"""Device control, UI reading, logs and the report for the end-to-end suite.

Standard library only, so a fresh machine needs nothing but Python 3 and the
Android SDK. Every check drives a real build on an emulator (or a phone) over
adb, the same way a rider would, and keeps a screenshot of what it saw.
"""
from __future__ import annotations

import html
import json
import os
import re
import shutil
import sqlite3
import subprocess
import tempfile
import time
import traceback
from contextlib import contextmanager
from dataclasses import dataclass, field
from pathlib import Path

PKG = "com.eried.eucplanet"
HUD_PKG = "com.eried.eucplanet.hud"
RECEIVER = PKG + "/.survey.SurveyControlReceiver"
SURVEY = "com.eried.eucplanet.SURVEY_"


def find_adb() -> str:
    env = os.environ.get("ADB")
    if env:
        return env
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or os.path.join(
        os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk")
    exe = "adb.exe" if os.name == "nt" else "adb"
    p = os.path.join(sdk, "platform-tools", exe)
    return p if os.path.exists(p) else exe


ADB = find_adb()


@dataclass
class Node:
    x: int
    y: int
    text: str
    bounds: tuple


class Device:
    """One adb target: the phone, the watch, or the HUD's host."""

    def __init__(self, serial: str):
        self.serial = serial
        self.is_emulator = serial.startswith("emulator-")
        self._log_mark = None

    # --- adb ---------------------------------------------------------------
    def adb(self, *args, timeout=120, binary=False, check=False):
        r = subprocess.run([ADB, "-s", self.serial, *args], capture_output=True, timeout=timeout)
        if check and r.returncode != 0:
            raise RuntimeError(f"adb {' '.join(args)} failed: {r.stderr.decode(errors='replace')[:300]}")
        return r.stdout if binary else r.stdout.decode("utf-8", errors="replace")

    def sh(self, cmd: str, timeout=120) -> str:
        return self.adb("shell", cmd, timeout=timeout)

    def install(self, apk: str):
        out = self.adb("install", "-r", "-d", apk, timeout=300)
        if "Success" not in out:
            raise RuntimeError(f"install {apk} failed: {out.strip()[-300:]}")

    def installed_version(self, pkg=PKG) -> tuple[str, str, str]:
        d = self.sh(f"dumpsys package {pkg}")
        name = re.search(r"versionName=(\S+)", d)
        code = re.search(r"versionCode=(\d+)", d)
        inst = re.search(r"installerPackageName=(\S+)", d)
        return (name.group(1) if name else "", code.group(1) if code else "", inst.group(1) if inst else "")

    def pid(self, pkg=PKG) -> str:
        return self.sh(f"pidof {pkg}").strip()

    def start(self, pkg=PKG, activity=".MainActivity"):
        self.sh(f"am start -n {pkg}/{activity}")

    def stop(self, pkg=PKG):
        self.sh(f"am force-stop {pkg}")

    def grant(self, pkg, *perms):
        for p in perms:
            self.sh(f"pm grant {pkg} android.permission.{p}")

    def broadcast(self, what: str, **extras):
        args = " ".join(f"--es {k} '{v}'" for k, v in extras.items())
        self.sh(f"am broadcast -a {SURVEY}{what} -n {RECEIVER} {args}")

    def key(self, code: str):
        self.sh(f"input keyevent KEYCODE_{code}")

    def tap(self, x, y):
        self.sh(f"input tap {x} {y}")

    def long_press(self, x, y, ms=900):
        self.sh(f"input swipe {x} {y} {x} {y} {ms}")

    def swipe(self, x1, y1, x2, y2, ms=300):
        self.sh(f"input swipe {x1} {y1} {x2} {y2} {ms}")

    def geo_fix(self, lat: float, lng: float):
        if not self.is_emulator:
            raise RuntimeError("GPS fixes need an emulator")
        self.adb("emu", "geo", "fix", f"{lng:.6f}", f"{lat:.6f}")

    def forward(self, local: int, remote: int):
        self.adb("forward", f"tcp:{local}", f"tcp:{remote}")

    def forward_remove(self, local: int):
        self.adb("forward", "--remove", f"tcp:{local}")

    def setprop(self, k: str, v: str):
        self.sh(f"setprop {k} '{v}'")

    # --- logs --------------------------------------------------------------
    def log_clear(self):
        self.adb("logcat", "-c")

    def log(self) -> str:
        return self.adb("logcat", "-d", timeout=60)

    def wait_log(self, pattern: str, timeout=20.0):
        rx = re.compile(pattern)
        end = time.time() + timeout
        while time.time() < end:
            m = rx.search(self.log())
            if m:
                return m
            time.sleep(1)
        return None

    def count_log(self, pattern: str) -> int:
        return len(re.findall(pattern, self.log()))

    # --- screen ------------------------------------------------------------
    def ui(self) -> list[Node]:
        self.sh("uiautomator dump /sdcard/e2e_ui.xml")
        x = self.adb("exec-out", "cat", "/sdcard/e2e_ui.xml")
        out = []
        for m in re.finditer(r"<node [^>]*>", x):
            n = m.group(0)
            t = re.search(r' text="([^"]*)"', n)
            d = re.search(r'content-desc="([^"]*)"', n)
            b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
            label = html.unescape((t.group(1) if t else "") or (d.group(1) if d else ""))
            if label and b:
                x1, y1, x2, y2 = map(int, b.groups())
                out.append(Node((x1 + x2) // 2, (y1 + y2) // 2, label, (x1, y1, x2, y2)))
        return out

    def texts(self) -> list[str]:
        return [n.text for n in self.ui()]

    def find(self, pattern: str, nodes=None):
        rx = re.compile(pattern)
        for n in nodes if nodes is not None else self.ui():
            if rx.search(n.text):
                return n
        return None

    def wait_text(self, pattern: str, timeout=10.0):
        end = time.time() + timeout
        while time.time() < end:
            n = self.find(pattern)
            if n:
                return n
            time.sleep(0.7)
        return None

    def tap_text(self, pattern: str, timeout=8.0) -> bool:
        n = self.wait_text(pattern, timeout)
        if n:
            self.tap(n.x, n.y)
        return n is not None

    def value_below(self, label: str) -> str | None:
        """A dashboard tile's value: the text right under its label."""
        nodes = self.ui()
        lab = self.find(rf"^{label}$", nodes)
        if not lab:
            return None
        below = [n for n in nodes if abs(n.x - lab.x) < 60 and 0 < n.y - lab.y < 120]
        return below[0].text if below else None

    def screencap(self, path: Path):
        path.write_bytes(self.adb("exec-out", "screencap", "-p", binary=True, timeout=60))

    # --- app data (debug builds) ------------------------------------------
    def run_as_read(self, rel: str) -> bytes:
        return self.adb("exec-out", "run-as", PKG, "cat", rel, binary=True)

    def settings_json(self) -> str:
        raw = self.run_as_read("files/datastore/eucplanet_settings.preferences_pb")
        return raw.decode("utf-8", errors="replace")

    @contextmanager
    def database(self, write=False):
        """The app's Room database, pulled with the app stopped; pushed back when [write]."""
        self.stop()
        tmp = Path(tempfile.mkdtemp(prefix="e2e_db_"))
        try:
            for f in ("eucplanet.db", "eucplanet.db-wal", "eucplanet.db-shm"):
                data = self.run_as_read(f"databases/{f}")
                if data and not data.startswith(b"run-as:"):
                    (tmp / f).write_bytes(data)
            con = sqlite3.connect(tmp / "eucplanet.db")
            yield con
            if write:
                con.commit()
                con.execute("pragma wal_checkpoint(TRUNCATE)")
                con.execute("pragma journal_mode=DELETE")
            con.close()
            if write:
                self.adb("push", str(tmp / "eucplanet.db"), "/data/local/tmp/e2e.db")
                self.sh("chmod 644 /data/local/tmp/e2e.db; run-as %s sh -c 'rm -f databases/eucplanet.db-wal "
                        "databases/eucplanet.db-shm; cat /data/local/tmp/e2e.db > databases/eucplanet.db'; "
                        "rm /data/local/tmp/e2e.db" % PKG)
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


# --- report -----------------------------------------------------------------

@dataclass
class Check:
    name: str
    surface: str
    description: str
    status: str = "running"
    notes: list = field(default_factory=list)
    shots: list = field(default_factory=list)
    seconds: float = 0.0


class Failed(Exception):
    pass


class Skipped(Exception):
    pass


class Report:
    def __init__(self, out: Path, title: str, meta: dict):
        self.out = out
        self.shots = out / "shots"
        self.shots.mkdir(parents=True, exist_ok=True)
        self.title = title
        self.meta = meta
        self.checks: list[Check] = []

    @contextmanager
    def check(self, name: str, surface: str, description: str):
        c = Check(name, surface, description)
        self.checks.append(c)
        t0 = time.time()
        print(f"[{surface}] {name} ...", flush=True)
        try:
            yield c
            if c.status == "running":
                c.status = "pass"
        except Skipped as e:
            c.status = "skip"
            c.notes.append(str(e))
        except Failed as e:
            c.status = "fail"
            c.notes.append(str(e))
        except Exception as e:  # a broken step is a failed check, with the cause
            c.status = "fail"
            c.notes.append(f"{type(e).__name__}: {e}")
            c.notes.append(traceback.format_exc(limit=3))
        c.seconds = round(time.time() - t0, 1)
        print(f"    -> {c.status.upper()} ({c.seconds}s) {' | '.join(n for n in c.notes if len(n) < 200)}", flush=True)
        self.write()

    def shot(self, c: Check, dev: Device, label: str):
        fn = f"{len(self.checks):02d}_{re.sub(r'[^a-z0-9]+', '_', c.name.lower())}_{len(c.shots)}"
        png = self.shots / f"{fn}.png"
        try:
            dev.screencap(png)
            c.shots.append((shrink(png), label))
        except Exception as e:
            c.notes.append(f"screenshot failed: {e}")

    def shot_file(self, c: Check, png: Path, label: str):
        if png.exists():
            dst = self.shots / png.name
            if png != dst:
                shutil.copy(png, dst)
            c.shots.append((shrink(dst), label))

    def write(self):
        data = {"title": self.title, "meta": self.meta, "checks": [c.__dict__ for c in self.checks]}
        (self.out / "report.json").write_text(json.dumps(data, indent=1), encoding="utf-8")
        (self.out / "report.html").write_text(render_html(data), encoding="utf-8")


def expect(cond, msg: str):
    if not cond:
        raise Failed(msg)


def shrink(png: Path) -> str:
    """A half-size JPEG of [png] for the report (Windows imaging through
    PowerShell, no Python packages); the PNG name when that is not there."""
    jpg = png.with_suffix(".jpg")
    if os.name == "nt":
        ps = (
            "Add-Type -AssemblyName System.Drawing;"
            f"$i=[System.Drawing.Image]::FromFile('{png}');"
            "$w=[int]($i.Width/2);$h=[int]($i.Height/2);"
            "$b=New-Object System.Drawing.Bitmap $w,$h;"
            "$g=[System.Drawing.Graphics]::FromImage($b);"
            "$g.InterpolationMode='HighQualityBicubic';$g.DrawImage($i,0,0,$w,$h);"
            "$c=[System.Drawing.Imaging.ImageCodecInfo]::GetImageEncoders()|?{$_.MimeType -eq 'image/jpeg'};"
            "$p=New-Object System.Drawing.Imaging.EncoderParameters 1;"
            "$p.Param[0]=New-Object System.Drawing.Imaging.EncoderParameter([System.Drawing.Imaging.Encoder]::Quality,[long]72);"
            f"$b.Save('{jpg}',$c,$p);$g.Dispose();$b.Dispose();$i.Dispose()"
        )
        for shell in ("powershell", "pwsh"):
            try:
                subprocess.run([shell, "-NoProfile", "-Command", ps], capture_output=True, timeout=60)
                if jpg.exists():
                    png.unlink(missing_ok=True)
                    return jpg.name
            except FileNotFoundError:
                continue
    return png.name


def render_html(data: dict) -> str:
    """The report page: a private artifact page as well as a local file."""
    checks = data["checks"]
    counts = {s: sum(1 for c in checks if c["status"] == s) for s in ("pass", "fail", "skip")}
    rows = []
    for c in checks:
        shots = "".join(
            f'<figure><img src="shots/{html.escape(f)}" alt="{html.escape(l)}" loading="lazy"><figcaption>{html.escape(l)}</figcaption></figure>'
            for f, l in c["shots"])
        notes = "".join(f"<li>{html.escape(n)}</li>" for n in c["notes"] if n.strip())
        rows.append(
            f'<section class="check {c["status"]}"><header><span class="badge">{c["status"].upper()}</span>'
            f'<h2>{html.escape(c["name"])}</h2><span class="surface">{html.escape(c["surface"])}</span>'
            f'<span class="secs">{c["seconds"]} s</span></header>'
            f'<p>{html.escape(c["description"])}</p>'
            + (f"<ul>{notes}</ul>" if notes else "")
            + (f'<div class="shots">{shots}</div>' if shots else "")
            + "</section>")
    meta = "".join(f"<div><dt>{html.escape(k)}</dt><dd>{html.escape(str(v))}</dd></div>" for k, v in data["meta"].items())
    return f"""<title>EUC Planet E2E Run</title>
<meta name="claude:viewport-fit-sides" content="cover">
<style>
:root {{ --bg:#f6f7f4; --fg:#1d2320; --muted:#5d6762; --card:#ffffff; --line:#dfe3de;
  --pass:#1f7a46; --fail:#b3261e; --skip:#8a6d00; --accent:#0f6e74; }}
@media (prefers-color-scheme: dark) {{ :root:not([data-theme="light"]) {{ --bg:#121614; --fg:#e7ece8; --muted:#9aa59f;
  --card:#1b201d; --line:#2c332f; --pass:#5ccf8a; --fail:#ff8a80; --skip:#e6c25a; --accent:#5fc6cc; color-scheme:dark }} }}
:root[data-theme="dark"] {{ --bg:#121614; --fg:#e7ece8; --muted:#9aa59f; --card:#1b201d; --line:#2c332f;
  --pass:#5ccf8a; --fail:#ff8a80; --skip:#e6c25a; --accent:#5fc6cc; color-scheme:dark }}
body {{ background:var(--bg); color:var(--fg); font:15px/1.5 system-ui,-apple-system,Segoe UI,Roboto,sans-serif; margin:0;
  padding-left:max(16px,env(safe-area-inset-left,0px)); padding-right:max(16px,env(safe-area-inset-right,0px)); padding-block:24px; }}
main {{ max-width:1100px; margin:0 auto; display:flex; flex-direction:column; gap:16px; }}
h1 {{ font-size:1.6rem; margin:0; text-wrap:balance; }}
.summary {{ display:flex; gap:12px; flex-wrap:wrap; }}
.pill {{ padding:4px 12px; border-radius:999px; border:1px solid var(--line); background:var(--card); font-weight:600; }}
.pill.pass {{ color:var(--pass); }} .pill.fail {{ color:var(--fail); }} .pill.skip {{ color:var(--skip); }}
dl {{ display:grid; grid-template-columns:repeat(auto-fit,minmax(220px,1fr)); gap:4px 16px; margin:0; }}
dt {{ color:var(--muted); font-size:.8rem; text-transform:uppercase; letter-spacing:.04em; }} dd {{ margin:0 0 6px; overflow-wrap:anywhere; }}
.check {{ background:var(--card); border:1px solid var(--line); border-left:5px solid var(--line); border-radius:10px; padding:12px 16px; min-width:0; }}
.check.pass {{ border-left-color:var(--pass); }} .check.fail {{ border-left-color:var(--fail); }} .check.skip {{ border-left-color:var(--skip); }}
.check header {{ display:flex; align-items:baseline; gap:10px; flex-wrap:wrap; }}
.check h2 {{ font-size:1.05rem; margin:0; }}
.badge {{ font-size:.75rem; font-weight:700; letter-spacing:.05em; }}
.pass .badge {{ color:var(--pass); }} .fail .badge {{ color:var(--fail); }} .skip .badge {{ color:var(--skip); }}
.surface {{ color:var(--accent); font-size:.85rem; }} .secs {{ color:var(--muted); font-size:.8rem; margin-left:auto; }}
.check p {{ margin:6px 0; color:var(--muted); }}
.check ul {{ margin:4px 0 8px; padding-left:20px; font-size:.85rem; white-space:pre-wrap; overflow-wrap:anywhere; }}
.shots {{ display:flex; gap:10px; flex-wrap:wrap; }}
figure {{ margin:0; width:min(240px,100%); }} figure img {{ width:100%; border-radius:8px; border:1px solid var(--line); max-width:100%; }}
figcaption {{ font-size:.8rem; color:var(--muted); }}
</style>
<main>
<h1>{html.escape(data["title"])}</h1>
<div class="summary"><span class="pill pass">{counts['pass']} passed</span><span class="pill fail">{counts['fail']} failed</span><span class="pill skip">{counts['skip']} skipped</span></div>
<dl>{meta}</dl>
{''.join(rows)}
</main>
"""
