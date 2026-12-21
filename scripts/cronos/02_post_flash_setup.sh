#!/bin/bash
# 02_post_flash_setup.sh - After LineageOS 18.1 is flashed on the Echo Show 5 (cronos):
#   1. ro.boot.wificountrycode=JP in the vendor build.prop (cronos: /system/vendor/build.prop)
#   2. gpio-privacy-button.kl -> /system/usr/keylayout/ (0644, 0:0, u:object_r:system_file:s0)
#
# Works in two modes, detected from 'adb get-state':
#   recovery : TWRP (recommended; run right after 'twrp install', before reboot)
#   device   : booted LineageOS; enables adb root via echo_service and remounts /system rw
#
# Idempotent. The original build.prop is backed up on the device
# (build.prop.orig-echomuse) and on the host (<repo>/backups/post-flash-<ts>/).
#
# NOTE: system updates from EchoService rewrite the whole system partition, so
# re-run this script after every LineageOS update.
set -euo pipefail
. "$(cd "$(dirname "$0")" && pwd)/common.sh"

KL="$PRIVACY_KL"
[ -f "$KL" ] || die "Missing $KL"
COUNTRY="${COUNTRY:-JP}"

require_adb
state=$(adb get-state 2>/dev/null || true)
case "$state" in
    recovery)
        require_state recovery
        tv=$(adb shell getprop ro.twrp.version | tr -d '\r')
        [ -n "$tv" ] || die "Recovery is not TWRP."
        ok "TWRP $tv"
        TMPD=/tmp
        info "Mounting system (TWRP)"
        adb shell 'twrp mount /system >/dev/null 2>&1; mount /system_root >/dev/null 2>&1; mount /system >/dev/null 2>&1; true' >/dev/null 2>&1 || true
        ;;
    device)
        require_state device
        TMPD=/data/local/tmp
        if [ "$(adb shell id -u | tr -d '\r')" != "0" ]; then
            info "Enabling adb root (echo_service adb root on; adb root)"
            adb shell echo_service adb root on >/dev/null 2>&1 || warn "echo_service not found (not the Kiosk Satellite Edition image?)"
            adb root >/dev/null
            adb wait-for-device
            sleep 2
        fi
        [ "$(adb shell id -u | tr -d '\r')" = "0" ] || die "adb root failed. Use TWRP mode instead (adb reboot recovery)."
        info "Remounting /system read-write (adb remount)"
        rm_out=$(adb remount 2>&1 || true)
        printf '%s\n' "$rm_out"
        if ! printf '%s' "$rm_out" | grep -qi 'remount succeeded'; then
            warn "adb remount did not report success; trying mount -o remount,rw"
            adb shell 'mount -o remount,rw / 2>/dev/null || mount -o remount,rw /system 2>/dev/null; true'
        fi
        ;;
    *) die "No device in recovery or device state (state='${state:-none}')." ;;
esac

# ---- device-side script --------------------------------------------------------
DEV=$(mktemp -t muse-setup)
trap 'rm -f "$DEV"' EXIT
cat >"$DEV" <<'DEVEOF'
#!/system/bin/sh
# args: <country> <kl source on device> <mode: check|apply>
COUNTRY="$1"; KLSRC="$2"; MODE="$3"
# Scratch dir = where the host pushed us (/tmp in TWRP, /data/local/tmp when booted).
TMPDIR="$(dirname "$KLSRC")"
fail() { echo "FAIL $*"; exit 1; }

# Locate the system root dir (the one that contains build.prop and usr/).
SYS=""
for c in /system_root/system /system/system /system; do
    if [ -f "$c/build.prop" ] && [ -d "$c/usr" ]; then SYS="$c"; break; fi
done
[ -n "$SYS" ] || fail "system not mounted (no build.prop under /system_root/system, /system/system, /system)"
echo "SYS $SYS"

# Vendor build.prop: separate /vendor partition if mounted from its own block device,
# otherwise <system>/vendor/build.prop (cronos has no vendor partition).
VPROP=""
if grep -q ' /vendor ' /proc/mounts && [ -f /vendor/build.prop ]; then VPROP=/vendor/build.prop; fi
[ -n "$VPROP" ] || { [ -f "$SYS/vendor/build.prop" ] && VPROP="$SYS/vendor/build.prop"; }
[ -n "$VPROP" ] || fail "vendor build.prop not found"
echo "VPROP $VPROP"

# Remount the filesystem holding it read-write.
for m in /system_root /system / /vendor; do
    grep -q " $m " /proc/mounts && mount -o remount,rw "$m" 2>/dev/null
done
touch "$VPROP" 2>/dev/null || fail "$VPROP is read-only"

[ "$MODE" = "check" ] && { echo "CHECK_OK"; exit 0; }

# 1. Wi-Fi country code (edit in place to keep owner/mode/SELinux label of the file).
[ -f "$VPROP.orig-echomuse" ] || cp -p "$VPROP" "$VPROP.orig-echomuse" || fail "backup of build.prop"
WANT="ro.boot.wificountrycode=$COUNTRY"
if grep -qx "$WANT" "$VPROP"; then
    echo "PROP already set"
elif grep -q '^ro.boot.wificountrycode=' "$VPROP"; then
    sed "s/^ro\.boot\.wificountrycode=.*/$WANT/" "$VPROP" >"$TMPDIR/muse-vprop.new" || fail "sed"
    cat "$TMPDIR/muse-vprop.new" >"$VPROP"; rm -f "$TMPDIR/muse-vprop.new"
    echo "PROP replaced"
else
    [ -n "$(tail -c 1 "$VPROP")" ] && echo >>"$VPROP"
    echo "$WANT" >>"$VPROP"
    echo "PROP appended"
fi
[ "$(grep -c '^ro.boot.wificountrycode=' "$VPROP")" = "1" ] || fail "ro.boot.wificountrycode appears more than once"
grep -qx "$WANT" "$VPROP" || fail "verification of $WANT"

# 2. Keylayout.
DST="$SYS/usr/keylayout/gpio-privacy-button.kl"
mkdir -p "$SYS/usr/keylayout"
cp "$KLSRC" "$DST" || fail "copy kl"
chmod 0644 "$DST" && chown 0:0 "$DST" || fail "chmod/chown kl"
chcon u:object_r:system_file:s0 "$DST" 2>/dev/null || echo "WARN chcon failed (SELinux label not set)"
ctx=$(ls -Z "$DST" 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i ~ /^u:object_r:/) print $i}')
[ "$ctx" = "u:object_r:system_file:s0" ] || echo "WARN context is '$ctx'"
cmp -s "$KLSRC" "$DST" || fail "kl content mismatch"
echo "KL $(ls -lZ "$DST" 2>/dev/null || ls -l "$DST")"
sync
echo "APPLY_OK"
DEVEOF

adb push "$DEV" "$TMPD/muse-setup.sh" >/dev/null
adb push "$KL" "$TMPD/gpio-privacy-button.kl" >/dev/null

info "Locating system / vendor build.prop"
chk=$(adb shell sh "$TMPD/muse-setup.sh" "$COUNTRY" "$TMPD/gpio-privacy-button.kl" check | tr -d '\r')
printf '%s\n' "$chk"
printf '%s' "$chk" | grep -q CHECK_OK || die "Pre-check failed (see above)."
VPROP=$(printf '%s\n' "$chk" | awk '$1=="VPROP"{print $2}')

# Host-side copy of the untouched build.prop (only the first time).
HB="$BACKUP_DIR/post-flash-$(date +%Y%m%d-%H%M%S)"
mkdir -p "$HB"
adb pull "$VPROP" "$HB/vendor-build.prop.before" >/dev/null && ok "host copy: $HB/vendor-build.prop.before"
# The on-device .orig-echomuse is created by the first 'apply'; copy it only on re-runs.
if adb shell "[ -f '$VPROP.orig-echomuse' ] && echo yes" | tr -d '\r' | grep -qx yes; then
    adb pull "$VPROP.orig-echomuse" "$HB/vendor-build.prop.orig-echomuse" >/dev/null \
        && ok "host copy: $HB/vendor-build.prop.orig-echomuse"
fi

info "Applying"
res=$(adb shell sh "$TMPD/muse-setup.sh" "$COUNTRY" "$TMPD/gpio-privacy-button.kl" apply | tr -d '\r')
printf '%s\n' "$res"
adb shell rm -f "$TMPD/muse-setup.sh" "$TMPD/gpio-privacy-button.kl" >/dev/null 2>&1 || true
printf '%s' "$res" | grep -q APPLY_OK || die "Setup failed (see above)."
adb pull "$VPROP" "$HB/vendor-build.prop.after" >/dev/null || true
diff "$HB/vendor-build.prop.before" "$HB/vendor-build.prop.after" || true
ok "ro.boot.wificountrycode=$COUNTRY + gpio-privacy-button.kl installed"

if [ "$state" = "device" ]; then
    # Does the running kernel expose an input device with that name?
    if adb shell cat /proc/bus/input/devices | tr -d '\r' | grep -q 'Name="gpio-privacy-button"'; then
        ok 'input device "gpio-privacy-button" present'
    else
        warn 'No input device named "gpio-privacy-button"; the .kl will not apply. Input devices:'
        adb shell cat /proc/bus/input/devices | tr -d '\r' | grep 'Name=' >&2 || true
    fi
fi

cat <<EOF

Next:
  - TWRP mode:   adb shell rm /sdcard/update.zip ; adb reboot
  - Device mode: adb reboot   (then 'adb unroot; adb shell echo_service adb root off')
After boot verify:
  adb shell getprop ro.boot.wificountrycode      # -> $COUNTRY
  adb shell cmd wifi get-country-code            # -> $COUNTRY (after Wi-Fi is on)
  adb shell cat /proc/bus/input/devices | grep -A4 gpio-privacy-button
EOF
