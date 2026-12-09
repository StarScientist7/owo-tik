import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// release key lives OUTSIDE the repo: ~/.android-keys/owo-tik.properties
// (storeFile=..., storePassword=..., keyAlias=..., keyPassword=...)
val keyProps = Properties().apply {
    val f = file(System.getProperty("user.home") + "/.android-keys/owo-tik.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
android {
    namespace = "com.owo.tik"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.owo.tik"
        minSdk = 29
        targetSdk = 34
        versionCode = 13
        versionName = "2.1.1"
    }
    // one small APK per phone type; install the one matching `adb shell getprop ro.product.cpu.abi`
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a"); isUniversalApk = false } }
    // the yt-dlp library runs python/ffmpeg straight from the extracted native-lib folder
    packaging { jniLibs { useLegacyPackaging = true } }
    signingConfigs {
        if (keyProps.containsKey("storeFile")) create("release") {
            storeFile = file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        // test copy installs next to the real app (fresh data, built-in yt-dlp)
        debug { applicationIdSuffix = ".test"; versionNameSuffix = "-test" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
}
