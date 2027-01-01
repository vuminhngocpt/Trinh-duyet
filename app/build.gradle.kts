plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val geckoVersion: String = providers.gradleProperty("geckoViewVersion")
    .orElse("133.0.20241125190000") // Thay bằng bản GeckoView có thật trên maven.mozilla.org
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
        vectorDrawables.useSupportLibrary = true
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
        val baseCode = android.defaultConfig.versionCode ?: 1
        variant.outputs.forEach { output ->
            val abiFilter = output.filters.find {
                it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI
            }?.identifier

            val computedCode = when (abiFilter) {
                "armeabi-v7a" -> baseCode * 10 + 1
                "arm64-v8a" -> baseCode * 10 + 2
                else -> baseCode
            }
            output.versionCode.set(computedCode)
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Dùng omni cho bản gọn/đa ABI phổ biến (hoặc đổi sang geckoview-<abi> nếu bản bạn chọn tách ABI)
    implementation("org.mozilla.geckoview:geckoview-omni:$geckoVersion")
}
