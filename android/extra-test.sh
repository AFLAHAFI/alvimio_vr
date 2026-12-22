# ARCore and Shizuku tests. Runs inside emulator-test.sh.
gh_apk() { curl -fsSL "https://api.github.com/repos/$1/releases?per_page=10" | python3 -c "
import sys,json,re
for r in json.load(sys.stdin):
  for a in r['assets']:
    if re.search(r'$2',a['name']): print(a['browser_download_url']); sys.exit()"; }

echo "== ARCore"
U=$(gh_apk google-ar/arcore-android-sdk 'for_emulator.*apk$'); echo "$U"
curl -fsSL -o /tmp/ar.apk "$U" && adb install -r /tmp/ar.apk
start; sleep 30; shot 20-ar-a
adb emu sensor status > $O/sensors.txt 2>&1
adb emu rotate >/dev/null 2>&1
sleep 5; shot 20-ar-b
start --es demo cube; sleep 14; shot 21-ar-demo

echo "== Shizuku"
U=$(gh_apk RikkaApps/Shizuku 'shizuku.*release.apk$'); echo "$U"
curl -fsSL -o /tmp/shizuku.apk "$U" && adb install -r /tmp/shizuku.apk
adb shell am start -n moe.shizuku.privileged.api/moe.shizuku.manager.MainActivity >/dev/null; sleep 4
D=$(adb shell pm path moe.shizuku.privileged.api | head -1 | sed 's/package://;s#/base.apk##' | tr -d '\r')
adb shell "$D/lib/x86_64/libshizuku.so" 2>&1 | tail -4
adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/start.sh 2>&1 | tail -3
