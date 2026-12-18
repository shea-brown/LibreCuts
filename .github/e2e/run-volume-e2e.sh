#!/bin/bash
# Runs the volume verification on the booted emulator and pulls its evidence.
set -x
mkdir -p e2e-out
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || exit 1
# The system's one-time "Viewing full screen" hint would cover every screenshot
adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c
# A hung test must not hide its evidence: bound the run, then always collect.
timeout 1500 adb shell am instrument -w -e timeout_msec 480000 -e class com.tharunbirla.librecuts.VolumeE2ETest \
  com.tharunbirla.librecuts.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tee e2e-out/instrument.txt
adb exec-out screencap -p > e2e-out/final-screen.png
adb logcat -d > e2e-out/logcat-full.txt
adb shell dumpsys activity activities | grep -E "ResumedActivity|topResumedActivity|mFocusedApp" > e2e-out/activity-state.txt
grep -E "VolumeE2E|VideoEditingActivity|VideoEditingViewModel|ExportService|FFmpegRenderEngine|AndroidRuntime|TestRunner" e2e-out/logcat-full.txt > e2e-out/logcat-app.txt
adb pull /sdcard/Android/data/com.tharunbirla.librecuts/files/volume-e2e e2e-out/device || adb shell ls -la /sdcard/Android/data/com.tharunbirla.librecuts/files/
ls -la e2e-out e2e-out/device || true
grep -q "^OK (4 tests)" e2e-out/instrument.txt
