plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val geckoVersion: String = providers.gradleProperty("geckoViewVersion")
    .orElse("REPLACE_WITH_GECKOVIEW_VERSION")
    .get()

android {
    namespace = "com.example.litebrowser"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.litebrowser"
        minSdk = 21
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .find { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier
            val baseCode = android.defaultConfig.versionCode ?: 1
            output.versionCode.set(
                when (abi) {
                    "armeabi-v7a" -> baseCode * 10 + 1
                    "arm64-v8a" -> baseCode * 10 + 2
                    else -> baseCode
                }
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Nếu bản GeckoView bạn chọn publish theo ABI:
    // implementation("org.mozilla.geckoview:geckoview-armeabi-v7a:$geckoVersion")
    // implementation("org.mozilla.geckoview:geckoview-arm64-v8a:$geckoVersion")

    // Hoặc dùng gói omni/release khớp với phiên bản có thật trên maven.mozilla.org:
    implementation("org.mozilla.geckoview:geckoview-omni:$geckoVersion")
}
