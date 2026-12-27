set -e
command -v convert >/dev/null || sudo apt-get install -y -qq imagemagick >/dev/null 2>&1 || true
out() { for f in one two three four; do [ -f $f.png ] && convert $f.png -resize 300x -quality 60 $f.jpg && echo "IMG $f $(base64 -w0 $f.jpg)"; done; adb logcat -d | grep -E 'BRGMerge|E AndroidRuntime|FATAL' | cut -c1-230 | tail -45 | sed 's/^/LOG /'; }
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
adb logcat -c; tapon 'text="Call both and merge"' 0; sleep 16; adb exec-out screencap -p > three.png # this virtual phone answers outgoing calls by itself
incall() { echo "LOG phone state $1: $(adb shell dumpsys telephony.registry | grep -m1 -oE 'mCallState=[0-9]')"; }
incall "merged (2 = in a call)"
echo "LOG incoming call while merged"; adb emu gsm call 0500000050; sleep 5; tapon 'text="Decline"' 0; sleep 4; incall "after declining it"
tapon 'text="End all calls"' 0; sleep 5; incall "after End all (0 = free)"
echo "LOG normal incoming call"; adb emu gsm call 0500000051; sleep 5; adb exec-out screencap -p > four.png
adb shell uiautomator dump /sdcard/u.xml >/dev/null; adb shell cat /sdcard/u.xml | grep -oE 'text="(Answer|ANSWER|Decline|Incoming[^"]*|0500000051)"' | sort -u | sed 's/^/LOG sees /'
tapon 'text="Answer"' 0; sleep 4; incall "answered"
adb shell am start -W -n $P/ae.bathtubrepair.merge.MainActivity >/dev/null; sleep 2; tapon 'text="Open the call"' 0; sleep 2; tapon 'text="End call"' 0; sleep 5; incall "ended"
echo "LOG second run"; adb shell am start -W -n $P/ae.bathtubrepair.merge.MainActivity >/dev/null; sleep 3
tapon 'text="Call both and merge"' 0; sleep 16; tapon 'text="End all calls"' 0; sleep 4; incall "second run ended"
adb logcat -d > log.txt; grep BRGMerge log.txt | sed 's/.*BRGMerge: /STEP /'
if grep -A25 "FATAL EXCEPTION" log.txt | grep -q bathtubrepair; then grep -A30 "FATAL EXCEPTION" log.txt; exit 1; fi
