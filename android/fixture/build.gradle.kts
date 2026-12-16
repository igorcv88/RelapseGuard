// Fixtures sintéticas para o harness físico: dois apps triviais e inofensivos, fora do catálogo.
// "target" é restringido nos testes; "control" verifica que instalações não relacionadas seguem livres.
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
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false }
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
