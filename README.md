# echo-muse

[Echo Muse 開発ノート](https://echo-muse.dev/) · [RSS](https://echo-muse.dev/rss.xml) · [AI 向け更新情報（JSON）](https://echo-muse.dev/updates.json)

Amazon Echo Show 5（第2世代 / `C76N8S` / コードネーム `cronos`、LineageOS 18.1）上で Meta の [muse-gadget-sdk](https://github.com/meta/muse-gadget-sdk) プロトコルおよび日本語名・「Hey Muse」のウェイクワードエンジンをネイティブ動作させ、Alexa のようにハンズフリー音声対話とリアルタイム字幕・公式アバター表示を行う Android スマートディスプレイ実装です。

## 構成

Muse Gadget プロトコル（BLE Community Pairing v5、`Noise_XX_25519_AESGCM_SHA256` 多重化トランスポート、Device API、リアルタイム音声／動画通話、公式アバター同期、`sound.play` MP3 再生、MediaCodec H.264 デコーダー）および「Hey Muse」ウェイクワードエンジン（`libmuse_opus.so` / `libmuse_wakeword.so`、`arm64-v8a`・`armeabi-v7a` 両 ABI 同梱）は、JitPack 経由で [`muse-gadget-android`](https://github.com/harupong/muse-gadget-android) の `media-rtc` / `wakeword` モジュールを利用します。

| パス | 役割 |
| --- | --- |
| `app/src/main/java/jp/nuits/echomuse/audio/` | Echo Muse 固有の 24kHz モノラル `AudioRecord` マイク入力（`AndroidMic24kCapture`）、24kHz PCM 合成チャイム（`EarconPlayer`：検知・接続完了・終了） |
| `app/src/main/java/jp/nuits/echomuse/service/` | 常駐 ForegroundService（`EchoMuseService`）、音量・明るさ・メディア再生・表示カード・端末状態（`echomuse.health`）・`sound.play` のコマンド連携、`CommandPermissions`、`MediaControls`、ADB 制御用 `AdminCommandReceiver`（`android.permission.DUMP` 保護） |
| `native/chibi_wakeword/` / `scripts/build_chibi_wakeword.py` | 任意の日本語名で呼び出すための `chibi-asr` ストリーミングかな認識器（Rust、NEON 最適化パッチ込み）を `armeabi-v7a` 向け `libchibi_wakeword.so` としてビルドする JNI ブリッジ |
| `native/chibi_tts/` / `scripts/build_chibi_tts.py` | 音声通話の Muse の声を端末内で合成するための `chibi-yomi`（読み）と `chibi-tts`（音声）を、同じく `libchibi_tts.so` としてビルドする JNI ブリッジ |
| `app/src/main/java/jp/nuits/echomuse/wakeword/` | ウェイクワード検出（日本語名の `ChibiWakeWordDetector` と、SDK の「Hey Muse」を包む `MuseWakeWord`）、読みの解決、設定の保存、無音時に推論を止める音量ゲート、小さな声の音量補正、通話へ引き継ぐ先読みバッファー |
| `app/src/main/java/jp/nuits/echomuse/tts/` | 端末内の音声合成（文字起こしの整形と区切り、SDK の `VoicePcmSink` を包んで声を差し替える `TtsVoiceSink`、モデルの取得と検証、設定の保存） |
| `app/src/main/java/jp/nuits/echomuse/alert/` | 端末内で動くタイマー・目覚ましアラーム・リマインダー表示（`timer.*` / `alarm.*` / `alert.*` コマンド、保存、`AlarmManager` 予約）。通信が切れていても鳴動し、画面から手動でペアリングを解除したときだけ消去する |
| `app/src/main/java/jp/nuits/echomuse/ui/` | Echo Show 5 の 960×480 横長タッチ画面向け UI（四辺外周シグナルフレーム＋左右2カラム構成、焼き付き防止モーション、夜間減光モード） |
| `scripts/set-sdk-token.ps1` | PC から ADB 経由で SDK トークン（`mgst_...`）の登録と BLE ペアリング受付開始を行う補助スクリプト |
| `scripts/gpio-privacy-button.kl` | 本体上部マイクミュートボタン（`gpio-privacy-button` / `key 116`）が `Generic.kl` で `POWER`（画面消灯・ロック）に割り当てられるのを防ぎ、`WAKEUP` に分離するためのキーレイアウト定義（`/system/usr/keylayout/gpio-privacy-button.kl`） |

## 純正の Alexa と一緒に使う

純正の Fire OS 6 のままでも動きます。Alexa はこれまでどおり使え、「ぷりんちゃん」などの名前で呼んだときだけ Muse の画面が出て、会話が終わると Alexa のホームへ戻ります。入れ方、元に戻し方、確かめた結果は [純正 Alexa との共存](docs/stock-alexa-coexistence.md) にあります。

## ビルドとテスト

`app/build.gradle.kts` で JitPack 上の `com.github.harupong.muse-gadget-android:media-rtc` および `wakeword`（`arm64-v8a` / `armeabi-v7a` 両 ABI 同梱）を参照しているため、Android NDK によるローカルネイティブビルドなしで単体テストと APK ビルドを実行できます。日本語ウェイクワードの `libchibi_wakeword.so` と音声合成の `libchibi_tts.so` はビルド済みのものを Git に含めています。cronos 向けの `armeabi-v7a` しかないため、APK には `armeabi-v7a` のライブラリだけを入れます。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

プロトコル実装やネイティブライブラリ（`libmuse_wakeword.so` / `libmuse_opus.so`）の更新・相互運用テストは [`harupong/muse-gadget-android`](https://github.com/harupong/muse-gadget-android) リポジトリー側で行い、公開タグを `app/build.gradle.kts` で参照します。

## 初回セットアップ（Muse アプリとのペアリング）

1. [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens) で SDK トークン（`mgst_...`、48文字）を発行します。
2. Echo Show 5 を USB（または同一 LAN のワイヤレス ADB）で接続し、以下を実行してトークン登録と BLE ペアリング受付（10分間）を開始します（本体画面から直接入力することも可能です）。

```powershell
pwsh scripts/set-sdk-token.ps1 mgst_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx -OpenPairing
```

3. スマートフォンの **Muse** アプリを開き、**Settings > Devices > Developer mode** で **Allow community devices** を有効にします。
4. **Settings > Devices > ＋ (Add Device)** から、Echo Show 5 の画面に表示されている **`MuseGadgetXXXXXX`** を選択し、案内される現在の Wi-Fi 接続を選んで完了します。

ペアリング完了後は待機時計画面に移行し、待機画面に表示されるウェイクワード（Muse の名前が「きなこ」なら **「きなこ」**、日本語モデルがなければ **「Hey Muse」**）で話しかけるか画面の **「タップして話す」** を押すだけでリアルタイム音声対話が始まります。

## 音量・明るさ・音楽アプリの操作

Echo Muse を画面に表示した状態で依頼します。最初の利用時に Android の設定が開いたら、必要な権限を確認して Echo Muse への許可を選び、「戻る」で **2分以内** にアプリへ戻ってください。保留した操作を一度だけ実行し、結果を画面に表示します。許可せずに戻ると操作は取り消されます。

| 依頼の例 | 必要な設定 |
| --- | --- |
| 「音量を30%にして」 | 追加の許可は不要です。 |
| 「画面の明るさを40%にして」 | 「システム設定の変更」を許可します。端末全体の明るさが手動設定になります。 |
| 「音楽を止めて」「次の曲にして」「今の曲は何？」 | 「通知へのアクセス」を許可します。再生セッションのある音楽アプリが必要です。Echo Muse は通知本文を読み取ったり送信したりしません。 |

設定から戻った後の結果は端末に表示されます。詳しくは [権限の確認と Gadget SDK の調査結果](docs/muse-protocol-scope.md#操作に必要な権限と-muse-への応答) を参照してください。

## Muse が休止したとき

「Muse は休止中です」と表示されたら、スマートフォンか PC で [muse.ai](https://muse.ai/) を開き、ペアリングに使ったアカウントでログインしてください。VM が復帰すると Echo Muse が自動で再接続します。

再接続すると案内が消え、そのまま待受画面に戻ります。ガジェット単独で復帰できない現象は [Muse Gadget SDK の Issue #701](https://github.com/meta/muse-gadget-sdk/issues/701) でも報告されています。

## 日本語ウェイクワード

Muse の名前がかなの場合、その名前がそのままウェイクワードになります（名前を変えると自動で追従します）。漢字や英字の名前では、設定画面の「読みを編集」で読みをかなまたはローマ字で登録します。

反応するのは、名前が話し始めに来たときと「ねえ」「ヘイ」「おい」「おーい」「あの」「ちょっと」の直後だけです。「大きな声」（オオ**キナコ**エ）のように、ほかの言葉の途中に含まれる場合は反応しません。聞き取った内容は通常ログに残りません。調査時だけ `adb shell setprop log.tag.ChibiWakeWord VERBOSE` で出力できます。

呼びかけに気づきにくいとき、または誤って反応するときは、設定画面の「日本語ウェイクワードの感度」を変えます。名前をそのまま聞き取れた場合は感度に関係なく反応し、聞き間違えた場合の一致スコアが次の値以上なら反応します。値は「きなこ」を、Echo Show 5 の録音と合成音声で、最大 32 dB 小さくした場合まで含めて試した結果（聞き間違えた呼びかけ 0.47〜0.67、ごく小さい呼びかけ 0.2〜0.4、似た音の「機内コード」「ひな子さん」0.43 以下、「きのこ」0.19 以下、雑音 0.001 以下）から決めました。

| 感度 | 必要なスコア |
| --- | --- |
| 低 | 0.60 |
| 標準（初期値） | 0.45 |
| 高 | 0.35 |

「ぷりんちゃん」だけは読み違えが多いので、複数の表記で採点し、必要なスコアを標準で 0.07 に下げています（[測定結果](docs/stock-alexa-coexistence.md#ぷりんちゃんの聞き分け)）。

離れた場所からの小さな声も聞き取れるように、部屋の静かさに合わせて話し声とみなす音量を決め（おおむね -64〜-46 dBFS）、認識モデルに渡す音声だけを最大 26 dB 大きくします。Muse に送る音声は録音したままです。

### 呼び出しやすいウェイクワードの選び方

Chibi-ASR は汎用のかな認識器のため、名前の音の構造によって遠距離（キッチンなど）での反応率が大きく変わります。安定した呼び出しには次の特徴を満たす名前が有利です。

- **4〜5 モーラ以上の長さがあること**: 3 モーラ（「きなこ」など）は遠距離で 1 文字欠けるだけでスコアが大きく落ちます。4〜5 モーラあると多少の崩れに強くなります。
- **語頭にエネルギーの強い音（強母音・有声音・濁音）があること**: 「ア・オ・エ」などの母音や「ド・バ・ガ・マ・モ・ラ」などの有声音始まりは、遠距離でも音量ゲートを起こしやすく語頭が消えにくくなります。逆に「キ・チ・シ・ヒ」などの無声音始まりは遠距離で真っ先に落ちやすくなります。
- **半濁音（パ・ピ・プ・ペ・ポ）を避けること**: 日本語の `/p/` は無声音かつ出現頻度が低いため、Chibi-ASR で「ホ・オ・コ・ト」などに誤認識されやすい傾向があります（実機では「ポムポム」が「オモコム」「ホムトムコム」「ホーム」と読まれ不発になりやすくなりました）。
- **音のメリハリがあり日常会話と被りにくいこと**: 破裂音・摩擦音・濁音の切り替わりがあり、普段の会話に出にくい語（例: 「アレクサ」「アルパカ」「ドラえもん」「アンパンマン」など）は誤起動を抑えつつ反応率を保ちやすくなります。

Muse 側で名前を変更した場合、自動追従が有効であれば Echo Muse アプリを再起動すると制御リンク接続時に新しい名前へ自動で切り替わります。

### 声だけで使えるタイマー

名前に続けて「きなこ、3分タイマーかけて」「10秒タイマー」「1時間半のタイマー」「タイマー止めて」のように言うと、Muse に接続せず端末だけでタイマーを操作します。通信が切れているときや Muse の休止中も使えます。「タイマー」という言葉と時間（止めるときは「止めて」「キャンセル」など）を聞き取れた場合だけが対象で、それ以外の依頼や、どのタイマーを止めるか決められない場合は、名前からの音声をそのまま Muse に渡します。

待機画面の時計アイコン（休止中の画面では右上の「タイマー」）からは、1・3・5・10・15分、または1〜180分の指定で、触ってセットできます。動いているタイマーの表示に触れると一覧が開き、1件ずつ、またはまとめてキャンセルできます。

認識モデル `chibi-asr-int4.gguf`（約 18 MB）は Git に含めていません。`downloads/chibi-models/chibi-asr-int4.gguf` に置いてビルドすると APK に同梱され、置かなければ「Hey Muse」で待ち受けます。

設定は ADB からも変更できます。

```powershell
adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_WAKEWORD -n jp.nuits.echomuse/.service.AdminCommandReceiver --es engine chibi --ez follow true
adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_WAKEWORD -n jp.nuits.echomuse/.service.AdminCommandReceiver --es kana きなこ --es aliases キラコ,キナゴ
adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_WAKEWORD -n jp.nuits.echomuse/.service.AdminCommandReceiver --es sensitivity high
```

### Muse の声を端末内の声に替える（試作）

設定画面の「Muse の声を本体の声に替える（音声通話）」を入れると、次の音声通話から、Muse の元の音声の代わりに、届いた文字起こしを端末内の `chibi-tts` が読み上げます。既定はオフで、映像通話には効きません。

モデル（計約 10 MB）は Git にも APK にも含めていません。設定画面の「ダウンロード」で取得すると、サイズと SHA-256 を確かめてからアプリの `files/musegadget/tts/` に置きます。話者の一覧はモデルファイルから読みます。`chibi-tts` の `add-voice` で作ったモデルを同じ場所に `custom-voice.gguf` として置くと、公式の音声モデルの代わりに使います。モデルがないときや合成に失敗したときは、Muse の元の声で話します。

オンのときに通話以外で試し聞きする場合や、ADB から設定する場合は次のとおりです。

```powershell
adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_TTS -n jp.nuits.echomuse/.service.AdminCommandReceiver --ez enabled true --es voice mio
adb shell am broadcast -a jp.nuits.echomuse.ACTION_SET_TTS -n jp.nuits.echomuse/.service.AdminCommandReceiver --es say こんにちは
```

## 電波法・運用上の注意

- LineageOS 導入時に `/system/vendor/build.prop` へ `ro.boot.wificountrycode=JP` を設定し、`Wifi Country Code = JP` で動作させています。
- 5GHz 帯の屋外・親機制限を避けるため、端末の Wi-Fi テザリング（SoftAP）機能は使用しないでください。

## ライセンス

本リポジトリーのコードは [MIT License](LICENSE) の下で公開されています。[`muse-gadget-android`](https://github.com/harupong/muse-gadget-android) 経由で組み込まれるネイティブライブラリおよび依存ライブラリの著作権表示・ライセンス条件については [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) を参照してください。
