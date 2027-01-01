#!/system/bin/sh
# Runs inside an isolated emulator. The instrumentation connection belongs to
# this shell, not the desktop process that submitted the test.
set -eu
umask 077
cd "$(dirname "$0")"
case "$1" in ''|*[!0-9]*) exit 2 ;; esac
test "$1" -le 86400
test "$(getprop ro.kernel.qemu)" = 1
test "$(settings get global airplane_mode_on)" = 1
cmd wifi status | grep -q 'Wifi is disabled'
echo "$1" > seconds
case "${2:-0}" in 0|1) echo "${2:-0}" > signal ;; *) exit 2 ;; esac
echo "$$" > runner.pid
case "${3:-0}" in 0|1) echo "${3:-0}" > plugins ;; *) exit 2 ;; esac
logcat -v epoch -T 1 -s LisnQA:I LisnPlayback:I TestRunner:I > events.log 2>&1 &
logger=$!
stop_logger() {
    kill "$logger" 2>/dev/null || true
    wait "$logger" 2>/dev/null || true
}
trap stop_logger EXIT
# Allow the logger to attach before exercise starts, including the cold start.
sleep 1
code=0
am instrument -w -r -e lisnQA isolated -e soak "$1" -e signal "${2:-0}" -e plugins "${3:-0}" \
    -e class com.glass.lisn.PlaybackDeviceTest \
    com.glass.lisn.test/androidx.test.runner.AndroidJUnitRunner > runner.log 2>&1 || code=$?
sleep 1
stop_logger
trap - EXIT
printf '%s\n' "$code" > result.tmp
mv result.tmp result
