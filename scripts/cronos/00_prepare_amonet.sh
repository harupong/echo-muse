#!/bin/bash
# 00_prepare_amonet.sh - Host-side only. Extracts R0rt1z2's amonet-cronos v2 package
# and checks that it can run on this Mac. Never talks to the device.
#
# Usage: ./00_prepare_amonet.sh [path/to/amonet-cronos-v2.x.x.zip]
#
# Why: fastbrick.sh is '#!/bin/bash' and uses 'declare -A', which macOS's
# /bin/bash 3.2 does not support -> run it with Homebrew bash 5 instead.
# The bundled bin/fastboot may be a Linux binary; this script reports it and
# can point it at Homebrew's fastboot (original kept as bin/fastboot.orig).
set -euo pipefail
. "$(cd "$(dirname "$0")" && pwd)/common.sh"

mkdir -p "$AMONET_DIR"
zip="${1:-}"
if [ -z "$zip" ]; then
    zip=$(ls -1t "$AMONET_DIR"/amonet-cronos-v2*.zip "$HOME"/Downloads/amonet-cronos-v2*.zip 2>/dev/null | head -n 1 || true)
fi
[ -n "$zip" ] && [ -f "$zip" ] || die "amonet-cronos-v2.x.x.zip not found. Download it manually from
  https://xdaforums.com/t/unlock-root-twrp-unbrick-amazon-echo-show-5-2nd-gen-2021-cronos.4772596/
  and save it to $AMONET_DIR/"

case "$zip" in
    "$AMONET_DIR"/*) ;;
    *) info "Copying $zip -> $AMONET_DIR/"; cp -p "$zip" "$AMONET_DIR/"; zip="$AMONET_DIR/$(basename "$zip")" ;;
esac

info "Zip integrity: $zip"
unzip -tq "$zip" || die "Zip is corrupt. Re-download it."
shasum -a 256 "$zip" | tee "$zip.sha256.local"

name=$(basename "$zip" .zip)
dest="$AMONET_DIR/$name"
if [ -d "$dest" ]; then
    warn "$dest already exists; leaving it as is."
else
    unzip -q "$zip" -d "$dest"
fi
# Some packages have a single top-level folder.
if [ ! -f "$dest/fastbrick.sh" ]; then
    inner=$(find "$dest" -maxdepth 2 -name fastbrick.sh -print | head -n 1 || true)
    [ -n "$inner" ] || die "fastbrick.sh not found in $dest"
    dest=$(dirname "$inner")
fi
ok "Package extracted: $dest"

for f in fastbrick.sh profile.sh; do
    [ -f "$dest/$f" ] && ok "found $f" || warn "missing $f (package may be incomplete)"
done
chmod a+x "$dest"/*.sh 2>/dev/null || true

BREW_BASH=/opt/homebrew/bin/bash
[ -x "$BREW_BASH" ] || BREW_BASH=/usr/local/bin/bash
if [ -x "$BREW_BASH" ] && "$BREW_BASH" -c 'declare -A x; x[a]=1' 2>/dev/null; then
    ok "Bash with associative arrays: $BREW_BASH ($("$BREW_BASH" -c 'echo $BASH_VERSION'))"
else
    die "Homebrew bash 4+ not found. Run: brew install bash"
fi

HOST_FASTBOOT=$(command -v fastboot || true)
if [ -e "$dest/bin/fastboot" ]; then
    desc=$(file -b "$dest/bin/fastboot")
    info "bundled bin/fastboot: $desc"
    if printf '%s' "$desc" | grep -q 'Mach-O'; then
        ok "bundled fastboot is a macOS binary"
    elif [ -n "$HOST_FASTBOOT" ]; then
        warn "bundled fastboot is not a macOS binary; it will not run here."
        if confirm "Point bin/fastboot and bin/fastboot32 at $HOST_FASTBOOT (originals kept as *.orig)?"; then
            for fb in fastboot fastboot32; do
                if [ -e "$dest/bin/$fb" ] && [ ! -e "$dest/bin/$fb.orig" ]; then
                    mv "$dest/bin/$fb" "$dest/bin/$fb.orig"
                fi
                ln -sf "$HOST_FASTBOOT" "$dest/bin/$fb"
            done
            ok "bin/fastboot -> $HOST_FASTBOOT"
        fi
    else
        warn "No host fastboot. brew install --cask android-platform-tools"
    fi
else
    warn "bin/fastboot not in package; check the XDA instructions."
fi

cat <<EOF

Ready. When the Show is in fastboot mode (unplug power, hold Vol- + Vol+ + privacy
button, plug power back in, keep holding until the fastboot screen) and on USB:

  cd "$dest"
  $BREW_BASH ./fastbrick.sh

If fastbrick seems to hang while it sends the image: Homebrew's fastboot 37.x refuses
images slightly over max-download-size ("unable to resparse"), and fastbrick.sh hides
that error and retries. Flash it from a second terminal in the same folder:

  fastboot -S 512M flash brick bin/fastbrick.img

Never unplug the Show while fastbrick runs. Then run 01_twrp_backup.sh BEFORE any wipe.
EOF
