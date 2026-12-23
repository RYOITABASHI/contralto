# R8 rules for the Contralto release build (minify on). Android components declared in the manifest (activity,
# accessibility service, QS tile, Shizuku provider, receivers) are kept by AGP's generated rules.

# Contralto's own class names appear at runtime: metrics / loop signatures use action and outcome class names
# (a::class.simpleName), so names stay readable; unused code is still removed and optimized.
-keepnames class dev.contralto.** { *; }

# Background mode: the system calls back into this AIDL stub through Binder (descriptor + Stub must stay).
-keep class android.hardware.display.IVirtualDisplayCallback { *; }
-keep class android.hardware.display.IVirtualDisplayCallback$* { *; }

# Shizuku: ShizukuShell reflects on Shizuku.newProcess; the provider and binder classes are looked up by name.
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.**
-dontwarn moe.shizuku.**

# Hidden-API exemptions (used through Shizuku's shell process for the virtual display).
-keep class org.lsposed.hiddenapibypass.** { *; }

# kotlinx.serialization (the library ships rules; these cover Contralto's @Serializable classes in :core).
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod, RuntimeVisibleAnnotations
-keepclassmembers @kotlinx.serialization.Serializable class dev.contralto.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.contralto.**$$serializer { *; }
-keepclasseswithmembers class dev.contralto.** { kotlinx.serialization.KSerializer serializer(...); }

# OkHttp / Okio: optional TLS providers that are not on Android.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# onnxruntime (only in builds with -Pkoe.wakeword.ort=true): JNI looks Java classes up by name.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
