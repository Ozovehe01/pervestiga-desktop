// The app: everything that is the same on every system. What differs between them is asked of a Computer.
plugins {
    `java-library`
    `java-test-fixtures`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(desktop.plugins.compose)
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core"))
    api(desktop.compose.desktop)
    implementation(desktop.compose.material3)
    implementation(desktop.pty4j)
    runtimeOnly(desktop.slf4j.nop)
    // The checks every system goes through, run by each one's own tests on that system.
    testFixturesApi(libs.junit)
    testFixturesApi(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(compose.desktop.currentOs)
}

// What runs a cell and keeps its figures and tables is the phone's own.
tasks.processResources {
    val shared = gradle.extra["shared"] as File
    into("python") { from(shared.resolve("app/src/main/python/pv_capture.py"), shared.resolve("engine/src/main/resources/linux/cell.py")) }
}

tasks.test {
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
