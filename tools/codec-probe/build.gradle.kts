plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.udprdp.codecprobe"
    compileSdk = 35
    buildFeatures { aidl = true }
    sourceSets.getByName("main") {
        java.srcDir(layout.buildDirectory.dir("generated/diagnosticSources"))
        aidl.srcDir(rootProject.file("sender/src/main/aidl"))
        res.srcDir(rootProject.file("receiver/src/main/res"))
    }
    defaultConfig {
        applicationId = "com.udprdp.codecprobe"
        minSdk = 29
        targetSdk = 34
        versionCode = 31
        versionName = "Diagnostics-31"
    }
    // CI signs the unsigned APK with the permanent release certificate and lineage.
    buildTypes { debug { signingConfig = null } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

 dependencies {
    implementation(project(":common"))
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
val prepareDiagnosticSources by tasks.registering(Exec::class) {
    val out=layout.buildDirectory.dir("generated/diagnosticSources")
    inputs.dir(rootProject.file("sender/src/main/kotlin"))
    inputs.dir(rootProject.file("receiver/src/main/kotlin"))
    inputs.file(rootProject.file("common/src/main/kotlin/com/udprdp/common/LtrRecovery.kt"))
    inputs.file(rootProject.file("common/src/main/kotlin/com/udprdp/common/AvcLtrHeaders.kt"))
    inputs.file("prepare_sources.py")
    inputs.file(rootProject.file("common/src/main/java/com/udprdp/codecprobe/GameStressView.java"))
    outputs.dir(out)
    commandLine("python3",file("prepare_sources.py").absolutePath,rootProject.projectDir.absolutePath,out.get().asFile.absolutePath)
}
tasks.named("preBuild").configure { dependsOn(prepareDiagnosticSources) }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { dependsOn(prepareDiagnosticSources) }
