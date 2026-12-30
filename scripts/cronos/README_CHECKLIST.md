# Echo Show 5（第2世代 / C76N8S / cronos）→ LineageOS 18.1 + Echo Muse 手順書

作業フォルダ: リポジトリ `echo-muse`（以下 `<repo>`）。素材は gitignore 済みの `<repo>/downloads/`（`amonet/` `rom/` `apk/`）、バックアップは `<repo>/backups/` に置きます。
スクリプトはすべて `<repo>/scripts/cronos/` で実行します（パスはスクリプトの位置から自動で解決）。プライバシーボタンの `.kl` はリポジトリの `scripts/gpio-privacy-button.kl` を使います。

> [!IMPORTANT]
> - Show は **ロック解除が終わるまで Wi-Fi に繋がない**（Fire OS の自動更新で exploit が塞がれるのを防ぐため）。
> - `fastbrick` 実行中は **絶対に USB と電源を抜かない**。
> - **TWRP バックアップ（手順 4）を取るまで wipe / flash をしない。**

## 0. 事前準備（自宅に着く前 / 着いたらすぐ）

| 項目 | 状態 |
| --- | --- |
| adb / fastboot（Homebrew, 37.0.3） | 済 |
| Homebrew bash 5（`fastbrick.sh` は `declare -A` を使うので macOS の bash 3.2 では動かない） | 済 `/opt/homebrew/bin/bash` |
| ROM `downloads/rom/lineageos-echo-kiosk-satellite-2026.12.4-cronos.zip`（SHA-256 照合と `unzip -t` 済） | 済 |
| **amonet-cronos v2**（`amonet-cronos-v2.0.1.zip`）を XDA から手動ダウンロードし、`<repo>/downloads/amonet/` に置く（`~/Downloads/` に置いた場合も 00 が自動でコピー） | **未** |
| **Echo Muse APK**（`fork` ブランチ）を `./gradlew assembleDebug` でビルド（`app/build/outputs/apk/debug/app-debug.apk` を優先して使う。別途入手した場合は `<repo>/downloads/apk/app-debug.apk` に置く） | **未** |
| **Muse SDK トークン**（`mgst_...`, 48文字）を https://gadgets.muse.ai で発行 | **未** |
| ディスク空き容量 15GB 以上（現在 約17GB。バックアップ前に確認） | 要確認 |

amonet の入手先（ログインや Cloudflare の確認はブラウザで手動で行う）:
https://xdaforums.com/t/unlock-root-twrp-unbrick-amazon-echo-show-5-2nd-gen-2021-cronos.4772596/

```sh
cd <repo>/scripts/cronos
./00_prepare_amonet.sh          # 展開・zip検査・bash / fastboot の確認（端末には触れない）
```

## 1. Fastboot モードに入れる

1. Show の電源プラグを抜く。
2. **音量− + 音量＋ + プライバシーボタン** を同時に押したまま電源を挿し、fastboot 画面が出るまで押し続ける。
3. データ通信対応の USB ケーブルで Mac に繋ぐ。
4. `fastboot devices` に表示されることを確認する（表示されなくても fastbrick が待ち受ける）。

## 2. fastbrick（ロック解除と TWRP 書き込み）

```sh
cd <repo>/downloads/amonet/amonet-cronos-v2.0.1   # 00 の最後に表示されたパス
/opt/homebrew/bin/bash ./fastbrick.sh
```

- 終了すると TWRP 3.7.0_9-0 で自動的に再起動する（cronos では `fastboot-step.sh` は不要）。
- **イメージの送信中に止まって見える場合**: Homebrew 版の fastboot 37.x は、イメージが `max-download-size` をわずかに超えると `unable to resparse` で送信を拒否する。`fastbrick.sh` はこのエラーを表示せずに再試行を続ける。同じフォルダーで別のターミナルを開き、分割サイズを指定して送る:

  ```sh
  fastboot -S 512M flash brick bin/fastbrick.img
  ```

- 「already unlocked」と出た場合: TWRP のバージョンが `3.2.3-0` なら amonet 1 なので、XDA の amonet 1 からの更新手順（zip を `twrp install`）に従う。

## 3. TWRP を確認する

```sh
adb devices -l                       # 状態が recovery になっていること
adb shell getprop ro.twrp.version    # 3.7.0_9-0 であること。違う場合はここで止める
```

## 4. 【必須】TWRP バックアップ（wipe より前）

```sh
./01_twrp_backup.sh                  # 空き 9GB 以上。--skip-userdata を付けると不完全扱いで、エラー終了する
```

- `<repo>/backups/<日時>/` に `boot` `system` `userdata` `lk` `tee1` `tee2` `recovery` などの raw イメージ、`SHA256SUMS.txt`、`RESTORE.txt` を保存する。
- amonet 2 の TWRP では `lk` / `tee1` / `tee2` が `/dev/null` を指すためスキップされる。実体は `lk_real` / `tee1_real` / `tee2_real` として保存する。`kb` / `dkb` / `persist` も対象。
- 端末側の sha256 とも照合する。**最後に `[OK] Backup complete` が出なければ先へ進まない。**
- cronos には `vendor` パーティションと `vbmeta` パーティションがない（vendor は `/system/vendor` にある）。この2つは「見つからない」としてスキップされる。
- 2026-12-22 取得済みのバックアップ（`backups/20261222-103131` 等）は Google Drive に退避済み: https://drive.google.com/drive/u/0/folders/1FhYt47b7BmVhyaS0_veFIbrAdAAJWODk

## 5. Wipe と LineageOS 18.1 の書き込み（TWRP）

```sh
cd <repo>/downloads/rom
adb shell twrp wipe cache
adb shell twrp wipe data
adb push lineageos-echo-kiosk-satellite-2026.12.4-cronos.zip /sdcard/update.zip
adb shell twrp install /sdcard/update.zip
```

`assert failed` などのエラーが出たら **再起動しない**（TWRP が動いている間は復旧できる）。

## 6. JP の Wi-Fi 国コードとプライバシーボタン（TWRP のまま、再起動前に）

```sh
cd <repo>/scripts/cronos
./02_post_flash_setup.sh             # /system/vendor/build.prop と keylayout を設定
adb shell rm /sdcard/update.zip
adb reboot
```

初回起動は約1分半かかる。画面に出る USB デバッグの確認で **「このパソコンを常に許可」→「許可」** を選ぶ。

```sh
adb shell getprop sys.boot_completed      # 1
adb shell getprop ro.boot.wificountrycode # JP
```

## 7. Kiosk Satellite の自動インストールを止める（Wi-Fi に繋ぐ前に）

このイメージは、Wi-Fi に繋がると Kiosk Satellite を自動でインストールし、Device Owner とホームアプリに設定します。Echo Muse だけを動かす場合は先に止めます。

```sh
adb shell setprop persist.echo.ks_install 0    # 次回以降の起動で動かさない
adb shell setprop ctl.stop echo_ks_install     # 初回起動ですでに待機しているプロセスを止める
adb shell echo_service time sync $(date +%s) $(readlink /etc/localtime | sed 's#.*zoneinfo/##')
adb shell "echo_service wifi connect '<SSID>' '<パスワード>'"   # 可能なら 5GHz（BT と 2.4GHz は無線を共有する）
adb shell echo_service wifi
adb shell cmd wifi get-country-code       # JP
```

## 8. APK のインストールと Muse のペアリング

```sh
./03_install_and_pair.sh --token-prompt --open-pairing
# または ./03_install_and_pair.sh mgst_XXXXXXXX... --open-pairing
```

Muse アプリで **Settings > Devices > ＋ (Add Device)** を開き、画面に出る `MuseGadgetXXXXXX` を選んで Wi-Fi を選択する（受付は10分間）。

## 9. スモークテスト

```sh
./04_smoke_test.sh        # タイマー10秒 → 買い出し通知 → アラーム登録/取消 → alarm_ringing プレビュー → dismiss
```

`PASS=9 FAIL=0` になれば完了。logcat は `<repo>/backups/smoke-*.logcat.txt` に保存される。

---

## 付録 A: Kiosk Satellite を外す（すでに入ってしまった場合）

Device Owner になったアプリは、そのままではアンインストールできません。

- **確実な方法**: 手順 5 からやり直す（`twrp wipe data` → install）。初回起動後、Wi-Fi に繋ぐ前に手順 7 の `setprop` を実行する。
- **root で外す方法**（Kiosk Satellite の設定は消える）:

  ```sh
  adb shell setprop persist.echo.ks_install 0   # 先に止めないと次の起動で再インストールされる
  adb shell echo_service adb root on && adb root
  adb shell rm -f /data/system/device_owner_2.xml /data/system/device_policies.xml
  adb reboot
  adb uninstall me.jxl.kiosk_satellite
  adb unroot; adb shell echo_service adb root off
  ```

  （`dpm remove-active-admin` は testOnly のアプリにしか効かないので、ここでは使えない）

## 付録 B: 注意点

- `02_post_flash_setup.sh` で入れた設定は `/system` に書き込まれる。EchoService のシステム更新は system パーティション全体を書き換えるため、**更新するたびに 02 を実行し直す**（TWRP でもログイン後に adb root でもよい）。Kiosk Satellite が無ければ、Home Assistant からの自動更新は起こらない。
- このイメージは電源ボタン（プライバシーボタンと共用）を EchoService で制御している（短押しでプライバシー、3秒長押しで画面のオン/オフ）。`gpio-privacy-button.kl` で 116 を `WAKEUP` に割り当てると、長押しで画面を消す動作は効かなくなる見込み。元に戻すには `.kl` を削除して再起動する。
- 起動後に `adb shell cat /proc/bus/input/devices | grep -A4 gpio-privacy-button` で、入力デバイス名が `.kl` のファイル名と一致しているか確認する（02 を端末モードで実行した場合は自動で確認する）。
