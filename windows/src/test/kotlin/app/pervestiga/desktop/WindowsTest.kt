package app.pervestiga.desktop

class WindowsTest : ComputerTest(Windows)

class WindowsAssistantTest : AssistantTest(Windows)

/** The same with the PowerShell that every Windows has, where the new one isn't installed. */
private object OldPowerShell : Computer by Windows {
    override fun command(text: String, work: java.io.File, typed: Boolean) = Windows.command(text, work, typed, "powershell.exe")
    override val shellName get() = "Windows PowerShell 5.1"
}

class OldPowerShellTest : ComputerTest(OldPowerShell)

class OldPowerShellAssistantTest : AssistantTest(OldPowerShell)
