plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.udprdp.common"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    defaultConfig {
        minSdk = if (providers.gradleProperty("legacyReceiver").orNull == "true") 26 else 29
        externalNativeBuild { cmake { arguments += if(project.providers.gradleProperty("codecProbe").orNull=="true") "-DUDPRDP_DIAGNOSTIC=ON" else "-DUDPRDP_DIAGNOSTIC=OFF" } }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    if (providers.gradleProperty("legacyReceiver").orNull == "true") {
        lint { checkOnly += "NewApi" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("androidx.core:core:1.15.0"); testImplementation("junit:junit:4.13.2") }
