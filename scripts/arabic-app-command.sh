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
prove_once() {
  local op="$1" limit="${2:-60}"
  adb logcat -c
  adb shell am broadcast -a com.soultechnologies.soulmindx.PROOF -p "$PKG" --es op "$op" > /dev/null 2>&1
  local waited=0 line=""
  while [ "$waited" -lt "$limit" ]; do
    line=$(adb logcat -d -s PROOF:I 2>/dev/null | grep "RESULT $op ::" | tail -1)
    [ -n "$line" ] && break
    sleep 2
    waited=$((waited + 2))
  done
  echo "${line:-RESULT $op :: FAIL no result within ${waited}s}" | tee -a "$LOG"
  echo "${line:-RESULT $op :: FAIL no result within ${waited}s}" | sed 's/^/::notice title=proof::/' 2>/dev/null || true
}

# Schedule now, let the alarm have its minute outside the receiver, then ask what happened.
# The typed turn in the call, which needs no recogniser: this is what keeps the call usable
# on a phone whose speech service refuses to listen.
prove_once call_typed 40
prove_once reminder_call_schedule 40
sleep 30
adb shell dumpsys alarm > "$OUT/alarms.txt" 2>&1 || true
grep -m1 -B1 -A2 "$PKG" "$OUT/alarms.txt" 2>/dev/null | tr '\n' ' ' | cut -c1-300 \
  | sed 's/^/::notice title=alarm table::/' || true
prove_once reminder_call_status 60
sleep 2
adb exec-out screencap -p > "$OUT/reminder-call.png" 2>/dev/null || true

adb shell dumpsys activity activities 2>/dev/null | grep -m2 "mResumedActivity\|topResumedActivity" >> "$LOG" 2>&1

# The app command is the primary check here; the call reminder reports on its own line above.
case "$line" in
  *"RESULT device_command :: PASS"*) exit 0 ;;
  *) exit 1 ;;
esac
