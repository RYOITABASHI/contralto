# Third-party notices

Contralto itself is licensed under the Apache License 2.0 (`LICENSE`). Material from ClosePaw is credited in `NOTICE`.
This file lists what else ships inside the Contralto APK, and what Contralto uses without shipping it.

## Libraries in the APK

The release runtime classpath of `:app` (and `:core`), with the license each artifact declares in its POM.
Regenerate with `python scripts/third_party.py` (needs `ANDROID_HOME` and a prior build) whenever dependencies change.

| Artifact | Version | License (from its POM) | Project |
|---|---|---|---|
| `androidx.annotation:annotation` | 1.6.0 | The Apache Software License, Version 2.0 | https://developer.android.com/jetpack/androidx/releases/annotation#1.6.0 |
| `androidx.annotation:annotation-experimental` | 1.3.0 | The Apache Software License, Version 2.0 | https://developer.android.com/jetpack/androidx/releases/annotation#1.3.0 |
| `androidx.annotation:annotation-jvm` | 1.6.0 | The Apache Software License, Version 2.0 | https://developer.android.com/jetpack/androidx/releases/annotation#1.6.0 |
| `androidx.arch.core:core-common` | 2.1.0 | The Apache Software License, Version 2.0 | https://developer.android.com/topic/libraries/architecture/index.html |
| `androidx.arch.core:core-runtime` | 2.1.0 | The Apache Software License, Version 2.0 | https://developer.android.com/topic/libraries/architecture/index.html |
| `androidx.collection:collection` | 1.0.0 | The Apache Software License, Version 2.0 | http://developer.android.com/tools/extras/support-library.html |
| `androidx.concurrent:concurrent-futures` | 1.0.0 | The Apache Software License, Version 2.0 | https://developer.android.com/topic/libraries/architecture/index.html |
| `androidx.core:core` | 1.12.0 | The Apache Software License, Version 2.0 | https://developer.android.com/jetpack/androidx/releases/core#1.12.0 |
| `androidx.core:core-ktx` | 1.12.0 | The Apache Software License, Version 2.0 | https://developer.android.com/jetpack/androidx/releases/core#1.12.0 |
| `androidx.interpolator:interpolator` | 1.0.0 | The Apache Software License, Version 2.0 | http://developer.android.com/tools/extras/support-library.html |
| `androidx.lifecycle:lifecycle-common` | 2.3.1 | The Apache Software License, Version 2.0 | https://developer.android.com/jetpack/androidx/releases/lifecycle#2.3.1 |
| `androidx.lifecycle:lifecycle-runtime` | 2.3.1 | The Apache Software License, Version 2.0 | https://developer.android.com/jetpack/androidx/releases/lifecycle#2.3.1 |
| `androidx.versionedparcelable:versionedparcelable` | 1.1.1 | The Apache Software License, Version 2.0 | http://developer.android.com/tools/extras/support-library.html |
| `com.google.guava:listenablefuture` | 1.0 | The Apache Software License, Version 2.0 | https://github.com/google/guava |
| `com.squareup.okhttp3:okhttp` | 4.12.0 | The Apache Software License, Version 2.0 | https://square.github.io/okhttp/ |
| `com.squareup.okio:okio` | 3.6.0 | The Apache Software License, Version 2.0 | https://github.com/square/okio/ |
| `com.squareup.okio:okio-jvm` | 3.6.0 | The Apache Software License, Version 2.0 | https://github.com/square/okio/ |
| `dev.rikka.shizuku:aidl` | 13.1.5 | MIT License | https://github.com/RikkaApps/Shizuku-API |
| `dev.rikka.shizuku:api` | 13.1.5 | MIT License | https://github.com/RikkaApps/Shizuku-API |
| `dev.rikka.shizuku:provider` | 13.1.5 | MIT License | https://github.com/RikkaApps/Shizuku-API |
| `dev.rikka.shizuku:shared` | 13.1.5 | MIT License | https://github.com/RikkaApps/Shizuku-API |
| `org.jetbrains:annotations` | 23.0.0 | The Apache Software License, Version 2.0 | https://github.com/JetBrains/java-annotations |
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.3.0 | Apache-2.0 | https://kotlinlang.org/ |
| `org.jetbrains.kotlin:kotlin-stdlib-common` | 2.3.0 | Apache-2.0 | https://kotlinlang.org/ |
| `org.jetbrains.kotlin:kotlin-stdlib-jdk7` | 1.9.10 | The Apache License, Version 2.0 | https://kotlinlang.org/ |
| `org.jetbrains.kotlin:kotlin-stdlib-jdk8` | 1.9.10 | The Apache License, Version 2.0 | https://kotlinlang.org/ |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.9.0 | The Apache Software License, Version 2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | 1.9.0 | The Apache Software License, Version 2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm` | 1.9.0 | The Apache Software License, Version 2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| `org.jetbrains.kotlinx:kotlinx-serialization-core` | 1.7.3 | The Apache Software License, Version 2.0 | https://github.com/Kotlin/kotlinx.serialization |
| `org.jetbrains.kotlinx:kotlinx-serialization-core-jvm` | 1.7.3 | The Apache Software License, Version 2.0 | https://github.com/Kotlin/kotlinx.serialization |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | 1.7.3 | The Apache Software License, Version 2.0 | https://github.com/Kotlin/kotlinx.serialization |
| `org.jetbrains.kotlinx:kotlinx-serialization-json-jvm` | 1.7.3 | The Apache Software License, Version 2.0 | https://github.com/Kotlin/kotlinx.serialization |
| `org.lsposed.hiddenapibypass:hiddenapibypass` | 6.1 | The Apache Software License, Version 2.0 | https://github.com/LSPosed/AndroidHiddenApiBypass |

Also in the APK:

| Component | License | Where |
|---|---|---|
| Cormorant Garamond SemiBold (font, Copyright 2015 the Cormorant Project Authors) | SIL Open Font License 1.1 | `app/src/main/assets/fonts/`, license text in `app/src/main/assets/licenses/OFL-CormorantGaramond.txt` |
| `com.microsoft.onnxruntime:onnxruntime-android` 1.32.0 | MIT | only in builds made with `-Pcontralto.wakeword.ort=true`; the default build does not contain it |

Notes for redistribution (the APK is a redistribution of these libraries):

- **Apache-2.0** artifacts: the license text is `LICENSE` in this repository. Where an artifact carries its own
  `NOTICE` file, that notice must be reproduced in the app's "open source licenses" screen or alongside the APK.
- **MIT** (Shizuku-API, `dev.rikka.shizuku:*`): the copyright and permission notice, copied from
  https://github.com/RikkaApps/Shizuku-API (`LICENSE`), is in `app/src/main/assets/licenses/MIT-Shizuku-API.txt`.
- The app shows these texts, `LICENSE` and `NOTICE` under Settings → Open source licenses.
- **OkHttp** bundles the Public Suffix List (`publicsuffixes.gz`), which is under the Mozilla Public License 2.0
  (data, unmodified). Its source is https://publicsuffix.org/list/.
- `*-bom` artifacts only align versions and contain no code; they are left out of the table.
- Build-time only (not in the APK): the Android Gradle Plugin, the Kotlin compiler and serialization plugin, R8,
  JUnit / kotlin-test / kotlinx-coroutines-test, the Gradle wrapper (`gradle/wrapper/gradle-wrapper.jar`, Apache-2.0).

## Not shipped (downloaded or installed by the owner)

| Component | License | How Contralto uses it |
|---|---|---|
| Shizuku (the app) | Apache-2.0 | Optional; installed by the owner from its own release. Contralto only talks to it through Shizuku-API. |
| llama.cpp / llama-server | MIT | Runs the AI server or an on-device server; started by the owner. Not in the APK or this repository. |
| Qwen3-VL-8B/4B-Instruct (GGUF) | Apache-2.0 | Model weights on the AI server; downloaded by the owner. |
| microsoft/Sico-GUI-4B | MIT (base Qwen3.5-4B: check its model card) | Candidate on-device model; downloaded by the owner. |

Model weights are never committed or bundled (`*.gguf` is git-ignored). If Contralto ever downloads a model itself, the
download screen must show the model's license and link before downloading.
