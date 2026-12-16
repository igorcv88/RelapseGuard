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
    testImplementation("org.json:json:20250517")
    testImplementation(kotlin("test-junit"))
}
tasks.test {
    systemProperty("relapseguard.catalog", rootProject.file("catalog/services.json").absolutePath)
}
detekt { config.setFrom(rootProject.file("detekt.yml")); buildUponDefaultConfig = true }
