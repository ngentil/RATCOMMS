mkdir -p ui
adb install -r -g $(ls ratcomms/build/outputs/apk/debug/*.apk | head -1)
adb logcat -c
adb shell am start -n app.retic/app.ratcomms.MainActivity --ez uicheck true
for i in $(seq 1 90); do sleep 5; adb logcat -d -s UICHECK:V AndroidRuntime:E > ui/log.txt; grep -qE "FINISHED|Process: app.retic" ui/log.txt && break; done
adb pull /sdcard/Android/data/app.retic/files ui/shots || true
grep -E "FAILED|ERROR|FATAL|FINISHED|Exception|at app" ui/log.txt | cut -c1-600
true
