#!/bin/bash
# run.sh SCRIPT ANDROID : one phone check on a fresh emulator with the fake agent, on a GitHub machine (.github/workflows/phone-checks.yml).
# ANDROID is the system image's number (34, 36.1). BUILDS is the folder builds.sh made: old.apk, new.apk, and fake/ with the fake agent's jars.
# WANT is the new app's version name. The last line starts with RESULT. The exit code is 0 only when every step passed.
set -u
script=$1 android=$2 here=$(cd "$(dirname "$0")" && pwd)
export OUT=${OUT:-$PWD/out} FILES=$PWD/files PYTHONUNBUFFERED=1 ANDROID_AVD_HOME=$PWD/avd
adb=$ANDROID_HOME/platform-tools/adb
export NOSNAP=
# Android 16: no pictures for the list of recent apps. Taking one can restart Android on this emulator.
[ "${android%%.*}" -ge 36 ] && NOSNAP=1
mkdir -p "$OUT" "$FILES" "$ANDROID_AVD_HOME"
python3 "$here/make_files.py" "$FILES"
result() { echo "RESULT $script, Android $android: $*" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"; }

echo no | "$ANDROID_HOME"/cmdline-tools/latest/bin/avdmanager create avd -n phone -k "system-images;android-$android;google_apis;x86_64" -d pixel_6 >/dev/null || { result "FAILED, no phone could be made"; exit 3; }
sed -i '/^disk.dataPartition.size\|^hw.ramSize\|^hw.camera.back=/d' "$ANDROID_AVD_HOME/phone.avd/config.ini"
printf '%s\n' disk.dataPartition.size=2147483648 hw.camera.back=emulated >> "$ANDROID_AVD_HOME/phone.avd/config.ini"

mkfifo cmd.fifo && : > fake.log || { result "FAILED, no pipe for the fake agent"; exit 3; }
tail -f cmd.fifo | java -cp "$BUILDS/fake/*" app.talaria.fake.FakeHermesMainKt 8642 emulator-test-key-0123456789 fake.log > "$OUT/fake.out" 2>&1 &

boot=$SECONDS
"$ANDROID_HOME"/emulator/emulator -avd phone -no-window -no-audio -gpu swiftshader_indirect -no-snapshot -no-boot-anim -cores 4 -memory 4096 > "$OUT/emulator.txt" 2>&1 &
up=
for _ in $(seq 150); do [ "$(timeout 25 "$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && { up=1; break; }; sleep 2; done
[ -n "$up" ] || { tail -30 "$OUT/emulator.txt"; result "FAILED, the emulator didn't start"; exit 3; }
boot=$((SECONDS - boot)); echo "the emulator started in $boot s"
[ -n "$NOSNAP" ] && "$adb" shell service call window 137 i32 0
"$adb" shell 'settings put global hide_error_dialogs 1; settings put global verifier_verify_adb_installs 0; cmd uimode night no; wm dismiss-keyguard'
since=$("$adb" shell "date '+%Y-%m-%d %H:%M:%S'" | tr -d '\r')

start=$SECONDS
timeout 3000 python3 "$here/$script.py" cmd.fifo fake.log "$BUILDS/old.apk" "$BUILDS/new.apk" 2>&1 | tee "$OUT/script.txt"; code=${PIPESTATUS[0]}
took=$((SECONDS - start))
[ "$code" = 0 ] && ! grep -qx "EVERY CHECK PASSED" "$OUT/script.txt" && code=8
trouble=$(cd "$here" && python3 -c 'import sys, drive; print(drive.app_trouble(sys.argv[1]) or "")' "$since" 2>&1) || trouble="couldn't be read: $trouble"
[ -z "$trouble" ] || { echo "FAIL the app crashed or froze: $trouble"; [ "$code" = 0 ] && code=9; }
[ "$code" = 0 ] || { "$adb" exec-out screencap -p > "$OUT/end.png"; timeout 60 "$adb" logcat -d > "$OUT/logcat.txt"; }
cp fake.log "$OUT/"
count=$(grep -E '^[0-9]+/[0-9]+ passed' "$OUT/script.txt" | tail -1)
failed=$(grep '^FAIL' "$OUT/script.txt" | cut -d' ' -f2 | tr '\n' ' ')
result "$([ "$code" = 0 ] && echo passed || echo "FAILED (exit $code)"), ${count:-it stopped before the end}${failed:+, failed: $failed}, $((took / 60)) min $((took % 60)) s"
exit "$code"
