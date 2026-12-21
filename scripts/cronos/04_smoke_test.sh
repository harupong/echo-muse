#!/bin/bash
# 04_smoke_test.sh - ADB smoke test of Echo Muse Phase 1 / Phase 2 features.
#
# Requires an APK built from the echo-muse 'fork' branch (ACTION_START_TIMER,
# ACTION_NOTIFY_ALERT, ACTION_DISMISS_ALERT, ACTION_SET_ALARM, ACTION_CANCEL_ALARM
# are not on 'main').
#
# Usage: ./04_smoke_test.sh [--fast]     (--fast: shorter waits, no prompts)
set -uo pipefail
. "$(cd "$(dirname "$0")" && pwd)/common.sh"

FAST=false
[ "${1:-}" = "--fast" ] && FAST=true
require_state device
adb shell pm path "$PKG" >/dev/null 2>&1 || die "$PKG is not installed. Run 03_install_and_pair.sh first."

pass=0; failn=0; results=()
step() {
    # step "label" ACTION [extras...]
    local label="$1"; shift
    info "$label"
    if muse_broadcast "$@"; then
        ok "$label"; pass=$((pass + 1)); results+=("PASS  $label")
    else
        warn "$label FAILED"; failn=$((failn + 1)); results+=("FAIL  $label")
    fi
}
pause() {
    # pause seconds "what to look at"
    if $FAST; then sleep "$(( $1 < 3 ? $1 : 3 ))"; return; fi
    echo "   ... ${2} (${1}s)"
    sleep "$1"
}

adb shell am start -n "$MAIN_ACTIVITY" >/dev/null 2>&1
sleep 2
adb logcat -c 2>/dev/null || true

# Phase 1: local timer
step "Timer 10s (ACTION_START_TIMER)" ACTION_START_TIMER --ei seconds 10 --es label スモークテスト
pause 13 "画面でカウントダウン → 10秒後にタイマーが鳴ることを確認"
step "Dismiss ringing timer (ACTION_DISMISS_ALERT)" ACTION_DISMISS_ALERT

# Phase 1: alert notification
step "Alert notify 買い出し (ACTION_NOTIFY_ALERT)" ACTION_NOTIFY_ALERT --es title 買い出し --es body 牛乳と卵 --ez chime true
pause 6 "「買い出し」通知とチャイムを確認"
step "Dismiss alert (ACTION_DISMISS_ALERT)" ACTION_DISMISS_ALERT

# Phase 2: alarm schedule + cancel (does not ring; just checks the AlarmManager round trip)
step "Set alarm 07:00 weekdays (ACTION_SET_ALARM)" ACTION_SET_ALARM --es time 07:00 --es label スモークアラーム --es repeat weekdays
step "Cancel alarm スモークアラーム (ACTION_CANCEL_ALARM)" ACTION_CANCEL_ALARM --es label スモークアラーム

# Phase 2: alarm ringing UI preview
step "Preview alarm_ringing UI (ACTION_PREVIEW_UI)" ACTION_PREVIEW_UI --es mode alarm_ringing
pause 6 "アラーム鳴動画面を確認"
step "Dismiss (ACTION_DISMISS_ALERT)" ACTION_DISMISS_ALERT
step "Reset preview (ACTION_PREVIEW_UI reset)" ACTION_PREVIEW_UI --es mode reset

mkdir -p "$BACKUP_DIR"
LOG="$BACKUP_DIR/smoke-$(date +%Y%m%d-%H%M%S).logcat.txt"
adb logcat -d 2>/dev/null | tr -d '\r' | grep -iE 'echomuse|AndroidRuntime|FATAL' >"$LOG" || true
if grep -q 'FATAL EXCEPTION' "$LOG"; then
    warn "FATAL EXCEPTION in logcat (see $LOG)"; failn=$((failn + 1)); results+=("FAIL  no crash in logcat")
fi

echo
printf '%s\n' "${results[@]}"
echo "PASS=$pass FAIL=$failn   logcat: $LOG"
[ "$failn" -eq 0 ] || exit 1
