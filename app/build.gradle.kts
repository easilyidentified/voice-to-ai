import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    namespace = "com.easilyidentified.voicetoai"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.easilyidentified.voicetoai"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "0.4.1"
    }
    // Set in GRADLE_USER_HOME/gradle.properties. Without it, a release APK is built unsigned.
    val signing = providers.gradleProperty("voiceToAi.signing").orNull?.let { path ->
        val values = Properties().apply { file(path).inputStream().use(::load) }
        signingConfigs.create("release") {
            storeFile = file(values.getProperty("storeFile"))
            storePassword = values.getProperty("storePassword")
            keyAlias = values.getProperty("keyAlias")
            keyPassword = values.getProperty("storePassword") // PKCS12 has one password for both
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signing
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0") // FileProvider
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
