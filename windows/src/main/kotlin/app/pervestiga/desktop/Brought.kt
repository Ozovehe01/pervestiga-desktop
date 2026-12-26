package app.pervestiga.desktop

import java.io.File

/**
 * Programs that people expect in a terminal and Windows doesn't come with: Node with npm, and git. Whoever has their own uses
 * it, as its folder comes first. For who hasn't, the name is there, and the first time it is used the program is got from who
 * makes it, for this app alone and without an administrator.
 */
internal class Brought(private val dir: File, private val arm: Boolean) {
    private class Program(val key: String, val said: String, val address: String, val sha256: String, /** The folder in the download that holds it. */ val root: String, /** Where its programs are in that. */ val bin: String, val names: Map<String, String>)

    private val node = "node-v24.22.3-win-" + if (arm) "arm64" else "x64"
    private val all = listOf(
        // The checksums are those their makers published.
        Program("node", "Node.js", "https://nodejs.org/dist/v24.22.3/$node.zip", if (arm) "b3cc74a295b39d4f273271e96f58c06dd2b35757ca12abec64c7d0598b434f14" else "e612af99f626ab415ea225af6bce5c971feb448cb5cae250bb1c3fa50c5f7d9f",
            node, "", mapOf("node" to "node.exe", "npm" to "npm.cmd", "npx" to "npx.cmd")),
        Program("git", "Git", GIT + if (arm) "arm64.zip" else "64-bit.zip", if (arm) GIT_ARM else GIT_X64, "", "cmd", mapOf("git" to "git.exe")),
    )
    private fun at(p: Program) = File(dir, p.key + "-" + p.sha256.take(12))

    /** Those with the programs that are here, then the one with the names of those that aren't. */
    fun folders(): List<String> {
        val names = File(dir, "names")
        runCatching {
            names.mkdirs()
            write(File(dir, "get.ps1"), GET)
            for (p in all) for ((name, file) in p.names) write(File(names, "$name.cmd"), """
                @echo off
                setlocal
                set "PSModulePath="
                set "PV_NAME=${p.said}"
                set "PV_FROM=${p.address}"
                set "PV_SUM=${p.sha256}"
                set "PV_ROOT=${p.root}"
                set "PV_TO=%~dp0..\${at(p).name}"
                if not exist "%PV_TO%\" powershell.exe -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%~dp0..\get.ps1" <nul
                endlocal
                if not exist "%~dp0..\${at(p).name}\" exit /b 1
                "%~dp0..\${at(p).name}\${if (p.bin.isEmpty()) "" else p.bin + "\\"}$file" %*
            """)
        }
        return all.map { File(at(it), it.bin).path } + names.path
    }
    private fun write(file: File, text: String) = text.trimIndent().trim().replace("\n", "\r\n").plus("\r\n").let { if (!file.isFile || file.readText() != it) file.writeText(it) }

    private companion object {
        const val GIT = "https://github.com/git-for-windows/git/releases/download/v2.56.1.windows.2/MinGit-2.56.1.2-"
        const val GIT_X64 = "e9a9cad9be796c049d2bf709aadb728d85615011675b8e0c67548bda66f30d28"
        const val GIT_ARM = "84ae1d8b39131a6ad363004a3681cc9fa7490ce8eb82bc4f956fa047a2701caf"
        /** Its words go beside the program's own output, not into it. npm keeps what is installed for everywhere where Node's own installer has it do so. */
        val GET = """
            ${'$'}ErrorActionPreference = 'Stop'
            ${'$'}to = [IO.Path]::GetFullPath(${'$'}env:PV_TO); ${'$'}part = "${'$'}to.${'$'}PID"; ${'$'}zip = "${'$'}part.zip"
            function Say(${'$'}text) { [Console]::Error.WriteLine(${'$'}text) }
            try {
                Say "Getting ${'$'}env:PV_NAME, the first time only."
                [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
                (New-Object Net.WebClient).DownloadFile(${'$'}env:PV_FROM, ${'$'}zip)
                ${'$'}s = [IO.File]::OpenRead(${'$'}zip); try { ${'$'}sum = [BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash(${'$'}s)).Replace('-', '').ToLower() } finally { ${'$'}s.Close() }
                if (${'$'}sum -ne ${'$'}env:PV_SUM) { throw 'The download was damaged. Try again.' }
                ${'$'}null = New-Item -ItemType Directory -Force ${'$'}part
                ${'$'}tar = "${'$'}env:SystemRoot\System32\tar.exe"
                if (Test-Path ${'$'}tar) { & ${'$'}tar -xf ${'$'}zip -C ${'$'}part; if (${'$'}LASTEXITCODE) { throw "It couldn't be unpacked." } }
                else { Add-Type -AssemblyName System.IO.Compression.FileSystem; [IO.Compression.ZipFile]::ExtractToDirectory(${'$'}zip, ${'$'}part) }
                ${'$'}from = if (${'$'}env:PV_ROOT) { "${'$'}part\${'$'}env:PV_ROOT" } else { ${'$'}part }
                if (Test-Path "${'$'}from\node_modules\npm") {
                    [IO.File]::WriteAllText("${'$'}from\node_modules\npm\npmrc", 'prefix=${'$'}{APPDATA}\npm')
                    Remove-Item "${'$'}from\*.ps1"
                }
                if (-not (Test-Path ${'$'}to)) { Move-Item ${'$'}from ${'$'}to }
            } catch { Say "${'$'}env:PV_NAME couldn't be got. ${'$'}(${'$'}_.Exception.Message)"; exit 1 }
            finally { Remove-Item ${'$'}zip, ${'$'}part -Recurse -Force -ErrorAction SilentlyContinue }
        """
    }
}
