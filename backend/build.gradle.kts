plugins {
    java
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

java {
    // Bytecode targets Java 21 regardless of the JDK running Gradle (see docs/DECISIONS.md).
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
    options.compilerArgs.add("-parameters")
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-security") // approved for milestone 6: admin login, CSRF
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    // MockWebServer plays OpenAI/Anthropic; the official SDK proves base-URL-only compatibility (SPEC.md, Testing).
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0") // same OkHttp line as openai-java
    testImplementation("com.openai:openai-java:4.112.0")
    testImplementation("com.anthropic:anthropic-java:3.17.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform {
        excludeTags("perf") // manual check, see perfTest
    }
    // Same as main(): run in UTC so results never depend on the developer's host time zone.
    systemProperty("user.timezone", "UTC")
}

// Manual: seeds 1M events and times the dashboard API (docs/DECISIONS.md, Milestone 6). Not run in CI.
tasks.register<Test>("perfTest") {
    description = "Seeds one million events and checks dashboard API latency"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform {
        includeTags("perf")
    }
    systemProperty("user.timezone", "UTC")
    System.getProperty("perf.events")?.let { systemProperty("perf.events", it) }
    maxHeapSize = "2g"
    testLogging {
        showStandardStreams = true
    }
    outputs.upToDateWhen { false }
}

springBoot {
    // build-info.properties feeds the version shown by GET /api/status. No timestamp, so builds stay cacheable.
    buildInfo {
        excludes = setOf("time")
    }
}

// The dashboard (frontend/, built with `npm run build` or by the Dockerfile's node stage) is served from the jar.
// When frontend/dist does not exist the jar simply has no UI; the API and proxy work either way.
tasks.processResources {
    from(rootProject.file("frontend/dist")) {
        into("static")
    }
}

tasks.bootJar {
    archiveFileName = "llm-cost-tracker.jar"
}

tasks.jar {
    enabled = false
}
