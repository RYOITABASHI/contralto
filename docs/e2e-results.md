# Reproducing device measurements

The README reports development measurements from one Galaxy Z Fold6. Compare new runs using the same device, Android version, display mode, model, and image size. Report the configuration with the results.

## Build and prepare a test device

Build with JDK 17 and Android SDK Platform 36.

```sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
adb -s <test-device-serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

Use a dedicated test device with synthetic accounts and test data. Complete Contralto's setup and enable its accessibility service. Allow Shizuku if you plan to run commands on the virtual display. Copy `prototype/local.env.example` to `prototype/local.env` and set `ANDROID_SERIAL` and, for model tests, the AI server URL. Select the intended model in the app before testing.

## Replay a small set

```sh
python prototype/e2e_app.py tier0 --ids 2,3,21,22 --passes 2
python prototype/e2e_app.py brain --ids B1,B5 --reps 2 --edge 512 --tag smoke
```

The first run exercises opening apps, clock navigation, and calculator input. The second opens public example sites and asks for their titles. It can send visible screen content to the selected AI server. Use the `--bg` flag on the model run to compare a separate virtual-display run; report the two surfaces separately.

The runner writes JSONL under `prototype/runs/`. Report the pass count, median command time, and median time per model step. The files may contain screen text and must stay out of Git. These smoke commands are a subset of the historical benchmarks referenced by the README.

## Release smoke test

Install `releaseTest` alongside the debug build. Open the calculator, then use the release-test app's floating button to ask for an example page in Chrome. Check that the calculator stays on the physical screen. Repeat and tap the running indicator while the command is active. In `adb logcat -s contralto.metrics`, check for a background command with a virtual display ID and a separate `stopped` result. The log records command outcomes and timings without the spoken answer.
