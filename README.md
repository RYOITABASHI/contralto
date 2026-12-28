# Contralto

Voice-driven, local-first phone control for Android.

[日本語](README.ja.md)

You say what you want, and Contralto operates the phone through Android's accessibility service: it opens apps, taps,
scrolls and types. Many commands are handled by rules, without an AI model. For screens the rules do not know, sign in with
ChatGPT and Contralto asks it on your own ChatGPT plan: no API key and no server. You can run your own AI server instead.
A model on the phone itself is experimental.

[![Contralto works in Google Maps in the background while Calculator stays on the screen](docs/media/contralto-demo.gif)](https://github.com/RYOITABASHI/contralto/releases/download/v0.1.0/contralto-demo.mp4)

The demo (66 s; [download it with sound](https://github.com/RYOITABASHI/contralto/releases/download/v0.1.0/contralto-demo.mp4), 4 MB): it starts a stopwatch, calculates on the screen, searches Google Maps
in the background and then shows the result. The Maps search uses Shizuku and ChatGPT. Waits are sped up where marked.

> **Status: early development (version 0.3.1).** Everything was developed and measured on one phone, a Galaxy Z Fold6
> with Android 17. Read [Known weaknesses](#known-weaknesses) before you rely on it.

## Getting started

1. Download the APK from this repository's Releases page and open it on the phone. Android asks you to allow installs from
   that source.
2. Open Contralto and follow the setup screens. If Android blocks the accessibility switch: tap the grey
   Contralto entry once, close the message, then app info → ⋮ → Allow restricted settings.
3. For anything beyond simple commands, choose your ChatGPT plan in the setup (or later in Settings, AI): sign in and turn
   the switch on.
4. Commands run on the screen in front of you. Shizuku is optional: with it, say "in the background" and Contralto works on a
   screen you do not see while you keep using the phone. "Show me" then brings the result to the front.
5. Optional: to talk from any app by holding the power button, choose Contralto as the phone's digital assistant (Settings,
   "Hold the power button to talk"). It then replaces the assistant that opens this way now, such as Gemini.

## What it does

### Without a model

These run on the phone with rules and need no server:

- open an app or a settings page; back, home, scroll
- tap something that is named on the screen, and short step lists ("open settings and tap Wi-Fi")
- type into a field, open a web address
- arithmetic, and questions about the phone itself (time, date, battery, Wi-Fi)
- read notifications aloud when you ask ("read my notifications", "what was that notification?"); off until you turn it on in the
  settings. Nothing is sent or kept. Sign-in codes and news about your money, as far as they can be recognised, and banking, payment and protected apps
  are only counted, and while the phone is locked you hear only how many there are
- start navigation in Google Maps and, while it is navigating, answer questions about the route
- arrange split-screen and pop-up windows (needs Shizuku)

A sequence that worked is saved on the phone for that command and screen, and can be replayed next time without a model.

Commands are understood in Japanese, English and Simplified Chinese. Japanese is the reference language. Answers are
spoken in the language of the command.

Examples: "open settings and tap Wi-Fi", "calculate 12 times 3 on the calculator",
「設定を開いてWi-Fiを押して」, 「打开设置然后点击WLAN」.

### With ChatGPT (recommended, off by default)

Settings, AI, "Use your ChatGPT plan", "Continue with ChatGPT". Signing in alone sends nothing: you then turn the switch on,
after a dialog that lists what is sent. From then on Contralto asks ChatGPT first, through OpenAI's preview of
plan usage for open-source apps, and your AI server, if you set one, when ChatGPT cannot answer. Contralto says which one took
over. It uses your plan's allowance; which plans are eligible is decided by OpenAI and may change.

### With your own AI server (optional)

If the rules cannot handle a command, Contralto sends the screen to your server and carries out the action the model
chooses, one step at a time, up to 8 steps per goal. A request that names several apps is split into one goal per app.
With neither ChatGPT nor a server, Contralto says that it cannot do the command.

Commands run on your visible screen. Say “in the background” to run one on an invisible virtual display instead (needs
Shizuku); it stops if that display is unavailable. Say “show me” to bring its result to your screen.

### Talking with it

- It understands words like "it" or "and tomorrow?" from the last three commands and their answers, for three minutes. This needs a model.
- When a command takes long, it says now and then what it is doing. You can turn that off.
- Tap the floating button while it is speaking: it falls silent and listens. Hold the button while it is working to add something
  or change the command; a tap stops it. With the wake word (see below) the wake phrase does the same without touching the phone.
  A question that needs your yes or no cannot be interrupted this way.

### Other optional parts

| Part | What it needs |
|---|---|
| Background mode: run a command on an invisible virtual display while your screen stays as it is | [Shizuku](https://shizuku.rikka.app/) |
| **Experimental:** on-phone model, alone or when the others cannot be reached. Much less accurate than ChatGPT | Shizuku, plus a `llama-server` binary and a GGUF model that you put on the phone. Contralto downloads neither |
| Replies read by a voice on your server | a server that implements [docs/tts-server.md](docs/tts-server.md) (in Japanese) |
| Wake word | a build with `-Pcontralto.wakeword.ort=true` and wake-word model files. **This repository contains no model files**, so a plain build has no working wake word |

## Where your data goes

**Screen content.** Contralto reads the text and layout of the screen on the phone. No AI server is set by default, and
then screen content is not sent to any AI server. With a server set, each model step sends:

- your command and the steps done so far, and up to three commands of the last three minutes with what Contralto said about them
- a list of up to 80 elements on the screen, including their text
- a downscaled screenshot (512 px by default), unless you turn images off

This can include anything visible: messages, names, notifications. The content of Android's protected screens is not
sent.

**ChatGPT.** Only after you sign in and turn the switch on yourself, and only while it is on, the same content goes to OpenAI instead, plus the mail and
calendar text if you turned on those questions. Not sent to OpenAI: protected screens, and any step for which a banking,
payment, securities, password or authenticator app that Contralto recognizes is on the display or was read earlier in the
same command. The sign-in is stored encrypted with a key in the phone's Keystore.

**Which addresses are allowed.** The AI server and the voice server must be on the phone itself, on a private network
(10/8, 172.16/12, 192.168/16, IPv6 unique-local) or on Tailscale (100.64/10, `*.ts.net`). The address a host name
resolves to is checked as well, and redirects are not followed. The check is on the address only: Contralto cannot know
what your server does with the data. **Plain HTTP is allowed. On a home network it is not encrypted.**

**Audio.** Commands are recognized with Android's on-device speech recognizer. Contralto never switches to cloud
recognition and does not save the audio. Replies use the phone's text-to-speech and prefer an offline voice. If you
choose the server voice, the text of each reply is sent to that server; a reply can contain text from the screen.

**Other apps.** What Contralto does in an app can use the network as usual: a web address opens in your browser, and a
destination goes to Google Maps.

**What is stored on the phone** (in the app's private storage, excluded from Android backup):

- settings, including the AI server's API key, which is not separately encrypted
- for commands that worked: the command, the steps, the labels of the controls that were tapped, and text that was typed
- which app you chose when several have the same name
- measurements: times, counts and outcomes, without screen text, in at most two files of about 5 MB
- if you record your own wake phrase: its text and a small detector trained from your voice, not the recordings

The last commands and answers are kept in memory for three minutes, never stored. After a question about your mail, calendar or
notifications, or a command that read a banking, payment or password app, all of them are dropped.

There is no analytics, crash reporting or account in the app, other than the optional ChatGPT sign-in.

## Safety

The checks below are fixed code. They look at each action and the current screen, not at what the model says.

| Situation | What happens |
|---|---|
| Banking, payment, wallet, securities, crypto, password-manager or authenticator app | not opened; if one is in front, only Home is possible |
| Control that says buy, pay, order, subscribe or similar | never pressed |
| Delete, uninstall or reset; book, sign up or start a free trial; send, post or share; a button that only says save or register | asks first, and needs a clear yes |
| Enter in a field that is not an address or search field | asks first |
| Protected screen (for example, an app that blocks screenshots) | only Back and Home |
| The model wants to flip a switch or move a slider | refused, unless your command asked for a change |
| "Don't send it" or "don't press enter" in your command | Enter is not pressed |
| Apps you list as protected | not operated and not replaced |
| Phone is locked | commands that need the screen wait up to 60 seconds for you to unlock; Contralto does not unlock the phone |

While a command that an AI works on is running, press and hold the status dot or the floating button to add or correct
something ("no, the one in Osaka"). Contralto holds still while you speak, then goes on from where it is. Your words do not
lift a safety check. Commands that take no additions (questions about mail, navigation) are replaced by what you said.

If the AI gets stuck, it looks at the screen again and tries one other way before it gives up. "Done" is not taken from any
AI unchecked: when the last action failed, nothing changed or typed text is not there, Contralto says that it could not
confirm the result. This catches contradictions; it does not prove that the right thing was done.

To stop: tap the status dot, the Quick Settings tile or the floating button while it runs, or say "stop" while it is
listening. To turn it off completely, use Settings → Accessibility → Contralto.

**Limits of these checks**

- They work from word lists and app lists. An app that is not recognized as a money app, unusual wording, or another
  language can get past them.
- A button with no readable label, for example an image only, cannot be judged, and a tap on it is allowed.
- "Yes" is taken from speech recognition, and the speaker is not identified.
- The model can choose a wrong but permitted action. Stay near the phone, and do not use Contralto where a mistake
  would be costly.
- The driving behaviour is not a certified hands-free system. Follow the law where you drive.

## Requirements

- Android 12 (API 31) or later is the minimum the app is built for. It has been run only on a Galaxy Z Fold6 with
  Android 17. Other phones and versions are untested.
- On-device speech recognition with the language pack for your language.
- For the optional AI server: an OpenAI-compatible API (`/v1/chat/completions`) and a model that can read images.

### Permissions

| Permission or access | Why |
|---|---|
| Accessibility service | read the screen, tap, scroll and type, take a screenshot for the AI server, show the stop controls. Contralto cannot operate anything without it |
| Microphone | hear commands and answers; the wake word if you turn it on |
| Notifications | status of a command running in the background, and the wake-word notification |
| Notification access (optional) | read notifications aloud when you ask. Android lets the app see all notifications then; Contralto looks at them only when asked |
| Foreground service (microphone) | only for the wake word |
| Internet | reach the AI server and the voice server you set |
| Network and Wi-Fi state | answer questions about the connection; notice when the server may be reachable again |
| Vibration, wake lock | feedback; keep the processor awake while a command runs |
| Shizuku (optional) | adb-level access for background mode, window layouts and the on-phone model |

## Build

You need JDK 17 and the Android SDK (platform 36).

```sh
./gradlew :core:test :app:testDebugUnitTest   # tests that need no phone
./gradlew :app:assembleDebug                  # app/build/outputs/apk/debug/
./gradlew :app:assembleRelease                # unsigned unless keystore.properties exists
```

For a signed release, copy `keystore.properties.example` to `keystore.properties` and fill it in. The debug build
accepts commands over adb for testing; the release build does not contain that receiver.
See the [release checklist](docs/releasing.md) for verification and signing.

When you install an APK from a file, Android may block the accessibility switch. Tap the grey entry once, then open the
app's info page and ⋮ → Allow restricted settings. The app's setup screens guide you through the rest.

## Set up an AI server

The app talks to an OpenAI-compatible server. The setup that was measured is llama.cpp's `llama-server` with
Qwen3-VL-8B-Instruct (Q4_K_M), which uses about 6.5 GB of GPU memory with this configuration
([server/contralto-vlm.service](server/contralto-vlm.service)):

```sh
llama-server -m Qwen3VL-8B-Instruct-Q4_K_M.gguf --mmproj mmproj-Qwen3VL-8B-Instruct-F16.gguf \
  -ctk q8_0 -ctv q8_0 -ngl 999 -fa on -np 2 -ub 1024 -c 12288 --jinja --host 192.168.1.10 --port 8091
```

1. Bind the server to a LAN or Tailscale address, not to `0.0.0.0`. Consider `--api-key`.
2. In Contralto, open Settings → AI server and enter `http://192.168.1.10:8091/v1`, the model name and the API key if
   you use one. Several addresses, separated by commas, are tried in order.
3. Use the connection test in the setup screens. It asks only for the list of models.

Download the model yourself and check its license. More detail: [server/README.md](server/README.md).

## Measurements

All on one Galaxy Z Fold6, and mostly on simple, harmless screens:

| What | Result | Source |
|---|---|---|
| Test commands that should work without a model | 23 of 24 | [docs/e2e-results.md](docs/e2e-results.md) |
| Time per such command, median | 0.48 s with rules, 0.41 s replayed | same |
| Everyday tasks with ChatGPT (`gpt-6.2-sol`), by voice, in the background | 9 of 10 finished: 7 at the first try, 2 after fixes made the same day. The Play Store task does not work with ChatGPT alone | see below |
| Time per such task | 3 to 30 s | same |
| One model step, median, with the server above | about 2.3 s | [server/README.md](server/README.md) |

The ten ChatGPT tasks were run on 2026-12-23, once or twice each, by the developer: look up the sunrise in Chrome, search
YouTube, read the screen timeout, the Android version and the free storage in Settings, search the Play Store, find cafés
in Google Maps, read the alarms, read tomorrow's calendar, look up a height on Wikipedia. "Finished" is what the app's log
says; the answers were not scored one by one. This is a small test, not a success rate you can expect.

See [reproducing the measurements](docs/e2e-results.md) for the test setup, commands, and what to record. The table summarizes development measurements from one device.

## Known weaknesses

- Multi-step tasks that depend on the model are unreliable. In the tests the model alone could not complete a sum on
  the calculator.
- It can copy a value wrongly from one app to another. By default, values are read aloud before they are used.
- Rules and app names were tuned on Samsung's One UI in Japanese. Expect more misses on other phones and languages.
- Background mode and window layouts use non-public Android interfaces and can break with a system update. Some apps
  do not draw correctly on the virtual display; Settings was black in some of the tests.
- An app that is already open on your screen (Google Maps, for example) cannot also be used in the background: close it first.
- ChatGPT is never shown the Play Store, because its purchase sheets are there. Without your own AI server or the
  on-phone model, tasks in the Play Store stop.
- Sign-in codes and news about money in notifications are recognised by their words. Unusual wording can get past that and is
  then read aloud.
- Most documents under `docs/` are development notes in Japanese.
- Contralto is not a certified assistive product.

## Layout of the repository

| Path | What |
|---|---|
| `app/` | the Android app |
| `core/` | rules, safety checks, model client and wake-word logic, in plain Kotlin |
| `server/` | AI server scripts, evaluation tools and a mock voice server |
| `prototype/` | the first adb-based prototype and the device test scripts |
| `docs/` | measurement procedures and interface descriptions |

## License

Apache License 2.0: [LICENSE](LICENSE). Parts adapted from ClosePaw are credited in [NOTICE](NOTICE). Libraries and the
bundled font are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Model weights are not included and have
their own licenses.
