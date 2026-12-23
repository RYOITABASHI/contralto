# Building a release candidate

Run the tests and build the minified release APK with JDK 17 and Android SDK Platform 36. Use `gradlew.bat` on Windows.

```sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleRelease
AAPT2="$ANDROID_HOME/build-tools/35.0.0/aapt2" sh scripts/release-check.sh
```

Use the `releaseTest` build for [device smoke tests](e2e-results.md#release-smoke-test).

## Signing and distribution

The release build is unsigned until a maintainer supplies `keystore.properties`. See [keystore.properties.example](../keystore.properties.example). Keep the keystore and its credentials outside the public source tree, and use the same release key for updates to existing installs.

After signing, verify the APK with Android SDK Build Tools `apksigner`. Record the APK's SHA-256 checksum alongside the exact version that was built. Review the source snapshot, third-party notices, and data disclosures in the README before publishing a release. Choose the publishing channel and version before creating the release tag.
