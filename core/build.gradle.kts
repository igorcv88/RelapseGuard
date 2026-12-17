plugins { kotlin("jvm"); id("io.gitlab.arturbosch.detekt") }
kotlin { jvmToolchain(21) }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}
tasks.withType<JavaCompile>().configureEach { options.release.set(17) }
java { targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    // Android provides org.json at runtime; JVM tests bring their own copy.
    compileOnly("org.json:json:20250517")
    // Assinatura v2 dos placeholders no aparelho (Apache-2.0).
    implementation("com.android.tools.build:apksig:8.11.1")
    testImplementation("org.json:json:20250517")
    testImplementation(kotlin("test-junit"))
}
tasks.test {
    systemProperty("relapseguard.catalog", rootProject.file("catalog/services.json").absolutePath)
    systemProperty("relapseguard.envelopeCases", rootProject.file("protocol/fixtures/v1/envelope-cases.json").absolutePath)
    inputs.file(rootProject.file("protocol/fixtures/v1/envelope-cases.json"))
    systemProperty("relapseguard.recoveryCases", rootProject.file("protocol/fixtures/v1/recovery-cases.json").absolutePath)
    systemProperty("relapseguard.syncCases", rootProject.file("protocol/fixtures/v1/sync-cases.json").absolutePath)
    inputs.file(rootProject.file("protocol/fixtures/v1/sync-cases.json"))
    inputs.file(rootProject.file("protocol/fixtures/v1/recovery-cases.json"))
    systemProperty("relapseguard.protocolCases", rootProject.file("protocol/fixtures/v1/cases.json").absolutePath)
    inputs.file(rootProject.file("protocol/fixtures/v1/cases.json"))
    systemProperty("relapseguard.template", rootProject.file("android/app/src/main/assets/placeholder-template.apk").absolutePath)
}
detekt { config.setFrom(rootProject.file("detekt.yml")); buildUponDefaultConfig = true }
