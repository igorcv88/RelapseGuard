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
        // B07: mesmo package ID do alvo com versionCode longo maior que o do placeholder (versionCodeMajor=1):
        // a única barreira restante é o certificado. Controle positivo: instala sobre o alvo (mesma chave).
        create("highver") { dimension = "role"; applicationIdSuffix = ".target"; versionName = "lab-highver" }
        // B07: controle positivo do downgrade privilegiado (pm install -d) num app depurável da própria suíte.
        create("controlv2") { dimension = "role"; applicationIdSuffix = ".control"; versionCode = 2; versionName = "lab-2" }
        create("impostor") { dimension = "role"; applicationIdSuffix = ".target"; versionName = "relapseguard-placeholder" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
