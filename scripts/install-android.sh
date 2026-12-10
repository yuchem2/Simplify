#!/bin/sh
# Builds the Android app (Release) and installs it on the phone connected by USB, keeping its data.
#
# Release is signed with this computer's debug key (~/.android/debug.keystore), the key whose SHA-1 the
# Google Cloud project's Android OAuth client lists; another key would break Google sign-in and could not
# update the installed app.
#
# Usage: scripts/install-android.sh [device serial]   (or ANDROID_SERIAL; `adb devices` lists them)
set -eu

cd "$(dirname "$0")/../Apps/android"
: "${JAVA_HOME:=/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export JAVA_HOME
ADB="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
APK=app/build/outputs/apk/release/app-release.apk

if [ -n "${1:-}" ]; then export ANDROID_SERIAL="$1"; fi
if [ -z "${ANDROID_SERIAL:-}" ]; then
  devices=$("$ADB" devices | awk 'NR > 1 && $2 == "device" { print $1 }')
  count=$(printf '%s' "$devices" | grep -c . || true)
  if [ "$count" -ne 1 ]; then
    echo "Connect one device, or name it: scripts/install-android.sh <serial>" >&2
    "$ADB" devices -l >&2
    exit 1
  fi
  export ANDROID_SERIAL="$devices"
fi

./gradlew -q :app:assembleRelease

# -r keeps the app's data. A copy signed with another key cannot be updated; uninstalling it would delete
# its memos and passwords, so that is left to the person.
if ! "$ADB" install -r "$APK"; then
  echo "Install failed. If it says INSTALL_FAILED_UPDATE_INCOMPATIBLE, the installed app has another signature:" >&2
  echo "sync its memos first, then 'adb uninstall dev.yoom.simplify' and run this again." >&2
  exit 1
fi
"$ADB" shell am start -n dev.yoom.simplify/.MainActivity >/dev/null
echo "Installed on $ANDROID_SERIAL"
