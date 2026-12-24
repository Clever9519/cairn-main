#!/usr/bin/env bash
# The whole app with a throwaway vault, on an emulator (ScreenShowDeviceTest, test code only).
#   tools/show.sh [-s emulator-N] [stay=600] [theme=light|dark] [fresh=true] [decoy=true] [empty=true] [font=1.3] [backup=true] [scan=true]
#                 [locked=true [at=N]]  (the pages seen without an open vault; Page down and Page up move)
#                 [pro=trial|last|ended|owned|pending|noprice|loading]
#   tools/show.sh [-s emulator-N] shot <file.png> | tap "<text or description>" | back | front | stop
# NOBUILD=1 skips the Gradle build and uses the APK already there.
cd "$(dirname "$0")/.." || exit 2
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$HOME/android-toolchain/android-sdk/platform-tools/adb.exe}"
SERIAL=emulator-5582
if [ "$1" = "-s" ]; then SERIAL="$2"; shift 2; fi
case "$SERIAL" in emulator-*) ;; *) echo "Refused: $SERIAL is not an emulator." >&2; exit 2 ;; esac
adb() { "$ADB" -s "$SERIAL" "$@"; }
PKG=com.cairnlabs.core.shared.test
ACTIVITY=$PKG/com.cairnlabs.core.show.ShowActivity

case "$1" in
  shot)
    [ -n "$2" ] || { echo "shot needs a file name" >&2; exit 2; }
    mkdir -p "$(dirname "$2")"
    adb exec-out screencap -p >"$2" && echo "$2"
    ;;
  tap)
    [ -n "$2" ] || { echo "tap needs a text" >&2; exit 2; }
    adb shell uiautomator dump /sdcard/show-ui.xml >/dev/null || exit 1
    nodes=$(adb exec-out cat /sdcard/show-ui.xml | sed 's/></>\n</g')
    # An exact text or description first, then one that contains it.
    node=$(printf '%s\n' "$nodes" | grep -F -m1 -e "text=\"$2\"" -e "content-desc=\"$2\"")
    [ -n "$node" ] || node=$(printf '%s\n' "$nodes" | grep -i -m1 -E "(text|content-desc)=\"[^\"]*$(printf '%s' "$2" | sed 's/[][\.*^$()+?{}|]/\\&/g')")
    [ -n "$node" ] || { echo "Not on screen: $2" >&2; exit 1; }
    set -- $(printf '%s' "$node" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p')
    adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
    ;;
  back) adb shell input keyevent KEYCODE_BACK ;;
  front) adb shell am start -n "$ACTIVITY" >/dev/null ;;
  stop)
    adb shell am force-stop $PKG
    adb shell pm clear $PKG >/dev/null 2>&1
    echo stopped
    ;;
  ''|*=*)
    APK=shared/build/outputs/apk/androidTest/shared-androidTest.apk
    if [ -z "$NOBUILD" ]; then
      mkdir -p build
      ./gradlew :shared:assembleAndroidDeviceTest --console=plain >build/show-build.log 2>&1 ||
        { grep -E '^e: |error:|What went wrong' -A2 build/show-build.log | head -20; exit 1; }
    fi
    [ -f "$APK" ] || APK=$(find shared/build/outputs/apk -name '*.apk' | head -1)
    args=(-e show true -e class com.cairnlabs.core.show.ScreenShowDeviceTest)
    for a in "$@"; do args+=(-e "${a%%=*}" "${a#*=}"); done
    adb shell am force-stop $PKG
    adb install -r -g "$APK" >/dev/null || exit 1
    adb shell pm clear $PKG >/dev/null
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard >/dev/null 2>&1
    # Clearing the log can fail on this Android, so count what an earlier show left and wait for more.
    ready() { adb logcat -d -s VaultShow:I | grep -c READY; }
    crashes() { adb logcat -d -s AndroidRuntime:E TestRunner:E | grep -cE 'FATAL|failed:'; }
    adb logcat -c 2>/dev/null
    had=$(ready); bad=$(crashes)
    adb shell am instrument "${args[@]}" $PKG/androidx.test.runner.AndroidJUnitRunner >/dev/null || exit 1
    for i in $(seq 1 90); do
      if [ "$(ready)" -gt "$had" ]; then echo "open on $SERIAL"; exit 0; fi
      if [ "$(crashes)" -gt "$bad" ]; then break; fi
      sleep 1
    done
    echo "The first screen was not drawn." >&2
    adb logcat -d -s AndroidRuntime:E TestRunner:E | tail -30 >&2
    exit 1
    ;;
  *) sed -n '2,7p' tools/show.sh >&2; exit 2 ;;
esac
