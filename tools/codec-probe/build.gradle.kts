plugins { id("com.android.application") }
android {
    namespace = "com.udprdp.codecprobe"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.udprdp.codecprobe"
        minSdk = 29
        targetSdk = 34
        versionCode = 9
        versionName = "W01.1+W05-DIAG-GAME30-MATRIX"
    }
    signingConfigs {
        create("permanent") {
            storeFile = rootProject.file("signing/release-debug.jks")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes { debug { signingConfig = signingConfigs.getByName("permanent") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
