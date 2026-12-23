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

# ---------------- телефон
if [ "${API:-34}" -ge 34 ]; then
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 30; shot p01_home
S=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${S%x*}; H=${S#*x}; echo "size $W $H"
FORM=$((H*43/100))
adb shell input tap $((W/2)) $FORM; sleep 3; shot p02_home_typing
adb shell input text hello; sleep 1; shot p03_home_typed
adb shell input keyevent BACK; sleep 2; shot p04_home_kb_closed
tap "Меню"; sleep 2; shot p05_menu; adb shell input keyevent BACK; sleep 1
open $T; shot p06_page
adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*4/10)) 300; sleep 2; shot p07_scrolled_down
adb shell input swipe $((W/2)) $((H*4/10)) $((W/2)) $((H*5/10)) 300; sleep 2; shot p08_scrolled_up
tap "Меню"; sleep 2; shot p09_menu_page; adb shell input keyevent BACK; sleep 1
adb shell input tap $((W/2)) $((H-H*5/100)); sleep 2; shot p10_address
adb shell input keyevent BACK; sleep 1; adb shell input keyevent BACK; sleep 1
open "$T?2#short" 6; shot p11_short
adb shell input swipe $((W/2)) $((H*6/10)) $((W/2)) $((H*4/10)) 300; sleep 2; shot p11b_short_dragged
adb shell input tap $((W/3)) $((H*815/1000)); sleep 5; ime phone_field; shot p12_field_keyboard
adb shell input keyevent BACK; sleep 1; shot p12b_closed
open "$T?6#tv" 6; adb shell input tap $((W/3)) $((H*41/100)); sleep 5; ime phone_mid; shot p12d_mid_field; adb shell input keyevent BACK; sleep 2; shot p12e_mid_closed
open "$T?5#end" 6; shot p12c_end; adb shell input swipe $((W/2)) $((H*4/10)) $((W/2)) $((H*5/10)) 300; sleep 2; shot p12f_end_touched
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 4; shot l01_landscape
tap "Меню"; sleep 2; shot l02_landscape_menu; adb shell input keyevent BACK; adb shell settings put system user_rotation 0; sleep 3
open "$T?3" 6; adb shell input swipe $((W/3)) $((H*155/1000)) $((W/3)) $((H*155/1000)) 1200; sleep 2; shot p13_context
adb shell input keyevent BACK; sleep 1
open https://no-such-site.invalid 6; shot p14_error

else adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 25; adb shell input tap 100 100; sleep 1; fi

# ---------------- ТВ
adb shell am force-stop $PKG
adb shell wm size 1080x1920; adb shell wm density 320
P=/data/data/$PKG/shared_prefs/bekbrowser.xml
adb shell "grep -q ui_mode $P && sed -i 's#<string name=\"ui_mode\">[a-z]*</string>#<string name=\"ui_mode\">tv</string>#' $P || sed -i 's#</map>#<string name=\"ui_mode\">tv</string></map>#' $P"
adb shell ls $P
# Клавиатура эмулятора со стрелками — вместо пульта
DEV=$(adb shell getevent -pl | awk '/add device/{d=$4} /KEY_DOWN /{print d; exit}'); echo "remote: $DEV"
key() { adb shell "sendevent $DEV 1 $1 1; sendevent $DEV 0 0 0; sleep ${2:-0.08}; sendevent $DEV 1 $1 0; sendevent $DEV 0 0 0"; }
PGDN=109; OK=28; BACK=158; UP=103; DOWN=108; LEFT=105; RIGHT=106
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 20; shot t01_home
key $RIGHT; sleep 1; key $OK; sleep 0.25; shot t02_typing_early; sleep 3; shot t03_typing
adb shell input text hello; sleep 1; shot t04_typed
key $BACK; sleep 2; shot t05_kb_closed; key $LEFT 0.4; sleep 1; key $LEFT 0.1; sleep 2; shot t05b_moved
key $OK 1.0; sleep 2; shot t06_menu
key $RIGHT; sleep 1; key $DOWN; sleep 1; key $DOWN; sleep 1; shot t07_menu_focus
key $BACK; sleep 1; key $OK 1.0; sleep 2; key $OK; sleep 3; shot t08_address
key $BACK; sleep 1; key $BACK; sleep 1
key $OK 1.0; sleep 2; key $RIGHT; sleep 1; key $OK; sleep 2; shot t08b_qr; key $BACK; sleep 1
key $OK 1.0; sleep 2; key $DOWN; sleep 1; key $DOWN; sleep 1; key $DOWN; sleep 1; key $DOWN; sleep 1; key $DOWN; sleep 1; key $OK; sleep 6; shot t08c_update; key $BACK; sleep 1
adb shell am force-stop $PKG; sleep 1; open "$T?4#tv" 14; shot t09_page
key $DOWN 0.1; sleep 1; key $DOWN 0.1; sleep 1; shot t10_cursor; key $OK; sleep 4; ime tv_field; shot t11_field_keyboard
key $BACK; sleep 2; shot t11b_closed
adb shell settings put global disable_window_blurs 1; key $OK 1.0; sleep 2; shot t11c_menu_noblur; key $BACK; sleep 1
open https://no-such-site.invalid 6; shot t12_error
# Строка поиска должна подниматься каждый раз, и когда клавиатура открывается медленно
adb shell am force-stop $PKG; adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 14; key $RIGHT
for n in 1 2 3 4 5 6; do
  [ $n -ge 4 ] && adb shell 'for i in 1 2 3 4 5 6; do timeout 5 sh -c "while :; do :; done" & done' >/dev/null 2>&1 &
  sleep 0.5; key $OK; sleep 6; ime loop$n; shot t2${n}_loop_open; key $BACK; sleep 3; shot t2${n}_loop_shut
  [ $n = 1 ] && key $LEFT 0.1; sleep 1
done
# Прокрутка у края: окна поверх страницы (modal.html), обычная страница, настройки uBO
scroll_test() { # scroll_test <вид> [сколько секунд держать «вниз»]
  adb shell am force-stop $PKG; open "http://localhost:8000/modal.html?$1#$1" 12
  key $DOWN "${2:-3.5}"; sleep 1; shot "m_$1_1down"; key $UP 0.2; sleep 1; key $UP "${2:-3.5}"; sleep 1; shot "m_$1_2up"; }
for k in auto wrap hidden tall frame app page; do scroll_test $k; done
key $PGDN; sleep 2; shot m_page_3pgdn
# Кнопка под краем экрана: долистать, подвести курсор и нажать — окно должно закрыться (метка CLOSED)
adb shell am force-stop $PKG; open "http://localhost:8000/modal.html?z#tall" 12; key $DOWN 3.5
for i in 1 2 3; do key $UP 0.1; sleep 0.5; done; key $OK; sleep 1; shot m_click_1; key $UP 0.05; sleep 0.5; key $OK; sleep 1; shot m_click_2
adb shell am force-stop $PKG; adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 14
key $OK 1.0; sleep 2; for i in 1 2 3 4; do key $DOWN; sleep 1; done; key $OK; sleep 8; shot m_ubo_0; key $DOWN 3.5; sleep 1; shot m_ubo_1down
adb logcat -d -s BekBrowser AndroidRuntime | tail -40
adb logcat -d | grep -A12 'FATAL EXCEPTION' | head -40
exit 0
