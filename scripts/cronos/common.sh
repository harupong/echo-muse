# shellcheck shell=bash
# Shared helpers for the Echo Show 5 (cronos) host-side scripts.
# Sourced by 00-04_*.sh. Not executable on its own.
#
# Set ANDROID_SERIAL=<serial> when more than one adb device is connected.

CRONOS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$CRONOS_DIR/../.." && pwd)"
# Gitignored staging dirs (/downloads/, /backups/ in .gitignore).
AMONET_DIR="${AMONET_DIR:-$REPO_ROOT/downloads/amonet}"
ROM_DIR="${ROM_DIR:-$REPO_ROOT/downloads/rom}"
BACKUP_DIR="${BACKUP_DIR:-$REPO_ROOT/backups}"
PRIVACY_KL="${PRIVACY_KL:-$REPO_ROOT/scripts/gpio-privacy-button.kl}"
# Prefer a fresh local build; fall back to a manually staged APK.
if [ -z "${APK_PATH:-}" ]; then
    if [ -f "$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk" ]; then
        APK_PATH="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
    else
        APK_PATH="$REPO_ROOT/downloads/apk/app-debug.apk"
    fi
fi
PKG="jp.nuits.echomuse"
RECEIVER="$PKG/.service.AdminCommandReceiver"
MAIN_ACTIVITY="$PKG/.ui.MainActivity"
KS_PKG="me.jxl.kiosk_satellite"

if [ -t 1 ]; then
    C_RED=$'\033[31m'; C_GRN=$'\033[32m'; C_YEL=$'\033[33m'; C_CYN=$'\033[36m'; C_RST=$'\033[0m'
else
    C_RED=''; C_GRN=''; C_YEL=''; C_CYN=''; C_RST=''
fi

info() { printf '%s==>%s %s\n' "$C_CYN" "$C_RST" "$*"; }
ok()   { printf '%s[OK]%s %s\n' "$C_GRN" "$C_RST" "$*"; }
warn() { printf '%s[WARN]%s %s\n' "$C_YEL" "$C_RST" "$*" >&2; }
die()  { printf '%s[ERROR]%s %s\n' "$C_RED" "$C_RST" "$*" >&2; exit 1; }

confirm() {
    # confirm "question" -> returns 0 on y/yes
    local ans
    read -r -p "$1 [y/N] " ans
    [[ "$ans" =~ ^([yY]|[yY][eE][sS])$ ]]
}

require_adb() {
    command -v adb >/dev/null 2>&1 || die "adb not found. brew install --cask android-platform-tools"
}

# Exactly one device (or ANDROID_SERIAL set) and in the expected state.
# require_state recovery|device
require_state() {
    local want="$1" n state
    require_adb
    if [ -z "${ANDROID_SERIAL:-}" ]; then
        n=$(adb devices | awk 'NR>1 && NF>=2 {c++} END {print c+0}')
        [ "$n" -ge 1 ] || die "No adb device found. Check the USB cable (data-capable) and 'adb devices -l'."
        [ "$n" -eq 1 ] || die "$n adb devices connected. Set ANDROID_SERIAL=<serial> (see 'adb devices -l')."
    fi
    state=$(adb get-state 2>/dev/null || true)
    [ "$state" = "$want" ] || die "Device state is '${state:-unknown}', expected '$want'. ('adb devices -l')"
    ok "adb device in '$want' state: $(adb get-serialno 2>/dev/null)"
}

# Run a broadcast to Echo Muse's AdminCommandReceiver and require result=0 AND data="OK:...".
# (A missing receiver or an unhandled action also yields result=0, but without OK data.)
# muse_broadcast <ACTION_SUFFIX> [am extras...]   (extras must not contain single quotes)
muse_broadcast() {
    local action="$PKG.$1"; shift
    local extras="" out
    for a in "$@"; do extras+=" '$a'"; done
    out=$(adb shell "am broadcast -a $action -n $RECEIVER$extras" 2>&1 | tr -d '\r')
    printf '%s\n' "$out"
    printf '%s' "$out" | grep -q 'result=0' && printf '%s' "$out" | grep -q 'data="OK:'
}
