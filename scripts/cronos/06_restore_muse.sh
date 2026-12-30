#!/bin/bash
# 06_restore_muse.sh - Write a 01_twrp_backup.sh backup of Echo Muse back from TWRP.
#
# Usage: ./06_restore_muse.sh BACKUP
# WRITES system, userdata, then boot. Never metadata, lk, tee, recovery or preloader.
# Does not reboot. Stops at the first mismatch; the Show then stays in TWRP.
set -euo pipefail
. "$(cd "$(dirname "$0")" && pwd)/common.sh"
. "$CRONOS_DIR/twrp_common.sh"

[ -d "${1:-}" ] || { sed -n '2,7p' "$0"; exit 1; }
DIR="$(cd "$1" && pwd)"

check_backup "$DIR"
# The backup must be the LineageOS one, not the Fire OS one from before the first flash.
[ "$(awk '$1=="system"{print $3}' "$DIR/VERIFIED.txt")" != \
    500ee017426a304342e09e56c91b75df341b3f03d5d7f0ae75a3c09865dfe831 ] \
    || die "これは純正 Fire OS のバックアップです。"

one_usb_device recovery
info "adb のバイナリ転送を試験しています"
T=$(mktemp); trap 'rm -f "$T"' EXIT
# Every byte value, so a pty or CRLF translation cannot go unseen.
perl -e 'binmode STDOUT; print pack("C*",0..255) x 16' >"$T"
dd if=/dev/urandom bs=1048576 count=8 2>/dev/null >>"$T"
sent=$(shasum -a 256 "$T" | awk '{print $1}')
got=$(adb shell -T 'cat >/tmp/bintest; sha256sum /tmp/bintest; rm -f /tmp/bintest' <"$T" | awk '{print $1}')
[ "$got" = "$sent" ] || die "adb shell -T でデータが壊れます。書き込みを始めていません。"
rc=0; adb shell -T 'exit 7' </dev/null || rc=$?
[ "$rc" -eq 7 ] || die "adb shell が終了コードを返しません。書き込みを始めていません。"
ok "8MB を無傷で転送、終了コードも伝わる"

check_twrp "$DIR"
confirm "system / userdata / boot を $DIR で上書きしますか?" || die "中止しました。何も書いていません。"

for p in "${IMAGES[@]}"; do
    size=$(stat -f %z "$DIR/$p.img")
    sha=$(awk -v p="$p" '$1==p{print $3}' "$DIR/VERIFIED.txt")
    partition_ready "$p" "$size"
    info "$p を書いています"
    adb shell -T "dd of=$BYNAME/$p bs=4194304 2>/dev/null && sync" <"$DIR/$p.img" \
        || die "$p の書き込みが失敗しました。再起動しないでください。TWRP のまま、同じコマンドをやり直せます。"
    got=$(adb shell "echo 3 >/proc/sys/vm/drop_caches; sha256sum $BYNAME/$p" </dev/null | tr -d '\r' | awk '{print $1}')
    [ "$got" = "$sha" ] \
        || die "$p の SHA-256 が一致しません。再起動しないでください。TWRP のまま、同じコマンドをやり直せます。"
    ok "$p: 書き込みと SHA-256 が一致"
done
ok "3つとも一致しました。'adb shell twrp wipe cache' のあと 'adb reboot' で起動してください。"
