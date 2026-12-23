#!/bin/sh
# Sanity check of a minified release build (run after ./gradlew :app:assembleRelease, or :app:assembleReleaseTest
# with the argument releaseTest).
#  - the manifest's components and the classes found by name / reflection / Binder survived R8 under their own names;
#  - the debug-only adb receiver is not in the release APK;
#  - the package is dev.contralto.app (releaseTest: dev.contralto.app.rtest).
# Env: AAPT2 (default: aapt2 on PATH). Exit 1 on any failure.
cd "$(dirname "$0")/.." || exit 1
V=${1:-release}
APK=$(ls app/build/outputs/apk/$V/app-*.apk 2>/dev/null | head -1)
MAP=app/build/outputs/mapping/$V/mapping.txt
AAPT2=${AAPT2:-aapt2}
[ -f "$APK" ] && [ -f "$MAP" ] || { echo "no release APK / mapping: run ./gradlew :app:assemble<Variant> first" >&2; exit 1; }
fail=0
for c in dev.contralto.app.ContraltoAccessibilityService dev.contralto.app.ContraltoTileService dev.contralto.app.MainActivity \
         android.hardware.display.IVirtualDisplayCallback 'android.hardware.display.IVirtualDisplayCallback$Stub' \
         rikka.shizuku.Shizuku rikka.shizuku.ShizukuProvider org.lsposed.hiddenapibypass.HiddenApiBypass \
         'dev.contralto.core.Action$Swipe$$serializer'; do
  grep -qF "$c -> $c:" "$MAP" && echo "kept   $c" || { echo "LOST   $c" >&2; fail=1; }
done
grep -A400 -F "rikka.shizuku.Shizuku -> rikka.shizuku.Shizuku:" "$MAP" | grep -q " -> newProcess$" \
  && echo "kept   Shizuku.newProcess (reflection)" || { echo "LOST   Shizuku.newProcess" >&2; fail=1; }
if grep -qF "dev.contralto.app.DebugCommandReceiver" "$MAP" || "$AAPT2" dump xmltree --file AndroidManifest.xml "$APK" | grep -q "DebugCommandReceiver"; then
  echo "FOUND  DebugCommandReceiver in the release build" >&2; fail=1
else echo "absent DebugCommandReceiver"; fi
PKG=dev.contralto.app; [ "$V" = releaseTest ] && PKG=$PKG.rtest
"$AAPT2" dump packagename "$APK" | tr -d "\r" | grep -qx "$PKG" && echo "package $PKG" || { echo "WRONG  package (want $PKG)" >&2; fail=1; }
exit $fail
