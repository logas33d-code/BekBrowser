#!/usr/bin/env bash
# Плавность клавиатуры: сколько кадров опоздало и сколько процессора съел движок, пока она открывается и закрывается.
# Числа эмулятора сами по себе ничего не значат — сравнивать только «до» и «после» (строки PERF в логе).
# Потом те же движения в замедлении, со снимками посередине.
source scripts/ui_test/common.sh
HEAVY=http://localhost:8000/heavy.html
cpu() { adb shell "for p in \$(pgrep -f $PKG); do cat /proc/\$p/stat; done 2>/dev/null" | awk '{sub(/^.*\) /,""); t+=$12+$13} END{print t*10}'; }
perf() { # perf <название> <команда…>
  local name=$1; shift; adb shell dumpsys gfxinfo $PKG reset >/dev/null; local c0=$(cpu); "$@"; sleep 1.5; local c1=$(cpu)
  echo "PERF $name: cpu=$((c1-c0))ms $(adb shell dumpsys gfxinfo $PKG | grep -E 'Total frames rendered|Janky frames:|50th|90th|95th|99th' | sed -E 's/^ +//' | head -6 | tr '\n' ' ')"; }
slow() { adb shell settings put global animator_duration_scale "$1"; sleep 1; }
back() { adb shell input keyevent BACK; }

if [ "${API:-34}" -ge 34 ]; then
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 30
S=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); W=${S%x*}; H=${S#*x}
BAR="$((W/2)) $((H-H*5/100))"
adb shell input tap $BAR; sleep 4; back; sleep 2; back; sleep 1 # прогрев клавиатуры
open $HEAVY 12
for n in 1 2 3; do
  perf "bar_open_$n" adb shell input tap $BAR; ime bar_$n; sleep 1
  perf "bar_close_$n" back; sleep 1; adb shell input tap $((W/2)) $((H/4)); sleep 1
done
open "$HEAVY?2" 10; slow 10
adb shell input tap $BAR; sleep 1; shot s_bar_1; shot s_bar_2; sleep 3; shot s_bar_3; back; sleep 0.6; shot s_bar_4; shot s_bar_5; sleep 4; shot s_bar_6; slow 1
open "http://localhost:8000/page.html?9#tv" 6; adb shell input tap $((W/3)) $((H*41/100)); sleep 3; shot s_site_1; back; sleep 2; shot s_site_2
else adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 25; adb shell input tap 100 100; sleep 1; fi

tv_mode
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 20; key $RIGHT; sleep 0.5
key $OK; sleep 4; key $BACK; sleep 2 # прогрев
for n in 1 2 3; do perf "tv_open_$n" key $OK; ime tv_$n; sleep 1; perf "tv_close_$n" key $BACK; sleep 1; done
shot s_tv_0; slow 10; key $OK; sleep 1; shot s_tv_1; shot s_tv_2; sleep 4; shot s_tv_3; key $BACK; sleep 0.6; shot s_tv_4; shot s_tv_5; sleep 4; shot s_tv_6; slow 1
adb logcat -d | grep -A12 'FATAL EXCEPTION' | head -40
exit 0
