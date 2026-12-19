#!/bin/bash
# Smoke test of the exact preview APK published on the fork's release page.
set -x
mkdir -p smoke-out
PKG=com.tharunbirla.librecuts.volumepreview
URL=https://github.com/shea-brown/LibreCuts/releases/download/preview-clip-volume-1/LibreCuts-volume-preview-x86_64.apk
EXPECTED=3e5ac0036ac4ee76167eadd509961d115a954117f1166e1f3d0d37d57498ed39
curl -fsSL -o preview.apk "$URL" || exit 1
sha256sum preview.apk | tee smoke-out/sha256.txt
grep -q "$EXPECTED" smoke-out/sha256.txt || exit 1
adb install -r preview.apk || exit 1
adb shell settings put secure immersive_mode_confirmations confirmed
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell pm grant $PKG android.permission.READ_MEDIA_VIDEO
adb push app/src/androidTest/assets/e2e_main.mp4 /sdcard/Movies/e2e_main.mp4
adb logcat -c

adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1
sleep 8
adb exec-out screencap -p > smoke-out/01-home.png
adb shell dumpsys package $PKG | grep -E "versionName|versionCode" | head -2 > smoke-out/version.txt

adb shell am start -n $PKG/com.tharunbirla.librecuts.VideoEditingActivity --eu VIDEO_URI file:///sdcard/Movies/e2e_main.mp4
sleep 20
adb exec-out screencap -p > smoke-out/02-editor.png
adb shell input tap 750 1895
sleep 3
adb exec-out screencap -p > smoke-out/03-clip-selected.png
adb shell input tap 730 2260
sleep 3
adb exec-out screencap -p > smoke-out/04-volume-panel.png
adb shell input tap 330 2280
sleep 3
adb exec-out screencap -p > smoke-out/05-volume-changed.png

adb logcat -d > smoke-out/logcat.txt
adb shell pidof $PKG > smoke-out/pid.txt
cat smoke-out/pid.txt smoke-out/version.txt
grep -c "FATAL EXCEPTION" smoke-out/logcat.txt
! grep -q "FATAL EXCEPTION" smoke-out/logcat.txt && test -s smoke-out/pid.txt
