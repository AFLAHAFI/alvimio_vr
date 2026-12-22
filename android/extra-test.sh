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
start --es open real; sleep 25; shot 20-ar-a
ls $ANDROID_HOME/emulator/resources/macros 2>/dev/null
adb emu automation play $ANDROID_HOME/emulator/resources/macros/Walk_to_image_room; for i in 1 2 3 4 5 6; do sleep 3; shot 20-ar-walk$i; done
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
start --ez noar true --es open phone; sleep 14; shot 40-phone-a
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | grep -oE 'text="[^"]+"[^>]*bounds="[^"]+"' | sed 's/resource-id.*bounds/ bounds/' | head -20
adb shell input tap 800 540; sleep 3; shot 40-phone-b
fi
