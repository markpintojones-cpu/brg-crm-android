set -e
P=ae.bathtubrepair.calls.test
adb install -r BRG-Calls-test.apk
for x in READ_CALL_LOG READ_PHONE_STATE CALL_PHONE READ_CONTACTS POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$x; done
adb logcat -c
adb shell am start -W -n $P/ae.bathtubrepair.calls.MainActivity
sleep 8
adb exec-out screencap -p > one.png
adb emu gsm call 0500000017; sleep 5; adb emu gsm cancel 0500000017; sleep 9
# Pretend the phone is connected, with a made-up customer, to see the real screens (the CRM answers 401 to this key).
adb shell am force-stop $P
echo '<?xml version="1.0" encoding="utf-8"?><map><string name="key">smoke</string><long name="from" value="99999999999999"/></map>' > calls.xml
echo '{"today":"2030-01-01","customers":[["500000017","Sample Customer",1,"SR-0001",1,"Crack repair","Scheduled"]],"staff":[],"ignored":[],"missed":[{"id":1,"phone":"+971500000017","hits":1,"at":"2030-01-01 10:00:00"}],"invoices":[],"leads":[],"reminders":[],"last":{},"templates":[],"services":[],"people":[]}' > crm.json
adb push calls.xml crm.json /data/local/tmp/ && adb shell chmod 644 /data/local/tmp/calls.xml /data/local/tmp/crm.json
adb shell run-as $P mkdir -p shared_prefs files
adb shell run-as $P cp /data/local/tmp/calls.xml shared_prefs/calls.xml
adb shell run-as $P cp /data/local/tmp/crm.json files/crm.json
adb root; sleep 3; adb wait-for-device
adb shell iptables -I OUTPUT -p tcp --dport 443 -j REJECT; adb shell ip6tables -I OUTPUT -p tcp --dport 443 -j REJECT || true # no internet for the app, so the made-up key is not refused
adb shell am start -W -n $P/ae.bathtubrepair.calls.MainActivity
sleep 6
adb exec-out screencap -p > two.png; adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'
# Up to three rings: on this small virtual phone Google services sometimes restart mid-call.
SEEN=0
for n in 1 2 3; do
  adb emu gsm call 0500000017
  for w in 1 2 3 4 5 6; do sleep 2; if adb shell dumpsys notification --noredact | grep -qE "android.title=.*Calling: Sample Customer"; then SEEN=1; echo "CALLER NAME OK on ring $n after $((w*2))s"; break; fi; done
  adb emu gsm cancel 0500000017; sleep 6
  [ $SEEN = 1 ] && break; echo "ring $n: no caller name"
done
[ $SEEN = 1 ] || { echo "CALLER NAME MISSING"; adb logcat -d | grep -iE 'bathtub|PHONE_STATE|BroadcastQueue' | tail -40; exit 1; }
adb shell am start -W -n $P/ae.bathtubrepair.calls.MainActivity; sleep 4
adb shell input tap 320 2250 || true; sleep 2
adb shell content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n:
adb shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:1 --bind mimetype:s:vnd.android.cursor.item/name --bind data1:s:Zara
adb shell content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:1 --bind mimetype:s:vnd.android.cursor.item/phone_v2 --bind data1:s:0550000031
adb shell am force-stop $P; adb shell am start -W -n $P/ae.bathtubrepair.calls.MainActivity; sleep 5
W=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); X=${W%x*}; Y=${W#*x}
adb shell input tap $((X/2)) $((Y*935/1000)); sleep 2
adb exec-out screencap -p > three.png
adb shell content query --uri content://com.android.contacts/data/phones --projection display_name:data1 | head -3
adb shell input tap $((X*75/100)) $((Y*92/1000)); sleep 3
adb exec-out screencap -p > four.png
# Ring five more times: the app must stay alive.
A=$(adb shell pidof $P); for n in 1 2 3 4 5; do adb emu gsm call 05000000$((n+20)); sleep 5; adb emu gsm cancel 05000000$((n+20)); sleep 5; echo "RING $n pid $A now $(adb shell pidof $P)"; done
echo "KEY KEPT: $(adb shell run-as $P cat shared_prefs/calls.xml | grep -c smoke || true)"
adb shell dumpsys package $P | grep -E "READ_CALL_LOG|READ_PHONE_STATE" | head -4
adb logcat -d > log.txt
grep -E 'has died|Killing |dying proc|depends on provider|Fatal signal|FATAL EXCEPTION|beginning of crash|OutOfMemory|lowmemorykiller|libc    : |Watchdog|ANR in|AndroidRuntime' log.txt | grep -v 'Watchdog' | tail -30; adb logcat -b events -d | grep -E 'am_kill|am_proc_died|am_crash|am_low_memory' | grep -iE 'bathtub|crash|low_mem|provider|acore|phone' | tail -20; adb shell cat /proc/meminfo | head -3
grep -iE "PHONE_STATE.*(denied|skipp|bathtub)|Permission Denial.*bathtub" log.txt | head -5 || true
if grep -A25 "FATAL EXCEPTION" log.txt | grep -q bathtubrepair; then grep -A30 "FATAL EXCEPTION" log.txt; exit 1; fi
grep -E "chromium.*(Uncaught|Refused)" log.txt || echo "NO SCREEN ERRORS"
sudo apt-get install -y -qq imagemagick >/dev/null 2>&1 || true
for f in one two three four; do convert $f.png -resize 300x -quality 60 $f.jpg; echo "IMG $f $(base64 -w0 $f.jpg)"; done
