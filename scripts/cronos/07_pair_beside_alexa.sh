#!/bin/bash
# Registers the Muse SDK token on an Echo Show 5 (2nd gen) that runs Echo Muse beside Alexa on stock Fire OS, sets the
# wake word and opens the BLE pairing for ten minutes. See docs/stock-alexa-coexistence.md.
#
#   scripts/cronos/07_pair_beside_alexa.sh [wake word in kana, ぷりんちゃん by default]
#
# The token is asked for without showing it, and is on no command line of this computer.
set -euo pipefail

WORD="${1:-ぷりんちゃん}"
APP=jp.nuits.echomuse
TO="-n $APP/.service.AdminCommandReceiver"

if [[ ! "$WORD" =~ ^[ぁ-んァ-ヶー]+$ ]]; then
  echo "呼び名は、ひらがなかカタカナで指定してください。" >&2
  exit 1
fi

# The Show may hang on an adb server at another port than the default one. Only one on USB will do, over all of them.
# A port without a server is left alone: a second server would fight over the device.
PORTS="$(for port in $(printf '%s\n' "${ANDROID_ADB_SERVER_PORT:-5037}" 5037 5038 | sort -u); do
  nc -z 127.0.0.1 "$port" 2>/dev/null && echo "$port"
done || true)"
FOUND="$(for port in ${PORTS:-5037}; do
  ANDROID_ADB_SERVER_PORT="$port" adb devices -l 2>/dev/null </dev/null |
    awk -v p="$port" '$2 == "device" && / usb:/ && / product:cronos( |$)/ {print p, $1}'
done)"
if [ "$(grep -c . <<<"$FOUND")" -ne 1 ]; then
  echo "Echo Show 5(cronos)を 1 台だけ、USB でつないでください。" >&2
  exit 1
fi
read -r ANDROID_ADB_SERVER_PORT SERIAL <<<"$FOUND"
export ANDROID_ADB_SERVER_PORT
show() { adb -s "$SERIAL" shell "$@"; }

if ! show pm path "$APP" </dev/null | grep -q '^package:'; then
  echo "Echo Muse が入っていません。先に APK をインストールしてください。" >&2
  exit 1
fi

read -rsp "SDK トークン(mgst_ で始まる 48 文字。貼り付けても表示されません): " TOKEN
echo
TOKEN="$(tr -d '[:space:]' <<<"$TOKEN")"
if [[ ! "$TOKEN" =~ ^mgst_[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$ ]]; then
  echo "トークンの形が違います。もう一度コピーしてください。" >&2
  exit 1
fi

# A broadcast that reached nobody ends with result=0 as well, but without the app's OK.
say_if_failed() {
  grep -q 'result=0, data="OK' <<<"$1" || { echo "失敗しました: $(tail -1 <<<"$1")" >&2; exit 1; }
}
# First, as Android hands no broadcast to an app that was never opened or was stopped.
show "am start -n $APP/.ui.MainActivity" </dev/null >/dev/null 2>&1
say_if_failed "$(show "am broadcast -a $APP.ACTION_SET_WAKEWORD $TO --es engine chibi --ez follow false --es kana '$WORD'" </dev/null)"
say_if_failed "$(show "read -r t; am broadcast -a $APP.ACTION_SET_TOKEN $TO --es token \"\$t\"" <<<"$TOKEN")"
out="$(show "am broadcast -a $APP.ACTION_START_PAIRING $TO" </dev/null)"
say_if_failed "$out"
echo "準備ができました。10 分以内に、スマートフォンの Muse アプリで「$(grep -oE 'MuseGadget[A-Za-z0-9_-]*' <<<"$out" | head -1)」を追加してください。"
