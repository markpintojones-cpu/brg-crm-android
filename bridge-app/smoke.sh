set -e
command -v convert >/dev/null || sudo apt-get install -y -qq imagemagick >/dev/null 2>&1 || true
out() { for f in one two three four; do [ -f $f.png ] && convert $f.png -resize 300x -quality 60 $f.jpg && echo "IMG $f $(base64 -w0 $f.jpg)"; done; adb logcat -d | grep -E 'BRGMerge|BRGLine|E AndroidRuntime|FATAL' | cut -c1-230 | tail -45 | sed 's/^/LOG /'; }
python3 bridge-app/pretend_crm.py >/dev/null 2>&1 </dev/null &
CRM=$!
trap 'out; kill $CRM' EXIT
P=ae.bathtubrepair.merge.smoke
adb install -r smoke.apk
for x in CALL_PHONE READ_PHONE_STATE POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$x; done
adb shell am start -W -n $P/ae.bathtubrepair.merge.MainActivity; sleep 4; adb exec-out screencap -p > one.png
adb shell cmd role add-role-holder android.app.role.DIALER $P; sleep 2; echo "LOG holders: $(adb shell cmd role get-role-holders android.app.role.DIALER)"
adb shell am force-stop $P; adb shell am start -W -n $P/ae.bathtubrepair.merge.MainActivity; sleep 4
tapon() { adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | python3 -c "
import sys,re;x=sys.stdin.read()
m=[n for n in re.findall(r'<node[^>]*>',x) if sys.argv[1] in n][int(sys.argv[2])];a=list(map(int,re.findall(r'\d+',re.search(r'bounds=\"([^\"]*)\"',m).group(1))));print((a[0]+a[2])//2,(a[1]+a[3])//2)" "$1" "$2" | xargs adb shell input tap; }
incall() { echo "LOG phone state $1: $(adb shell dumpsys telephony.registry | grep -m1 -oE 'mCallState=[0-9]')"; }
crm() { curl -s -m 5 localhost:8099/t/$1; }
waitfor() { for i in $(seq 1 $2); do crm see | grep -q "\"st\": \"$1\"" && return 0; sleep 1; done; echo "LOG FAIL never reached $1: $(crm see)"; exit 1; }
tapon 'class="android.widget.EditText"' 0; adb shell input text 12345678; adb shell input keyevent 4; sleep 1; tapon 'text="Connect this phone"' 0; sleep 6
adb exec-out screencap -p > two.png; adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | grep -oE 'text="(Online|Stop taking[^"]*)"' | sed 's/^/LOG sees /'
echo "LOG 0. app open, +971 numbers"; crm askplus; sleep 25; echo "LOG $(crm see)"; crm end; sleep 5; incall "after 0"
echo "LOG 1. request with the app closed and the screen off; the technician ends it in the app"
adb shell input keyevent 3; sleep 1; adb shell input keyevent 223; sleep 3
crm ask; waitfor connected 40; incall "joined"; sleep 4; adb shell input keyevent 224; adb shell wm dismiss-keyguard; sleep 1; adb exec-out screencap -p > three.png
crm end; waitfor ended 15; sleep 3; incall "after End in the app (0 = free)"
echo "LOG 2. request while the office phone is on its own call"
adb emu gsm call 0500000051; sleep 4; tapon 'text="Answer"' 0; sleep 3; crm ask; waitfor failed 20; incall "own call still on"; adb emu gsm cancel 0500000051; sleep 4; incall "own call over"
echo "LOG 3. second team call, ended on the office phone"
crm ask; waitfor connected 40; adb shell am start -n $P/ae.bathtubrepair.merge.MainActivity >/dev/null; sleep 3; tapon 'text="Open the call"' 0; sleep 2; tapon 'text="End all calls"' 0; waitfor ended 15; sleep 2; incall "after End all"
adb shell am start -n $P/ae.bathtubrepair.merge.MainActivity >/dev/null; sleep 3; adb exec-out screencap -p > four.png
echo "LOG crm $(crm see)"
adb logcat -d > log.txt; grep -E 'BRGMerge' log.txt | sed 's/.*BRGMerge: /STEP /'
if grep -A25 "FATAL EXCEPTION" log.txt | grep -q bathtubrepair; then grep -A30 "FATAL EXCEPTION" log.txt; exit 1; fi
