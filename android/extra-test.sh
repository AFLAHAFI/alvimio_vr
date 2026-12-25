# ARCore and Shizuku tests. Runs inside emulator-test.sh.
gh_apk() { curl -fsSL -H "Authorization: Bearer $GH_TOKEN" "https://api.github.com/repos/$1/releases?per_page=10" | python3 -c "
import sys,json,re
for r in json.load(sys.stdin):
  for a in r['assets']:
    if re.search(r'$2',a['name']): print(a['browser_download_url']); sys.exit()"; }

if [ $API = 33 ]; then
echo "== ARCore"
U=$(gh_apk google-ar/arcore-android-sdk 'for_emulator.*apk$'); echo "$U"
curl -fsSL -o /tmp/ar.apk "$U" && adb install -r /tmp/ar.apk
start --es open lite,report; sleep 25; shot 20-ar-lite
start --ez light true --es open real; sleep 22; shot 20-ar-a
pip install -q grpcio-tools 2>&1 | tail -1
for f in $(find $ANDROID_HOME/emulator -name emulator_controller.proto | head -1); do mkdir -p /tmp/g; python3 -m grpc_tools.protoc -I"$(dirname $f)" --python_out=/tmp/g --grpc_python_out=/tmp/g emulator_controller.proto; done
PYTHONPATH=/tmp/g python3 ar-walk.py > $O/walk.txt 2>&1 & W=$!
for i in 1 2 3 4 5 6 7 8; do sleep 3; shot 20-ar-walk$i; done; wait $W; cat $O/walk.txt
start --ez light true --es open real,scan; sleep 20; shot 24-scan
echo "== ARCore slides away while the phone stands still, then corrects itself"
start --ez light true --es open real,slide; for i in 1 2 3 4; do sleep 4; shot 22-slide$i; done
start --ez light true --es open real,slide; sleep 14
start --ez light true --es open real,slide; sleep 16; shot 23-slide-again
echo "== own tracker: the same walk, recorded"
adb shell pm clear $P >/dev/null; adb shell pm grant $P android.permission.CAMERA; adb shell run-as $P mkdir -p files; adb shell run-as $P touch files/rec
start --ez noar true --es open real; sleep 24; shot 21-own-a
PYTHONPATH=/tmp/g python3 ar-walk.py > $O/walk2.txt 2>&1 & W=$!
for i in 1 2 3 4 5 6 7 8; do sleep 3; shot 21-own-walk$i; done; wait $W; cat $O/walk2.txt
adb exec-out run-as $P cat files/rec.bin > $O/rec.bin; ls -l $O/rec.bin
adb emu sensor status > $O/sensors.txt 2>&1

else
echo "== Shizuku"
U=$(gh_apk RikkaApps/Shizuku 'shizuku.*release.apk$'); echo "$U"
curl -fsSL -o /tmp/shizuku.apk "$U" && adb install -r /tmp/shizuku.apk
adb shell am start -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >/dev/null; sleep 4
D=$(adb shell pm path moe.shizuku.privileged.api | head -1 | sed 's/package://;s#/base.apk##' | tr -d '\r')
adb shell "$D/lib/x86_64/libshizuku.so" 2>&1 | tail -4
adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/start.sh 2>&1 | tail -3
adb shell pm grant $P moe.shizuku.manager.permission.API_V23
start --ez noar true --es open phone; sleep 12; shot 40-phone-a
adb shell input tap 800 540; sleep 3; shot 40-phone-b
start --ez noar true --es open phone,phonego; sleep 13; shot 41-settings; sleep 6; shot 41-search; sleep 5; shot 41-typed
fi
