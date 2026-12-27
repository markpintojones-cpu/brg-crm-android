set -e
command -v convert >/dev/null || sudo apt-get install -y -qq imagemagick >/dev/null 2>&1 || true
out() { for f in one two three four; do [ -f $f.png ] && convert $f.png -resize 300x -quality 60 $f.jpg && echo "IMG $f $(base64 -w0 $f.jpg)"; done; adb logcat -d | grep -E 'BRGMerge|AndroidRuntime|FATAL|Role.*(merge|DIALER)|Telecom.*(merge|InCall.*bind|placeCall|0500)' | cut -c1-230 | tail -45 | sed 's/^/LOG /'; }
trap out EXIT
P=ae.bathtubrepair.merge.test
adb install -r BRG-Merge-test.apk
for x in CALL_PHONE READ_PHONE_STATE POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$x; done
adb shell am start -W -n $P/ae.bathtubrepair.merge.MainActivity; sleep 4; adb exec-out screencap -p > one.png
adb shell cmd role add-role-holder android.app.role.DIALER $P; sleep 2; echo "LOG holders: $(adb shell cmd role get-role-holders android.app.role.DIALER)"
adb shell am force-stop $P; adb shell am start -W -n $P/ae.bathtubrepair.merge.MainActivity; sleep 4
tapon() { adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | python3 -c "
import sys,re;x=sys.stdin.read()
m=[n for n in re.findall(r'<node[^>]*>',x) if sys.argv[1] in n][int(sys.argv[2])];a=list(map(int,re.findall(r'\d+',re.search(r'bounds=\"([^\"]*)\"',m).group(1))));print((a[0]+a[2])//2,(a[1]+a[3])//2)" "$1" "$2" | xargs adb shell input tap; }
fill() { tapon 'class="android.widget.EditText"' 0; adb shell input text $1; adb shell input keyevent 4; sleep 1; tapon 'class="android.widget.EditText"' 1; adb shell input text $2; adb shell input keyevent 4; sleep 1; }
fill 0500000041 0500000042; adb exec-out screencap -p > two.png
adb logcat -c; tapon 'text="Call both and merge"' 0; sleep 6; adb exec-out screencap -p > three.png
adb emu gsm list; adb emu gsm accept 0500000041; sleep 7; adb emu gsm list; adb emu gsm accept 0500000042; sleep 9
adb exec-out screencap -p > three.png; adb emu gsm list
adb emu gsm cancel 0500000042; sleep 5; echo "AFTER ONE LEAVES:"; adb emu gsm list
echo "--- person 1 does not pick up"; adb shell am start -n $P/ae.bathtubrepair.merge.MainActivity; sleep 3; tapon 'text="Call both and merge"' 0; sleep 5; adb emu gsm cancel 0500000041; sleep 5; adb emu gsm list
echo "--- normal incoming call"; adb emu gsm call 0500000050; sleep 5; adb exec-out screencap -p > four.png; tapon 'text="Answer"' 0; sleep 3; adb emu gsm list; tapon 'text="End call"' 0; sleep 3; adb emu gsm list
adb logcat -d > log.txt; grep BRGMerge log.txt | sed 's/.*BRGMerge: /STEP /'
if grep -A25 "FATAL EXCEPTION" log.txt | grep -q bathtubrepair; then grep -A30 "FATAL EXCEPTION" log.txt; exit 1; fi
