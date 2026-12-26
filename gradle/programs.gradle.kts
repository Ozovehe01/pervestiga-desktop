import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream

// The programs that go with the app. uv (https://github.com/astral-sh/uv, MIT or Apache 2.0) gives each note its own
// Python, and gets Python itself on a computer that has none; Ruff (https://github.com/astral-sh/ruff, MIT) checks and
// formats code, in the version the phone and the web have. Each system's build names their files, taken from PyPI and
// checked: extra["uv"] = mapOf("windows-x64" to listOf(address, sha256)).

abstract class FetchProgram : DefaultTask() {
    @get:Input abstract val address: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:Input abstract val program: Property<String>
    @get:OutputFile abstract val to: RegularFileProperty
    /** Its licences, which go where it goes. */
    @get:OutputDirectory abstract val licences: DirectoryProperty

    @TaskAction fun fetch() {
        val wheel = URI(address.get()).toURL().openStream().use { it.readBytes() }
        val sum = MessageDigest.getInstance("SHA-256").digest(wheel).joinToString("") { "%02x".format(it) }
        check(sum == sha256.get()) { "${program.get()} from ${address.get()} is not the file expected: $sum" }
        var found = false
        ZipInputStream(wheel.inputStream()).use { zip ->
            for (e in generateSequence { zip.nextEntry }) {
                val name = e.name.substringAfterLast('/')
                if (".dist-info/licenses/" in e.name && name.isNotEmpty()) licences.get().file(name).asFile.writeBytes(zip.readBytes())
                if (".data/scripts/" !in e.name || name != program.get()) continue
                to.get().asFile.apply { writeBytes(zip.readBytes()); setExecutable(true) }
                found = true
            }
        }
        check(found) { "There is no ${program.get()} in ${address.get()}" }
    }
}

val resources = layout.buildDirectory.dir("resources-app")
val fetchPrograms = tasks.register("fetchPrograms") { description = "Gets the programs that go with the app, for every kind of computer this system runs on." }
@Suppress("UNCHECKED_CAST")
val programs = listOf("uv", "ruff").associateWith { extra[it] as Map<String, List<String>> }
for ((name, files) in programs) for ((kind, from) in files) {
    val file = if (kind.startsWith("windows")) "$name.exe" else name
    val one = tasks.register<FetchProgram>("fetch-$name-$kind") {
        address = from[0]
        sha256 = from[1]
        program = file
        to = resources.map { it.file("$kind/$file") }
        licences = resources.map { it.dir("$kind/licences/$name") }
    }
    fetchPrograms { dependsOn(one) }
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(fetchPrograms) }
extra["resources"] = resources

// The tests run the app as it is installed: with its programs, on the system they are for.
tasks.named<Test>("test") {
    dependsOn(fetchPrograms)
    val arch = if (System.getProperty("os.arch") == "aarch64") "arm64" else "x64"
    systemProperty("compose.application.resources.dir", resources.get().dir(programs.getValue("uv").keys.first { it.endsWith(arch) }).asFile.path)
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
