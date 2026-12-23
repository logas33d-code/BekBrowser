#!/usr/bin/env bash
# Проверка VPN на эмуляторе: включить и выключить через меню, как пользователь. Процесс не должен перезапускаться.
set -u
PKG=uz.bek.browser; TRACE=https://www.cloudflare.com/cdn-cgi/trace; mkdir -p shots
dump() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml; }
tap() { # tap "<часть text/content-desc>"
  for _ in 1 2 3 4 5 6; do
    XY=$(dump | python3 -c "
import re,sys
for n in re.findall(r'<node [^>]*>', sys.stdin.read()):
    t=' '.join(re.findall(r'(?:text|content-desc)=\"([^\"]*)\"', n))
    if sys.argv[1] in t:
        a,b,c,d=map(int,re.search(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n).groups()); print((a+c)//2,(b+d)//2); break" "$1")
    [ -n "$XY" ] && { adb shell input tap $XY; echo "tap '$1' at $XY"; sleep 1; return 0; }; sleep 2
  done; echo "NOT FOUND: $1"; dump | grep -o 'text="[^"]*"' | sort -u | head -30; return 1; }
FAIL=0
shot() { # shot <имя> <on|off>: снимок экрана и проверка строки warp=… на странице Cloudflare
  adb exec-out screencap -p > "shots/$1.png"
  TXT=$(tesseract "shots/$1.png" - --psm 6 2>/dev/null)
  GOT=$(echo "$TXT" | tr -d ' ' | grep -ioE 'warp=(on|off|plus)' | head -1)
  if [ "$GOT" = "warp=$2" ]; then echo "PASS $1: $GOT"; else echo "FAIL $1: ждали warp=$2, на экране:"; echo "$TXT" | head -25; FAIL=1; fi; }
open() { adb shell am start -n $PKG/.MainActivity -a android.intent.action.VIEW -d "$TRACE" >/dev/null; sleep 12; }
# Окна «приложение не отвечает» самого эмулятора закрывают экран — прячем
adb shell settings put global hide_error_dialogs 1; adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null; sleep 15
adb install -r app/build/outputs/apk/release/*x86_64*.apk
tap "Wait" >/dev/null 2>&1
adb logcat -c; adb shell am start -n $PKG/.MainActivity; sleep 25
open; shot 1_off off; PID1=$(adb shell pidof $PKG)
tap "Меню" && tap "VPN" ; tap "Включить"; sleep 45; shot 2_on on; PID2=$(adb shell pidof $PKG)
adb logcat -d -s BekBrowser | grep -iE 'warp|vpn|sing-box|usque|masque|error' | tail -40
tap "Меню" && tap "VPN"; sleep 12; shot 3_off_again off; PID3=$(adb shell pidof $PKG)
tap "Меню" && tap "VPN"; sleep 12; shot 4_on_again on
adb shell am force-stop $PKG; sleep 2; open; sleep 6; shot 5_cold_start_on on
echo "PIDS: $PID1 / $PID2 / $PID3"
adb logcat -d -s BekBrowser AndroidRuntime | tail -40
[ "$PID1" = "$PID2" ] && [ "$PID2" = "$PID3" ] || { echo "FAIL: процесс перезапустился"; FAIL=1; }
exit $FAIL
