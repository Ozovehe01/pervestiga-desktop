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

val shared = gradle.extra["shared"] as File

// The look is the phone's too: what of it has nothing of Android in it is built from there. ui/Desktop.kt has a computer's side.
sourceSets.main { kotlin.srcDir(shared.resolve("ui/src/main/kotlin")) }

dependencies {
    api(project(":core"))
    api(desktop.compose.desktop)
    implementation(desktop.compose.material3)
    implementation(desktop.pty4j)
    implementation(desktop.jlatexmath)
    implementation(desktop.jgit)
    implementation(libs.markdown.m3)
    runtimeOnly(desktop.slf4j.nop)
    // The checks every system goes through, run by each one's own tests on that system.
    testFixturesApi(libs.junit)
    testFixturesApi(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(compose.desktop.currentOs)
}

// What runs a cell and keeps its figures and tables is the phone's own, and so are the letters.
tasks.processResources {
    into("font") { from(shared.resolve("app/src/main/res/font")) { include("*.ttf") } }
    from(shared.resolve("app/pervestiga.properties"))
    into("python") { from(shared.resolve("app/src/main/python/pv_capture.py"), shared.resolve("engine/src/main/resources/linux/cell.py"), shared.resolve("engine/src/main/resources/linux/pv_lacking.py")) }
}

tasks.test {
    // Where the tests leave pictures of the screens, to be looked at: -Pshots=folder.
    providers.gradleProperty("shots").orNull?.let { systemProperty("shots", it); outputs.upToDateWhen { false } }
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
