# Contralto のリモート TTS API（AIサーバー側の読み上げ）

Contralto（公開名 Contralto）の返事を、AIサーバーの TTS（MioTTS-0.6B ＋ MioCodec、llama.cpp GGUF）で読み上げるための API 契約。
サーバーの実装・モデル品質は T1 の担当、アプリ側（クライアント・フォールバック）はこの文書と `core/.../tts/` が正本。
モデル選定の経緯は `docs/tts-eval.md`（eval/tts ブランチ）。

## 前提

- 到達経路は Tailscale（または家の LAN、端末内）。アプリは脳（brain）と同じ `EndpointGuard` で URL を検査する：
  localhost / 127.0.0.0/8、RFC1918（10/8・172.16/12・192.168/16）、CGNAT 100.64/10、IPv6 ループバック・fc00::/7、`*.ts.net` のみ。
  名前解決の結果もこの範囲だけ。**リダイレクトは追わない**（3xx は失敗扱い）。
- HTTP（平文）でよい。Tailscale 内は WireGuard で暗号化される。認証は無し（tailnet の ACL で守る）。
- **読みの正規化はアプリが済ませてから送る**（`ReadingNormalizer`：数・単位・時刻・英字のアプリ名・URL・型番）。
  サーバーは正規化しない（二重にかけると「三点二」がさらに変わる恐れ）。
- 返事は長くても数文。アプリが文で区切って **1 リクエスト = 1〜数文（最大 120 文字）** にして送る（下記）。

## エンドポイント

アプリの設定には `http://<host>:<port>`（末尾 `/v1` 付きでも可）を入れる。例：`http://100.64.0.10:8092`。

### `POST /v1/tts`

リクエスト（`Content-Type: application/json`）：

```json
{"text": "設定を開きました。", "lang": "ja", "voice": "default", "format": "pcm16", "sample_rate": 24000}
```

| フィールド | 内容 |
|---|---|
| `text` | 読む文（UTF-8、正規化済み、最大 120 文字程度）。空は 400 |
| `lang` | `ja` / `en` / `zh`（ISO 639-1）。対応していない言語は **422**（MioTTS は中国語なし → `zh` は 422 でよい。アプリは即座に端末の音声で読む） |
| `voice` | 声の ID。`default` はサーバーの既定の声。知らない ID は 422 |
| `format` | `pcm16`（必須対応）。`opus`（Ogg Opus）は将来用の予約で、アプリはまだ送らない。未対応なら 415 |
| `sample_rate` | 希望のレート（ヒント）。**サーバーは無視してネイティブのレート（MioCodec なら 44100）で返してよい**。実際のレートはレスポンスヘッダーで示す。リサンプルの負荷をかける必要はない |

成功レスポンス：`200`、`Transfer-Encoding: chunked`、本文は **ヘッダー無しの生 PCM**（WAV ヘッダーを付けない）。

| ヘッダー | 値 |
|---|---|
| `Content-Type` | `audio/pcm`（必須） |
| `X-Audio-Sample-Rate` | 例 `44100`（必須、8000〜48000） |
| `X-Audio-Channels` | `1`（省略時 1、2 まで） |
| `X-Audio-Format` | `s16le`（省略可。符号付き 16 bit リトルエンディアン以外は不可） |

- チャンクの区切りはサンプルの途中でもよい（アプリが 2 バイト境界に揃える）。
- **最初の音声はできるだけ早く**送る。アプリは「リクエスト開始から最初の音声バイトまで」を既定 **1.5 秒**で打ち切り、
  その発話は端末の音声で読む。ヘッダーだけ先に送って音声が来ないのも打ち切りの対象。
  MioTTS は非ストリーミングでよい（1 文を合成し終えたら一括で書き出す）。デコーダが段階的に出せるなら順に流すとさらに速い。
- 音声が始まった後は、チャンクとチャンクの間が 3 秒（打ち切り時間の 2 倍、最低 3 秒）空くと途切れたとみなす。
- **生成の暴走対策はサーバー側で**：`tts-eval.md` の通り MioTTS は短文で 28 秒の音声を生成したことがある。
  文字数に比例した `max_tokens` と音声長の上限（目安：1 文字あたり 0.3 秒＋2 秒）で打ち切ること。
- 同時リクエスト：アプリは前のチャンクを受け取り終えた時点で次のチャンクを要求する（再生中に次を合成させる）。
  同時に来るのは基本 1 本。別の発話が始まると前のリクエストは切断される（クライアントが接続を閉じたら合成を止めてよい）。

エラー：

| コード | 意味 | アプリの扱い |
|---|---|---|
| 400 / 413 / 415 / 422 | 入力・言語・声・形式が対象外 | その発話だけ端末の音声。**サーバー障害には数えない** |
| 408 / 429 / 5xx（503 = モデル読込中・混雑） | いま読めない | 端末の音声。障害として数える |
| 接続できない・時間切れ・音声の形式違反 | | 端末の音声。障害として数える |

本文は短い JSON（`{"error": "lang zh not supported"}`）を推奨（アプリはログに先頭 256 バイトだけ残す）。

### `GET /v1/health`

`200`（本文は任意。推奨：`{"status":"ok","langs":["ja","en"],"voices":["default"],"sample_rate":44100}`）。
モデルの読み込み中は 503。アプリはサーキットブレーカーの回復確認にだけ使う（数分に 1 回）。

## アプリの動き（`core/.../tts/`、`app/.../voice/Speaker.kt`）

1. 設定「読み上げの声」が「AIサーバー」で URL が `EndpointGuard` を通るときだけ使う（既定は「端末の音声」）。
2. `SentenceChunker`：最初のチャンクは最初の 1 文だけ（最初の音を早く）。6 文字未満なら次の文とつなぐ。残りは 120 文字までまとめる。
   長すぎる文は 120 文字以内の読点・空白で切る。
3. `RemoteSpeech`：チャンクごとに `POST /v1/tts`、届いた PCM を順に `AudioTrack`（`USAGE_MEDIA` / `CONTENT_TYPE_SPEECH`）へ。
   - 1 チャンク目の音声が打ち切り時間内に来ない・エラー → **その発話全体**を端末の音声で。
   - 途中のチャンクが失敗・途切れ → 受け取った分を再生し終えてから、**残り**を端末の音声で。
4. 端末の音声と同じ振る舞い：オーディオフォーカス（MAY_DUCK、発話の終わりまで保持。フォールバックしても同じ発話 ID で保持）、
   メディア音量 0 なら字幕（`SilentCaption`、問いかけは振動も）、`Speaker.stop()`・次の発話で即座に止まる（AudioTrack を flush）、
   `isSpeaking()` は取得中から真（マイクが Contralto 自身の声を拾わないための待ちがそのまま効く）。
5. `TtsBreaker`：障害が **2 回連続**したら **5 分**はリモートを使わない（待ち時間なしで端末の音声）。
   5 分経った次の発話は端末の音声で読みつつ、裏で `GET /v1/health` を 1 回。200 なら次の発話からリモートに戻る。失敗ならさらに 5 分。
   設定を保存するとリセット。
6. ログ：`contralto.tts` タグに `remote ok first=<ms>` / `remote fallback <種類> chunk=<n>` / `breaker <状態>`（本文は出さない）。

設定（設定画面 / debug op）：

| 項目 | 既定 | debug op |
|---|---|---|
| 読み上げの声 | 端末の音声 | `tts:engine:system\|remote` |
| AIサーバーの TTS の URL | 空 | `tts:url:<url>`（EndpointGuard を通るものだけ） |
| 声の ID | `default` | `tts:voice:<id>` |
| 最初の音声の待ち時間 | 1500 ms（300〜5000） | `tts:timeout:<ms>` |

## 手元での確認（モックサーバー）

`server/tts-mock/tts_mock.py`（Python 標準ライブラリだけ）：文字数に比例した長さのサイン波を、この契約どおりチャンクで返す。

```sh
python server/tts-mock/tts_mock.py --port 8092                     # 127.0.0.1:8092
python server/tts-mock/tts_mock.py --first-delay 2.5               # 打ち切り → 端末の音声に切り替わるか
python server/tts-mock/tts_mock.py --fail 503 --reject-lang zh     # 障害 / 言語の拒否
adb reverse tcp:8092 tcp:8092                                      # 端末の 127.0.0.1:8092 → PC
adb shell am broadcast -a dev.contralto.app.ACTION -p dev.contralto.app --es op tts:url:http://127.0.0.1:8092
adb shell am broadcast -a dev.contralto.app.ACTION -p dev.contralto.app --es op tts:engine:remote
curl -s -X POST localhost:8092/v1/tts -H 'Content-Type: application/json' -d '{"text":"Hello there.","lang":"en"}' -o out.pcm -D -
```

## サーバー側チェックリスト（T1）

- [ ] `POST /v1/tts` が `audio/pcm` ＋ `X-Audio-Sample-Rate` で chunked の生 PCM を返す
- [ ] 1 文（20〜40 文字）の最初の音声が Tailscale 往復込みで 1.5 秒以内（tts-eval の TTFA 0.6〜0.7 s ＋ 往復）
- [ ] `zh` と未知の `voice` は 422、読み込み中は 503
- [ ] 暴走の打ち切り（max_tokens・音声長の上限）
- [ ] クライアントの切断で合成を止める
- [ ] `GET /v1/health`
