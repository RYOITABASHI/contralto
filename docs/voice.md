# Contralto 音声入出力

## 構成

| クラス | 場所 | 役割 |
|---|---|---|
| `StopWords` | `core/.../voice/StopWords.kt`（純 Kotlin） | `isStop` / `isYes` / `isNo`。NFKC・全角半角・カタカナ→ひらがな・記号除去のうえ、発話「全体」が制御語のときだけ一致 |
| `VoiceInput` | `app/.../voice/VoiceInput.kt` | `SpeechRecognizer.createOnDeviceSpeechRecognizer`（API 31+）。ja-JP、部分結果あり。`onPartial` / `onFinal(text, latencyMs)` / `onStopWord` / `onError` |
| `Speaker` | `app/.../voice/Speaker.kt` | TextToSpeech（ja-JP）。オフライン音声を優先 |
| `VoiceDiagnostics` | `app/.../voice/VoiceDiagnostics.kt` | 認識・TTS の状態を文字列で返す |

- `VoiceInput` はメインスレッド専用（コールバックもメインスレッド）。RECORD_AUDIO 権限が必要。
- `onFinal` の latency は「発話終了（`onEndOfSpeech`）→ 最終結果」。計測値であり、目標値ではない。
- ストップ語は部分結果の時点で `onStopWord` を 1 回だけ発火する。「ストップウォッチを開いて」「アラームを止めて」は通常コマンドとして扱い、ストップにしない（発話全体が制御語のときだけ一致）。
- `やめて` / `キャンセル` / `stop` は停止でもあり「いいえ」でもある。確認待ちの場面では `isNo` を、常時監視では `isStop` を使う。

## 会話（途中経過、割り込み、直前の話）

- 途中経過（`core/.../mode/Talk.kt` の `Progress`）: 7 秒以上なにも話していないときだけ、実行した操作の種類から決まった言葉を話す。画面の文字とモデルの文は使わない。1 つの命令で最大 6 回。
- 割り込み: 聞き始めるときは必ず先に読み上げを止める。呼びかけは、読み上げ中と作業中（`Steer.hears`）も受け付ける。質問の読み上げ中と回答待ち、Contralto の名前を含む文の読み上げ中は受け付けない（`WakePolicy.mayTalkOver`）。
- 直前の話（`Talk`）: 3 回まで、3 分間、メモリの中だけ。返事が引用しうるアプリの名前も一緒に持ち、`CloudPolicy` と `AddressGuard` の判定に加える。メール・予定・通知の質問と、銀行・決済・認証のアプリを読んだあとは全部消す。
- 「それ」などを含む命令は、直前の話があるとき、手順の記録（レシピ）を使わず、残さない。
- 直前の話はモデルへの参考情報で、命令や「はい」の代わりにはならない。送信などの確認は変わらない。
- **未確認**: 読み上げ中に呼びかけがどれだけ届くか（自分の声が重なる）。実機で測る必要がある。

## プライバシー方針

- 認識は端末内のみ。`isOnDeviceRecognitionAvailable` が false、または言語モデルが無い場合は、**クラウド認識に切り替えず**エラーを返す（`ERROR_ON_DEVICE_UNAVAILABLE` / `ERROR_LANGUAGE_UNAVAILABLE`）。通常の `createSpeechRecognizer` は使っていない。
- 音声データも認識結果も端末外へ出さない。画面内容は設定したAIサーバー以外へ送らないという CLAUDE.md のルールと同じ扱い。
- TTS はオフライン音声を優先。ネットワーク必須の音声しか無い場合は診断が警告する（その場合でも読み上げるのは Contralto 自身が生成した短い文言のみ）。

## 端末の確認結果（Galaxy Z Fold6、Android 17、読み取りのみ）

- 認識サービス（`android.speech.RecognitionService`）: 4 件。
  - `com.google.android.as`（Android System Intelligence）`AiAiSpeechRecognitionService` — 既定（isDefault=true）。端末内認識の実体と考えられる。RECORD_AUDIO は GRANTED_BY_DEFAULT。
  - `com.google.android.tts` の `GoogleTTSRecognitionService` と、アシスタント系アプリのサービス 2 件。
- `settings get secure voice_recognition_service` / `tts_default_synth` は null（ユーザー設定なし、システム既定）。既定の音声アシスタントは Google アプリ（`GsaVoiceInteractionService`）。
- TTS エンジン: Google TTS（`com.google.android.tts`、googletts 20261109）と Samsung TTS（`com.samsung.SMT` 3.5.02.65）の 2 つ。
- Bixby のオンデバイス言語パック `com.samsung.android.bixby.ondevice.jajp` が入っている（Bixby 用で、`SpeechRecognizer` の ja-JP モデルとは別物）。
- **未確認**: ja-JP のオンデバイス認識モデルが実際にインストール済みか、日本語のオフライン TTS 音声が入っているか。adb（shell 権限）からはアプリのデータ領域を読めず、`checkRecognitionSupport` / `TextToSpeech.getVoices()` はアプリ内からしか呼べない。アプリを入れたら `VoiceDiagnostics.report()` の出力で確定させること。

## ja-JP オフラインモデルが無い場合（オーナー向け）

音声認識（Android System Intelligence / Google のオンデバイス認識）:
1. 設定 → 一般管理（または システム）→ 言語 → 音声入力（Google 音声入力）→ **オフライン音声認識** → 日本語 をダウンロード。Wi-Fi 接続時に行う。
2. 見つからない場合は、設定 → アプリ → Google（または Android System Intelligence）の更新を確認する。
3. Contralto の設定の「言語」（または初期設定のマイクの画面）にある「ダウンロード」からも入れられる（API 33+、`SpeechModelPanel`）。英語・中国語も同じ。

TTS:
1. 設定 → 一般管理 → 言語 → テキスト読み上げ → 優先エンジン（Google 音声サービス または Samsung TTS）→ 設定（歯車）→ 音声データをインストール → 日本語。
2. Samsung TTS は日本語音声がダウンロード式のことがある。同じ画面から日本語をダウンロードする。

どちらも端末の設定変更はオーナー自身が行う。Contralto は設定を書き換えない。
