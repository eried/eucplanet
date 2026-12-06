#!/bin/sh
# Builds the Apple Watch app and runs it on a paired watch simulator, with
# the iPhone app carrying it as the App Store build will.
#   sh iosApp/run-watch-simulator.sh [iPhone simulator name]
# The iPhone app must be built first (sh iosApp/run-simulator.sh, same name).
# The watch app is not embedded in the project's iPhone target yet: that
# waits for its App ID (com.eried.eucplanet.ios.watchkitapp) on the portal,
# or TestFlight archives fail. Here it goes into a copy of the built app.
set -e
set -o pipefail
cd "$(dirname "$0")/.."
NAME="${1:-iPhone 17}"
OUT=build/ios-watch
xcodebuild -project iosApp/iosApp.xcodeproj -target EucPlanetWatch -configuration Debug -sdk watchsimulator \
  SYMROOT="$PWD/$OUT" OBJROOT="$PWD/$OUT/obj" \
  CODE_SIGN_IDENTITY=- CODE_SIGN_STYLE=Manual DEVELOPMENT_TEAM= PROVISIONING_PROFILE_SPECIFIER= build | grep -E "error:|BUILD (SUCCEEDED|FAILED)"
PHONE=$(xcrun simctl list devices available | grep -m1 "    $NAME (" | grep -oE '[0-9A-F-]{36}')
WATCH=$(xcrun simctl list pairs | grep -B1 "Phone: .*($PHONE)" | grep -oE 'Watch: .*\(([0-9A-F-]{36})\)' | grep -oE '[0-9A-F-]{36}' | head -1)
[ -n "$WATCH" ] || { echo "No watch simulator paired with $NAME"; exit 1; }
# The phone counts the watch app as installed only when it carries it (Watch/).
EMBED="$OUT/embed"
rm -rf "$EMBED" && mkdir -p "$EMBED"
cp -R build/ios-derived/Build/Products/Debug-iphonesimulator/EucPlanet.app "$EMBED/"
mkdir -p "$EMBED/EucPlanet.app/Watch"
cp -R "$OUT/Debug-watchsimulator/EucPlanetWatch.app" "$EMBED/EucPlanet.app/Watch/"
codesign --force --sign - --deep "$EMBED/EucPlanet.app" >/dev/null 2>&1
xcrun simctl boot "$PHONE" 2>/dev/null || true
xcrun simctl boot "$WATCH" 2>/dev/null || true
xcrun simctl bootstatus "$WATCH" -b >/dev/null
xcrun simctl install "$PHONE" "$EMBED/EucPlanet.app"
xcrun simctl install "$WATCH" "$EMBED/EucPlanet.app/Watch/EucPlanetWatch.app"
xcrun simctl launch "$WATCH" com.eried.eucplanet.ios.watchkitapp
echo "Watch $WATCH ready; launch the phone app (SIMCTL_CHILD_EUC_CONNECT=VIRTUAL:V14 for a wheel)."
