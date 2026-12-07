plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

val releaseKeystorePath: String? = System.getenv("TVGUARDIAN_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val releaseKeystorePassword: String? = System.getenv("TVGUARDIAN_KEYSTORE_PASSWORD")
val releaseKeyAlias: String? = System.getenv("TVGUARDIAN_KEY_ALIAS")
val releaseKeyPassword: String? = System.getenv("TVGUARDIAN_KEY_PASSWORD")
val useDebugSignForRelease: Boolean =
    System.getenv("TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE")?.equals("true", ignoreCase = true) == true
val licenseServerBaseUrl: String =
    System.getenv("TVGUARDIAN_LICENSE_API_URL")?.trim()?.trimEnd('/')?.takeIf { it.isNotBlank() }
        ?: "https://license.tvguardian.example"

android {
    namespace = "com.tvguardian.antiaddiction"
    compileSdk = 35

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.tvguardian.antiaddiction"
        minSdk = 21
        targetSdk = 35
        versionCode = 5
        versionName = "1.4.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "LICENSE_SERVER_BASE_URL", "\"$licenseServerBaseUrl\"")

        ndk {
            // Support both 32-bit domestic smart TVs (Haier/Xiaomi/Hisense/TCL) and 64-bit Android TV / Google TV.
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20")
                arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }

    signingConfigs {
        if (releaseKeystorePath != null &&
            file(releaseKeystorePath).exists() &&
            !releaseKeystorePassword.isNullOrBlank() &&
            !releaseKeyAlias.isNullOrBlank() &&
            !releaseKeyPassword.isNullOrBlank()
        ) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }

        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = when {
                signingConfigs.findByName("release") != null -> signingConfigs.getByName("release")
                useDebugSignForRelease -> signingConfigs.getByName("debug")
                else -> null
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    androidResources {
        // Keep MP3 and SQLite DB uncompressed in APK so AssetFileDescriptor works directly.
        noCompress += listOf("mp3", "db")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    lint {
        abortOnError = false
        warningsAsErrors = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.leanback)

    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
}
