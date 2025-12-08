plugins {
    kotlin("jvm")
    kotlin("plugin.serialization") version "1.9.0"
    id("com.github.johnrengelman.shadow") version "7.1.2"
    application
}

group = "com.example"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    val junitVersion = "5.10.2"

    testImplementation("org.junit.jupiter:junit-jupiter-api:$junitVersion")
    testImplementation("org.junit.jupiter:junit-jupiter-params:$junitVersion")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:$junitVersion")
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // --- Ktor ---
    implementation("io.ktor:ktor-server-core:3.1.2")
    implementation("io.ktor:ktor-server-netty:3.1.2")
    implementation("io.ktor:ktor-server-content-negotiation:3.1.2")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.1.2")

    // --- Kotlinx Serialization ---
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.0")

    // --- Exposed ORM ---
    implementation("org.jetbrains.exposed:exposed-core:0.61.0")
    implementation("org.jetbrains.exposed:exposed-dao:0.61.0")
    implementation("org.jetbrains.exposed:exposed-jdbc:0.61.0")

    // --- SQLite JDBC driver ---
    implementation("org.xerial:sqlite-jdbc:3.42.0.0")

    // --- BCrypt для хеширования паролей ---
    implementation("org.mindrot:jbcrypt:0.4")

    // --- Корутинные зависимости для Ktor ---
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")

    // --- Тесты ---
    testImplementation("org.jetbrains.kotlin:kotlin-test:1.9.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")

    implementation("org.slf4j:slf4j-simple:2.0.7")

    implementation("io.ktor:ktor-client-core:3.1.2")
    implementation("io.ktor:ktor-client-cio:3.1.2")
    implementation("io.ktor:ktor-client-content-negotiation:3.1.2")

    testImplementation("io.ktor:ktor-server-test-host:3.1.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test")

    // --- Micrometer (для метрик) + Prometheus registry ---
    implementation("io.ktor:ktor-server-metrics-micrometer:3.1.2")
    implementation("io.micrometer:micrometer-registry-prometheus:1.13.10")  // скажем, версия 1.13.10 актуальна на 2025

    // --- OpenTelemetry для Ktor (трассировка) ---
    implementation("io.opentelemetry.instrumentation:opentelemetry-ktor-3.0:2.18.1-alpha")
    // Возможно потребуются общие SDK зависимости, но opentelemetry-ktor-3.0 их подтягивает

    // OpenTelemetry SDK + auto‑configuration (обеспечивает AutoConfiguredOpenTelemetrySdk)
    implementation("io.opentelemetry:opentelemetry-sdk:1.57.0")  // примерная версия, выбери актуальную
    implementation("io.opentelemetry:opentelemetry-sdk-extension-autoconfigure:1.57.0")
    implementation("io.opentelemetry:opentelemetry-api:1.57.0")

    implementation("io.opentelemetry:opentelemetry-exporter-otlp:1.57.0")

    implementation("io.opentelemetry.semconv:opentelemetry-semconv:1.30.0")
}

tasks.test {
    useJUnitPlatform()
}
kotlin {
    jvmToolchain(19)
}

application {
    mainClass.set("auth.ApplicationKt")
}

tasks.shadowJar {
    manifest {
        attributes["Main-Class"] = application.mainClass.get()
    }
    archiveBaseName.set("auth-all")
    archiveClassifier.set("")  // или как предпочитаешь
}
