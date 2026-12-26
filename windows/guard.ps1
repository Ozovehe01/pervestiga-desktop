# The app as a person without an administrator's rights has it where links that a person made aren't followed (RedirectionGuard), as
# they aren't by an app that Windows' installer opened: --check runs a cell and a terminal there. Elsewhere in these tests the person
# is an administrator, whose links are always followed.
#   guard.ps1 <the app's folder>
param([string]$App)
$ErrorActionPreference = "Stop"
$at = "C:\pv-guard"; Remove-Item $at -Recurse -Force -ErrorAction SilentlyContinue
Copy-Item $App "$at\app" -Recurse
$word = "Pv-" + [guid]::NewGuid()
New-LocalUser pvperson -Password (ConvertTo-SecureString $word -AsPlainText -Force) | Out-Null
Add-LocalGroupMember -SID "S-1-5-32-545" -Member pvperson -ErrorAction SilentlyContinue
icacls $at /grant "pvperson:(OI)(CI)F" /T /Q | Out-Null
@'
# It starts with the administrator's folders in its environment; these are its own.
$env:USERPROFILE = [Environment]::GetFolderPath("UserProfile"); $env:USERNAME = "pvperson"; $env:HOMEPATH = $env:USERPROFILE.Substring(2)
$env:APPDATA = "$env:USERPROFILE\AppData\Roaming"; $env:LOCALAPPDATA = "$env:USERPROFILE\AppData\Local"; $env:TEMP = $env:TMP = "$env:LOCALAPPDATA\Temp"
$null = New-Item -ItemType Directory -Force $env:TEMP
Get-ChildItem env: | Where-Object { $_.Name -like "UV_*" -or $_.Name -like "JAVA_*" -or $_.Name -like "PSModulePath" } | ForEach-Object { Remove-Item "env:$($_.Name)" }
$env:UV_PYTHON_PREFERENCE = "only-managed" # no Python of the computer's own, as at most people's
$env:PATH = "$env:SystemRoot\System32;$env:SystemRoot;$env:SystemRoot\System32\WindowsPowerShell\v1.0"
Add-Type -Namespace Pv -Name Guard -MemberDefinition '[DllImport("kernel32.dll")] public static extern bool SetProcessMitigationPolicy(int policy, ref uint flags, System.IntPtr size);'
$f = [uint32]1; "Guarded: $([Pv.Guard]::SetProcessMitigationPolicy(16, [ref]$f, [IntPtr]4)), as $env:USERPROFILE"
$p = Start-Process "C:\pv-guard\app\Pervestiga.exe" -ArgumentList "--check", "C:\pv-guard\said.txt" -PassThru; $null = $p.Handle
if (-not $p.WaitForExit(240000)) { "It didn't end"; $p.Kill() }
"Ended with $($p.ExitCode)"
Set-Content C:\pv-guard\code.txt $p.ExitCode
'@ | Set-Content "$at\as.ps1"
$who = New-Object System.Management.Automation.PSCredential("pvperson", (ConvertTo-SecureString $word -AsPlainText -Force))
$p = Start-Process "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -ArgumentList "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "$at\as.ps1" -Credential $who -LoadUserProfile -WorkingDirectory $at -RedirectStandardOutput "$at\out.txt" -RedirectStandardError "$at\err.txt" -PassThru; $null = $p.Handle
if (-not $p.WaitForExit(300000)) { $p.Kill() }
Get-Content "$at\out.txt", "$at\err.txt", "$at\said.txt" -ErrorAction SilentlyContinue
$code = Get-Content "$at\code.txt" -ErrorAction SilentlyContinue
Remove-LocalUser pvperson
if ($code -ne "0") { exit 1 }
