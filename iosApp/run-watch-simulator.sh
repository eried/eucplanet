#!/bin/sh
# Runs the Apple Watch app on the watch simulator paired with an iPhone
# simulator. The iPhone app carries it (Embed Watch Content), so build that
# first: sh iosApp/run-simulator.sh [name], then
#   sh iosApp/run-watch-simulator.sh [iPhone simulator name]
# Boot order matters: with the watch up before the phone, the watch app
# shows No phone. This boots the watch only after the phone.
set -e
cd "$(dirname "$0")/.."
NAME="${1:-iPhone 17}"
APP=build/ios-derived/Build/Products/Debug-iphonesimulator/EucPlanet.app
[ -d "$APP/Watch/EucPlanetWatch.app" ] || { echo "Build the iPhone app first: sh iosApp/run-simulator.sh \"$NAME\""; exit 1; }
PHONE=$(xcrun simctl list devices available | grep -m1 "    $NAME (" | grep -oE '[0-9A-F-]{36}')
WATCH=$(xcrun simctl list pairs | grep -B1 "Phone: .*($PHONE)" | grep -oE 'Watch: .*\(([0-9A-F-]{36})\)' | grep -oE '[0-9A-F-]{36}' | head -1)
[ -n "$WATCH" ] || { echo "No watch simulator paired with $NAME"; exit 1; }
xcrun simctl boot "$PHONE" 2>/dev/null || true
xcrun simctl bootstatus "$PHONE" -b >/dev/null
xcrun simctl boot "$WATCH" 2>/dev/null || true
xcrun simctl bootstatus "$WATCH" -b >/dev/null
xcrun simctl install "$WATCH" "$APP/Watch/EucPlanetWatch.app"
xcrun simctl launch "$WATCH" com.eried.eucplanet.ios.watchkitapp
echo "Watch $WATCH ready; launch the phone app (SIMCTL_CHILD_EUC_CONNECT=VIRTUAL:V14 for a wheel)."
