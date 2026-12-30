#!/bin/bash
# 05_stock_fireos.sh - Put stock Fire OS 8892 on the Echo Show 5 with firebreak,
# with every fastboot write refused. See RESTORE_STOCK.md.
#
# Usage:
#   ./05_stock_fireos.sh guard-test          no device needed
#   ./05_stock_fireos.sh check-original ORIGINAL     no device needed
#   ./05_stock_fireos.sh preflight BACKUP ORIGINAL   reads only; the Show is in TWRP
#   ./05_stock_fireos.sh install BACKUP ORIGINAL     WRITES. runs all of the above first
#   ./05_stock_fireos.sh verify              reads only; before joining Wi-Fi
#
# BACKUP is today's Echo Muse backup, ORIGINAL the one taken before LineageOS.
set -euo pipefail
. "$(cd "$(dirname "$0")" && pwd)/common.sh"
. "$CRONOS_DIR/twrp_common.sh"

FIREBREAK="firebreak==2.0.1"
BUILD=0013759593604
UPDATE_HOSTS=(amzdigitaldownloads.edgesuite.net d1s31zyz7dcc2d.cloudfront.net
    d1s31zyz7dcc2d.cloudfront.prod.ota-cloudfront.net prod.ota-cloudfront.net
    softwareupdates.amazon.com updates.amazon.com)

guard_test() {
    local t; t=$(mktemp -d)
    cat >"$t/real" <<'EOF'
#!/bin/bash
echo "$*" >>"$STUB_LOG"
case "$1:${2:-}" in
    devices:*) printf 'STUB\tfastboot\n' ;;
    getvar:unlock_status) echo "unlock_status: $STUB_UNLOCKED" ;;
    getvar:lk_build_desc) echo "lk_build_desc: 44072a3-20240709_162755" ;;
    getvar:product) echo "product: CRONOS" ;;
esac
EOF
    chmod +x "$t/real"
    PATH="$GUARD_DIR:$PATH" FASTBOOT_GUARD_REAL="$t/real" FASTBOOT_GUARD_LOG="$t/denied" \
        STUB_LOG="$t/reached" uvx --from "$FIREBREAK" python "$GUARD_DIR/test_guard.py" \
        "$GUARD_DIR/fastboot" "$t" || die "ラッパーの試験に失敗しました。インストールへ進まないでください。"
    rm -rf "$t"
    ok "fastboot ラッパーは有効"
}

# Every file the original backup lists must be here and match, extra/ included.
check_original() {
    local d p bad=""
    for p in "${IMAGES[@]}"; do
        grep -q " $p.img\$" "$1/SHA256SUMS.txt" || die "$1/SHA256SUMS.txt に $p.img がありません。"
    done
    grep -q ' cache.img$' "$1/extra/SHA256SUMS.txt" || die "$1/extra/SHA256SUMS.txt に cache.img がありません。"
    info "旧バックアップを全件照合しています(数十秒)"
    for d in "$1" "$1/extra"; do
        (cd "$d" && shasum -a 256 -c SHA256SUMS.txt) || bad=1
    done
    [ -z "$bad" ] || die "欠けているか、一致しないファイルがあります(上の FAILED の行)。"
    ok "旧バックアップは全件一致"
}

preflight() {
    [ "$1" != "$2" ] || die "BACKUP と ORIGINAL に同じフォルダーが指定されています。"
    check_original "$2"
    check_backup "$1"
    check_twrp "$1"
    local free; free=$(( $(df -Pk "$REPO_ROOT" | awk 'NR==2{print $4}') / 1024 / 1024 ))
    [ "$free" -ge 8 ] || die "Mac の空きが ${free}GB です。8GB 以上必要です。"
    ok "Mac の空き ${free}GB"
}

install() {
    local cache
    guard_test
    preflight "$1" "$2"
    mkdir -p "$REPO_ROOT/downloads"
    cache=$(mktemp -d "$REPO_ROOT/downloads/firebreak-cache.XXXXXX")
    info "firebreak を開始します。消去の確認には yes と入力してください。"
    info "拒否した fastboot の記録: $cache/denied.log"
    if ! PATH="$GUARD_DIR:$PATH" XDG_CACHE_HOME="$cache" FASTBOOT_GUARD_LOG="$cache/denied.log" \
        uvx "${FIREBREAK/==/@}" --no-update-check unlock fireos6; then
        [ -s "$cache/denied.log" ] && warn "fastboot への書き込みを拒否しました。端末は fastboot にいます。"
        die "firebreak が完了しませんでした。再起動も Wi-Fi 接続もせず、表示を控えて相談してください。"
    fi
    [ ! -s "$cache/denied.log" ] || die "fastboot への書き込みが拒否されています。Wi-Fi に繋がず相談してください。"
    ok "firebreak 完了。Wi-Fi に繋ぐ前に ./05_stock_fireos.sh verify を実行してください。"
}

verify() {
    local hosts h keys mine
    one_usb_device device
    want sys.boot_completed "$(prop sys.boot_completed)" 1
    want ro.build.version.number "$(prop ro.build.version.number)" "$BUILD"
    hosts=$(adb shell cat /system/etc/hosts </dev/null | tr -d '\r')
    for h in "${UPDATE_HOSTS[@]}"; do
        awk -v h="$h" '$1=="127.0.0.1" && $2==h{f=1} END{exit !f}' <<<"$hosts" \
            || die "$h が塞がれていません。Wi-Fi に繋がないでください。"
        ok "更新サーバーを遮断: $h"
    done
    want ro.adb.secure "$(prop ro.adb.secure)" 1
    keys=$(adb shell cat /adb_keys </dev/null | tr -d '\r' | awk 'NF{print $1}')
    mine=$(awk 'NR==1{print $1}' "$HOME/.android/adbkey.pub")
    [ "$keys" = "$mine" ] || die "/adb_keys がこの Mac の鍵1つだけではありません。Wi-Fi に繋がないでください。"
    ok "adb を許可された鍵はこの Mac の1つだけ"
    ok "確認完了。Wi-Fi に繋いで Alexa の初期設定へ進めます。"
}

folder() { [ -d "$1" ] || die "フォルダーがありません: '$1'"; (cd "$1" && pwd); }

case "${1:-}" in
    guard-test) guard_test ;;
    check-original) d=$(folder "${2:-}"); check_original "$d" ;;
    preflight | install) d=$(folder "${2:-}"); o=$(folder "${3:-}"); "$1" "$d" "$o" ;;
    verify) verify ;;
    *) sed -n '2,13p' "$0"; exit 1 ;;
esac
