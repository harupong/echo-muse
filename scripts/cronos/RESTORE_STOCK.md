# Echo Show 5（第2世代 / cronos）を Alexa が使える Fire OS に戻す手順

LineageOS 18.1 + Echo Muse から、いったん Fire OS 6 に戻すための手順です。あとで Echo Muse に戻せる状態を保ちます。
調査日: 2026-12-31。**この手順はまだ実機で通していません。** 端末への書き込みは手順 2 から始まります。

## 結論

**firebreak の `unlock fireos6` で純正 Fire OS 6575.1（ビルド 8892）を入れる。ブートローダーは解除したままにする。**

- 8892 は、LineageOS を入れる前にこの端末で動いていたビルドと同じ。FTVDB に載っている最新でもある [5]。
- 書き換えるのは `boot` `system` `userdata` `cache` だけ。文鎮化につながる preloader / lk / tee は触らない [1][2]。
- 自動更新の通信先を端末内で塞ぐので、更新で解除を失う経路を断てる [1][2]。
- 完全な純正との違いは、`boot` の adb まわりと `/system/etc/hosts` だけ。Alexa のアプリ群は Amazon の配布物のまま。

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
- 欠けている3つを取り戻す場合は、[README_CHECKLIST.md](README_CHECKLIST.md) 手順 4 の Google Drive フォルダーを、所有者のアカウントでブラウザーから開いてダウンロードし、`shasum -a 256 -c SHA256SUMS.txt` で照合する。Drive 側に実物があるかは未確認。

## 戻し方の比較

| | 1. firebreak `unlock`（推奨） | 2. 自分のバックアップを `dd` | 3. 純正 `.bin` を TWRP で入れる | 4. firebreak `stock` |
| --- | --- | --- | --- | --- |
| 中身 | 純正 8892 + root adb + 更新ブロック | 純正 8892 | 純正 8892 | 純正 8892 |
| preloader / lk / tee | 触らない | 触らない | TWRP が保護する [6] | **純正に書き換える** |
| ブートローダー | 解除のまま | 解除のまま | 解除のまま | **再ロック** |
| 更新ブロック | あり | なし | なし | なし |
| 必要なもの | Amazon の配布ファイル（自動取得） | Drive から `system.img` | Amazon の配布ファイル | 自動取得 |
| cronos での実績 | あり [1] | なし | XDA の案内どおり [6] | あり [1] |

- 2 は 3 と結果が同じで、ダウンロードと手作業の分だけ不利。
- 4 は「もう Echo Muse に戻さない」と決めたとき用。cronos には bootrom からの復旧手段が知られておらず [1]、preloader の書き込み中に失敗すると直せない可能性がある。
- `userdata` は戻さず初期化する。Alexa の登録はやり直しになるが、古い認証情報と今の状態が食い違う心配がない。

## リスクと復旧手段

| 起きること | 復旧 |
| --- | --- |
| 書き込み途中で失敗、Fire OS が起動しない | **再起動せず**同じコマンドをやり直す。再起動後でも、起動時に音量＋で TWRP、音量−で fastboot に入る操作を試す（cronos での割り当ては未確認） |
| TWRP に入れない | fastboot から amonet の `boot-recovery.sh`、または `fastboot-step.sh`（TWRP を `recovery` と `swdl` に書き直す） |
| preloader が壊れる | **復旧手段なし。** だから手順 2〜4 では preloader を書かない |

**やってはいけないこと**

- `lk` `tee1` `tee2` `expdb` `recovery` `swdl` `mmcblk0boot0` をバックアップから書き戻す。
- Fire OS の上から `boot` / `recovery` に `dd` する。XDA は起動不能になると警告している [6]。
- fastboot で純正ファームを書く。XDA は TWRP 以外から入れないよう求めている [6]。

## 自動更新（OTA）の扱い

- Amazon の更新ファイルは preloader / lk / tee も含む [1]。端末の更新機能がそれを書けば、解除は失われると考えるべき。amonet を入れた状態での実測例は見つからなかった。
- **古い lk のままなら、`fastbrick.sh` でもう一度解除できる。** 8892 の lk は 2024-07-09 版で対応範囲内。
- **2026年版の lk が入ると解除できなくなり、Echo Muse には戻れない。** amonet 2.0.2 の `fastbrick.sh` は 2026 年以降の lk を「patched」として止まる。前例はビルド 8848 [3]。8851〜8892 は 2024 年版に戻っているが、次の更新がどちらかは分からない。
- 対策: 推奨手順は更新サーバー6件を `/system/etc/hosts` で `127.0.0.1` に向ける。cronos の更新機能が確認に使うのは `softwareupdates.amazon.com` [1]。
- 追加の対策（任意）: ルーターの DNS で `softwareupdates.amazon.com` を塞ぐ。推奨以外の方法で戻すなら**必須**。
- 「更新を確認」は押さない。Fire OS を最新にしたい場合は、新ビルドの lk が対応範囲かを先に調べる。

## 手順

### 0. 準備（端末に触れない）

- 空き容量 12GB 以上（バックアップ約 7.5GB、Fire OS 約 1.4GB）。
- データ通信対応の USB ケーブル。端末は電源プラグも挿したままにする。
- Alexa アプリにログインできること。Wi-Fi のパスワード。
- **ほかの Android 端末を adb から外す。** 同じ Mac に Fire TV などが繋がっていると、書き込み先を取り違えるおそれがある。

```sh
adb disconnect          # Wi-Fi 経由の接続をすべて切る
adb devices -l          # USB の Echo Show 1台だけになること（product:lineage_cronos など）
```

### 1. 今の Echo Muse をバックアップする（約25分。強く推奨）

これがあると、Echo Muse に戻すときに設定・トークン・ペアリングごと復元できる見込み。端末のデータは暗号化されていない（`ro.crypto.state=unsupported`）ため、raw イメージのまま戻せる。

```sh
cd <repo>
apk=$(adb shell pm path jp.nuits.echomuse | tr -d '\r' | sed 's/^package://')
adb pull "$apk" backups/echo-muse-before-stock.apk

adb reboot recovery                           # TWRP へ
adb devices -l                                # recovery と出るまで待つ
adb shell getprop ro.twrp.version             # 3.7.0_9-0 であること
cd scripts/cronos && ./01_twrp_backup.sh
```

- `[OK] Backup complete` が出るまで次へ進まない。
- 今の APK は未コミットの変更を含むビルドなので、リポジトリからは再現できない。必ず残す。
- `userdata.img` には Muse のトークンと Wi-Fi のパスワードが平文で入る。**公開の場所に置かない。**

### 2. Fire OS 8892 を入れる（約10分 + ダウンロード。ここから端末を書き換える）

TWRP のまま実行する。

```sh
adb devices -l                                # recovery が1台だけ
uvx firebreak@2.0.1 unlock fireos6
```

- 端末のデータを消す確認が出たら `yes`。1.4GB の取得、SHA-256 の照合、書き込み、読み戻し確認まで自動で行う。
- 実行中は USB と電源を抜かない。
- 「not unlocked」やボタン操作の案内が出たら想定外。**先へ進まず中断する。**
- 初回起動には数分かかる。

この方法は cronos の実機で測定済みだが、**LineageOS が入った状態から始めた記録は見つからなかった。** コード上は「ビルド番号のない system」として純正の system を丸ごと書く。

### 3. Wi-Fi に繋ぐ前に確認する

```sh
adb shell getprop ro.build.version.number     # 0013759593604
adb shell cat /system/etc/hosts               # softwareupdates.amazon.com が 127.0.0.1
```

hosts に入っていなければ Wi-Fi に繋がない。

### 4. Alexa の初期設定（本人の操作）

1. 画面の案内で言語を選び、Wi-Fi に繋ぎ、Amazon アカウントでログインする。
2. Alexa アプリの「デバイス」に出ることを確認する。古い同名の登録が残っていれば削除する。
3. 「アレクサ、今何時？」、カメラ、プライバシーボタンを試す。

更新サーバーを塞いだ状態で初期設定が通ることは、同じ方式の Echo Spot で確認されている [1]。cronos での記録は見つからなかった。途中で止まる場合は手順 2 をやり直し、それでもだめなら次の「代替手順」を使う。

### 代替手順: 純正 `.bin` を TWRP で入れる

**先にルーターで `softwareupdates.amazon.com` を塞ぐ。** 純正の `boot` は初回起動時に純正 recovery を作り直すサービスを持つため、TWRP が消える可能性がある。その場合も lk は解除されたままなので、fastboot から TWRP を書き直せる見込み。

```sh
# update-kindle-cronos-NS65751_user_8892_0013759593604.bin
# https://d1s31zyz7dcc2d.cloudfront.net/2026/12/7/5f31a6aa-3f46-4927-9859-92cdbe4675a2/update-kindle-cronos-NS65751_user_8892_0013759593604.bin
shasum -a 256 fireos.bin    # 6319b535a11cbab4d8d2a3331c894698f7dd80796fb5029547d9dcc70a621c03
adb shell twrp wipe cache
adb shell twrp wipe data
adb push fireos.bin /sdcard/update.zip
adb shell twrp install /sdcard/update.zip
adb reboot
```

## 失われるもの

- Echo Muse の設定、Muse とのペアリング、SDK トークン、タイマーとアラーム、ウェイクワードと音声の設定、アバター、端末内の音声モデル。いずれも `userdata` にあり、手順 1 のバックアップに入る。
- LineageOS 側の Wi-Fi 設定と adb の許可。

## Echo Muse に戻すとき

解除を保っているので、README_CHECKLIST.md の手順 1〜4（fastboot と fastbrick）は不要。`adb reboot recovery` で TWRP に入り、バージョンが `3.7.0_9-0` であることを確かめてから、どちらかを行う。

**A. 手順 1 のバックアップを戻す（推奨。約20分）**

```sh
cd <repo>/backups/<手順1の日時>
shasum -a 256 -c SHA256SUMS.txt
B=/dev/block/platform/soc/by-name
adb shell 'umount /sdcard /data /system /cache 2>/dev/null; grep mmcblk0p /proc/mounts'  # 何も出ないこと
for p in boot system userdata; do
  adb shell "dd of=$B/$p bs=4194304" < $p.img
  adb shell "sync; sha256sum $B/$p"           # SHA256SUMS.txt の値と一致すること
done
adb reboot
```

トークンの再発行も再ペアリングも要らない見込み（Muse 側で登録を消していない場合）。

**B. 入れ直す（約40分）**

README_CHECKLIST.md の手順 5〜9 を行う。足りないものは2つ。

- ROM: Mac の `downloads/rom/` は消えている。[cronos-2026.12.4][7] から取り直す。SHA-256 は `ffbec2448763101a02cd97fd817a3263dcc540743a74e9c8e3586bed3d569bae`。
- SDK トークン: 手元に控えがなければ https://gadgets.muse.ai で再発行する。Muse アプリでの再ペアリングも必要。

## 所要時間の目安

| 作業 | 時間 | 本人の操作 |
| --- | --- | --- |
| USB と電源の接続、ほかの端末の切断 | 5分 | あり |
| 今の状態のバックアップ | 約25分（12/22 の実績 約23分） | なし |
| Fire OS の書き込みと初回起動 | 約10分 + 1.4GB の取得 | 確認に `yes` |
| Alexa の初期設定と動作確認 | 10〜15分 | あり |

合計で約1時間、本人の操作は20分ほど。通常はボタン操作も分解も不要。TWRP に入れないときだけ、電源を抜き、音量− + 音量＋ + プライバシーボタンを押しながら挿して fastboot にする。

## 出典

1. firebreak: [Echo Show 5 (2nd Generation) の導入・復元の記録][1]
2. firebreak: [書き込み処理のコード `root.py`][2]
3. firebreak: [cronos のビルドとブートローダーの一覧][3]
4. firebreak: [純正イメージのハッシュ][4]
5. FTVDB: [cronos のファームウェア一覧][5]（2024-08-24〜2026-12-07、19件）
6. XDA: [amonet-cronos のスレッド][6]。自動取得が拒否されるため**本文は直接読めておらず、検索結果の抜粋で確認した**。代替手順を使う前にブラウザーで最初の投稿を読むこと。
7. LineageOS イメージ: [cronos-2026.12.4][7]

amonet の挙動は、手元の `amonet-cronos-v2.0.2.zip`（SHA-256 は firebreak が指定する値と一致）の `fastbrick.sh` と `update-binary` でも確認した。

[1]: https://github.com/bboe/firebreak/blob/main/docs/unlocking.md#echo-show-5-2nd-generation
[2]: https://github.com/bboe/firebreak/blob/main/firebreak/run/fireos/root.py
[3]: https://github.com/bboe/firebreak/blob/main/docs/devices.md#cronos
[4]: https://github.com/bboe/firebreak/blob/main/firebreak/devices/cronos-partitions.csv
[5]: https://ftvdb.com/echo/firmware/com.amazon.cronos.android.os/
[6]: https://xdaforums.com/t/unlock-root-twrp-unbrick-amazon-echo-show-5-2nd-gen-2021-cronos.4772596/
[7]: https://github.com/jxlarrea/lineageos-echo-kiosk-satellite/releases/tag/cronos-2026.12.4
