package app.pervestiga.desktop

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The user's own shell on Mac and Linux, with the note's Python in use. The user's settings are read first, as in any
 * terminal, and the environment is put in use after them: many put a Python of their own first (conda, pyenv, Homebrew).
 */
class UnixShell(private val shell: String) {
    private val name = File(shell).name

    /** PATH as the user's shell has it once it has read their settings; null when it doesn't say within a few seconds. */
    fun path(): String? = runCatching {
        val p = ProcessBuilder(shell, "-l", "-i", "-c", "echo; echo \"$MARK\$PATH\"").redirectErrorStream(true).redirectInput(File("/dev/null")).start()
        val said = StringBuilder()
        val reader = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { said.appendLine(it) } } }.apply { isDaemon = true; start() }
        if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly()
        reader.join(500)
        // fish has a list there, with spaces.
        said.lines().lastOrNull { it.startsWith(MARK) }?.removePrefix(MARK)?.let { if (name == "fish") it.replace(' ', ':') else it }?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun start(environment: File?, work: File, login: Boolean): ShellStart {
        work.mkdirs()
        val activate = environment?.let { File(it, "bin/activate") }
        // One that isn't made yet is in use from when it is.
        val use = when {
            activate == null -> ""
            activate.isFile -> ". ${quoted(activate.path)}\n"
            else -> "export VIRTUAL_ENV=${quoted(environment.path)} PATH=${quoted(activate.parent)}:\"\$PATH\"\n"
        }
        return when (name) {
            "zsh" -> {
                // zsh reads its files from one folder ($ZDOTDIR). This one's read the user's, wherever they keep them, then ours.
                val theirs = quoted(System.getenv("ZDOTDIR") ?: System.getProperty("user.home"))
                val ours = quoted(work.path)
                for (f in listOf(".zshenv", ".zprofile", ".zshrc", ".zlogin")) {
                    val last = f == if (login) ".zlogin" else ".zshrc"
                    File(work, f).writeText(
                        "ZDOTDIR=$theirs\n[ -n \"\${PV_ZDOTDIR:-}\" ] && ZDOTDIR=\"\$PV_ZDOTDIR\"\n" +
                            "case \"\${HISTFILE:-}\" in $ours/*) HISTFILE=\"\$ZDOTDIR/.zsh_history\" ;; esac\n" +
                            "[ -f \"\$ZDOTDIR/$f\" ] && . \"\$ZDOTDIR/$f\"\n" +
                            if (last) "unset PV_ZDOTDIR\n$use" else "PV_ZDOTDIR=\"\$ZDOTDIR\" ZDOTDIR=$ours\n",
                    )
                }
                ShellStart(listOfNotNull(shell, "-l".takeIf { login }, "-i"), mapOf("ZDOTDIR" to work.path))
            }
            "bash" -> {
                val rc = File(work, "bashrc")
                rc.writeText(
                    (if (login) "[ -f /etc/profile ] && . /etc/profile\nfor f in ~/.bash_profile ~/.bash_login ~/.profile; do [ -f \"\$f\" ] && { . \"\$f\"; break; }; done\n"
                    else "[ -f /etc/bash.bashrc ] && . /etc/bash.bashrc\n[ -f ~/.bashrc ] && . ~/.bashrc\n") + use,
                )
                ShellStart(listOf(shell, "--rcfile", rc.path, "-i"))
            }
            "fish" -> ShellStart(listOfNotNull(shell, "-l".takeIf { login }, "-i") + if (activate == null) emptyList() else listOf("-C", if (activate.isFile) "source ${quoted(activate.path)}.fish" else "set -gx VIRTUAL_ENV ${quoted(environment.path)}; set -gx PATH ${quoted(activate.parent)} \$PATH"))
            // Any other: it has the environment from the start, and what the user's settings then do is theirs.
            else -> ShellStart(listOf(shell, "-i"), if (environment == null) emptyMap() else mapOf("VIRTUAL_ENV" to environment.path, "PATH" to File(environment, "bin").path + ":" + (path() ?: System.getenv("PATH").orEmpty())))
        }
    }

    private fun quoted(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private companion object { const val MARK = "PERVESTIGA_PATH=" }
}
