#!/bin/bash
# P33.8 boards: runs the board app on iPhone simulators and saves pictures in out/, and what each screen printed (its
# size, the accessibility settings it saw, what VoiceOver would read) in out/board-log.txt. Run build.sh first.
# Usage: shots.sh main | duo        (two parts, so that a stuck iPhone Duo can never cost the main pictures)
set -u
cd "$(dirname "$0")"
mkdir -p out/raw
ID=com.cairnlabs.app.boards
FAILED=0
PART=${1:-main}

say() { echo "$*" | tee -a out/board-log.txt; }

# Starts a simulator of the device type whose name contains $1, waiting at most $2 seconds for it to boot.
start() {
  local type
  type=$(xcrun simctl list devicetypes | grep -F "$1" | grep -oE 'com[.]apple[^)]*' | head -1)
  [ -n "$type" ] || { say "NO DEVICE TYPE $1"; return 1; }
  DEV=$(xcrun simctl create "board $1" "$type") || { say "CANNOT MAKE $1"; return 1; }
  booted "$2" || return 1
  xcrun simctl status_bar "$DEV" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4
  xcrun simctl spawn "$DEV" defaults write com.apple.keyboard.preferences DidShowContinuousPathIntroduction -bool true
  xcrun simctl install "$DEV" build/Cairn.app || { say "INSTALL FAILED $1"; return 1; }
  # The first launch is slow (shaders, fonts): one that nobody looks at.
  xcrun simctl launch "$DEV" $ID -screen photos >/dev/null; sleep 10
  say "STARTED $1 ($type)"
}

# Boots $DEV and waits for it, at most $1 seconds.
booted() {
  xcrun simctl boot "$DEV" 2>/dev/null
  xcrun simctl bootstatus "$DEV" -b >/dev/null 2>&1 & local waiter=$!
  local waited=0
  while kill -0 $waiter 2>/dev/null; do
    sleep 5; waited=$((waited + 5))
    if [ $waited -ge "$1" ]; then kill $waiter 2>/dev/null; say "BOOT TIMED OUT after $1 s"; return 1; fi
  done
  say "BOOTED in about $waited s"
}

look() { xcrun simctl ui "$DEV" "$@" || say "SIMCTL UI FAILED: $*"; sleep 2; }

# name, seconds to wait, then start arguments. DISPLAYS (e.g. "1 3") takes one picture per display (iPhone Duo).
shot() {
  local name=$1 wait=$2; shift 2
  xcrun simctl terminate "$DEV" $ID >/dev/null 2>&1
  xcrun simctl launch --stdout="$PWD/out/raw/$name.txt" --stderr="$PWD/out/raw/$name.err" "$DEV" $ID "$@" >/dev/null \
    || { say "LAUNCH FAILED $name"; FAILED=1; return; }
  sleep "$wait"
  xcrun simctl spawn "$DEV" launchctl list | grep -q $ID || { say "NOT RUNNING $name"; FAILED=1; }
  if [ -n "${DISPLAYS:-}" ]; then
    for d in $DISPLAYS; do xcrun simctl io "$DEV" screenshot --display="$d" "out/$name-display$d.png" >/dev/null 2>&1 || say "NO PICTURE $name display $d"; done
  else
    xcrun simctl io "$DEV" screenshot "out/$name.png" >/dev/null 2>&1 || say "NO PICTURE $name"
  fi
  cat "out/raw/$name.txt" >> out/board-log.txt 2>/dev/null
}

main() {
  start "iPhone 17 (" 300 || exit 1
  for mode in light dark; do
    look appearance $mode
    ax=no; [ $mode = light ] && ax=yes
    shot $mode-unlock 6 -screen unlock -ax $ax
    shot $mode-typing 4 -screen typing
    shot $mode-photos 6 -screen photos -ax $ax
    shot $mode-select 4 -screen select
    shot $mode-viewer 6 -screen viewer -ax $ax
    shot $mode-info 6 -screen info
    shot $mode-files 6 -screen files -ax $ax
    shot $mode-vault 6 -screen vault -ax $ax
    shot $mode-backup 7 -screen backup -ax $ax
    shot $mode-pro 7 -screen pro -ax $ax
  done
  shot camera 6 -screen camera -ax yes
  shot camera-recording 6 -screen camerarec -ax yes
  shot camera-settings 6 -screen camerasettings -ax yes
  look appearance light
  look content_size accessibility-extra-large
  for s in unlock photos viewer files vault backup pro camera; do shot large-text-$s 6 -screen $s; done
  look content_size large

  # Reduce Transparency, Reduce Motion and Increase Contrast. The first two have no simctl switch: they are written to
  # the simulator's settings and the phone restarts. Each picture's log line says whether the app saw them.
  look increase_contrast enabled
  xcrun simctl spawn "$DEV" defaults write com.apple.Accessibility EnhancedBackgroundContrastEnabled -bool true
  xcrun simctl spawn "$DEV" defaults write com.apple.Accessibility ReduceMotionEnabled -bool true
  xcrun simctl shutdown "$DEV"
  booted 240 && {
    xcrun simctl status_bar "$DEV" override --time 9:41 --batteryState charged --batteryLevel 100 --wifiBars 3 --cellularBars 4
    for mode in light dark; do
      look appearance $mode
      for s in photos viewer camera pro backup; do shot reduced-$mode-$s 6 -screen $s; done
    done
  }
  xcrun simctl shutdown "$DEV"

  # The iPhone 12's size (iPhone 17e, 6.1 inches).
  start "iPhone 17e" 300 && {
    look appearance light
    for s in unlock photos camera pro; do shot small-$s 6 -screen $s; done
    xcrun simctl shutdown "$DEV"
  } || FAILED=1
}

duo() {
  say "XCODE $(xcodebuild -version | tr '\n' ' ')"
  say "DEVICE TYPES: $(xcrun simctl list devicetypes | grep -iE 'duo|fold' | tr '\n' ';')"
  # Apple gives no documented way to fold from a script. Look for one, and say what was found.
  say "SIMCTL VERBS: $(xcrun simctl help 2>&1 | grep -iE 'pose|fold|hinge|posture|display' | tr '\n' ';')"
  say "SIMCTL IO: $(xcrun simctl io 2>&1 | grep -iE 'pose|fold|hinge|display' | tr '\n' ';')"
  local tool
  tool=$(xcrun --find devicehubctl 2>/dev/null || true)
  say "DEVICEHUBCTL: ${tool:-not in Xcode}"
  say "DEVELOPER TOOLS: $(ls "$(xcode-select -p)/usr/bin" | grep -iE 'hub|device|sim' | tr '\n' ' ')"
  start "iPhone Duo" 480 || { FAILED=1; return; }
  local pose=boot
  for round in 1 2; do
    for mode in light dark; do
      look appearance $mode
      DISPLAYS="1 2 3" shot duo-$pose-$mode-photos 7 -screen photos -fold yes -ax $([ $mode = light ] && echo yes || echo no)
      DISPLAYS="1 2 3" shot duo-$pose-$mode-viewer 7 -screen viewer -fold yes
      DISPLAYS="1 2 3" shot duo-$pose-$mode-unlock 6 -screen unlock -fold yes
      DISPLAYS="1 2 3" shot duo-$pose-$mode-camera 6 -screen camera -fold yes
    done
    # The other pose, only with a tool that Xcode itself has.
    [ -n "$tool" ] || break
    local other=open
    grep -q "window 4" out/raw/duo-boot-light-photos.txt 2>/dev/null || other=closed
    "$tool" "$DEV" pose $other >> out/board-log.txt 2>&1 || { say "POSE CHANGE FAILED"; break; }
    sleep 4; pose=$other
  done
  xcrun simctl shutdown "$DEV"
}

if [ "$PART" = duo ]; then duo; else main; fi
ls out
exit $FAILED
