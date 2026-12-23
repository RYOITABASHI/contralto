# P0 results: tier 0 (no model) on Galaxy Z Fold6

> koe was the app's name before Contralto (2026-12-18); the results below quote the old names as they were measured.

Measured 2026-12-17 over adb (Wi-Fi), SM-F956Q, Android 17 build, locale ja-JP, **unfolded** main display
1856x2160 @ density 464. 29 commands (24 that rules should solve, 5 that must fall through to the brain).
Raw per-command records: `prototype/runs/results.jsonl` (git-ignored). Reproduce: `python koe_p0.py run`, `python summarize.py`.

## Headline

| metric | value |
|---|---|
| tier 0 resolved (of 24 solvable) | **21 / 24 = 88%** (with the phone-specific alias tables in `koe_p0.py`) |
| resolved and the phone really ended in the expected state | 21 / 21 = **100%** (no wrong action taken) |
| same set, **without** alias tables (labels + kana/width folding only) | 15 / 24 = **63%** |
| first pass of this run, before alias-table fixes (see failure mode 1) | 17 / 24 = 71% correct, 3 resolved-but-wrong/unsound |
| must-fall-through commands that correctly returned "needs brain" | 5 / 5 |

Honest caveat: the set is small, harmless-app-only, and I wrote the alias table after seeing the labels, so 88% is an
upper bound for "commands a user would naturally say"; the 63% no-alias figure is the floor.

## Timing (ADB, not on-device)

| step | median | min-max | note |
|---|---|---|---|
| `uiautomator dump` (via `exec-out ... /dev/tty`) | **2256 ms** | 2117-3225 | constant ~2.2 s even on 35-node screens; dominated by uiautomator start-up + idle wait, not by size |
| foreground query (`dumpsys activity activities`) | ~115 ms | | |
| resolve (Python, 30-250 node trees) | **0.4 ms** | 0.06-1.45 | rules + fold + tree walk; trivially inside the 20 ms budget even in Python |
| action: `am start` / `input tap` / `keyevent` | 129 ms | 97-166 | ~67 ms of that is the adb shell round trip itself (`adb shell true` median 67 ms, wifi/Tailscale) |
| action: scroll (`input swipe`, 300 ms gesture) | 417 ms | 403-431 | includes the 300 ms swipe duration |
| ~1 MB/s `adb pull` (APK label extraction) | | | pulling 200+ APKs took ~30 min; not a runtime concern |

The 2.2 s dump is an ADB artefact; the AccessibilityService `getRootInActiveWindow` path is the thing P1 must measure.
What this shows is that tier 0 *logic* costs ~0.4 ms, so the whole 0.3 s budget is the executor and the screen read.

## Per-command results (final run)

| id | command | category | tier0 | ok | dump ms | resolve ms | action ms | note |
|---|---|---|---|---|---|---|---|---|
| 1 | 設定を開いて | launch | yes | yes | 2749 | 1.11 | 126 | |
| 2 | 時計開いて | launch | yes | yes | 2310 | 0.52 | 128 | |
| 3 | 電卓を起動して | launch | yes | yes | 2278 | 0.44 | 162 | |
| 4 | クロームを開いて | launch | yes | yes | 2192 | 0.43 | 129 | needs alias (label is "Chrome") |
| 5 | プレイストア開いて | launch | yes | yes | 2157 | 0.39 | 108 | needs alias (label "Google Play Store") |
| 6 | カメラ開いて | launch | yes | yes | 2280 | 0.42 | 97 | then Home, no photo |
| 7 | せっていを開いて | launch-fold | yes | yes | 2290 | 0.40 | 165 | needs alias (kanji label) |
| 8 | 設定アプリを開いて | launch-fold | yes | yes | 2204 | 0.37 | 134 | "アプリ" suffix stripped |
| 9 | Ｃｈｒｏｍｅを開いて | launch-fold | yes | yes | 2179 | 0.40 | 123 | full-width folded by NFKC |
| 10 | ユーチューブを開いて | launch-alias | yes | yes | 2246 | 0.38 | 136 | needs alias |
| 11 | 地図を開いて | launch-alias | yes | yes | 2234 | 0.58 | 166 | needs alias (label "Maps") |
| 12 | ファイルを開いて | launch-alias | yes | yes | 2437 | 0.40 | 143 | label マイファイル; works by unique substring |
| 13 | ホームに戻って | nav | yes | yes | 2384 | 0.19 | 134 | |
| 14 | 戻って | nav | yes | yes | 2181 | 0.06 | 129 | Back from a Settings sub-page left Settings entirely (two-pane layout), see device notes |
| 15 | 下にスクロール | scroll | yes | yes | 2195 | 0.07 | 431 | |
| 16 | 上にスクロール | scroll | yes | yes | 3225 | 0.06 | 403 | |
| 17 | ディスプレイを押して | tap | yes | yes | 2241 | 0.77 | 108 | non-clickable title text -> clickable ancestor |
| 18 | 「バッテリー」を開いて | tap | **no** | NO | 2288 | 0.65 | | item below the fold, not in the tree |
| 19 | サウンドとバイブをタップ | tap | yes | yes | 2200 | 0.27 | 130 | |
| 20 | 他のオプションを押して | tap | yes | yes | 2179 | 1.08 | 121 | see failure mode 6 (first attempt failed) |
| 21 | ストップウォッチをタップ | tap | **no** | NO | n/a | | | `uiautomator dump` fails on Clock main screen |
| 22 | 7を押して | tap-calc | yes | yes | 2117 | 0.19 | 116 | |
| 23 | プラスを押して | tap-calc | yes | yes | 2136 | 0.33 | 129 | key is labelled "+" / desc "足し算": needs spoken-symbol table |
| 24 | Learn moreを押して | tap-webview | **no** | NO | 2290 | 1.17 | | Chrome web node has bounds [0,0][0,0] |
| 25-29 | このページを要約して / 一番上の記事を開いて / Wi-Fiはオンになってる？ / 明日の天気を教えて / Chromeでexample.comを開いて | brain | no | yes | ~2300 | <1.5 | | all fell through (expected) |

Passed-test caveat: #14 and #19 were redesigned after run 1 (my expectations were wrong about this phone's Settings layout,
not a resolver fault); run 1 results are kept in `runs/results_run1.jsonl`.

## Failure modes (categorized)

1. **Label mismatch (the biggest one).** Spoken forms rarely equal the launcher label: クローム vs "Chrome", プレイストア vs
   "Google Play Store", ユーチューブ vs "YouTube", 地図 vs "Maps", せってい vs 設定. kana/width folding fixes only
   full-width and katakana/hiragana; it does not bridge kanji<->kana or katakana<->Latin. Without alias tables 6 of 24 launches fail.
   Alias entries must include the **written** kanji forms (my first alias list had only kana "ちず", so 地図 failed in run 1).
2. **Base-APK labels are not the launcher labels.** Google apps ship as split APKs; `aapt2 dump badging` on the base APK returns the
   English default ("Maps", "Messages", "Photos", "Calendar", "Drive", "Google Play Store"). The ja strings exist in
   `split_config.ja.apk` (メッセージ, フォト, カレンダー, ドライブ verified there). On device use `PackageManager.loadLabel`; on a PC prototype
   this is a trap. Maps/Play Store ja launcher labels were not verified.
3. **Target not in the tree (below the fold / virtualized lists).** 「バッテリー」 exists in Settings but is off-screen, so it is not in the
   dump. A tier-0 "scroll and re-check, up to N times" loop would solve it; today it falls to the brain.
4. **Symbol / icon-ish labels.** Calculator keys: text "+" with content-desc "足し算"; "−" 引き算, "×" 掛け算, "÷" 割り算, "=" 計算,
   "C" クリア, "." 小数点. Spoken プラス/たす/かける/イコール need a spoken-symbol table (`SCREEN_ALIASES` in `koe_p0.py`). Without it, #23 fails.
5. **Web content / zero bounds.** In Chrome the example.com "Learn more" node (clickable) reported bounds `[0,0][0,0]` (not laid out in the
   accessibility tree), so no tap point exists. WebView/Chrome content needs a screenshot/brain path, or scroll-into-view, or `performAction(CLICK)` rather than coordinates.
6. **Transient / stale windows.** After an earlier test left an overflow popup open, a fresh `SHOW_ALARMS` start returned a dump of only the
   popup window (8 nodes) and #20 found nothing (dump root = the *active window*, which was the popup). Fixed by pressing Back after the test.
   Resolver should treat "very few nodes / no match" as "retry after ~300 ms or consider all windows", not as a final miss.
7. **Screens that never go idle.** `uiautomator dump` returns "ERROR: could not get idle state" on the Clock app's main screen
   (`ClockPackage`; constantly animating). This is a uiautomator limitation; AccessibilityService does not wait for idle, so it should not
   occur on device, but the P1 snapshot must still cope with `rootInActiveWindow == null` and FLAG_SECURE.
8. **Ambiguity.** Not hit with the stock apps in the fixture set (two "カレンダー" apps, Samsung and Google, exist; no test spoke it). Three
   YouTube-like packages were present in this test (stock + two others); the alias maps ユーチューブ to the stock package directly.
   The resolver must return NeedsBrain (or ask) on equal-score matches instead of picking one; `match_app` does this.
9. **Contains-matching is both useful and dangerous.** ファイル -> マイファイル works by unique substring, but "設定" would also match
   a screen item "通知設定" if exact matching is skipped. Keep exact > alias > contains and require uniqueness at each tier.

## Recommendations for the resolver squad

- Port `fold()` (NFKC -> lower-case -> katakana-to-hiragana -> strip spaces/punctuation) and the tiered match order: exact label -> alias -> unique substring; ambiguous -> NeedsBrain.
- Ship an alias table keyed by **package** with written forms (kanji + kana + katakana + Latin): see `ALIASES` in `koe_p0.py` and
  `fixtures/apps.json`. Phone-specific entries needed here: Chrome (くろーむ, ぐーぐるくろーむ, ぶらうざ), Play Store (ぷれいすとあ, ぐーぐるぷれい),
  設定 (せってい), 時計 (とけい, あらーむ), 電卓 (でんたく, けいさんき, 計算機), カメラ, YouTube (ゆーちゅーぶ), Maps (ちず, 地図, まっぷ),
  マイファイル (ふぁいる), ギャラリー (がぞう, 写真, 画像), メッセージ (SMS), フォト. Generate extra aliases from `AppEntry.label` readings where possible.
- Ship a spoken-symbol / number table for screen taps (`SCREEN_ALIASES`): プラス/たす->+/足し算, マイナス/ひく, かける, わる, イコール, クリア, 0-9 in kana and kanji.
  Match against both `text` and `contentDescription`; on this phone the desc often carries the human name (足し算) while text is the glyph.
- Tap target = nearest clickable ancestor-or-self (title TextViews in Settings are not clickable; their row is). Verified for Settings rows.
- Add "scroll and retry" (bounded, 2-3 swipes of the largest scrollable node) before giving up on a `tap` that found no node; use direction-aware `Scroll` actions. "下にスクロール" = finger moves up.
- Treat zero-area bounds and `visibleToUser == false` as unusable (my `_vis`); for those, prefer `ClickNode` through the accessibility action, else NeedsBrain.
- Treat "no match with < ~15 nodes" as a probable transient state: re-snapshot once after ~300 ms before returning NeedsBrain.
- Fall-through phrases worked with a plain "no verb pattern / no target" rule; do not try to be clever about questions (…ってる？) or summaries.
- Verify launches by foreground package after ~1.5 s in tests; `am start` returned in ~130 ms but the window is not up yet.
- Resolution is cheap (0.4 ms in Python), so spend effort on correctness (ambiguity checks) rather than speed.

## Things that surprised me about this device

- **The home screen is a custom launcher** (a terminal-style app is the default HOME), not One UI Home. There is no stock home-screen fixture;
  `fixtures/home_custom_launcher.json` has the structure only, all text replaced by `[text]`. "ホームに戻って" is simply KEYCODE_HOME and was verified by the resolved HOME package.
- The phone is used **unfolded** (1856x2160, density override 464). Samsung Settings is then two-pane: the "top" screen's activity is
  reported as `.Settings$ConnectionsSettingsActivity` (the 接続 pane is pre-selected, so "接続をタップ" is a no-op), and Back from a sub-page can exit Settings.
  Fold/unfold changes screen structure, so recipe-cache signatures must include screen size.
- `uiautomator dump` takes a flat ~2.2 s, and fails outright on the Clock main screen.
- `am start -n 'pkg/Class$Inner'` needs quoting in the adb shell (YouTube's launcher activity is `Shell$HomeActivity`).
- Settings relaunch resumes the previous sub-page unless started with `-f 0x10008000` (CLEAR_TASK|NEW_TASK); tests do this in setup.
- Chrome's tab strip on the unfolded display exposes **every open tab title** as content-desc (dozens of tabs): a big privacy surface and a large noisy
  tree. Fixtures replace those with `[tab title]`. Each `example.com` VIEW intent in my setup opened a new tab (about 8 "Example Domain" tabs left in Chrome; harmless, close when convenient).
- Several Samsung/Google labels come only from split APKs (failure mode 2).

## Fixtures (`prototype/fixtures/`, scrubbed, ScreenSnapshot/UiNode field names, `capturedAtMs` = 0)

| file | content | scrubbing |
|---|---|---|
| `settings_top.json` | Settings top (activity `.Settings$ConnectionsSettingsActivity`), 90 nodes | account name -> `[account name]` |
| `settings_display.json` | Settings > ディスプレイ (`.SubSettings`), 73 nodes | brightness value |
| `clock_alarms.json` | Clock alarm list (`AlarmWidgetListActivity`), 104 nodes | all times/dates -> 07:00 / 1月1日 |
| `calculator.json` | Samsung Calculator, 35 nodes | none needed |
| `chrome_example_com.json` | Chrome tablet UI on example.com, 56 nodes | tab titles, account, tab count; tab strip cut to 7 |
| `home_custom_launcher.json` | the owner's custom launcher, structure only | every text replaced, package renamed `com.example.launcher`, resource ids nulled |
| `apps.json` | 27 `AppEntry` (system/Google/Samsung + Spotify/Zoom/OneDrive) with aliases | other installed apps dropped |

`make_fixtures.py` audits every string against a forbidden-pattern list before writing. Not available as fixtures: the Clock *main* tab screen (dump fails) and a stock home screen.
