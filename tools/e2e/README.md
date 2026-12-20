# End-to-end suite

One command drives a debug build on emulators the way a rider would, across
every surface an emulator can reach, and writes `report.html` with a
screenshot for each check. Python 3 standard library and the Android SDK only.

| Suite | What it drives |
| --- | --- |
| `phone` | cold start, welcome tour, weather panel, the virtual V14, P6, KingSong and Begode, alarm cooldown, Stop All with a recording, route arrival, roundabout cue (real Oslo route), round trip, shared address, atomic settings toggle, picture-in-picture, engine previews, voice retry |
| `amazfit` | a scripted watch polls the phone's Amazfit bridge: live frame, refused commands, light through the shared action, vibrate queue cap |
| `hud` | the HUD app on the same emulator: forged install status, unlinked presses, a linked press reaching the phone |
| `wear` | the Wear OS emulator paired with the phone: app version and source, live dial, light from the watch |
| `garmin` | the watch app built for one device, run in the Connect IQ simulator, receiving the phone's frames |

## Run it

```bash
./gradlew :app:assembleDebug :hud:assembleDebug :wear:assembleDebug
adb -s emulator-5564 forward tcp:5601 tcp:5601     # pairs the watch emulator
python tools/e2e/e2e.py --phone emulator-5564 --watch emulator-5566 \
  --apk app/build/outputs/apk/debug/phone-debug.apk \
  --hud-apk hud/build/outputs/apk/debug/hud-debug.apk \
  --wear-apk wear/build/outputs/apk/debug/wearos-debug.apk \
  --garmin-sdk "$APPDATA/Garmin/ConnectIQ/Sdks/<sdk folder>" \
  --garmin-key garmin-watch-app/developer_key.der \
  --network --out e2e-out
```

- `--only phone,amazfit` runs some suites. The exit code is 1 when a check fails.
- It **clears the phone app's data** first (`pm clear`), so the welcome tour
  shows. Add `--keep-data` on a phone whose data matters.
- `--network` adds the checks that fetch a real route from Valhalla.
- `--wear-from-play`: the watch app came from the Play Store; the suite then
  only reads its version and source and expects the Play installer. A Play
  watch app pairs only with the Play phone app (Play re-signs both).
- Garmin needs the store key restored to `garmin-watch-app/developer_key.der`
  (see docs/GARMIN_SETUP.md, never a generated key) and runs on an emulator only:
  the simulator link is the debug build's TETHERED mode over `adb forward 7381`.
- On a real phone the checks that need simulated GPS or turn a system package
  off are skipped.

The test routes and rides are generated (Oslo test coordinates, virtual
wheels), never a rider's real trips or places.
