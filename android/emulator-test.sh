#!/bin/bash
# Runs the debug app in an emulator on GitHub and saves screenshots and logs in /tmp/out.
O=/tmp/out; mkdir -p $O; cd "$(dirname "$0")"
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p $ANDROID_AVD_HOME
IMG="system-images;android-34;google_apis;x86_64"
yes | sdkmanager --install "$IMG" emulator platform-tools 2>&1 | tail -3
echo no | avdmanager create avd -n t -k "$IMG" -d pixel_6 --force 2>&1 | tail -3
C=~/.android/avd/t.avd/config.ini; [ -f $C ] || C=$(find ~ -name config.ini -path "*t.avd*" | head -1)
sed -i '/hw.camera/d;/hw.ramSize/d;/hw.lcd/d' $C; printf 'hw.camera.back=virtualscene\nhw.camera.front=none\nhw.ramSize=5120\nhw.lcd.width=720\nhw.lcd.height=1600\nhw.lcd.density=280\nhw.gyroscope=yes\n' >> $C
nohup emulator -avd t -no-window -gpu swiftshader_indirect -no-snapshot -noaudio -no-boot-anim -camera-back virtualscene -cores 4 > $O/emulator.log 2>&1 &
sleep 5; pgrep -f 'qemu|emulator' >/dev/null || { cat $O/emulator.log; echo "::error::$(tail -3 $O/emulator.log | tr '\n' ' ')"; exit 1; }
timeout 420 adb wait-for-device shell 'while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done' || { echo "::error::emulator did not start"; exit 1; }
adb shell settings put global window_animation_scale 0; adb shell settings put system screen_off_timeout 1800000; adb shell input keyevent 82
APK=app/build/outputs/apk/debug/app-debug.apk
adb install -r $APK || exit 1
P=com.alvimio.vision; for x in CAMERA RECORD_AUDIO; do adb shell pm grant $P android.permission.$x; done
shot() { adb exec-out screencap -p > $O/$1.png; echo "shot $1"; }
start() { adb shell am force-stop $P; sleep 1; adb shell am start -n $P/.MainActivity "$@" >/dev/null; }
adb logcat -G 8M; adb logcat -c

echo "== first start, no ARCore"
start --ez noar true; sleep 25; shot 01-start
adb shell input tap 60 60; sleep 3; shot 02-ring
adb shell input tap 60 60; sleep 2
for d in push resize move two ring; do start --ez noar true --es demo $d; sleep 12; [ $d = two ] || true; shot 1-$d-a; sleep 6; shot 1-$d-b; done

echo "== phone helper from the shell"
adb shell "CLASSPATH=\$(pm path $P | cut -d: -f2 | head -1) app_process -Djava.class.path=\$(pm path $P | cut -d: -f2 | head -1) / com.alvimio.vision.PhoneServiceTest com.android.settings/.Settings 200" > $O/phone.txt 2>&1
for i in 1 2 3 4; do adb pull /data/local/tmp/phone$i.png $O/ >/dev/null 2>&1; done; cat $O/phone.txt

[ -f extra-test.sh ] && . ./extra-test.sh
adb logcat -d -v time > $O/logcat.txt
grep -E "AndroidRuntime|FATAL|Vision|World|WebWin|ArTracker|GyroTracker|HandEngine|PhoneService|PhoneWin|Gl  |AVDEMO|ExtTex|CanvasTex" $O/logcat.txt | grep -v "ActivityTaskManager" > $O/app.txt
grep -A25 "FATAL EXCEPTION" $O/logcat.txt | head -80 > $O/crash.txt
if [ -s $O/crash.txt ]; then E=$(head -c 2500 $O/crash.txt); echo "::error::${E//$'\n'/%0A}"; fi
exit 0
