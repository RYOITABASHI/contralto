// Two small test apps with INVENTED mails and events, for trying the mail and calendar questions on a phone.
// A module of its own, debug only, never a dependency of :app: no release of Contralto can contain it.
//   ./gradlew :fakeapps:assembleMailDebug :fakeapps:assembleCalendarDebug
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.contralto.fake"
    compileSdk = 36
    defaultConfig {
        minSdk = 31
        targetSdk = 34 // plain Back handling (onBackPressed) and no forced edge-to-edge
        versionCode = 1
        versionName = "1"
    }
    flavorDimensions += "kind"
    productFlavors {
        create("mail") { dimension = "kind"; applicationId = "dev.contralto.fake.mail" }
        create("calendar") { dimension = "kind"; applicationId = "dev.contralto.fake.calendar" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    beforeVariants { v -> if (v.buildType != "debug") v.enable = false }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
