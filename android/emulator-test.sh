#!/bin/bash
# Runs the debug app in an emulator on GitHub and saves screenshots and logs in /tmp/out.
API=${API:-34}; O=/tmp/out; mkdir -p $O; exec > >(tee $O/run.txt) 2>&1; cd "$(dirname "$0")"
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p $ANDROID_AVD_HOME
IMG="system-images;android-$API;google_apis;x86_64"
yes | sdkmanager --install "$IMG" emulator platform-tools 2>&1 | tail -3
echo no | avdmanager create avd -n t -k "$IMG" -d pixel_6 --force 2>&1 | tail -3
[ $API = 33 ] && L='360 800 160' || L='720 1600 280'; set -- $L
C=~/.android/avd/t.avd/config.ini; [ -f $C ] || C=$(find ~ -name config.ini -path "*t.avd*" | head -1)
sed -i '/hw.camera/d;/hw.ramSize/d;/hw.lcd/d' $C; printf 'hw.camera.back=virtualscene\nhw.camera.front=emulated\nhw.ramSize=5120\nhw.lcd.width=%s\nhw.lcd.height=%s\nhw.lcd.density=%s\nhw.gyroscope=yes\n' $1 $2 $3 >> $C
nohup emulator -avd t -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -camera-back virtualscene -cores 4 -grpc 8554 > $O/emulator.log 2>&1 &
sleep 5; pgrep -f 'qemu|emulator' >/dev/null || { cat $O/emulator.log; echo "::error::$(tail -3 $O/emulator.log | tr '\n' ' ')"; exit 1; }
timeout 420 adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done' || { echo "::error::emulator did not start"; exit 1; }
adb shell settings put global window_animation_scale 0; adb shell settings put global hide_error_dialogs 1; adb shell settings put system screen_off_timeout 1800000; adb shell input keyevent 82; adb shell settings put secure immersive_mode_confirmations confirmed
adb emu rotate; adb emu rotate; adb emu rotate; sleep 3
APK=app/build/outputs/apk/debug/app-debug.apk
adb install -r $APK || exit 1
P=com.alvimio.vision; for x in CAMERA RECORD_AUDIO; do adb shell pm grant $P android.permission.$x; done
adb() { timeout 120 $ANDROID_HOME/platform-tools/adb "$@"; }  # nothing may hang
shot() { adb exec-out screencap -p > $O/$1.png; echo "shot $1"; }
start() { adb shell am force-stop $P; sleep 1; adb shell am start -n $P/.MainActivity --es mode ${MODE:-normal} "$@" >/dev/null; }
adb logcat -G 8M; adb logcat -c

if [ $API != 33 ]; then
echo "== without ARCore"
start --ez noar true; sleep 20; shot 01-start
for o in keyboard studio,shapes studio,models studio,models2 game lite,report blackcam phone space,youtube box,help help ring dots library settings tabs min,ring box,library arrange; do adb shell pm clear $P >/dev/null; for x in CAMERA RECORD_AUDIO; do adb shell pm grant $P android.permission.$x; done; start --ez noar true --es open $o; sleep 14; shot 02-$o; done
adb shell pm clear $P >/dev/null; adb shell pm grant $P android.permission.CAMERA
for d in resize move two ring point pic; do start --ez noar true --es open real --es demo $d; sleep 11; shot 03-$d-a; sleep 9; shot 03-$d-b; done
start --ez noar true --es open studio --es demo cube; sleep 16; shot 03-cube

echo "== phone helper from the shell"
adb shell "CLASSPATH=\$(pm path $P | cut -d: -f2 | head -1) app_process -Djava.class.path=\$(pm path $P | cut -d: -f2 | head -1) / com.alvimio.vision.PhoneServiceTest com.android.settings/.Settings 410" > $O/phone.txt 2>&1
for i in 1 2 3 4; do adb pull /data/local/tmp/phone$i.png $O/ >/dev/null 2>&1; done; cat $O/phone.txt

fi
[ -f extra-test.sh ] && . ./extra-test.sh
if [ $API != 33 ]; then
timeout 100 $ANDROID_HOME/platform-tools/adb logcat -d -v time > $O/logcat0.txt; grep -A12 "FATAL EXCEPTION\|ANR in com.alv" $O/logcat0.txt > $O/crash0.txt
echo "== typing done"
echo "== hand AI with real photos (ARM build, translated)"
mkdir -p /tmp/h; for f in pointing_up victory thumb_up thumbs_down fist right_hands left_hands woman_hands hand_landmarker_hands pointing_up_rotated; do curl -fsSL -o /tmp/h/$f.jpg https://storage.googleapis.com/mediapipe-assets/$f.jpg || rm -f /tmp/h/$f.jpg; done; ls /tmp/h
adb uninstall $P >/dev/null; adb install --abi arm64-v8a $APK; adb shell pm grant $P android.permission.CAMERA
adb shell rm -rf /data/local/tmp/h; adb push /tmp/h /data/local/tmp/ | tail -1; adb shell chmod -R a+rX /data/local/tmp/h; adb shell run-as $P mkdir -p files/h; for f in $(ls /tmp/h); do adb shell "run-as $P sh -c 'cat > files/h/$f' < /data/local/tmp/h/$f"; done; adb shell run-as $P ls -l files/h
start --ez noar true --es demo img:/data/data/$P/files/h; sleep 40; for i in 1 2 3 4 5 6; do sleep 5; shot 30-arm$i; done
timeout 100 $ANDROID_HOME/platform-tools/adb logcat -d -v time > $O/logcat2.txt
start --ez noar true --es open blackcam; sleep 75; shot 31-arm-black
start --ez noar true --es open report; sleep 40; shot 32-arm-report
adb logcat -d -v time > $O/logcat3.txt; grep -A14 "FATAL EXCEPTION\|Fatal signal" $O/logcat3.txt > $O/crash3.txt
adb uninstall $P >/dev/null; adb install $APK
echo "== typing in a web page"; adb shell pm clear $P >/dev/null; adb shell pm grant $P android.permission.CAMERA
start --ez noar true --es open type; sleep 8; shot 04-type-a; sleep 2; shot 04-type-b; sleep 5; shot 04-type-c; adb logcat -d -v time > $O/logcat1.txt; sleep 14; shot 04-type-go
fi
timeout 100 $ANDROID_HOME/platform-tools/adb logcat -d -v time > $O/logcat.txt
grep -E "AndroidRuntime|FATAL|Vision|World|WebWin|ArTracker|GyroTracker|HandEngine|PhoneService|PhoneWin|Gl  |AVDEMO|ExtTex|CanvasTex" $O/logcat.txt | grep -v "ActivityTaskManager" > $O/app.txt
grep -A25 "FATAL EXCEPTION" $O/logcat.txt | head -80 > $O/crash.txt
if [ -s $O/crash.txt ]; then E=$(head -c 2500 $O/crash.txt); echo "::error::${E//$'\n'/%0A}"; fi
exit 0
