plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.udprdp.receiver"
    compileSdk = 35
    defaultConfig {
        applicationId = if (providers.gradleProperty("legacyReceiver").orNull == "true") "com.udprdp.receiver.legacy" else "com.udprdp.receiver"
        manifestPlaceholders["receiverLabel"] = if (providers.gradleProperty("legacyReceiver").orNull == "true") "UDP-RDP Receiver Legacy" else "UDP-RDP Receiver"
        minSdk = if (providers.gradleProperty("legacyReceiver").orNull == "true") 26 else 29
        targetSdk = 35
        versionCode = providers.gradleProperty("versionCode").orElse("1").get().toInt()
        versionName = providers.gradleProperty("versionName").orElse("1.0.1").get()
    }
    // CI signs the unsigned APK with the permanent release certificate and lineage.
    buildTypes {
        debug { signingConfig = null }
        release { signingConfig = null; isMinifyEnabled = false }
    }
    if (providers.gradleProperty("legacyReceiver").orNull == "true") {
        lint { checkOnly += "NewApi" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation(project(":common")) }
