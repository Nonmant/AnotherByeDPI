plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val telegramAdTag = providers.gradleProperty("telegramAdTag").orElse("").get()
require(telegramAdTag.isEmpty() || telegramAdTag.matches(Regex("[0-9a-fA-F]{32}"))) { "telegramAdTag must contain 32 hexadecimal characters" }
val telegramMiddleProxy = telegramAdTag.isNotEmpty() || providers.gradleProperty("telegramMiddleProxy").orElse("false").get().toBooleanStrict()
val galaxyStore = providers.gradleProperty("galaxyStore").orElse("false").get().toBooleanStrict()

android {
    namespace = "com.asterlike.zapret2ui"
    compileSdk = 34
    defaultConfig {
        applicationId = if (galaxyStore) "io.github.nonmant.anotherbyedpi" else "com.asterlike.zapret2ui"
        minSdk = 26
        targetSdk = 34
        versionCode = 107
        versionName = "1.4.0"
        buildConfigField("boolean", "TELEGRAM_MIDDLE_PROXY", telegramMiddleProxy.toString())
        buildConfigField("String", "TELEGRAM_AD_TAG", "\"$telegramAdTag\"")
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        // The DPI engine is an executable in the read-only native library directory.
        jniLibs { useLegacyPackaging = true }
    }
    if (galaxyStore) {
        require(!telegramMiddleProxy) { "The Galaxy Store build uses the local WebSocket proxy." }
        sourceSets.getByName("release").res.srcDir("src/galaxy/res")
    }
    splits {
        abi {
            isEnable = !galaxyStore
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = false
        }
    }
}

dependencies {
    implementation(files("libs/hev-socks5-tunnel-2.20.0-api26.aar"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Keep the existing secret store compatible with earlier installations.
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
