#!/bin/sh
# Cold-start time of $PKG/$ACT: force-stop, start with -W, 3 runs, print each and the median.
t=""
for n in 1 2 3; do
  adb shell am force-stop "$PKG"
  sleep 3
  v=$(adb shell am start -W -n "$PKG/$ACT" | tr -d '\r' | sed -n 's/^TotalTime: //p')
  echo "COLDSTART run $n: ${v}ms"
  t="$t $v"
  sleep 4
done
m=$(echo $t | tr ' ' '\n' | grep -E '^[0-9]+$' | sort -n | sed -n 2p)
echo "COLDSTART MEDIAN: ${m}ms"
