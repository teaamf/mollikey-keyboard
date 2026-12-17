#!/usr/bin/env bash
# Prepare an explicitly selected, task-owned emulator before instrumentation starts.
# Usage: ANDROID_SERIAL=emulator-5560 bash tools/prepare_emulator.sh
set -euo pipefail
export MSYS_NO_PATHCONV=1

if [[ ! ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]]; then
  echo "Set ANDROID_SERIAL to the task-owned emulator serial (for example emulator-5560)." >&2
  exit 2
fi
for command in adb timeout python; do
  command -v "$command" >/dev/null || { echo "Missing required command: $command" >&2; exit 2; }
done
adb_cmd() { timeout 30 adb -s "$ANDROID_SERIAL" "$@"; }

BOOT_ATTEMPTS=${MOLLIKEY_PREPARE_BOOT_ATTEMPTS:-120}
FOCUS_ATTEMPTS=${MOLLIKEY_PREPARE_FOCUS_ATTEMPTS:-12}
if [[ ! $BOOT_ATTEMPTS =~ ^[1-9][0-9]*$ || ! $FOCUS_ATTEMPTS =~ ^[1-9][0-9]*$ ]]; then
  echo "MOLLIKEY_PREPARE_BOOT_ATTEMPTS and MOLLIKEY_PREPARE_FOCUS_ATTEMPTS must be positive integers." >&2
  exit 2
fi

echo "waiting for boot on $ANDROID_SERIAL…"
booted=false
for ((attempt=0; attempt<BOOT_ATTEMPTS; attempt++)); do
  if state=$(adb_cmd shell getprop sys.boot_completed 2>/dev/null) && [[ ${state//$'\r'/} == 1 ]]; then
    booted=true
    break
  fi
  sleep 5
done
if [[ $booted != true ]]; then echo "Emulator boot did not complete; inspect the same running instance." >&2; exit 1; fi
qemu=$(adb_cmd shell getprop ro.kernel.qemu)
if [[ ${qemu//$'\r'/} != 1 ]]; then echo "The selected target is not a verified emulator." >&2; exit 2; fi

ui_dump="/data/local/tmp/mollikey-prepare-ui-$$.xml"
cleanup() { adb_cmd shell rm -f "$ui_dump" >/dev/null 2>&1 || true; }
trap cleanup EXIT
current_focus() { adb_cmd shell dumpsys window | grep 'mCurrentFocus'; }
tap_text() {
  adb_cmd shell uiautomator dump "$ui_dump" >/dev/null 2>&1
  adb_cmd shell cat "$ui_dump" | python -c '
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.fromstring(sys.stdin.read())
except ET.ParseError:
    sys.exit(0)
for node in root.iter("node"):
    if node.get("text") != sys.argv[1]:
        continue
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    if bounds:
        left, top, right, bottom = map(int, bounds.groups())
        if right > left and bottom > top:
            print((left + right) // 2, (top + bottom) // 2)
            break
' "$1"
}

# An observed ANR can appear shortly after boot. Keep it in the evidence before dismissing it.
for ((attempt=0; attempt<FOCUS_ATTEMPTS; attempt++)); do
  focus=$(current_focus) || focus=""
  if [[ $focus == *"Not Responding"* ]]; then
    xy=$(tap_text "Wait") || xy=""
    if [[ $xy =~ ^[0-9]+[[:space:]][0-9]+$ ]]; then
      read -r x y <<< "$xy"
      echo "dismissing an observed not-responding dialog on $ANDROID_SERIAL"
      adb_cmd shell input tap "$x" "$y"
    fi
  fi
  sleep 5
done
focus=$(current_focus) || focus=""
if [[ -z $focus || $focus == *"=null"* || $focus == *"Not Responding"* ]]; then
  echo "Emulator window focus is still unavailable or blocked; inspect it before testing." >&2
  exit 1
fi
previous=$(adb_cmd shell settings get secure show_ime_with_hard_keyboard)
adb_cmd shell settings put secure show_ime_with_hard_keyboard 1
echo "show_ime_with_hard_keyboard: ${previous//$'\r'/} -> 1"
echo "focus: $focus"
