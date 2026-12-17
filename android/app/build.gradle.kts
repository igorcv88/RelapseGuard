plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.gitlab.arturbosch.detekt")
}
android {
    namespace = "io.github.igorcv88.relapseguard"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "io.github.igorcv88.relapseguard"
        // Usa SystemClock.currentNetworkTimeClock (API 33) como fonte de hora confiável.
        minSdk = 33
        targetSdk = 36
        versionCode = 5
        versionName = "0.4.0-lote2"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // O catálogo versionado é empacotado sem cópia manual.
    sourceSets["main"].assets.srcDir(rootProject.file("catalog"))
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
dependencies {
    implementation(project(":core"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3:1.3.2")
    // D05: cliente MQTT (Java puro, EPL-2.0/EDL-1.0).
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
}
detekt { config.setFrom(rootProject.file("detekt.yml")); buildUponDefaultConfig = true }
