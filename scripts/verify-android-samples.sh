#!/usr/bin/env bash
set -euo pipefail

pages="${1:?Expected Android page size in bytes}"
logs="${RUNNER_TEMP:?}/android-diagnostics"
mkdir -p "$logs"

log_memory() {
    echo "Android memory ($1):" | tee -a "$logs/memory.log"
    adb shell cat /proc/meminfo | grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree):' \
        | tee -a "$logs/memory.log" || echo "Memory counters unavailable" >&2
}

run_sample() {
    local sample="$1" package="$2"
    local log="$logs/$sample-instrumentation.log"
    echo "Running $sample on $ANDROID_SERIAL (expected page size: $pages bytes)"
    adb install -r -t "samples/kmp-$sample-app/build/outputs/apk/androidTest/debug/"*.apk
    log_memory "before $sample"

    # am instrument can exit successfully even when the test process crashes.
    if adb shell am instrument -w -e expectedPageSize "$pages" \
        "$package/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$log" &&
        grep -Eq '^OK \([1-9][0-9]* tests?\)$' "$log"; then
        return 0
    fi

    # The emulator action shuts the device down as soon as this script exits.
    echo "::error::$sample instrumentation failed on $ANDROID_SERIAL ($pages-byte pages)"
    log_memory "after $sample failure"
    adb logcat -b crash -d -v threadtime | tee "$logs/$sample-crash.log" || echo "Crash buffer unavailable" >&2
    adb logcat -b main -b system -b events -d -v threadtime \
        AndroidRuntime:E TestRunner:I ActivityManager:W libc:F am_crash:I am_kill:I am_anr:I lmkd:I '*:S' \
        | tail -n 300 | tee "$logs/$sample-logcat.log" || echo "System log unavailable" >&2
    if [[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 30 ]]; then
        adb shell dumpsys activity exit-info "$package" | tee "$logs/$sample-exit.log" || echo "Exit info unavailable" >&2
    fi
    return 1
}

run_sample room io.github.s0d3s.sqlcipher.room.sample.test
run_sample sqldelight io.github.s0d3s.sqlcipher.sample.test
adb exec-out run-as io.github.s0d3s.sqlcipher.sample.test cat files/android.db > "$RUNNER_TEMP/android.db"
test -s "$RUNNER_TEMP/android.db"
