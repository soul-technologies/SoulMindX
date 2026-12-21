#!/usr/bin/env bash
# The Arabic app command on its own.
#
# "افتح الإعدادات" is sent through the device fast path - no model, no network - and the phone
# must actually open Settings. This is a separate entry point on purpose: the sentence he cares
# about gets its own verdict and its own screenshot, so it can be green while other proofs are red.
set -uo pipefail

PKG="com.aistudio.soulmindx.krvztp"
OUT="evidence"
mkdir -p "$OUT"
APK="${APK:-app/build/outputs/apk/debug/app-debug.apk}"
LOG="$OUT/arabic-command.txt"

adb wait-for-device
adb shell settings put global window_animation_scale 0 > /dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 0 > /dev/null 2>&1 || true
echo "installing $APK" >> "$LOG"
adb install -r "$APK" >> "$LOG" 2>&1

# The app must be running for the receiver to answer; launch it the way a person does.
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 6

adb logcat -c
adb shell am broadcast -a com.soultechnologies.soulmindx.PROOF -p "$PKG" --es op device_command > /dev/null 2>&1
waited=0
line=""
while [ "$waited" -lt 120 ]; do
  line=$(adb logcat -d -s PROOF:I 2>/dev/null | grep "RESULT device_command ::" | tail -1)
  [ -n "$line" ] && break
  sleep 2
  waited=$((waited + 2))
done
line="${line:-RESULT device_command :: FAIL no result within ${waited}s}"
echo "$line" | tee -a "$LOG"
echo "::notice title=proof::$line" 2>/dev/null || true
echo "$line" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" 2>/dev/null || true

sleep 3
adb exec-out screencap -p > "$OUT/arabic-app-command.png" 2>/dev/null || true

# The call-shaped reminder, end to end. It lives in this light job because the long tool-loop
# run dies before it reaches these checks, and a proof that never runs proves nothing.
adb logcat -c
adb shell am broadcast -a com.soultechnologies.soulmindx.PROOF -p "$PKG" --es op reminder_call_flow > /dev/null 2>&1
# What the system thinks of the alarm: registered, and for when. A "never fired" verdict without
# this line cannot tell a missing alarm from a late one.
sleep 3
adb shell dumpsys alarm > "$OUT/alarms.txt" 2>&1 || true
grep -A2 "$PKG" "$OUT/alarms.txt" | head -20 >> "$LOG" || true
# Publish what the system said about the alarm: an unreadable artifact cannot settle it.
grep -m1 -B1 -A2 "$PKG" "$OUT/alarms.txt" 2>/dev/null | tr '\n' ' ' | cut -c1-300 \
  | sed 's/^/::notice title=alarm table::/' || true
waited=0
call_line=""
while [ "$waited" -lt 240 ]; do
  call_line=$(adb logcat -d -s PROOF:I 2>/dev/null | grep "RESULT reminder_call_flow ::" | tail -1)
  [ -n "$call_line" ] && break
  sleep 2
  waited=$((waited + 2))
done
call_line="${call_line:-RESULT reminder_call_flow :: FAIL no result within ${waited}s}"
echo "$call_line" | tee -a "$LOG"
echo "::notice title=proof::$call_line" 2>/dev/null || true
adb exec-out screencap -p > "$OUT/reminder-call.png" 2>/dev/null || true

case "$call_line" in
  *"RESULT reminder_call_flow :: PASS"*) ;;
  *) exit 1 ;;
esac
adb shell dumpsys activity activities 2>/dev/null | grep -m2 "mResumedActivity\|topResumedActivity" >> "$LOG" 2>&1

case "$line" in
  *"RESULT device_command :: PASS"*) exit 0 ;;
  *) exit 1 ;;
esac
