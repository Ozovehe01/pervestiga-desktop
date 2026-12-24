plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(desktop.plugins.compose) apply false
}

// Outputs never go into the Android checkout.
project(":core") { layout.buildDirectory.set(rootProject.layout.projectDirectory.dir("build/core")) }
