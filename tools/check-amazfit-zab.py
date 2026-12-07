"""Fail when the Zepp OS bundle leaves out a watch that app.json targets.

usage: python tools/check-amazfit-zab.py <bundle.zab> <app.json>

zeus build quietly drops any deviceSource it does not know, and the store then
never offers the app on that watch. The Cheetah 2 Ultra was listed under ids
that are not its own and went missing from the store that way.
"""
import json
import sys
import zipfile


def main():
    zab, app_json = sys.argv[1], sys.argv[2]
    with zipfile.ZipFile(zab) as z:
        manifest = json.loads(z.read("manifest.json"))
    packaged = {p["deviceSource"] for zpk in manifest["zpks"] for p in zpk["platforms"]}
    with open(app_json, encoding="utf-8") as f:
        app = json.load(f)
    wanted = {}
    for target in app["targets"].values():
        for p in target["platforms"]:
            wanted[p["deviceSource"]] = p["name"]
    missing = sorted(set(wanted) - packaged)
    if missing:
        for ds in missing:
            print(f"not in the bundle: {wanted[ds]} ({ds})")
        print("zeus build does not know these deviceSource ids; check them against the Zepp device list.")
        sys.exit(1)
    print(f"all {len(wanted)} targeted devices are in the bundle")


if __name__ == "__main__":
    main()
