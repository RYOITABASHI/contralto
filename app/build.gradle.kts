import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Release signing from a git-ignored keystore.properties at the repository root (see keystore.properties.example).
// Without it the release APK is unsigned: the key is the owner's credential and never lives in the repository.
// Wake-word runtime behind a flag (docs/wakeword.md §5): ./gradlew -Pcontralto.wakeword.ort=true ... adds onnxruntime-android
// (arm64-v8a only, ~35 MB uncompressed .so). Without it the wake-word code builds against a stub that reports
// "runtime not built", and the APK is unchanged.
// (the old name -Pkoe.wakeword.ort=true is still accepted)
val wakeOrt: Boolean = ((findProperty("contralto.wakeword.ort") ?: findProperty("koe.wakeword.ort")) as String?)
    ?.toBoolean() ?: false

val releaseKeystore: Properties? = rootProject.file("keystore.properties").takeIf { it.isFile }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "dev.contralto.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.contralto.app"
        minSdk = 31
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
        buildConfigField("boolean", "WAKE_ORT", wakeOrt.toString())
        if (wakeOrt) ndk { abiFilters += "arm64-v8a" }
    }

    sourceSets["main"].java.srcDir(if (wakeOrt) "src/wakeOrt/java" else "src/wakeStub/java")

    signingConfigs {
        releaseKeystore?.let { p ->
            create("release") {
                storeFile = rootProject.file(p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8: shrink + optimize; keep rules for the AIDL callback, Shizuku, HiddenApiBypass, serialization,
            // OkHttp in proguard-rules.pro. Resources are not shrunk.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
        // For device tests of the minified build: release code and R8 rules, signed with the debug key, installed
        // side by side as dev.contralto.app.rtest (its own data, prefs and accessibility service; the owner's debug
        // install is untouched). Like release it has no adb DebugCommandReceiver. ./gradlew :app:assembleReleaseTest
        create("releaseTest") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".rtest"
            versionNameSuffix = "-rtest"
            matchingFallbacks += listOf("release")
        }
    }
    testOptions {
        // Orchestrator unit tests run on the JVM; android.util.Log returns defaults there.
        unitTests.isReturnDefaultValues = true
    }
    buildFeatures {
        aidl = true // IVirtualDisplayCallback stub for the Shizuku virtual display (bg package)
        buildConfig = true // BuildConfig.WAKE_ORT
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    // Background mode: virtual display created through Shizuku (shell uid). See dev.contralto.app.bg.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    // On-device wake word (opt-in build flag, see wakeOrt above). Apache-2.0 / MIT.
    if (wakeOrt) implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
}
