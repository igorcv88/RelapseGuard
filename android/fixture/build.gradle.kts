// Fixtures sintéticas para o harness físico: dois apps triviais e inofensivos, fora do catálogo.
// "target" é restringido nos testes; "control" verifica que instalações não relacionadas seguem livres;
// "social" imita telas de perfil/busca com nomes sintéticos para o detector.
plugins {
    id("com.android.application")
    kotlin("android")
}
android {
    namespace = "io.github.igorcv88.relapseguard.lab"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "io.github.igorcv88.relapseguard.lab"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "lab-1"
    }
    flavorDimensions += "role"
    productFlavors {
        create("target") { dimension = "role"; applicationIdSuffix = ".target" }
        create("control") { dimension = "role"; applicationIdSuffix = ".control" }
        // Mesmo package ID do alvo e o marcador de versão do placeholder, mas outra assinatura:
        // o RelapseGuard deve tratá-lo como app real (suspender, nunca desinstalar).
        // Rede social sintética para o detector (C03): cabeçalho com usuário vindo do intent e campo de busca.
        create("social") { dimension = "role"; applicationIdSuffix = ".social" }
        create("impostor") { dimension = "role"; applicationIdSuffix = ".target"; versionName = "relapseguard-placeholder" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
