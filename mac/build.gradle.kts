import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Pervestiga for Mac: a disk image, built on the kind of Mac it is for (Apple silicon, Intel).
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(desktop.plugins.compose)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":app"))
    implementation(if (System.getProperty("os.arch") == "aarch64") compose.desktop.macos_arm64 else compose.desktop.macos_x64)
    testImplementation(testFixtures(project(":app")))
}

extra["uv"] = mapOf(
    "macos-arm64" to listOf(
        "https://files.pythonhosted.org/packages/03/31/eaf2a50ef5d8a1f82ba4f3563735f38f080ff3fdf34760e27a1df5d8a409/uv-0.13.13-py3-none-macosx_11_0_arm64.whl",
        "c2fb77e3002ee32e993f964a0f5edb2df289bf4e20ca0cc4f0b82e0668910c02",
    ),
    "macos-x64" to listOf(
        "https://files.pythonhosted.org/packages/78/83/c6b88cc34991debf977ef01787a00545eb7c3fc0cdbc173488e544aef401/uv-0.13.13-py3-none-macosx_10_12_x86_64.whl",
        "ee224b944845c4ce7cb87e89e46fd6df93f18535809166150ebf605a03ed1a1c",
    ),
)
extra["ruff"] = mapOf(
    "macos-x64" to listOf(
        "https://files.pythonhosted.org/packages/72/26/4b2edf31cfebe9605d8f6ed8f1d6f376d3a53d4c9a123e62661c64c440f0/ruff-0.17.3-py3-none-macosx_10_12_x86_64.whl",
        "e407b4a6852853a9a2cdce96963e94ad9775578bb44e7561a0f2829f3cc04b11",
    ),
    "macos-arm64" to listOf(
        "https://files.pythonhosted.org/packages/a2/7e/537aba4b7f54397a374d2f6a6fc93e9c8015e18553f31a4a7b7dbced48b5/ruff-0.17.3-py3-none-macosx_11_0_arm64.whl",
        "b75cc113b3aca388933d8296b667b1ac401a80317ea3074c9b0a66541199da29",
    ),
)
apply(from = rootProject.file("gradle/programs.gradle.kts"))

compose.desktop.application {
    mainClass = "app.pervestiga.desktop.MacKt"
    nativeDistributions {
        targetFormats(TargetFormat.Dmg)
        packageName = "Pervestiga"
        // A Mac takes no version that begins with 0.
        packageVersion = "1.0.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        vendor = "Pervestiga"
        modules("java.net.http", "java.management", "java.security.jgss", "java.sql") // Net.kt; the others are what git needs (jdeps says which)
        description = "A lab notebook on your own computer"
        @Suppress("UNCHECKED_CAST")
        appResourcesRootDir.set(extra["resources"] as Provider<Directory>)
        macOS { bundleID = "app.pervestiga.desktop" }
    }
}
