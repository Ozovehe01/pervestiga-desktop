import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream

// uv (https://github.com/astral-sh/uv, MIT or Apache 2.0) goes with the app: it gives each note its own Python,
// and gets Python itself on a computer that has none. Each system's build names its files, taken from PyPI and
// checked: extra["uv"] = mapOf("windows-x64" to listOf(address, sha256)).

abstract class FetchUv : DefaultTask() {
    @get:Input abstract val address: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputDirectory abstract val into: DirectoryProperty

    @TaskAction fun fetch() {
        val wheel = URI(address.get()).toURL().openStream().use { it.readBytes() }
        val sum = MessageDigest.getInstance("SHA-256").digest(wheel).joinToString("") { "%02x".format(it) }
        check(sum == sha256.get()) { "uv from ${address.get()} is not the file expected: $sum" }
        ZipInputStream(wheel.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: error("There is no uv in ${address.get()}")
                val name = e.name.substringAfterLast('/')
                if (".data/scripts/" !in e.name || (name != "uv" && name != "uv.exe")) continue
                into.get().asFile.resolve(name).apply { writeBytes(zip.readBytes()); setExecutable(true) }
                return
            }
        }
    }
}

@Suppress("UNCHECKED_CAST")
val files = extra["uv"] as Map<String, List<String>>
val resources = layout.buildDirectory.dir("resources-app")
val fetchUv = tasks.register("fetchUv") { description = "Gets uv for every kind of computer this system runs on." }
for ((kind, from) in files) {
    val one = tasks.register<FetchUv>("fetchUv-$kind") {
        address = from[0]
        sha256 = from[1]
        into = resources.map { it.dir(kind) }
    }
    fetchUv { dependsOn(one) }
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(fetchUv) }
extra["resources"] = resources

// The tests run the app as it is installed: with its uv, on the system they are for.
tasks.named<Test>("test") {
    dependsOn(fetchUv)
    val arch = if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"
    systemProperty("compose.application.resources.dir", resources.get().dir(files.keys.first { it.endsWith(arch) }).asFile.path)
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
