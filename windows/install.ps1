# Installs the app as a person would: over the version that is out, if there is one, which it has to take the place of.
#   install.ps1 <the installer>
param([string]$New)
$ErrorActionPreference = "Stop"
$app = Join-Path $env:LOCALAPPDATA "Programs\Pervestiga\Pervestiga.exe"
function Install($exe) {
    $log = Join-Path $env:RUNNER_TEMP "install.txt"
    $p = Start-Process $exe -ArgumentList "/qn", "/l*v", $log -PassThru -Wait
    Write-Host "$exe ended with $($p.ExitCode)"
    if ($p.ExitCode -ne 0) { Get-Content $log -Tail 60 -ErrorAction SilentlyContinue; exit 1 }
}
$old = Join-Path $env:RUNNER_TEMP "Old-Setup.exe"
try { Invoke-WebRequest "https://github.com/$env:GITHUB_REPOSITORY/releases/download/windows/Pervestiga-Setup.exe" -OutFile $old } catch { Write-Host "No version is out yet: $($_.Exception.Message)" }
if (Test-Path $old) { Install $old }
Install $New
$there = @(Get-ItemProperty "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*", "HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*" -ErrorAction SilentlyContinue | Where-Object { $_.PSObject.Properties["DisplayName"] -and $_.DisplayName -eq "Pervestiga" })
$there | ForEach-Object { Write-Host "Installed: $($_.DisplayName) $($_.DisplayVersion)" }
Get-ChildItem (Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs") -Recurse -Filter "Pervestiga*" | ForEach-Object { Write-Host $_.FullName }
if (-not (Test-Path $app)) {
    Write-Host "It isn't at $app, but at:"
    Get-ChildItem $env:LOCALAPPDATA, $env:ProgramFiles -Recurse -Depth 4 -Filter "Pervestiga.exe" -ErrorAction SilentlyContinue | ForEach-Object { Write-Host $_.FullName }
    exit 1
}
if ($there.Count -ne 1) { Write-Host "It should be there once, not $($there.Count) times."; exit 1 }
