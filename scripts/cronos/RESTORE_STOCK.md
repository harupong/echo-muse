# Echo Show 5（第2世代 / cronos）を Alexa が使える Fire OS に戻す手順

LineageOS 18.1 + Echo Muse から、いったん Fire OS 6 に戻すための手順です。あとで Echo Muse に戻せる状態を保ちます。
調査日: 2026-12-31。**2027-01-01 に実機で手順 1〜4 を通し、Fire OS 8892 に戻しました**（[実機の結果](#実機の結果2027-01-01)）。Echo Muse への復元（A・B）は、まだ実機で試していません。Fire OS の書き込みは手順 2 から始まります。

## 結論

**firebreak の `unlock fireos6` で純正 Fire OS 6575.1（ビルド 8892）を入れる。ブートローダーは解除したままにする。** 直接は実行せず、必ず `05_stock_fireos.sh` から動かす。

- 8892 は、LineageOS を入れる前にこの端末で動いていたビルドと同じ。FTVDB に載っている最新でもある [5]。
- 書き換えるのは `boot` `system` `userdata` `cache` だけ。文鎮化につながる preloader / lk / tee は触らない [1][2]。ただし firebreak は、解除されていない fastboot を見つけると、確認なしで preloader を書き換える `fastboot flash brick` に進む。`05` はこれを止める（後述）。
- 自動更新の通信先を端末内で塞ぐので、更新で解除を失う経路を断てる [1][2]。
- 完全な純正との違いは、`boot` の adb まわりと `/system/etc/hosts` だけ。Alexa のアプリ群は Amazon の配布物のまま。

## 実機の結果（2027-01-01）

| 段階 | 結果 |
| --- | --- |
| バックアップ（手順 1） | 約13分。14区画すべて端末と SHA-256 が一致 |
| `preflight` / `install`（手順 2） | `preflight` は全項目 `[OK]`。firebreak は 5分29秒で完了し、そのうち初回起動の待ちが 151秒。fastboot の拒否は0件。質問は消去の確認1回だけ |
| `verify`（手順 3、Wi-Fi 接続前） | 「確認完了」 |
| 初期設定（手順 4） | 更新サーバーを塞いだまま完了（所有者の報告） |
| 初期設定の後（Wi-Fi 接続中、読み取りのみ） | `verify` は再び「確認完了」。ビルドは 8892 のまま。`/data/ota` と `/data/ota_package` は空 |

- lk は `44072a3-20240709_162755` のまま。`lk_real` `tee1_real` `tee2_real` `recovery` `mmcblk0boot0` は、書き込みの直後も初期設定の後も、手順 1 のバックアップと SHA-256 が一致した。
- Fire OS の上では `by-name/lk` `tee1` `tee2` が実際の区画を指す（TWRP では `/dev/null`）。更新が動けば書き込めるので、更新サーバーの遮断を外さない。
- **未確認:** 音声への応答、カメラ、プライバシーボタンの個別の結果。Echo Muse への復元（A・B）。

`verify` は USB で繋げばいつでもやり直せる。Fire OS を使い続けるあいだ、更新の画面が出たときや再起動を繰り返したときに実行する。

## バックアップの状態（`backups/20261222-103131`）

| イメージ | Mac | 照合結果 |
| --- | --- | --- |
| `boot` | あり | SHA256SUMS と一致。先頭 8,628,224 バイトが純正 8892 の `boot` と一致 |
| `system` | **なし** | SHA256SUMS に残る値が純正 8892 の `system` と**完全に一致** |
| `userdata` | **なし** | 比較対象なし。今回は使わない |
| `extra/cache` | **なし** | 使わない |
| `recovery` `MISC` `metadata` `mmcblk0boot0/1` | あり | SHA256SUMS と一致。`recovery` は TWRP、`mmcblk0boot0` は amonet の preloader |
| `extra/` の `lk_real` `tee1_real` `tee2_real` `kb` `dkb` `persist` `expdb` `logo` `p10_unnamed` | あり | SHA256SUMS と一致 |

- 純正の値は firebreak の [cronos-partitions.csv][4] による。`boot` の fingerprint は `Amazon/cronos/cronos:6.0/NS65751/8892N:user/amz-p,release-keys`。
- `lk_real` と `tee2_real` の中身は純正 8892 と同じ。amonet が変えているのは preloader / `tee1` / `expdb` / `recovery`（と `swdl`）。
- **`system.img` が Mac になくても困らない。** 同じ内容を Amazon の配布ファイルから作れる。
- それでも、**書き込みの前に旧バックアップを全件そろえて照合する**（手順 0）。`userdata` と `cache` は作り直せない。2026-12-31 に3つとも Drive から取り直し、18件すべて `SHA256SUMS.txt` と一致した（上の表はその前の状態）。

## 戻し方の比較

| | 1. firebreak `unlock`（推奨） | 2. 自分のバックアップを `dd` | 3. 純正 `.bin` を TWRP で入れる | 4. firebreak `stock` |
| --- | --- | --- | --- | --- |
| 中身 | 純正 8892 + root adb + 更新ブロック | 純正 8892 | 純正 8892 | 純正 8892 |
| preloader / lk / tee | 触らない | 触らない | **書き込む** | **純正に書き換える** |
| ブートローダー | 解除のまま | 解除のまま | 保証できない | **再ロック** |
| 更新ブロック | あり | なし | なし | なし |
| 判断 | **使う** | 使わない | **使わない** | 使わない |

- 2 は更新ブロックがなく、手作業も増える。
- 3 は、8892 の `.bin` の updater-script を読むと `system` と `boot` のほかに `lk` `tee1` `tee2` `mmcblk0boot0`（preloader）と `mmcblk0` 先頭の MBR へ書く。TWRP が防ぐという説明 [6] は自分で確かめられていないので使わない。
- 4 は「もう Echo Muse に戻さない」と決めたとき用。cronos には bootrom からの復旧手段が知られておらず [1]、preloader の書き込み中に失敗すると直せない可能性がある。
- `userdata` は戻さず初期化する。Alexa の登録はやり直しになるが、古い認証情報と今の状態が食い違う心配がない。

## リスクと復旧手段

| 起きること | 復旧 |
| --- | --- |
| 書き込み途中で失敗 | **再起動しない。** TWRP のまま同じコマンドをやり直す |
| TWRP に入れない | fastboot に入り、`fastboot getvar unlock_status` を読む。`true` なら amonet の `fastboot-step.sh`（TWRP を `recovery` と `swdl` に書き直す）。`false` なら**何も書かずに止まり**、fastbrick をやり直すかを改めて判断する |
| preloader が壊れる | **復旧手段なし。** だから手順 2〜4 では preloader を書かない |

amonet の `boot-recovery.sh` と `boot-fastboot.sh` は、preloader とシリアル通信するためのもので、fastboot 中の端末には使えない。

**やってはいけないこと**

- `lk` `tee1` `tee2` `expdb` `recovery` `swdl` `mmcblk0boot0` をバックアップから書き戻す。
- Fire OS の上から `boot` / `recovery` に `dd` する。XDA は起動不能になると警告している [6]。
- fastboot で純正ファームを書く。
- 純正 `.bin` を TWRP で入れる（上の表の 3）。
- `uvx firebreak ...` を `05_stock_fireos.sh` を通さずに実行する。

## fastboot の書き込みを止める仕組み

`guard/fastboot` は `--help` `--version` `devices [-l]` `getvar <名前1つ>` だけを本物へ渡し、ほかはすべて終了コード 97 で拒否する。`05` はこれを `PATH` の先頭に置いて firebreak を動かす。

- firebreak 2.0.1 は fastboot を名前だけで呼ぶので、`PATH` の先頭にあるものが使われる。cronos には、fastboot を使わずに書き込む経路（bootrom）が登録されていない。
- `./05_stock_fireos.sh guard-test` は端末なしで、firebreak 自身の fastbrick 処理を呼び、10回の `flash brick` がすべて拒否されることを確かめる。`install` は毎回これを先に行う。
- 拒否が起きたら、端末は fastboot にいる。先へ進まず状態を確かめる。

## 自動更新（OTA）の扱い

- Amazon の更新ファイルは preloader / lk / tee / MBR に書く（8892 の updater-script で確認）。端末の更新機能が実行すれば、解除は失われると考えるべき。amonet を入れた状態での実測例は見つからなかった。
- **古い lk のままなら、`fastbrick.sh` でもう一度解除できる。** 8892 の lk は 2024-07-09 版で対応範囲内。
- **2026年版の lk が入ると解除できなくなり、Echo Muse には戻れない。** amonet 2.0.2 の `fastbrick.sh` は 2026 年以降の lk を「patched」として止まる。前例はビルド 8848 [3]。8851〜8892 は 2024 年版に戻っているが、次の更新がどちらかは分からない。
- 対策: 推奨手順は更新サーバー6件を `/system/etc/hosts` で `127.0.0.1` に向ける。cronos の更新機能が確認に使うのは `softwareupdates.amazon.com` [1]。
- 追加の対策（任意）: ルーターの DNS で `softwareupdates.amazon.com` を塞ぐ。推奨以外の方法で戻すなら**必須**。
- 「更新を確認」は押さない。Fire OS を最新にしたい場合は、新ビルドの lk が対応範囲かを先に調べる。

## 手順

コマンドはすべて `scripts/cronos` で実行する。`OLD=../../backups/20261222-103131` としておく。

### 0. 準備（端末に触れない）

**旧バックアップをそろえて照合する。** 欠けているのは次の3つ。[README_CHECKLIST.md](README_CHECKLIST.md) 手順 4 の Google Drive フォルダーを所有者のアカウントで開き、**1つずつ**ダウンロードする（まとめると zip になり、空き容量が倍いる）。

| ファイル | サイズ（バイト） | 置き場所 |
| --- | --- | --- |
| `system.img` | 3,253,731,328 | `backups/20261222-103131/` |
| `userdata.img` | 4,139,564,544 | `backups/20261222-103131/` |
| `cache.img`（Drive では `extra` の中） | 268,434,432 | `backups/20261222-103131/extra/` |

```sh
./05_stock_fireos.sh check-original $OLD      # 「旧バックアップは全件一致」と出ること
```

**Fire OS を先に取得する。** 端末は要らない。約 3GB。Amazon の配布ファイルを SHA-256 で照合し、展開した system が旧バックアップの `system.img` と同じ内容であることまで確かめる。`install` もこれを使い、書く前に照合し直す。

```sh
./05_stock_fireos.sh prefetch
```

- 空き容量: 旧バックアップの3つに 7.7GB、手順 1 に 7.5GB、手順 2 に 3GB。始める前に 20GB あればよい。
- データ通信対応の USB ケーブル。端末は電源プラグも挿したままにする。
- Alexa アプリにログインできること。Wi-Fi のパスワード。
- **ほかの Android 端末を adb から外す。** 同じ Mac に Fire TV などが繋がっていると、スクリプトは止まる。

```sh
adb disconnect          # Wi-Fi 経由の接続をすべて切る
adb devices -l          # USB の Echo Show 1台だけになること（product:lineage_cronos など）
```

### 1. 今の Echo Muse をバックアップする（約15〜25分。必須）

設定・トークン・ペアリングごと戻すためのもの。端末のデータは暗号化されていない（`ro.crypto.state=unsupported`）ため、raw イメージのまま戻せる見込み。

```sh
apk=$(adb shell pm path jp.nuits.echomuse | tr -d '\r' | sed 's/^package://')
adb pull "$apk" ../../backups/echo-muse-before-stock.apk

adb reboot recovery                           # TWRP へ
adb devices -l                                # recovery と出るまで待つ
./01_twrp_backup.sh
```

- `[OK] Backup complete` が出るまで次へ進まない。`boot` `system` `userdata` のどれかが端末のサイズ・SHA-256 と一致しなければ、エラーで終わる。
- `--skip-userdata` と `--no-device-hash` は使わない。
- 今の APK は未コミットの変更を含むビルドなので、リポジトリからは再現できない。必ず残す。
- `userdata.img` には Muse のトークンと Wi-Fi のパスワードが平文で入る。**公開の場所に置かない。**

### 2. Fire OS 8892 を入れる（約10分。ここから端末を書き換える）

TWRP のまま実行する。`NEW` は手順 1 でできたフォルダー。

```sh
NEW=../../backups/<手順1の日時>
./05_stock_fireos.sh preflight $NEW $OLD      # 読み取りだけ。最後まで [OK] であること
./05_stock_fireos.sh install $NEW $OLD        # 書き込む
```

- `preflight` は、新旧バックアップの照合、USB の端末が recovery の1台だけで fastboot が0台、機種、TWRP の版、lk の版、USB 設定の `mtp`、パーティション一覧とサイズ、未マウント、空き容量を確かめる。TWRP が `/data` などをマウントしていれば外す。
- `install` は上の確認と `guard-test` と `prefetch` の照合をやり直してから、専用のキャッシュ（`downloads/firebreak-cache`）で firebreak 2.0.1 を動かす。データを消す確認が出たら `yes`。
- 実行中は USB と電源を抜かない。
- エラーで止まったら、**再起動も Wi-Fi 接続もしない。** ボタン操作の案内が出ても従わず中断する。
- 初回起動には数分かかる。終わったら `downloads/firebreak-cache` は消してよい。

LineageOS が入った状態から始めた記録は、ほかに見つからなかった。2027-01-01 にこの端末で成功した。

### 3. Wi-Fi に繋ぐ前に確認する

```sh
./05_stock_fireos.sh verify                   # 「確認完了」と出るまで Wi-Fi に繋がない
```

加工後の `boot` は、Wi-Fi に繋ぐと TCP 5555 で root の adb を待ち受ける。`verify` は、ビルド番号、更新サーバー6件の遮断、adb の認証が有効なこと、許可された鍵がこの Mac の1つだけであることを確かめる。

### 4. Alexa の初期設定（本人の操作）

1. 画面の案内で言語を選び、Wi-Fi に繋ぎ、Amazon アカウントでログインする。
2. Alexa アプリの「デバイス」に出ることを確認する。古い同名の登録が残っていれば削除する。
3. 「アレクサ、今何時？」、カメラ、プライバシーボタンを試す。

更新サーバーを塞いだ状態で初期設定が通ることは、同じ方式の Echo Spot で確認されている [1]。cronos でも 2027-01-01 に通った。途中で止まる場合は、更新ブロックを外さずに原因を調べる。

## 失われるもの

- Echo Muse の設定、Muse とのペアリング、SDK トークン、タイマーとアラーム、ウェイクワードと音声の設定、アバター、端末内の音声モデル。いずれも `userdata` にあり、手順 1 のバックアップに入る。
- LineageOS 側の Wi-Fi 設定と adb の許可。

## Echo Muse に戻すとき

解除を保っているので、README_CHECKLIST.md の手順 1〜4（fastboot と fastbrick）は不要。`adb reboot recovery` で TWRP に入り、バージョンが `3.7.0_9-0` であることを確かめてから、どちらかを行う。

**A. 手順 1 のバックアップを戻す（推奨。約20分）**

```sh
adb disconnect; adb devices -l                # recovery が1台だけ
./06_restore_muse.sh ../../backups/<手順1の日時>
adb shell twrp wipe cache                     # 上が「3つとも一致」で終わったときだけ
adb reboot
```

- 書く前に、バックアップの照合、adb でバイナリが壊れないことの試験、ブロックデバイス・サイズ・未マウントの確認を行う。
- `system` → `userdata` → `boot` の順に書き、1つずつ SHA-256 を読み戻す。一致しなければそこで止まる。スクリプトは再起動しない。
- `metadata` は書き戻さない。それで起動するかは**未検証**。起動しなければ B に切り替える。
- トークンの再発行も再ペアリングも要らない見込み（Muse 側で登録を消していない場合）。

**B. 入れ直す（約40分）**

README_CHECKLIST.md の手順 5〜9 を行う。アプリは手順 1 で保存した APK を入れる。

```sh
./03_install_and_pair.sh --apk ../../backups/echo-muse-before-stock.apk --token-prompt --open-pairing
```

- ROM: Mac の `downloads/rom/` は消えている。[cronos-2026.12.4][7] から取り直す。SHA-256 は `ffbec2448763101a02cd97fd817a3263dcc540743a74e9c8e3586bed3d569bae`。
- SDK トークン: 手元に控えがなければ https://gadgets.muse.ai で再発行する。Muse アプリでの再ペアリングも必要。

## 所要時間の目安

| 作業 | 時間 | 本人の操作 |
| --- | --- | --- |
| 旧バックアップ 7.7GB のダウンロードと照合 | 回線しだい | あり |
| USB と電源の接続、ほかの端末の切断 | 5分 | あり |
| 今の状態のバックアップ | 約15〜25分（実績 13分、23分） | なし |
| Fire OS の書き込みと初回起動 | 約10分（取得済みの場合） | 確認に `yes` |
| Alexa の初期設定と動作確認 | 10〜15分 | あり |

ダウンロードを除いて約1時間、本人の操作は20分ほど。通常はボタン操作も分解も不要。TWRP に入れないときだけ、電源を抜き、音量− + 音量＋ + プライバシーボタンを押しながら挿して fastboot にする。

## 出典

1. firebreak: [Echo Show 5 (2nd Generation) の導入・復元の記録][1]
2. firebreak: [書き込み処理のコード `root.py`][2]
3. firebreak: [cronos のビルドとブートローダーの一覧][3]
4. firebreak: [純正イメージのハッシュ][4]
5. FTVDB: [cronos のファームウェア一覧][5]（2024-08-24〜2026-12-07、19件）
6. XDA: [amonet-cronos のスレッド][6]。自動取得が拒否されるため**本文は直接読めておらず、検索結果の抜粋で確認した**。
7. LineageOS イメージ: [cronos-2026.12.4][7]

amonet の挙動は、手元の `amonet-cronos-v2.0.2.zip`（SHA-256 は firebreak が指定する値と一致）の `fastbrick.sh` と `update-binary` でも確認した。

[1]: https://github.com/bboe/firebreak/blob/main/docs/unlocking.md#echo-show-5-2nd-generation
[2]: https://github.com/bboe/firebreak/blob/main/firebreak/run/fireos/root.py
[3]: https://github.com/bboe/firebreak/blob/main/docs/devices.md#cronos
[4]: https://github.com/bboe/firebreak/blob/main/firebreak/devices/cronos-partitions.csv
[5]: https://ftvdb.com/echo/firmware/com.amazon.cronos.android.os/
[6]: https://xdaforums.com/t/unlock-root-twrp-unbrick-amazon-echo-show-5-2nd-gen-2021-cronos.4772596/
[7]: https://github.com/jxlarrea/lineageos-echo-kiosk-satellite/releases/tag/cronos-2026.12.4
