#!/usr/bin/env bash
# The proof run: everything the rework claims, exercised on the emulator the caller started.
#
# The emulator runner runs each line of its `script:` in a separate shell, so this lives in a
# file and is run as one script - the only way variables and failures survive between steps.
#
# Usage: bash scripts/emulator-proof.sh
set -uo pipefail

OUT="${OUT:-evidence}"
PKG="com.aistudio.soulmindx.krvztp"
SVC="$PKG/com.soultechnologies.soulmindx.access.AppControlService"
APK="${APK:-app/build/outputs/apk/debug/app-debug.apk}"
mkdir -p "$OUT"

echo "apk: $APK" | tee "$OUT/0-setup.txt"
adb wait-for-device
adb install -r "$APK" 2>&1 | tee -a "$OUT/0-setup.txt"

# App control is switched on the way a person does it: through Android's own accessibility
# setting, after the app is installed, so the service is connected before the tests run.
adb shell settings put secure enabled_accessibility_services "$SVC" 2>&1 | tee -a "$OUT/0-setup.txt"
adb shell settings put secure accessibility_enabled 1 2>&1 | tee -a "$OUT/0-setup.txt"
sleep 6
adb shell dumpsys accessibility > "$OUT/accessibility.txt" 2>&1 || true
if grep -q "com.soultechnologies.soulmindx" "$OUT/accessibility.txt"; then
  echo "app control: enabled and bound" | tee -a "$OUT/0-setup.txt"
else
  echo "app control: NOT bound - the screen tests will fail and that is the honest result" | tee -a "$OUT/0-setup.txt"
fi

# The instrumented proofs: the tool loop in all three provider formats, app control reading and
# tapping inside Settings, and an automation running through the real WorkManager worker.
./gradlew :app:connectedDebugAndroidTest --no-daemon 2>&1 | tee "$OUT/instrumented-tests.txt"
GRADLE_STATUS=${PIPESTATUS[0]}
cp -r app/build/reports/androidTests "$OUT/reports" 2>/dev/null || true
cp -r app/build/outputs/androidTest-results "$OUT/results" 2>/dev/null || true

echo "gradle exit: $GRADLE_STATUS" | tee -a "$OUT/0-setup.txt"
exit "$GRADLE_STATUS"
