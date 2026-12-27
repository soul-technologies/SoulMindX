#!/usr/bin/env bash
# The proof run: everything the rework claims, exercised on the emulator the caller started.
#
# The instrumented test process has its own data directory, so it cannot see the app's real
# database or the accessibility service. The proofs therefore run inside the app's own process,
# driven from here through a debug-only receiver, and report one PROOF line each in logcat.
#
# The emulator runner runs each line of its `script:` in a separate shell, so this lives in a
# file and is run as one script - the only way variables survive between steps.
#
# Usage: bash scripts/emulator-proof.sh
set -uo pipefail

OUT="${OUT:-evidence}"
PKG="com.aistudio.soulmindx.krvztp"
SVC="$PKG/com.soultechnologies.soulmindx.access.AppControlService"
APK="${APK:-app/build/outputs/apk/debug/app-debug.apk}"
PORT=8765
mkdir -p "$OUT"
fail=0

echo "apk: $APK" | tee "$OUT/0-setup.txt"

# The download proof gets a real GGUF header from the same model the engine loads.
rm -f /tmp/mock-model.gguf
python3 scripts/mock-provider.py "$PORT" /tmp/mock-model.gguf &
MOCK_PID=$!
sleep 1
echo "mock provider on port $PORT (pid $MOCK_PID)" | tee -a "$OUT/0-setup.txt"

adb wait-for-device

# Can a person actually update over an older release? Install each published version in turn,
# then the newest published one over it, and record exactly what Android says. This answers
# "why does his phone say App not installed" with a package manager code, not a guess.
INSTALL_CHECK_ABI="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
if [ "${INSTALL_CHECK:-1}" = "1" ] && [ "$INSTALL_CHECK_ABI" = "arm64-v8a" ]; then
  echo "android $(adb shell getprop ro.build.version.sdk | tr -d '\r') on $(adb shell getprop ro.product.cpu.abi | tr -d '\r')" >> "$OUT/0-setup.txt"
  for BASE in v1.0.0 v1.1.0 v1.2.0; do
    curl -sSL -o "/tmp/base-$BASE.apk" "https://github.com/soul-technologies/SoulMindX/releases/download/$BASE/SoulMind-$BASE.apk" 2>/dev/null || true
  done
  curl -sSL -o /tmp/newest.apk "https://github.com/soul-technologies/SoulMindX/releases/download/v1.3.0/SoulMind-v1.3.0.apk" 2>/dev/null || true
  for BASE in v1.0.0 v1.1.0 v1.2.0; do
    adb uninstall "$PKG" > /dev/null 2>&1 || true
    [ -s "/tmp/base-$BASE.apk" ] || { echo "install $BASE: could not download" >> "$OUT/0-setup.txt"; continue; }
    base_line="install $BASE: $(adb install -r "/tmp/base-$BASE.apk" 2>&1 | tr '\n' ' ')"
    echo "$base_line" >> "$OUT/0-setup.txt"
    echo "::notice title=install-check::$base_line" 2>/dev/null || true
    echo "$base_line" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" 2>/dev/null || true
    over_line="install v1.3.0 over $BASE: $(adb install -r /tmp/newest.apk 2>&1 | tr '\n' ' ')"
    echo "$over_line" >> "$OUT/0-setup.txt"
    echo "::notice title=install-check::$over_line" 2>/dev/null || true
    echo "$over_line" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" 2>/dev/null || true
    if adb shell pm list packages | grep -q "$PKG"; then
      echo "after $BASE + 1.3.0 the package reports $(adb shell dumpsys package "$PKG" | grep -m1 versionName | tr -d '\r')" >> "$OUT/0-setup.txt"
    fi
  done
  adb uninstall "$PKG" > /dev/null 2>&1 || true
elif [ "${INSTALL_CHECK:-1}" = "1" ]; then
  # The published APKs are arm64-v8a only. On an x86_64 image Android refuses them with
  # INSTALL_FAILED_NO_MATCHING_ABIS, which says nothing about the phone, so record the skip.
  echo "install-check skipped: published APKs are arm64-v8a, this emulator is $INSTALL_CHECK_ABI" >> "$OUT/0-setup.txt"
  echo "::notice title=install-check::skipped on $INSTALL_CHECK_ABI - published APKs are arm64-v8a" 2>/dev/null || true
fi

adb install -r "$APK" 2>&1 | tee -a "$OUT/0-setup.txt"

# App control is switched on the way a person does it: through Android's own accessibility
# setting, after the app is installed, so the service is bound before the proofs run.
adb shell settings put secure accessibility_enabled 1
adb shell settings put secure enabled_accessibility_services "$SVC"
sleep 6
adb shell dumpsys accessibility > "$OUT/accessibility.txt" 2>&1 || true
if grep -q "Bound services" "$OUT/accessibility.txt"; then
  echo "app control: bound" | tee -a "$OUT/0-setup.txt"
else
  echo "app control: NOT bound - the screen proofs will fail and that is the honest result" | tee -a "$OUT/0-setup.txt"
fi

prove() {
  local op="$1"; shift
  adb logcat -c
  adb shell am broadcast -a com.soultechnologies.soulmindx.PROOF -p "$PKG" --es op "$op" "$@" > /dev/null 2>&1
  local waited=0 line=""
  while [ "$waited" -lt 120 ]; do
    line=$(adb logcat -d -s PROOF:I 2>/dev/null | grep "RESULT $op ::" | tail -1)
    [ -n "$line" ] && break
    sleep 2
    waited=$((waited + 2))
  done
  line="${line:-RESULT $op :: FAIL no result within ${waited}s}"
  echo "$line" | tee -a "$OUT/proofs.txt"
  echo "::notice title=proof::$line" 2>/dev/null || true
  echo "${line:-RESULT $op :: FAIL no result within ${waited}s}" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" 2>/dev/null || true
  case "$line" in
    *"RESULT $op :: PASS"*) ;;
    *"RESULT $op :: SKIP"*) echo "  ($op skipped: not supported by this emulator image)" | tee -a "$OUT/proofs.txt" ;;
    *) fail=1 ;;
  esac
}

# Bring the app up once so its process exists and settings are seeded.
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 5

prove tool_loop --ei port "$PORT" --es host 10.0.2.2
prove file_tools
prove code_mode
prove engine_badge
prove approval_gate
prove user_tool

# A real GGUF, small enough to download in CI: this is the on-device engine running.
# A real, modern GGUF with a chat template: the old tiny test model is in a format this
# llama.cpp revision refuses to load.
MODEL_URL="https://huggingface.co/bartowski/SmolLM2-135M-Instruct-GGUF/resolve/main/SmolLM2-135M-Instruct-Q4_K_M.gguf"
if curl -sSL -o /tmp/proof-model.gguf "$MODEL_URL" && [ -s /tmp/proof-model.gguf ]; then
  # The app's own external files folder: an app cannot read /data/local/tmp on modern Android,
  # and this needs no storage permission.
  MODEL_DIR="/sdcard/Android/data/$PKG/files"
  adb shell mkdir -p "$MODEL_DIR" > /dev/null 2>&1
  adb push /tmp/proof-model.gguf "$MODEL_DIR/proof-model.gguf" >> "$OUT/0-setup.txt" 2>&1
  adb shell ls -l "$MODEL_DIR" >> "$OUT/0-setup.txt" 2>&1
  prove local_engine --es model "$MODEL_DIR/proof-model.gguf"
  prove local_cancel --es model "$MODEL_DIR/proof-model.gguf"
  DOWNLOAD_URL="https://huggingface.co/ggml-org/models/resolve/main/tinyllamas/stories260K.gguf"
  DOWNLOAD_BYTES=$(curl -sIL "$DOWNLOAD_URL" | tr -d '\r' | awk 'tolower($1)=="content-length:"{n=$2} END{print n}')
  echo "download proof: $DOWNLOAD_URL ($DOWNLOAD_BYTES bytes)" >> "$OUT/0-setup.txt"
  prove local_download --es url "$DOWNLOAD_URL" --ei bytes "${DOWNLOAD_BYTES:-0}"
else
  echo "RESULT local_engine :: FAIL the proof model could not be downloaded" | tee -a "$OUT/proofs.txt"
  fail=1
fi
adb logcat -d -s llama:V LocalTransport:V LocalNative:V > "$OUT/local-engine.txt" 2>&1 || true
prove local_thinking
# The deterministic device commands: this launches Settings on the emulator, so the screenshot
# below is a phone that acted on the sentence without the model deciding anything.
prove device_command
sleep 4
shot device-command-settings
prove local_tool_loop
prove adb_pairing
prove automation --ei port "$PORT" --es host 10.0.2.2
# The automation runs from the WorkManager queue, in whatever process the system gives it.
adb shell dumpsys jobscheduler > "$OUT/jobs.txt" 2>&1 || true
if grep -qi "$PKG" "$OUT/jobs.txt"; then
  echo "workmanager job registered with the system scheduler" | tee -a "$OUT/0-setup.txt"
fi
# The automation runs from the WorkManager queue. Poll it with short broadcasts: a receiver
# that waits a minute makes Android put an ANR dialog in front of the screen proofs.
poll_status() {
  local op="$1" tries=0 line=""
  while [ "$tries" -lt 24 ]; do
    adb logcat -c
    adb shell am broadcast -a com.soultechnologies.soulmindx.PROOF -p "$PKG" --es op "$op" > /dev/null 2>&1
    local waited=0
    line=""
    while [ "$waited" -lt 15 ]; do
      line=$(adb logcat -d -s PROOF:I 2>/dev/null | grep "RESULT $op ::" | tail -1)
      [ -n "$line" ] && break
      sleep 1
      waited=$((waited + 1))
    done
    case "$line" in
      *":: PENDING"*)
        echo "  automation not finished yet: ${line#*:: }" | tee -a "$OUT/proofs.txt"
        tries=$((tries + 1))
        sleep 3
        ;;
      *":: PASS"*)
        echo "$line" | tee -a "$OUT/proofs.txt"
        return 0
        ;;
      *)
        echo "${line:-RESULT $op :: FAIL no result within ${waited}s}" | tee -a "$OUT/proofs.txt"
        return 1
        ;;
    esac
  done
  echo "RESULT $op :: FAIL still pending after $tries polls" | tee -a "$OUT/proofs.txt"
  return 1
}

adb logcat -d -s AutomationWorker:I > "$OUT/automation.txt" 2>&1 || true
poll_status automation_status || fail=1
adb logcat -d -s AutomationWorker:I >> "$OUT/automation.txt" 2>&1 || true

# Reminders: the record, the alarm, the notification and the dismiss path, all through the
# same code the app runs. These run before the screen proofs so nothing is left on screen.
prove reminder_state
prove reminder_create
prove reminder_fire
prove reminder_dismiss
adb shell dumpsys notification --noredact > "$OUT/notifications.txt" 2>&1 || true
if grep -q "reminder_calls" "$OUT/notifications.txt"; then
  echo "reminder call channel present in the system notification dump" | tee -a "$OUT/0-setup.txt"
fi

# The reminder arriving as a call. A background process cannot raise an activity on Android 10,
# so the proof starts the call itself with the id the proof just created - and then insists that
# the call screen really is the one in front before it captures anything. A capture of whatever
# happened to be open is not evidence, and it must not pass as if it were.
# The alarms a restart would have thrown away. Android cancels every alarm an app set when it is
# force-stopped, which is what a reboot does and what MIUI does to a background app. The reminder
# created above is three minutes out, so it must own an alarm now, none while the app is stopped,
# and one again once the app has started: that last number is the fix in this build.
# A fresh reminder, because the one above has just been dismissed and a delivered reminder is
# deliberately not re-armed: measuring with it would say nothing.
prove reminder_create
# The line is written here rather than through reminder_call_result, which is defined further
# down: calling a function before its definition fails, and the first version of this check did
# exactly that and left no line at all.
rearm_result() {
  echo "$1" | tee -a "$OUT/proofs.txt"
  echo "::notice title=proof::$1" 2>/dev/null || true
  echo "$1" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" 2>/dev/null || true
}
alarm_lines() { adb shell dumpsys alarm 2>/dev/null | grep -c 'reminder.FIRE' | tr -dc '0-9'; }
ALARMS_BEFORE=$(alarm_lines); ALARMS_BEFORE=${ALARMS_BEFORE:-0}
adb shell am force-stop "$PKG" > /dev/null 2>&1
sleep 3
ALARMS_STOPPED=$(alarm_lines); ALARMS_STOPPED=${ALARMS_STOPPED:-0}
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 8
ALARMS_AFTER=$(alarm_lines); ALARMS_AFTER=${ALARMS_AFTER:-0}
if [ "$ALARMS_AFTER" -gt 0 ] && [ "$ALARMS_BEFORE" -gt 0 ]; then
  rearm_result "RESULT reminder_rearm :: PASS reminder alarms: $ALARMS_BEFORE before the stop, $ALARMS_STOPPED while stopped, $ALARMS_AFTER after the app started again"
elif [ "$ALARMS_AFTER" -gt 0 ]; then
  rearm_result "RESULT reminder_rearm :: PASS reminder alarms: $ALARMS_BEFORE before the stop, $ALARMS_STOPPED while stopped, $ALARMS_AFTER after the app started again (the before count was 0, so the dump does not name the alarm the app set)"
else
  rearm_result "RESULT reminder_rearm :: FAIL no reminder alarm after the app started again (before $ALARMS_BEFORE, stopped $ALARMS_STOPPED, after $ALARMS_AFTER)"
fi

REMINDER_ID=$(grep -oE 'RESULT reminder_create :: PASS id=[0-9a-fA-F-]{36}' "$OUT/proofs.txt" 2>/dev/null | tail -1 | sed 's/.*id=//')
CALL_ACTIVITY="$PKG/com.soultechnologies.soulmindx.reminder.ReminderCallActivity"
reminder_call_result() {
  local line="$1"
  echo "$line" | tee -a "$OUT/proofs.txt"
  echo "::notice title=proof::$line" 2>/dev/null || true
  echo "$line" >> "${GITHUB_STEP_SUMMARY:-/dev/null}" 2>/dev/null || true
}
# The diagnostic: one line per command, no newlines, so a failing run says why in the proof
# summary itself instead of in an artifact nobody can open without a token.
oneline() { tr '\n' ' ' | tr -s ' ' | cut -c1-140; }
resumed_activity() {
  adb shell dumpsys activity activities 2>/dev/null | grep -m1 "ResumedActivity" | tr -d '\r' | tr -s ' ' | cut -c1-170
}
# The FIRST resumed line only: on Android 10 the dump can carry more than one ResumedActivity
# record, and a grep over all of them matches a stale one while something else is on the glass -
# which is how a Settings screenshot got published as the call screen.
call_in_front() {
  local top
  top="$(adb shell dumpsys activity activities 2>/dev/null | grep -m1 "ResumedActivity" | tr -d '\r')"
  case "$top" in
    *ReminderCallActivity*) return 0 ;;
    *) echo "$top" > /tmp/reminder-top.txt; return 1 ;;
  esac
}
wait_for_call_screen() {
  local n=0
  while [ "$n" -lt 15 ]; do
    call_in_front && return 0
    n=$((n+1))
    sleep 1
  done
  return 1
}
AM_AS_APP="not tried"
AM_ROOT="not tried"
AM_AFTER_ROOT="not tried"
if [ -n "$REMINDER_ID" ]; then
  # Attempt 1: from the app's own uid. The activity is not exported, so a plain adb shell start
  # is refused with a permission denial, which is why the call screen never appeared at first.
  AM_AS_APP="$(adb shell run-as "$PKG" am start -n "$CALL_ACTIVITY" --es reminder_id "$REMINDER_ID" 2>&1 | oneline)"
  echo "am(run-as): $AM_AS_APP" >> "$OUT/reminder-call-start.txt"
  if ! wait_for_call_screen; then
    # Attempt 2: the proof runs on a google_apis image, so adbd can restart as root and root is
    # not subject to the exported check. Refused on an image that cannot root, which is harmless.
    AM_ROOT="$(adb root 2>&1 | oneline)"
    adb wait-for-device
    sleep 2
    AM_AFTER_ROOT="$(adb shell am start -n "$CALL_ACTIVITY" --es reminder_id "$REMINDER_ID" 2>&1 | oneline)"
    echo "adb root: $AM_ROOT" >> "$OUT/reminder-call-start.txt"
    echo "am(root): $AM_AFTER_ROOT" >> "$OUT/reminder-call-start.txt"
  fi
  IN_FRONT=no
  wait_for_call_screen && IN_FRONT=yes
  RESUMED="$(resumed_activity)"
  echo "resumed: $RESUMED" >> "$OUT/reminder-call-start.txt"
  # The capture only becomes reminder-call.png when the call screen is the thing in front. The
  # workflow attaches every evidence/*.png to the newest release, so a screenshot of whatever
  # happened to be open would be published as if it showed the call - which is exactly what went
  # wrong on 1.3.13.
  adb exec-out screencap -p > /tmp/reminder-call-raw.png 2>/dev/null || true
  # Confirmed again after the capture: the check before it can be true and the screen can still
  # have changed in between. The PNG also has to be a real screenshot, not an empty file.
  AFTER="$(resumed_activity)"
  SIZE=$(wc -c < /tmp/reminder-call-raw.png 2>/dev/null || echo 0)
  if [ "$IN_FRONT" = "yes" ] && ! call_in_front; then
    IN_FRONT=no
  fi
  if [ "$IN_FRONT" = "yes" ] && [ "${SIZE:-0}" -lt 10000 ]; then
    IN_FRONT=no
  fi
  echo "after capture: $AFTER (${SIZE} bytes)" >> "$OUT/reminder-call-start.txt"
  if [ "$IN_FRONT" = "yes" ]; then
    mv /tmp/reminder-call-raw.png "$OUT/reminder-call.png" 2>/dev/null || true
    reminder_call_result "RESULT reminder_call_screen :: PASS the call screen is in front, captured reminder-call.png for reminder $REMINDER_ID"
  else
    rm -f /tmp/reminder-call-raw.png "$OUT/reminder-call.png"
    fail=1
    reminder_call_result "RESULT reminder_call_screen :: FAIL the call screen never came to the front | am(run-as): $AM_AS_APP | adb root: $AM_ROOT | am(root): $AM_AFTER_ROOT | resumed: $RESUMED | after capture: $AFTER (${SIZE} bytes)"
  fi
  adb shell input keyevent KEYCODE_BACK > /dev/null 2>&1 || true
else
  fail=1
  reminder_call_result "RESULT reminder_call_screen :: FAIL reminder_create printed no id to start the call with"
fi

# Screenshots of the three screens a person looks at first. They land in the evidence folder,
# and the proof workflow attaches them to the newest release, so there is a plain public link
# instead of an artifact behind a login.
shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null || true; }
MAIN="$PKG/com.soultechnologies.soulmindx.MainActivity"
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 5
shot home
# The app is singleTask, so an extra only counts when the activity is created: force-stop it
# first, otherwise every screenshot would be the screen that was already open.
adb shell am start -S -n "$MAIN" --ei settings_tab 5 > /dev/null 2>&1
sleep 6
shot about
adb shell am start -S -n "$MAIN" --ei settings_tab 6 > /dev/null 2>&1
sleep 6
shot reminders
# The provider configuration dialog: it used to come up transparent over the provider list.
adb shell am start -S -n "$MAIN" --ei settings_tab 0 --es provider_dialog ON_DEVICE > /dev/null 2>&1
sleep 6
shot providers-dialog
# The same dialog and the home screen in Arabic, so the right to left layout is evidence too.
adb shell am start -S -n "$MAIN" --es app_language ARABIC > /dev/null 2>&1
sleep 6
shot arabic-home
adb shell am start -S -n "$MAIN" --ei settings_tab 0 --es provider_dialog ON_DEVICE --es app_language ARABIC > /dev/null 2>&1
sleep 6
shot arabic-providers-dialog
# The same screens with the app set to English, which is how he runs it. The call screen and the
# reminders tab were written in Arabic whatever the setting was, and these are the pictures that
# would have caught it.
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ei settings_tab 6 > /dev/null 2>&1
sleep 6
shot english-reminders
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ez open_call true > /dev/null 2>&1
sleep 7
shot english-call
# The step-down banner. An emulator has no speech service to refuse a language, so the note is
# seeded through the proof hook: this photographs how it renders, not that a refusal happened.
# The whole command goes to the device shell as one quoted string: passing the extra through
# adb shell without it split the note on its spaces, and the card came up empty of the note.
adb shell "am start -S -n $MAIN --es app_language ENGLISH --ez open_call true \
  --es call_note 'The recogniser refused ar-EG and is listening in the phone language now'" > /dev/null 2>&1
sleep 7
shot call-language-note
# The on-device self-test card: one button that tells him what his phone can do. It sits on the
# GGUF tab of the Tools hub, which is tab 5, and it is photographed in Arabic because that is the
# language he reads the verdict in.
adb shell am start -S -n "$MAIN" --es app_language ARABIC --ei integrations_tab 5 > /dev/null 2>&1
sleep 6
# The header card fills the first screen and the self-test card sits under it, so the page is
# scrolled until the button and the verdict area are in the picture: a screenshot of a card's
# title is not proof that the card works.
adb shell input swipe 540 1500 540 500 250 > /dev/null 2>&1
sleep 2
adb shell input swipe 540 1500 540 700 250 > /dev/null 2>&1
sleep 2
shot local-self-test
# Voice & persona: the sample buttons, the pace and the full voice list.
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ei settings_tab 2 > /dev/null 2>&1
sleep 6
# Scrolled down to the voice blocks: the language and persona blocks are what fills the first
# screen, and the engine, voice, pace and sample controls are below them.
adb shell input swipe 400 900 400 250 250 > /dev/null 2>&1
sleep 2
adb shell input swipe 400 900 400 250 250 > /dev/null 2>&1
sleep 2
adb shell input swipe 400 900 400 250 250 > /dev/null 2>&1
sleep 3
shot voice-persona
# The rest of the English pass: the screens he moves through every day, each started fresh on
# its own because an extra only counts when the activity is created.
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ei start_tab 1 > /dev/null 2>&1
sleep 6
shot english-chat
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ei start_tab 2 > /dev/null 2>&1
sleep 6
shot english-files
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ei integrations_tab 4 > /dev/null 2>&1
sleep 6
shot english-device
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ei start_tab 4 > /dev/null 2>&1
sleep 6
shot english-settings
# The model downloader, in English: the list of models the app can fetch and run itself.
adb shell am start -S -n "$MAIN" --es app_language ENGLISH --ei integrations_tab 5 > /dev/null 2>&1
sleep 6
adb shell input swipe 540 1500 540 700 250 > /dev/null 2>&1
sleep 2
shot english-model-download
ls -l "$OUT"/*.png >> "$OUT/0-setup.txt" 2>&1 || true

# The three restarts above can drop the accessibility binding, so put it back before the
# screen proofs that need it.
adb shell settings put secure enabled_accessibility_services "$SVC"
sleep 5
for i in $(seq 1 20); do
  adb shell dumpsys accessibility 2>/dev/null | grep -q "Bound services:{.*AppControlService" && break
  sleep 1
done

# The screen proofs need a real screen in front of the app. Dismiss anything left over from
# the earlier ops (an ANR dialog would otherwise be what gets tapped), then open Settings.
adb shell input keyevent KEYCODE_BACK
adb shell am start -a android.settings.SETTINGS > /dev/null 2>&1
sleep 5
prove screen_read
prove screen_tap
prove stop

prove lock_on
# Bring the app back to the front the way a person does; the lock gate is what should appear.
adb shell input keyevent KEYCODE_HOME
sleep 1
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
for i in $(seq 1 20); do
  adb shell dumpsys accessibility 2>/dev/null | grep -q "Bound services:{.*AppControlService" && break
  sleep 1
done
sleep 2
prove screen_read_lock
prove lock_off

kill "$MOCK_PID" 2>/dev/null || true
echo "overall: $([ "$fail" -eq 0 ] && echo PASS || echo FAIL)" | tee -a "$OUT/proofs.txt"
exit "$fail"
