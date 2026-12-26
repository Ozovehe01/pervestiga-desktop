# What a person meets with the installer: setting the app up, installing over one that is open, the app's own update, and removing it.
#   update.ps1 <an older installer> <its version> <the new installer> <its version> <folder for the pictures>
param([string]$Old, [string]$OldVersion, [string]$New, [string]$NewVersion, [string]$To)
$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force $To | Out-Null
. (Join-Path $PSScriptRoot "hand.ps1")
$app = Join-Path $env:LOCALAPPDATA "PervestigaApp\Pervestiga.exe"
$own = Join-Path $env:LOCALAPPDATA "Pervestiga"
$notes = Join-Path $env:USERPROFILE "Pervestiga"
$bad = 0
function Say($what, $well) { Write-Host "$(if ($well) { 'Yes' } else { 'NO' }): $what"; if (-not $well) { $script:bad++ } }
function Entry { @(Get-ItemProperty "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*", "HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*" -ErrorAction SilentlyContinue | Where-Object { $_.PSObject.Properties["DisplayName"] -and $_.DisplayName -eq "Pervestiga" }) }
function Version { (Entry | ForEach-Object { $_.DisplayVersion }) -join "," }
function Running { [bool](Get-Process Pervestiga -ErrorAction SilentlyContinue) }
function Shortcuts { @(Get-ChildItem (Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs"), ([Environment]::GetFolderPath("Desktop")) -Recurse -Filter "Pervestiga*.lnk" -ErrorAction SilentlyContinue) }
function Close-App { Get-Process Pervestiga -ErrorAction SilentlyContinue | ForEach-Object { [void]$_.CloseMainWindow() }; if (-not (Wait-For "The app closed" 30 { -not (Running) })) { $script:bad++; Get-Process Pervestiga -ErrorAction SilentlyContinue | Stop-Process -Force } }
function Set-Up($exe, [string[]]$how) {
    $log = Join-Path $env:RUNNER_TEMP "setup.txt"
    $p = Start-Process $exe -ArgumentList ($how + @("/l*v", $log)) -PassThru; $null = $p.Handle
    if ($how -notcontains "/qn") { Start-Sleep 6; Picture "$($script:step)-setting-up" }
    if (-not $p.WaitForExit(240000)) { Picture "$($script:step)-stuck"; $p.Kill(); Say "Setup ended" $false }
    elseif ($p.ExitCode -ne 0) { Get-Content $log -Tail 80; Say "Setup ended well, not with $($p.ExitCode)" $false }
    Select-String $log -Pattern "PvOpen|CloseApplications" | Select-Object -Last 8 | ForEach-Object { Write-Host "  $($_.Line)" }
}
function Remove-It {
    $e = Entry
    $p = Start-Process msiexec -ArgumentList "/x", $e[0].PSChildName, "/qn", "/norestart" -PassThru -Wait
    Say "It was removed ($($p.ExitCode))" ($p.ExitCode -eq 0)
    Say "It is no longer among the installed apps" ((Entry).Count -eq 0)
    Say "Its folder is gone" (-not (Test-Path (Split-Path $app)))
    Say "Its shortcuts are gone" ((Shortcuts).Count -eq 0)
    if (Test-Path (Split-Path $app)) { Get-ChildItem (Split-Path $app) -Recurse | Select-Object -First 20 | ForEach-Object { Write-Host "  $($_.FullName)" } }
}

# Windows' installer follows no link that a person made. An app that does the same can't use its Python (windows/guard.ps1).
function Free { @(Get-Process Pervestiga -ErrorAction SilentlyContinue | Where-Object { $f = [uint32]0; [void][Look.Hand]::GetProcessMitigationPolicy($_.Handle, 16, [ref]$f, [IntPtr]4); $f -band 1 }).Count -eq 0 }

# The app's record of each note: had it not known a folder again, it would have made another.
function Known { (Get-ChildItem "$own\notes" -Directory -ErrorAction SilentlyContinue | Sort-Object Name | ForEach-Object { $_.Name }) -join "," }

$step = "20"; Write-Host "`n== The app is removed, and the notes stay"
if (Running) { Close-App }
$known = Known
$before = @(Get-ChildItem $notes -Recurse -File -Force -ErrorAction SilentlyContinue).Count
Remove-It
$after = @(Get-ChildItem $notes -Recurse -File -Force -ErrorAction SilentlyContinue).Count
Say "The notes' $before files are all there ($after)" ($before -gt 0 -and $before -eq $after)

$step = "21"; Write-Host "`n== Setting it up opens it"
Set-Up $Old @()
$there = Front-App 40; Say "It opened by itself" $there
Say "It follows the links that a person made" (Free)
if (-not $there) { Open-App }
Say "It is $OldVersion ($(Version))" ((Version) -eq $OldVersion)
Say "It has its shortcuts" ((Shortcuts).Count -ge 2)
Start-Sleep 6 # it has looked through the folders
Say "It knows its notes again ($(Known))" ($known -and $known -eq (Known))
Picture "$step-opened"

$step = "22"; Write-Host "`n== A newer one is installed by hand while it is open"
$was = (Get-Process Pervestiga | Select-Object -First 1).Id
Set-Up $New @()
Say "It opened by itself" (Front-App 40)
Say "It follows the links that a person made" (Free)
Say "The one that was open closed" (-not (Get-Process -Id $was -ErrorAction SilentlyContinue))
if (Get-Process -Id $was -ErrorAction SilentlyContinue) { & jstack $was | Select-Object -First 150 }
Say "It is $NewVersion ($(Version))" ((Version) -eq $NewVersion)
Picture "$step-opened"
Close-App
Remove-It

Write-Host "`n== It updates itself"
Set-Up $Old @("/qn")
Start-Sleep 3
Say "Set up silently, it isn't opened" (-not (Running))
$out = Join-Path $env:RUNNER_TEMP "release"; New-Item -ItemType Directory -Force $out | Out-Null
function Release-It($exe, $version) {
    Copy-Item $exe (Join-Path $out "Pervestiga-Setup.exe") -Force
    "$((Get-FileHash $exe -Algorithm SHA256).Hash.ToLower())  Pervestiga-Setup.exe" | Set-Content (Join-Path $out "Pervestiga-Setup.exe.sha256")
    $version | Set-Content (Join-Path $out "version.txt")
}
function Restart-ToUpdate {
    $w = [Look.Hand]::Inside(); $was = (Get-Process Pervestiga | Select-Object -First 1).Id
    [Look.Hand]::Press($w.Left + 206, $w.Bottom - 20)
    Say "Restart closed it" (Wait-For "It closed" 30 { -not (Get-Process -Id $was -ErrorAction SilentlyContinue) })
}
$server = Start-Process python -ArgumentList "-m", "http.server", "8123", "--bind", "127.0.0.1", "--directory", $out -PassThru -WindowStyle Hidden
$env:JAVA_TOOL_OPTIONS = "-Dpervestiga.release=http://127.0.0.1:8123"
try {
    # One that can't be installed: the app is back as it was, and says so.
    Release-It (Join-Path $env:SystemRoot "System32\where.exe") "0.9.1"
    Open-App
    Say "The update was downloaded" (Wait-For "It is here" 60 { Test-Path "$own\updates\Pervestiga-0.9.1.exe" })
    Start-Sleep 2; Picture "23-ready"
    Restart-ToUpdate
    Say "What it was is open again" (Front-App 60)
    Say "It knows that the update failed" (Test-Path "$own\updates\failed.txt")
    Picture "24-failed"
    Close-App
    Remove-Item "$own\updates" -Recurse -Force
    # The new one.
    Release-It $New $NewVersion
    Open-App
    Say "The update was downloaded" (Wait-For "It is here" 60 { Test-Path "$own\updates\Pervestiga-$NewVersion.exe" })
    Start-Sleep 2; Picture "25-ready"
    Restart-ToUpdate
    Start-Sleep 4; Picture "26-installing"
    if (-not (Wait-For "The new version is installed" 180 { (Version) -eq $NewVersion })) { $bad++ }
    Say "It opened by itself" (Front-App 60)
Say "It follows the links that a person made" (Free)
    Start-Sleep 20 # past the time in which the helper would open one more
    Say "It opened once" (@(Get-Process Pervestiga | Where-Object { $_.MainWindowHandle -ne 0 }).Count -eq 1)
    Say "The installer was cleared away" (-not (Test-Path "$own\updates\Pervestiga-$NewVersion.exe"))
    Picture "27-updated"
    Get-Content "$own\updates\log.txt" -ErrorAction SilentlyContinue
    Close-App
} finally { $env:JAVA_TOOL_OPTIONS = $null; Stop-Process -Id $server.Id -Force -ErrorAction SilentlyContinue }
Remove-It
Write-Host "What the app still keeps in ${own}:"
Get-ChildItem $own -ErrorAction SilentlyContinue | ForEach-Object { Write-Host ("  {0,-14} {1:n1} MB" -f $_.Name, ((Get-ChildItem $_.FullName -Recurse -File -Force -ErrorAction SilentlyContinue | Measure-Object Length -Sum).Sum / 1MB)) }
Say "The notes are still there" (@(Get-ChildItem $notes -Recurse -File -Force -ErrorAction SilentlyContinue).Count -ge $before)
exit $bad
