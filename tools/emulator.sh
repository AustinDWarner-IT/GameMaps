#!/usr/bin/env bash
# Boot the GameMaps emulator, install the latest debug build, and open the app.
#   tools/emulator.sh          # boot + install + launch
#   tools/emulator.sh drive    # ...then fake-drive a demo route through downtown LA
set -euo pipefail
export ANDROID_HOME="$HOME/Android/Sdk" ANDROID_SDK_ROOT="$HOME/Android/Sdk"
ADB="$ANDROID_HOME/platform-tools/adb"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
GPU="${GPU:-swiftshader_indirect}"   # software GL: this laptop's Intel GPU crashes the emulator in host mode

if ! "$ADB" devices | grep -q '^emulator-'; then
  # setsid + nohup: keep the emulator alive after this script (or its terminal) exits.
  setsid nohup "$ANDROID_HOME/emulator/emulator" -avd GameMapsLite -gpu "$GPU" -no-boot-anim \
    -no-snapshot-save -no-audio >/tmp/gamemaps-emulator.log 2>&1 < /dev/null &
  echo "Booting emulator (log: /tmp/gamemaps-emulator.log)..."
fi
until [ "$("$ADB" -e shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done

"$ADB" -e install -r "$APK" >/dev/null
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do
  "$ADB" -e shell pm grant dev.austin.gamemaps "android.permission.$p" || true
done
"$ADB" -e emu geo fix -118.2468 34.0407 >/dev/null   # start: downtown LA
"$ADB" -e shell am start -n dev.austin.gamemaps/.MainActivity >/dev/null
echo "GameMaps is open in the emulator window."

if [ "${1:-}" = drive ]; then
  echo "Type a destination in the app (e.g. Union Station), tap GO, then this drives there."
  python3 "$ROOT/tools/fake_drive.py" 34.0407,-118.2468 34.0562,-118.2365 --mph 25
fi
