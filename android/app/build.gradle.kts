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
        versionCode = 1
        versionName = "0.1.0-b1"
    }
    // Chave estável opcional (segredos do repositório na CI). Sem ela, cada build de CI tem
    // outra assinatura e não atualiza a anterior. Nunca versionar a chave: um APK assinado com
    // ela herdaria a concessão de root do KernelSU.
    val keystore = System.getenv("RG_KEYSTORE_FILE")?.let(::file)?.takeIf { it.isFile }
    if (keystore != null) {
        signingConfigs.create("stable") {
            storeFile = keystore
            storePassword = System.getenv("RG_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("RG_KEY_ALIAS")
            keyPassword = System.getenv("RG_KEY_PASSWORD")
        }
        buildTypes.getByName("debug").signingConfig = signingConfigs.getByName("stable")
    }
    buildFeatures { compose = true }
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
}
detekt { config.setFrom(rootProject.file("detekt.yml")); buildUponDefaultConfig = true }
