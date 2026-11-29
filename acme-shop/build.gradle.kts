import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.3.21"
    kotlin("plugin.serialization") version "2.3.21"
    application
}

group = "dev.mayday.demo"
version = "0.1.0"

repositories { mavenCentral() }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.postgresql:postgresql:42.7.14")

    testImplementation(kotlin("test"))
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.3"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:testcontainers-postgresql:2.0.5")
    // Mayday's classes (composite build, see settings.gradle.kts): the reader side of the history contract.
    testImplementation("dev.mayday:mayday")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Mayday builds no plain jar (only the boot jar): the tests take its compiled classes, which only its runtime
// variant offers, together with its runtime dependencies.
listOf(configurations.testCompileClasspath, configurations.testRuntimeClasspath).forEach { c ->
    c { attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.CLASSES))
    } }
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_21) } }

application {
    mainClass.set("acme.shop.MainKt")
    applicationName = "acme-shop"
}

tasks.test {
    useJUnitPlatform()
    // Mayday's resources (its schema migrations), which the classes variant leaves out.
    classpath += configurations.testRuntimeClasspath.get().incoming.artifactView {
        componentFilter { it is ProjectComponentIdentifier }
        attributes { attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.RESOURCES)) }
    }.files
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
