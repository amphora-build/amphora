#!/usr/bin/env bash
# Plugin protocol conformance (17-PLUGIN-ARCHITECTURE, :plugin-tck) on a device:
# builds :plugin-fixture and the :plugin-tck instrumentation APK, installs both and
# runs PluginTckSuite against PLUGIN_PKG. am instrument -w returns when the suite
# finishes (no fixed waits). Exit status: 0 when every test passed, 1 otherwise.
#
#   tools/device/plugin-tck.sh                               the in-tree fixture plugin
#   PLUGIN_PKG=build.amphora.plugin.itch tools/device/plugin-tck.sh    any installed plugin (fixture not installed)
#   SKIP_BUILD=1 tools/device/plugin-tck.sh                  reuse the APKs already built
#   TCK_ARGS='-e slowGameId big-game' tools/device/plugin-tck.sh   extra instrumentation arguments
#
# Device: ANDROID_SERIAL, else the Y700 (HA262AAH) when attached, else the only attached device.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
FIXTURE_PKG='build.amphora.plugin.fixture'
PLUGIN_PKG="${PLUGIN_PKG:-$FIXTURE_PKG}"
RUNNER='build.amphora.plugin.tck.test/androidx.test.runner.AndroidJUnitRunner'
FIXTURE_APK="$ROOT/plugin-fixture/build/outputs/apk/debug/plugin-fixture-debug.apk"
TCK_APK="$ROOT/plugin-tck/build/outputs/apk/androidTest/debug/plugin-tck-debug-androidTest.apk"

if [ -z "${ANDROID_SERIAL:-}" ]; then
  devices="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')"
  if printf '%s\n' "$devices" | grep -qx 'HA262AAH'; then
    ANDROID_SERIAL='HA262AAH'
  elif [ "$(printf '%s\n' "$devices" | grep -c .)" -eq 1 ]; then
    ANDROID_SERIAL="$devices"
  else
    echo "plugin-tck.sh: set ANDROID_SERIAL (attached: ${devices:-none})" >&2
    exit 1
  fi
fi
export ANDROID_SERIAL

if [ -z "${SKIP_BUILD:-}" ]; then
  "$ROOT/gradlew" -p "$ROOT" --console=plain -q :plugin-fixture:assembleDebug :plugin-tck:assembleDebugAndroidTest
fi

if [ "$PLUGIN_PKG" = "$FIXTURE_PKG" ]; then
  adb install -r "$FIXTURE_APK" >/dev/null
fi
adb install -r -t "$TCK_APK" >/dev/null

# Word splitting of TCK_ARGS is intended: it holds "-e key value" pairs.
# shellcheck disable=SC2086
out="$(adb shell am instrument -w -e pluginPackage "$PLUGIN_PKG" ${TCK_ARGS:-} "$RUNNER" | tr -d '\r')"
printf '%s\n' "$out"

# am instrument exits 0 even when tests fail: the verdict is in its output.
if printf '%s\n' "$out" | grep -q '^OK (' &&
  ! printf '%s\n' "$out" | grep -qE 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_RESULT: shortMsg=|Process crashed'; then
  echo "plugin-tck.sh: PASS ($PLUGIN_PKG on $ANDROID_SERIAL)"
  exit 0
fi
echo "plugin-tck.sh: FAIL ($PLUGIN_PKG on $ANDROID_SERIAL)" >&2
exit 1
