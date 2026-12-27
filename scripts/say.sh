#!/bin/bash
# "Say" a sentence to Plumb on a connected emulator/headset, as if spoken (debug builds only).
#   scripts/say.sh put two wall cabinets on this wall
# Uses ADB from PATH, or $ADB; pass a device with ANDROID_SERIAL.
set -euo pipefail
[ $# -gt 0 ] || { echo "usage: $0 <sentence>" >&2; exit 1; }
text="$*"
"${ADB:-adb}" shell am broadcast -a dev.plumb.app.debug.SAY -p dev.plumb.app --es text "$(printf '%q' "$text")" >/dev/null   # %q escapes it for the device shell
echo "said: $text"
