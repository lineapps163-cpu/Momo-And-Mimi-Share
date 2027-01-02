plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseKeystorePath = System.getenv("ANDROID_KEYSTORE_FILE")
val releaseStorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("ANDROID_KEY_ALIAS")
val releaseKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseKeystorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
).all { !it.isNullOrBlank() }

android {
    namespace = "com.momoandmimi.share"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.momoandmimi.share"
        minSdk = 24
        targetSdk = 35
        versionCode = 8
        versionName = "1.0.0"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    val levelPlayAppKey = providers.gradleProperty("LEVELPLAY_APP_KEY")
        .orElse(providers.environmentVariable("LEVELPLAY_APP_KEY")).getOrElse("")
    val levelPlayBannerId = providers.gradleProperty("LEVELPLAY_BANNER_AD_UNIT_ID")
        .orElse(providers.environmentVariable("LEVELPLAY_BANNER_AD_UNIT_ID")).getOrElse("")
    val levelPlayInterstitialId = providers.gradleProperty("LEVELPLAY_INTERSTITIAL_AD_UNIT_ID")
        .orElse(providers.environmentVariable("LEVELPLAY_INTERSTITIAL_AD_UNIT_ID")).getOrElse("")
    fun buildConfigString(value: String) = "\\"" + value.replace("\\\\", "\\\\\\\\").replace("\\"", "\\\\"") + "\\""
    defaultConfig {
        buildConfigField("String", "LEVELPLAY_APP_KEY", buildConfigString(levelPlayAppKey))
        buildConfigField("String", "LEVELPLAY_BANNER_AD_UNIT_ID", buildConfigString(levelPlayBannerId))
        buildConfigField("String", "LEVELPLAY_INTERSTITIAL_AD_UNIT_ID", buildConfigString(levelPlayInterstitialId))
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    implementation("com.unity3d.ads-mediation:mediation-sdk:9.8.0")
    implementation("com.unity3d.ads-mediation:unityads-adapter:5.17.0")
    implementation("com.google.android.gms:play-services-appset:16.0.0")
    implementation("com.google.android.gms:play-services-ads-identifier:18.1.0")
    implementation("com.google.android.gms:play-services-basement:18.1.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
