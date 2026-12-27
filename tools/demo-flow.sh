#!/usr/bin/env bash
# Drives Plumb on the PICO emulator through Scan -> Design -> services -> Install -> Auto-fill and saves screenshots.
# Coordinates assume the default emulator head pose in the simulated apartment.
# Usage: tools/demo-flow.sh [out-dir]   (rebuild + install first with ./gradlew assembleDebug)
set -euo pipefail
R="$(cd "$(dirname "$0")/../../.." && pwd)"
OUT="${1:-$R/research/plumb/flow}"
SERIAL="${SERIAL:-emulator-5554}"
ENV="$R/spaceprogram-env.sh"
ADB="$R/android-sdk/platform-tools/adb"
mkdir -p "$OUT"
tap() { "$ENV" pico-cli emulator input tap --source controller --x "$1" --y "$2" --hold-ms 100 --format json >/dev/null; sleep "${3:-1.5}"; }
shot() { "$ENV" pico-cli capture screenshot -d "$SERIAL" -o "$OUT/$1.png" --replace --format json >/dev/null; echo "saved $OUT/$1.png"; }

"$ADB" -s "$SERIAL" shell am force-stop dev.plumb.app
"$ADB" -s "$SERIAL" shell run-as dev.plumb.app rm -f shared_prefs/plumb_layout.xml   # start from an empty layout
"$ADB" -s "$SERIAL" logcat -c
"$ENV" pico-cli app launch dev.plumb.app -d "$SERIAL" --activity .platform.LaunchActivity --format json >/dev/null
for i in $(seq 1 30); do
  "$ADB" -s "$SERIAL" logcat -d | grep -q 'ROOM walls=[1-9]' && break; sleep 1
done
sleep 2; shot 01-scan
tap 0.47 0.33; shot 02-wall-selected          # niche wall
tap 0.7987 0.5362                              # Design
tap 0.7324 0.5864                              # Wall cabinet 60
tap 0.30 0.30; tap 0.40 0.30                   # two cabinets, second auto-slides flush
tap 0.8618 0.6056; tap 0.62 0.42               # floating shelf
shot 03-design
tap 0.8602 0.6361                              # Trace power cable
tap 0.205 0.305; tap 0.55 0.305                # cable start/end (snaps level) behind the cabinets
tap 0.7314 0.6351                              # Trace water pipe
tap 0.7246 0.33; tap 0.7246 0.47               # vertical pipe beside the shelf
shot 04-services
tap 0.8861 0.5362 2.5; shot 05-install         # Install, step 1
tap 0.7290 0.7516; tap 0.7290 0.7516 2.5; shot 06-install-drill   # Mark step done x2 -> risky drill step
tap 0.7987 0.5362 2; shot 07-back-to-design      # Design again (trace tool is off after a mode change)
tap 0.7759 0.7275                              # Clear layout (shelf still selected, so its edit row is shown; traced services stay)
tap 0.7055 0.6698 2.5; shot 08-autofill          # Auto-fill: wall row moves to clear the cable
tap 0.8861 0.5362 2.5; shot 09-install-autofill  # Install the auto-filled layout
"$ADB" -s "$SERIAL" logcat -d | grep -E ' Plumb  ' | grep -E 'ROOM|event=|FATAL' | tail -20 | cut -c30-220
"$ADB" -s "$SERIAL" logcat -d -b crash | tail -5
