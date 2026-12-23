#!/usr/bin/env bash
# Снимки интерфейса на эмуляторе: телефон и «ТВ» (1920×1080, пульт). Смотреть глазами, см. ветки ui-shots-*.
set -u
PKG=uz.bek.browser; mkdir -p shots
ime() { echo "$1: $(adb shell dumpsys input_method | grep -oE 'mInputShown=[a-z]+' | head -1)"; }
shot() { adb exec-out screencap -p > "shots/$1.png"; echo "shot $1"; }
open() { adb shell am start -n $PKG/.MainActivity -a android.intent.action.VIEW -d "$1" >/dev/null; sleep "${2:-8}"; }
dump() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml; }
tap() {
  for _ in 1 2 3 4; do
    XY=$(dump | python3 -c "
import re,sys
for n in re.findall(r'<node [^>]*>', sys.stdin.read()):
    t=' '.join(re.findall(r'(?:text|content-desc)=\"([^\"]*)\"', n))
    if sys.argv[1] in t:
        a,b,c,d=map(int,re.search(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n).groups()); print((a+c)//2,(b+d)//2); break" "$1")
    [ -n "$XY" ] && { adb shell input tap $XY; echo "tap '$1' at $XY"; return 0; }; sleep 1
  done; echo "NOT FOUND: $1"; return 1; }
adb root; sleep 3; adb wait-for-device
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure show_ime_with_hard_keyboard 1
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
echo "blur: $(adb shell getprop ro.surface_flinger.supports_background_blur)"
python3 -m http.server 8000 -d scripts/ui_test >/dev/null 2>&1 &
WEB=$!; trap "kill $WEB" EXIT
adb reverse tcp:8000 tcp:8000
T=http://localhost:8000/page.html
adb install -r app/build/outputs/apk/release/*x86_64*.apk
adb logcat -c

adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 30
adb shell am force-stop $PKG
adb shell wm size 1080x1920; adb shell wm density 320
P=/data/data/$PKG/shared_prefs/bekbrowser.xml
adb shell "grep -q ui_mode $P && sed -i 's#<string name=\"ui_mode\">[a-z]*</string>#<string name=\"ui_mode\">tv</string>#' $P || sed -i 's#</map>#<string name=\"ui_mode\">tv</string></map>#' $P"
adb shell ls $P
# Клавиатура эмулятора со стрелками — вместо пульта
DEV=$(adb shell getevent -pl | awk '/add device/{d=$4} /KEY_DOWN /{print d; exit}'); echo "remote: $DEV"
key() { adb shell "sendevent $DEV 1 $1 1; sendevent $DEV 0 0 0; sleep ${2:-0.08}; sendevent $DEV 1 $1 0; sendevent $DEV 0 0 0"; }
PGDN=109; OK=28; BACK=158; UP=103; DOWN=108; LEFT=105; RIGHT=106
# Кнопка под краем экрана: долистать, подвести курсор и нажать — окно должно закрыться (метка CLOSED)
adb shell am force-stop $PKG; open "http://localhost:8000/modal.html?z#tall" 12; key $DOWN 3.5
for i in 1 2; do key $UP 0.1; sleep 0.5; done; key $OK; sleep 1; shot m_click_1; key $UP 0.05; sleep 0.5; key $OK; sleep 1; shot m_click_2
# Кнопка под краем экрана: долистать, подвести курсор и нажать — окно должно закрыться (метка CLOSED)
adb shell am force-stop $PKG; open "http://localhost:8000/modal.html?z#auto" 12; key $DOWN 3.5
for i in 1 2; do key $UP 0.13; sleep 0.5; done; key $OK; sleep 1; shot m_aclick_1; key $UP 0.05; sleep 0.5; key $OK; sleep 1; shot m_aclick_2
exit 0
