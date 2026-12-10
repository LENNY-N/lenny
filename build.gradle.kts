import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.SecureRandom
import java.util.Base64

plugins {
    kotlin("jvm") version "2.3.21"
    kotlin("plugin.spring") version "2.3.21"
    kotlin("plugin.jpa") version "2.3.21"
    id("org.springframework.boot") version "4.1.2"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.skilledservices"
version = "0.1.0-SNAPSHOT"

// Keep the OTel family aligned while fixing crafted-tracestate CPU exhaustion (GHSA-ccrj-gw8r-854m).
extra["opentelemetry.version"] = "1.67.0"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    constraints {
        implementation("com.google.guava:guava:33.7.2-jre") {
            because("GHSA-xxph-c9ww-hj94 fixes unbounded allocation during collection deserialization")
        }
    }
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-authorization-server")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("com.google.firebase:firebase-admin:9.11.0")
    implementation(platform("org.springdoc:springdoc-openapi-bom:3.2.0"))
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui")
    implementation(platform("org.springframework.ai:spring-ai-bom:2.0.2"))
    implementation("org.springframework.ai:spring-ai-starter-model-openai")
    implementation(platform("software.amazon.awssdk:bom:2.59.0"))
    implementation("software.amazon.awssdk:s3")
    implementation("software.amazon.awssdk:url-connection-client")

    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
        javaParameters = true
    }
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

tasks.withType<Test> {
    useJUnitPlatform()
    // Integration suites use distinct disposable databases; retaining 32 contexts exhausts
    // the test worker heap and turns ordinary HTTP checks into unrelated timeouts.
    systemProperty("spring.test.context.cache.maxSize", "4")
    val ephemeralSecret = ByteArray(48).also(SecureRandom()::nextBytes)
    systemProperty("platform.security.jwt-secret-base64", Base64.getEncoder().encodeToString(ephemeralSecret))
    val ephemeralMessageKey = ByteArray(32).also(SecureRandom()::nextBytes)
    systemProperty("platform.messaging.encryption-key-base64", Base64.getEncoder().encodeToString(ephemeralMessageKey))
}
