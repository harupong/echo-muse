#!/bin/bash
# 01_twrp_backup.sh - Raw partition backup of an Echo Show 5 (cronos) from TWRP.
#
# Run RIGHT AFTER fastbrick.sh has booted the Show into TWRP, BEFORE any wipe or
# ROM flash. Read-only on the device (it only unmounts /data etc. so the image is
# consistent). Images go to <repo>/backups/<timestamp>/.
#
# Usage: ./01_twrp_backup.sh [--yes] [--skip-userdata] [--no-device-hash]
#   --yes             do not ask for confirmation
#   --skip-userdata   skip userdata (partial backup: ends with an error, not "Backup complete")
#   --no-device-hash  skip on-device sha256sum cross-check (partial backup, as above)
set -euo pipefail
. "$(cd "$(dirname "$0")" && pwd)/common.sh"

YES=false; SKIP_USERDATA=false; DEVICE_HASH=true
for a in "$@"; do
    case "$a" in
        --yes) YES=true ;;
        --skip-userdata) SKIP_USERDATA=true ;;
        --no-device-hash) DEVICE_HASH=false ;;
        -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
        *) die "Unknown option: $a" ;;
    esac
done

# Small first, big last. Names that do not exist are skipped.
# cronos (MT8163) has no vendor/vbmeta partition (vendor lives in /system/vendor),
# but they are probed anyway in case the layout differs.
# amonet 2's TWRP points lk/tee1/tee2 at /dev/null; the real ones are lk_real/tee1_real/tee2_real.
PARTS=(lk lk2 lk_real boot recovery tee1 tee2 tee1_real tee2_real kb dkb persist vbmeta vbmeta_system MISC misc metadata vendor system userdata)
# A backup without these, each matching the device, cannot bring the system back.
REQUIRED=(boot system userdata)
HWBOOT=(mmcblk0boot0 mmcblk0boot1)   # eMMC boot areas (preloader), read-only dump

# ---- 1. device checks -------------------------------------------------------
require_state recovery
twrp_ver=$(adb shell getprop ro.twrp.version | tr -d '\r')
[ -n "$twrp_ver" ] || die "ro.twrp.version is empty: this is not TWRP. Stop."
ok "TWRP version: $twrp_ver"
[ "$twrp_ver" = "3.7.0_9-0" ] || warn "Expected TWRP 3.7.0_9-0 (amonet 2). Got '$twrp_ver'. The LineageOS image requires 3.7.0_9-0."
dev_name=$(adb shell getprop ro.product.device | tr -d '\r')
[ "$dev_name" = "cronos" ] || warn "ro.product.device='$dev_name' (expected 'cronos')."

# ---- 2. discover partitions on the device ----------------------------------
PROBE=$(mktemp -t muse-probe)
trap 'rm -f "$PROBE"' EXIT
cat >"$PROBE" <<'DEVEOF'
#!/system/bin/sh
# usage: probe.sh name... ; prints "DIR <dir>" then "PART <name> <dev> <bytes>"
dir=""
for d in /dev/block/platform/soc/by-name /dev/block/by-name /dev/block/platform/*/by-name /dev/block/platform/*/*/by-name; do
    if [ -d "$d" ]; then dir="$d"; break; fi
done
echo "DIR $dir"
sz() {
    s=$(blockdev --getsize64 "$1" 2>/dev/null)
    if [ -z "$s" ]; then
        b=$(basename "$1"); s=$(( $(cat /sys/class/block/$b/size 2>/dev/null || echo 0) * 512 ))
    fi
    echo "$s"
}
for p in "$@"; do
    case "$p" in
        mmcblk*) dev="/dev/block/$p" ;;
        *) [ -n "$dir" ] || continue; dev="$dir/$p" ;;
    esac
    [ -e "$dev" ] || continue
    real=$(readlink -f "$dev")
    echo "PART $p $real $(sz "$real")"
done
DEVEOF
adb push "$PROBE" /tmp/muse-probe.sh >/dev/null
probe_out=$(adb shell sh /tmp/muse-probe.sh "${PARTS[@]}" "${HWBOOT[@]}" | tr -d '\r')
BYNAME=$(printf '%s\n' "$probe_out" | awk '$1=="DIR"{print $2}')
[ -n "$BYNAME" ] || die "No by-name directory found under /dev/block. Is this TWRP on cronos?"
ok "by-name dir: $BYNAME"

names=(); devs=(); sizes=(); total=0
while read -r tag n d s; do
    [ "$tag" = "PART" ] || continue
    if [ "$n" = "userdata" ] && $SKIP_USERDATA; then warn "skipping userdata (--skip-userdata)"; continue; fi
    if [ -z "$s" ] || [ "$s" -le 0 ]; then warn "size of $n unknown, skipping"; continue; fi
    names+=("$n"); devs+=("$d"); sizes+=("$s"); total=$((total + s))
done <<<"$probe_out"
[ "${#names[@]}" -gt 0 ] || die "No partitions found."
required() { local r; for r in "${REQUIRED[@]}"; do [ "$r" = "$1" ] && return 0; done; return 1; }
for r in "${REQUIRED[@]}"; do
    [ "$r" = "userdata" ] && $SKIP_USERDATA && continue
    printf '%s\n' "${names[@]}" | grep -qx "$r" || die "Required partition '$r' was not found on the device."
done

human() { awk -v b="$1" 'BEGIN{split("B KB MB GB TB",u); i=1; while(b>=1024&&i<5){b/=1024;i++} printf "%.1f %s", b, u[i]}'; }

echo
printf '%-14s %-28s %12s\n' PARTITION DEVICE SIZE
for i in "${!names[@]}"; do printf '%-14s %-28s %12s\n' "${names[$i]}" "${devs[$i]}" "$(human "${sizes[$i]}")"; done
echo "Total: $(human "$total")"

# ---- 3. host disk space -------------------------------------------------------
TS=$(date +%Y%m%d-%H%M%S)
OUT="$BACKUP_DIR/$TS"
mkdir -p "$OUT"
avail=$(( $(df -Pk "$OUT" | awk 'NR==2{print $4}') * 1024 ))
margin=$((1024 * 1024 * 1024))
info "Free on host: $(human "$avail") (need $(human $((total + margin))) incl. 1 GB margin)"
if [ "$avail" -lt $((total + margin)) ]; then
    rmdir "$OUT" 2>/dev/null || true
    die "Not enough free disk space. Free up space or re-run with --skip-userdata."
fi

echo
if ! $YES; then
    confirm "Back up the partitions above to $OUT ?" || { rmdir "$OUT" 2>/dev/null; die "Aborted by user."; }
fi

# ---- 4. metadata --------------------------------------------------------------
adb shell getprop            | tr -d '\r' >"$OUT/getprop.txt"
adb shell ls -l "$BYNAME"    | tr -d '\r' >"$OUT/partitions-by-name.txt"
adb shell cat /proc/partitions | tr -d '\r' >"$OUT/proc-partitions.txt"
adb shell cat /proc/mounts   | tr -d '\r' >"$OUT/proc-mounts-before.txt"
{ echo "date=$TS"; echo "twrp=$twrp_ver"; echo "device=$dev_name"; echo "serial=$(adb get-serialno)"; echo "byname=$BYNAME"; } >"$OUT/INFO.txt"

# Unmount anything mounted from the big filesystems so the raw image is consistent.
info "Unmounting /data, /sdcard, /system, /system_root, /vendor, /cache (TWRP mounts only)"
# 'twrp unmount' never returns for a partition that is not mounted (seen with /system), so ask
# only for mounted ones and limit the wait. The wait runs here: macOS has no timeout(1).
UNMOUNT_TIMEOUT=15
twrp_unmount() {
    local pid waited=0
    adb shell "grep -q ' $1 ' /proc/mounts" 2>/dev/null || return 0
    adb shell "twrp unmount $1" </dev/null >/dev/null 2>&1 &
    pid=$!
    while kill -0 "$pid" 2>/dev/null; do
        if [ "$waited" -ge "$UNMOUNT_TIMEOUT" ]; then
            kill "$pid" 2>/dev/null || true
            wait "$pid" 2>/dev/null || true
            warn "'twrp unmount $1' did not finish within ${UNMOUNT_TIMEOUT}s; falling back to umount."
            return 0
        fi
        sleep 1
        waited=$((waited + 1))
    done
    wait "$pid" 2>/dev/null || true
}
twrp_unmount /data
twrp_unmount /system
adb shell 'for m in /sdcard /data /system_root /system /vendor /cache; do grep -q " $m " /proc/mounts && umount "$m" 2>/dev/null; done; true' >/dev/null 2>&1 || true

device_sha() {
    adb shell "sha256sum '$1' 2>/dev/null || toybox sha256sum '$1' 2>/dev/null" | tr -d '\r' | awk '{print $1}'
}

partial=""
trap 'rm -f "$PROBE"; [ -n "$partial" ] && rm -f "$partial" && echo "removed partial $partial" >&2' EXIT
trap 'exit 130' INT TERM

# ---- 5. dump ------------------------------------------------------------------
fail=0
for i in "${!names[@]}"; do
    n="${names[$i]}"; d="${devs[$i]}"; s="${sizes[$i]}"
    img="$OUT/$n.img"
    if adb shell "grep -q '^$d ' /proc/mounts" 2>/dev/null; then
        warn "$n ($d) is still mounted; image may be inconsistent."
        if required "$n"; then fail=$((fail + 1)); continue; fi
    fi
    info "[$((i + 1))/${#names[@]}] $n  $(human "$s")  <- $d"
    partial="$img"
    adb exec-out "dd if='$d' bs=4194304 2>/dev/null" >"$img"
    partial=""
    got=$(stat -f %z "$img")
    if [ "$got" -eq 0 ]; then
        warn "$n: empty file!"; fail=$((fail + 1)); continue
    fi
    if [ "$got" -ne "$s" ]; then
        warn "$n: size mismatch (got $got, expected $s)"; fail=$((fail + 1)); continue
    fi
    local_sha=$(shasum -a 256 "$img" | awk '{print $1}')
    if $DEVICE_HASH; then
        dsha=$(device_sha "$d")
        if [ -z "$dsha" ]; then
            warn "$n: sha256sum not available on device; host hash only"
            if required "$n"; then fail=$((fail + 1)); fi
        elif [ "$dsha" != "$local_sha" ]; then
            warn "$n: SHA256 MISMATCH host=$local_sha device=$dsha"; fail=$((fail + 1)); continue
        else
            echo "$n $s $local_sha" >>"$OUT/VERIFIED.txt"
            ok "$n: size + SHA256 match device"
        fi
    else
        ok "$n: size OK ($got bytes)"
    fi
done

# ---- 6. checksums + restore notes ----------------------------------------------
( cd "$OUT" && shasum -a 256 ./*.img | sed 's#  \./#  #' >SHA256SUMS.txt && shasum -a 256 -c SHA256SUMS.txt >/dev/null ) \
    && ok "SHA256SUMS.txt written and verified" || { warn "SHA256SUMS verification failed"; fail=$((fail + 1)); }

cat >"$OUT/RESTORE.txt" <<EOF
Raw images of an Echo Show 5 (cronos), taken $TS from TWRP $twrp_ver.
Partition dir on the device: $BYNAME

Restore a small partition from TWRP (example: boot):
  adb push boot.img /tmp/boot.img
  adb shell dd if=/tmp/boot.img of=$BYNAME/boot bs=4194304
  adb shell sync

To put system, userdata and boot back together, use scripts/cronos/06_restore_muse.sh,
which checks each one before and after writing.

Do NOT write lk/preloader/tee/recovery back unless you know why: amonet 2 lives there.
mmcblk0boot0/1 (preloader) are kept for reference only.
EOF

echo
ls -lh "$OUT"
if [ "$fail" -gt 0 ]; then
    die "$fail problem(s) during backup. Do NOT wipe/flash until this is resolved. Output: $OUT"
fi
for r in "${REQUIRED[@]}"; do
    grep -q "^$r " "$OUT/VERIFIED.txt" 2>/dev/null \
        || die "$r was not verified against the device (--skip-userdata / --no-device-hash?). Not a full backup: $OUT"
done
ok "Backup complete: $OUT"
echo "Next: README_CHECKLIST.md step 5 (LineageOS) or RESTORE_STOCK.md step 2 (Fire OS)."
