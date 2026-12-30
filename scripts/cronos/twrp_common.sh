# shellcheck shell=bash
# TWRP checks shared by 05_stock_fireos.sh and 06_restore_muse.sh. Source after common.sh.

BYNAME=/dev/block/platform/soc/by-name
EXPECT_LK="44072a3-20240709_162755"
IMAGES=(system userdata boot)   # also the order 06 writes them in: boot last
GUARD_DIR="$CRONOS_DIR/guard"

prop() { adb shell getprop "$1" </dev/null | tr -d '\r'; }

# want "label" actual expected
want() {
    [ "$2" = "$3" ] || die "$1 が '$2' です(期待値: '$3')。ここで止めてください。"
    ok "$1 = $2"
}

# Exactly one adb device in state $1, on USB, and nothing in fastboot.
one_usb_device() {
    local list
    unset ANDROID_SERIAL
    list=$(adb devices -l | tr -d '\r' | awk 'NR>1 && NF')
    [ "$(printf '%s\n' "$list" | grep -c .)" -eq 1 ] \
        || die "adb に見える端末が1台ではありません。'adb disconnect' を実行し、ほかの端末を外してください。"
    want "adb の状態" "$(awk '{print $2}' <<<"$list")" "$1"
    grep -q ' usb:' <<<"$list" || die "USB 接続ではありません。"
    [ -z "$("$GUARD_DIR/fastboot" devices 2>/dev/null)" ] || die "fastboot の端末が見えています。"
    ok "USB の端末は1台、fastboot は0台"
}

# Three images present, checked against the device when dumped, and unchanged since.
check_backup() {
    local dir="$1" p size sha
    [ -f "$dir/VERIFIED.txt" ] || die "$dir/VERIFIED.txt がありません。01_twrp_backup.sh を完走させてください。"
    info "バックアップを照合しています(数十秒)"
    for p in "${IMAGES[@]}"; do
        read -r size sha < <(awk -v p="$p" '$1==p{print $2, $3}' "$dir/VERIFIED.txt") || true
        [ -n "${sha:-}" ] || die "$p は端末との照合を通っていません。"
        [ "$(stat -f %z "$dir/$p.img" 2>/dev/null)" = "$size" ] || die "$p.img のサイズが違います。"
        [ "$(shasum -a 256 "$dir/$p.img" | awk '{print $1}')" = "$sha" ] || die "$p.img の SHA-256 が違います。"
        ok "$p.img: サイズと SHA-256 が一致"
    done
}

# partition_ready NAME BYTES: a block device of that exact size that is not mounted.
partition_ready() {
    local out
    # shellcheck disable=SC2016
    out=$(adb shell "d=\$(readlink -f $BYNAME/$1); [ -b \"\$d\" ] || { echo notblock; exit; }
        [ \"\$(blockdev --getsize64 \$d)\" = $2 ] || { echo size; exit; }
        grep -q -e \"^\$d \" -e \"^$BYNAME/$1 \" /proc/mounts && { echo mounted; exit; }
        echo ready" </dev/null | tr -d '\r')
    [ "$out" = ready ] || die "$1 に書き込める状態ではありません(${out:-応答なし})。"
    ok "$1: ブロックデバイス、サイズ一致、未マウント"
}

check_twrp() {
    local dir="$1" p
    one_usb_device recovery
    want ro.product.device "$(prop ro.product.device)" cronos
    want ro.twrp.version "$(prop ro.twrp.version)" 3.7.0_9-0
    want ro.boot.lk_build_desc "$(prop ro.boot.lk_build_desc)" "$EXPECT_LK"
    [[ "$(prop sys.usb.config)" == *mtp* ]] || die "sys.usb.config に mtp がありません。"
    ok "sys.usb.config に mtp を含む"
    info "パーティション一覧"
    adb shell "ls -l $BYNAME/" </dev/null
    info "/proc/mounts のうち eMMC のもの"
    adb shell "grep mmcblk0 /proc/mounts || echo '(なし)'" </dev/null
    # TWRP mounts /data again on its own; the writers need it off.
    adb shell 'for m in /sdcard /data /system_root /system /cache; do grep -q " $m " /proc/mounts && umount "$m"; done; true' </dev/null >/dev/null 2>&1
    for p in "${IMAGES[@]}"; do partition_ready "$p" "$(stat -f %z "$dir/$p.img")"; done
}
