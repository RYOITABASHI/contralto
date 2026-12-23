# Screen collector (opt-in training data)

Records the UI structure of screens the owner visits — the node list the brain prompt carries — as training input
for a small on-device model. **Off by default**, debug builds only, no UI, no network: the files stay in the app's
private storage until pulled with adb.

Code: `core/src/main/kotlin/dev/contralto/core/collect/` (policy, record, gate, store) and
`app/src/main/java/dev/contralto/app/ScreenCollector.kt` (capture on the accessibility service).

## Turn on / off

```sh
adb shell am broadcast -n dev.contralto.app/.DebugCommandReceiver -a dev.contralto.app.ACTION --es op collect:on
adb shell am broadcast -n dev.contralto.app/.DebugCommandReceiver -a dev.contralto.app.ACTION --es op collect:off
adb shell am broadcast -n dev.contralto.app/.DebugCommandReceiver -a dev.contralto.app.ACTION --es op collect:status
adb shell am broadcast -n dev.contralto.app/.DebugCommandReceiver -a dev.contralto.app.ACTION --es op collect:clear
adb logcat -s contralto.debug contralto.collect
```

`status` logs `collect enabled=… service=… samples=… bytes=…/52428800 full=… last=…` (every op logs it after acting).

## Pull the files (debug build)

```sh
export MSYS_NO_PATHCONV=1   # Git Bash on Windows
adb shell run-as dev.contralto.app ls -l files/collect
adb exec-out run-as dev.contralto.app tar cf - -C files/collect . > collect.tar && tar xf collect.tar -C ./collect
# or one file:
adb exec-out run-as dev.contralto.app cat files/collect/screens-20261219.jsonl > screens-20261219.jsonl
```

Files: `files/collect/screens-YYYYMMDD.jsonl` (UTC day), one JSON record per line, 50 MB in total at most (recording
stops when full; `collect:clear` deletes the files and starts again).

## Record

```json
{"v":1,"ts":1766130000000,"pkg":"com.android.settings","activity":"com.android.settings.Settings","w":2160,"h":1856,
 "orientation":"landscape","sw":673,"fmt":{"maxNodes":80,"normalized":true,"centres":"CLICKABLE"},
 "nodes":["[3] 設定","[7]* <input> @520,98 | edit","[12]* 接続 / Wi-Fi・Bluetooth @500,231"],
 "raw":[{"id":3,"parentId":1,"text":"設定","className":"android.widget.TextView","bounds":{"left":40,"top":60,"right":300,"bottom":140}}, …],
 "hash":"3f9c0a1b2c3d4e5f"}
```

- `nodes`: exactly `BrainPrompt.promptNodes` + `BrainPrompt.line` (the brain's node lines, with node ids) under `fmt`.
- `raw`: the same nodes as `UiNode` objects (defaults omitted), to re-render with other prompt settings.
- `hash`: structural hash (node ids, classes, resource ids, texts after redaction); a screen of a package whose hash
  equals that package's previous capture within 10 minutes is not recorded again.

## What is never recorded

- Packages in `CollectPolicy` (messaging, email, SNS, password managers, authenticators, payments / wallets / banks,
  Play Store, phone / contacts, system UI incl. the notification shade and keyguard, permission and install dialogs,
  Google account sign-in, keyboards, Contralto itself), `BlockedApps` (package and label), the owner's protected apps,
  and any package whose name contains bank, pay, wallet, mail, messag, chat, auth, card, crypto, coin or a securities
  token (`…sec`, `securities`; Samsung's `com.sec.` namespace excepted).
- A locked phone or an off screen; anything but an application window on the main display; a screen known to be
  FLAG_SECURE; any window with a password field (the whole screen is skipped).
- Anything while a command runs or Contralto is listening.
- Browsers (`BrowserPolicy.BROWSERS`: Chrome, Samsung Internet, Firefox, Edge, Brave, Opera, Vivaldi, DuckDuckGo,
  the Google app, …): recorded only when the address bar can be read (known address-bar ids, else a URL-looking text in
  the top quarter) and its host / path is not denied (mail, banks / ginko, pay, wallet, card, securities / shoken, SBI,
  Rakuten, X / Twitter, Facebook, Instagram, Threads, TikTok, LINE, Discord, Slack, Messenger, WhatsApp, Telegram,
  LinkedIn, note.com, Google accounts, sign-in / auth / account paths, PayPal, Amazon /gp/buy and /ap/signin,
  checkout / cart / order / payment paths). No readable URL → skipped (fail closed). Private / incognito tabs → skipped.
- Editable fields' text is replaced with `<input>`.
- Browser screens: the address bar keeps its URL without query / fragment (scheme + host + path); every URL in
  any node's text loses its query / fragment.

Capture timing: after window state / content changes settle for 1.5 s (6 s at most), at most one capture per 5 s, on
the collector's own background thread.
