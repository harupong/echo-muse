#!/bin/bash
# 03_install_and_pair.sh - macOS equivalent of echo-muse's scripts/set-sdk-token.ps1.
#
# Installs Echo Muse, grants runtime permissions, launches MainActivity, and
# optionally sends the Muse SDK token and opens BLE pairing (10 minutes).
#
# Usage:
#   ./03_install_and_pair.sh [mgst_TOKEN] [--open-pairing] [--apk PATH] [--no-install]
#   ./03_install_and_pair.sh --token-prompt --open-pairing   # type token without echo / history
#   MUSE_SDK_TOKEN=mgst_... ./03_install_and_pair.sh --open-pairing
#
# Token: 48 chars, issued at https://gadgets.muse.ai
set -euo pipefail
. "$(cd "$(dirname "$0")" && pwd)/common.sh"

APK="$APK_PATH"
TOKEN="${MUSE_SDK_TOKEN:-}"
OPEN_PAIRING=false; DO_INSTALL=true; PROMPT=false
while [ $# -gt 0 ]; do
    case "$1" in
        --open-pairing) OPEN_PAIRING=true ;;
        --apk) shift; APK="${1:?--apk needs a path}" ;;
        --no-install) DO_INSTALL=false ;;
        --token-prompt) PROMPT=true ;;
        -h|--help) sed -n '2,13p' "$0"; exit 0 ;;
        mgst_*) TOKEN="$1" ;;
        *) die "Unknown argument: $1 (token must start with mgst_)" ;;
    esac
    shift
done
if $PROMPT; then
    read -r -s -p "Muse SDK token (mgst_...): " TOKEN; echo
fi

TOKEN_RE='^mgst_[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$'
if [ -n "$TOKEN" ]; then
    TOKEN=$(printf '%s' "$TOKEN" | tr -d '[:space:]')
    [[ "$TOKEN" =~ $TOKEN_RE ]] || die "SDKトークンの形式が不正です。gadgets.muse.ai で発行された 48文字の mgst_... トークンを指定してください。"
    ok "Token format OK (${TOKEN:0:9}…${TOKEN: -4})"
fi

require_state device
[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] || die "Android has not finished booting (sys.boot_completed != 1)."

# Kiosk Satellite (from the jxlarrea image) as device owner / home app would sit on top of Echo Muse.
if adb shell pm path "$KS_PKG" >/dev/null 2>&1; then
    warn "Kiosk Satellite ($KS_PKG) is installed. It makes itself the home app and device owner."
    warn "See README_CHECKLIST.md 'Kiosk Satellite を外す' to remove it so Echo Muse runs alone."
fi
[ "$(adb shell getprop persist.echo.ks_install | tr -d '\r')" = "0" ] \
    || warn "persist.echo.ks_install is not 0: the image will (re)install Kiosk Satellite once online. Run: adb shell setprop persist.echo.ks_install 0"

if $DO_INSTALL; then
    [ -f "$APK" ] || die "APK not found: $APK  (build echo-muse 'fork' branch: ./gradlew assembleDebug, or stage it at downloads/apk/app-debug.apk, or pass --apk PATH)"
    info "Installing $APK"
    adb install -r -g "$APK"
fi
adb shell pm path "$PKG" >/dev/null 2>&1 || die "$PKG is not installed."
ok "$PKG installed: $(adb shell dumpsys package "$PKG" | tr -d '\r' | awk -F= '/versionName/{print $2; exit}')"

info "Granting runtime permissions"
for p in RECORD_AUDIO ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do
    if adb shell pm grant "$PKG" "android.permission.$p" >/dev/null 2>&1; then ok "granted $p"; else warn "could not grant $p"; fi
done
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1 && ok "appops SYSTEM_ALERT_WINDOW allow" || true
adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1 && ok "battery optimisation exemption" || true

info "Launching MainActivity"
adb shell am start -n "$MAIN_ACTIVITY" | tr -d '\r'
sleep 3

if [ -n "$TOKEN" ]; then
    info "Echo Show 5 の Echo Muse へ SDKトークンを送信しています..."
    muse_broadcast ACTION_SET_TOKEN --es token "$TOKEN" || die "SDKトークンの設定に失敗しました"
fi

if $OPEN_PAIRING; then
    info "BLEペアリング受付（10分間）を開始しています..."
    muse_broadcast ACTION_START_PAIRING || die "ACTION_START_PAIRING failed"
    cat <<'EOF'

Muse アプリ: Settings > Devices > ＋ (Add Device) で画面に表示される
MuseGadgetXXXXXX を選び、Wi-Fi を選択して完了してください（受付は10分間）。
EOF
fi
ok "Done."
