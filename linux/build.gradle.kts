import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Pervestiga for Linux: a package for Debian and Ubuntu, and a folder that runs on any other.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(desktop.plugins.compose)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":app"))
    implementation(if (System.getProperty("os.arch") == "aarch64") compose.desktop.linux_arm64 else compose.desktop.linux_x64)
    testImplementation(testFixtures(project(":app")))
}

extra["uv"] = mapOf(
    "linux-x64" to listOf(
        "https://files.pythonhosted.org/packages/98/42/8826fee580a06e9f8dff54ea832cd742f802f1d0e8e8472b3326b2b487ef/uv-0.13.13-py3-none-manylinux2014_x86_64.manylinux_2_17_x86_64.whl",
        "282acd989aab172885143c209d8ecf3b5cce1d38a8756f243567853039f26dde",
    ),
    "linux-arm64" to listOf(
        "https://files.pythonhosted.org/packages/c7/72/a2eb9945611e5ef0d04b6e61d7b5c54895998f7c0e3e4e120007720c1c8c/uv-0.13.13-py3-none-manylinux_2_28_aarch64.whl",
        "ce3efdfd8ad9db1fc1f4a091695b9c8ad39451d75e4e780dc41e9ef066a932f4",
    ),
)
extra["ruff"] = mapOf(
    "linux-x64" to listOf(
        "https://files.pythonhosted.org/packages/f0/20/fecedea2209f574ab92033b344e01a7f0c2dc76c6d6d19a14c9f8141173f/ruff-0.17.3-py3-none-manylinux_2_17_x86_64.manylinux2014_x86_64.whl",
        "7fa4b0f931cdbcb8a52044f370a3eb429fb42eb88807b0e800fcaa98dd42b24e",
    ),
    "linux-arm64" to listOf(
        "https://files.pythonhosted.org/packages/3d/66/283e39734f66c8a5ebaa93c22eb7b7515779a0b1d5a5c0ad20e05c0edb41/ruff-0.17.3-py3-none-manylinux_2_17_aarch64.manylinux2014_aarch64.whl",
        "ab5fa7ed5ce18554ea69d850ad162cbaa0c85fc47c08d83a569f806681c9a6ad",
    ),
)
apply(from = rootProject.file("gradle/programs.gradle.kts"))

tasks.test { environment("LC_ALL", "C.UTF-8") } // as Linux.kt has it on a system without a language

compose.desktop.application {
    mainClass = "app.pervestiga.desktop.LinuxKt"
    nativeDistributions {
        targetFormats(TargetFormat.Deb)
        packageName = "pervestiga"
        packageVersion = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        vendor = "Pervestiga"
        modules("java.net.http", "java.management", "java.security.jgss", "java.sql") // Net.kt; the others are what git needs (jdeps says which)
        description = "A lab notebook on your own computer"
        @Suppress("UNCHECKED_CAST")
        appResourcesRootDir.set(extra["resources"] as Provider<Directory>)
        linux {
            shortcut = true
            menuGroup = "Science"
            appCategory = "science"
        }
    }
}
