# Contributing

Bug reports and pull requests are welcome, in English or Japanese.

**Reports.** Say which phone, Android version and language you use, what you said, what happened, and which AI answered
(none, your server, ChatGPT or the on-phone model). Remove names, messages and other private text from screenshots.

**Changes.**

- Prefer an improvement of the general loop (look, act, check) over a rule for one app or one phrase.
- Do not loosen the safety checks (`core/.../safety`, `EndpointGuard`, `OpenAiGuard`) without discussing it in an issue first.
- Add a test, and run `./gradlew :core:test :app:testDebugUnitTest`.
- Text that the user sees or hears needs Japanese, English and Simplified Chinese. See [docs/i18n.md](docs/i18n.md).
- No model files, keys, recordings or real screen contents in the repository.

Contributions are accepted under the [Apache License 2.0](LICENSE). Report security problems as described in
[SECURITY.md](SECURITY.md).
