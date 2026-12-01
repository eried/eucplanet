#!/bin/sh
# Xcode build phase: stamps the built Info.plist with the app's real version,
# so a build from Xcode (simulator, debug, deploy-device.sh) shows what the
# Android app and TestFlight show instead of the project's 0.1 (1).
#
# The version is Android's versionName in app/build.gradle.kts, the same
# source testflight.sh reads; the build number is the commit count, as
# testflight.sh numbers its uploads. testflight.sh sets MARKETING_VERSION and
# CURRENT_PROJECT_VERSION itself, and then this leaves the plist alone.
set -e
PLIST="$TARGET_BUILD_DIR/$INFOPLIST_PATH"
[ -f "$PLIST" ] || exit 0
cd "$SRCROOT/.."
if [ "$MARKETING_VERSION" = "0.1" ]; then
  VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts | head -n 1)
  [ -n "$VERSION" ] && /usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $VERSION" "$PLIST"
fi
if [ "$CURRENT_PROJECT_VERSION" = "1" ]; then
  BUILD=$(git rev-list --count HEAD 2>/dev/null || true)
  [ -n "$BUILD" ] && /usr/libexec/PlistBuddy -c "Set :CFBundleVersion $BUILD" "$PLIST"
fi
# The branch, the HEAD commit time and the build configuration, for About
# and the DEV footer, as Android bakes GIT_BRANCH, BUILD_STAMP and DEBUG into
# BuildConfig (IosDashboardHost reads them).
stamp() {
  /usr/libexec/PlistBuddy -c "Delete :$1" "$PLIST" >/dev/null 2>&1 || true
  /usr/libexec/PlistBuddy -c "Add :$1 $2 $3" "$PLIST"
}
BRANCH=$(git rev-parse --abbrev-ref HEAD 2>/dev/null || true)
EPOCH=$(git log -1 --format=%ct 2>/dev/null || date +%s)
STAMP=$(TZ=UTC date -r "$EPOCH" +%y%m%d.%H%M)
stamp EUCGitBranch string "$BRANCH"
stamp EUCBuildStamp string "$STAMP"
if [ "$CONFIGURATION" = "Debug" ]; then stamp EUCDebugBuild string YES; else stamp EUCDebugBuild string NO; fi
exit 0
