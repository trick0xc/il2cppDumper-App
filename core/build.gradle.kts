plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.tukaani:xz:1.9")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "4g"
    systemProperty("junit.jupiter.extensions.autodetection.enabled", "true")
    // Pasta com os arquivos reais do Free Fire para os testes byte a byte.
    (project.findProperty("il2cpp.fixtures") as String?)?.let { systemProperty("il2cpp.fixtures", it) }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
    }
}
