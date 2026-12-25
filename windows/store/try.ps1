# Installs the Store's package as the Store does, tries the app in it, and removes it. The package is signed for that with a
# certificate of the moment.
#   try.ps1 <the package> <folder for the pictures>
param([string]$Package, [string]$To)
$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force $To | Out-Null
$id = Get-Content (Join-Path $PSScriptRoot "identity.json") -Raw | ConvertFrom-Json
$kit = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\10.*\x64\signtool.exe" | Sort-Object { [version]$_.Directory.Parent.Name } | Select-Object -Last 1
$signed = Join-Path $env:RUNNER_TEMP "signed.msix"; Copy-Item $Package $signed -Force
$c = New-SelfSignedCertificate -Type Custom -Subject $id.publisher -KeyUsage DigitalSignature -CertStoreLocation Cert:\CurrentUser\My -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3", "2.5.29.19={text}")
$cer = Join-Path $env:RUNNER_TEMP "try.cer"; Export-Certificate -Cert $c -FilePath $cer | Out-Null
Import-Certificate -FilePath $cer -CertStoreLocation Cert:\LocalMachine\TrustedPeople | Out-Null
& $kit.FullName sign /fd SHA256 /sha1 $c.Thumbprint $signed; if ($LASTEXITCODE) { throw "It wasn't signed" }
Import-Module Appx -UseWindowsPowerShell -WarningAction SilentlyContinue
$bad = 0
function Say($what, $well) { Write-Host "$(if ($well) { 'Yes' } else { 'NO' }): $what"; if (-not $well) { $script:bad++ } }

Add-AppxPackage $signed
$p = Get-AppxPackage $id.name
Write-Host "Installed: $($p.PackageFullName) in $($p.InstallLocation)"
$own = Join-Path $env:LOCALAPPDATA "Packages\$($p.PackageFamilyName)\LocalState\Pervestiga"

# Whether a cell, a terminal and a command work, from inside the package. The window that looks after it closes at once: the file tells.
$check = Join-Path $env:RUNNER_TEMP "store-check.txt"; Remove-Item $check -ErrorAction SilentlyContinue
Invoke-CommandInDesktopPackage -PackageFamilyName $p.PackageFamilyName -AppId Pervestiga -Command (Join-Path $p.InstallLocation "Pervestiga.exe") -Args "--check $check"
foreach ($n in 1..180) { if ((Test-Path $check) -and (Get-Item $check).Length) { break }; Start-Sleep 1 }
Start-Sleep 1
$said = Get-Content $check -Raw -ErrorAction SilentlyContinue; Write-Host $said
Say "Its cells, terminal and commands work" ($said -match "Everything works\.")

# As a person uses it.
& (Join-Path (Split-Path $PSScriptRoot) "look.ps1") "shell:AppsFolder\$($p.PackageFamilyName)!Pervestiga" $To $own
Say "It can be used" ($LASTEXITCODE -eq 0)
Say "It keeps its records in its own folder" (Test-Path (Join-Path $own "settings.json"))
Get-ChildItem $own, (Join-Path $env:LOCALAPPDATA "Packages\$($p.PackageFamilyName)\LocalCache") -Recurse -Depth 2 -ErrorAction SilentlyContinue | Select-Object -First 40 | ForEach-Object { Write-Host "  $($_.FullName)" }

$notes = Join-Path $env:USERPROFILE "Pervestiga"
$before = @(Get-ChildItem $notes -Recurse -File -Force).Count
Get-Process Pervestiga -ErrorAction SilentlyContinue | Stop-Process -Force; Start-Sleep 2
Remove-AppxPackage $p.PackageFullName
Say "It was removed" (-not (Get-AppxPackage $id.name))
Say "The notes are still there" ($before -gt 0 -and @(Get-ChildItem $notes -Recurse -File -Force).Count -eq $before)

# Installed again: Windows deleted all the app had of its own, and it has its notes as they were.
function Known { (Get-ChildItem "$notes\.pervestiga\notes" -Directory -ErrorAction SilentlyContinue | Sort-Object Name | ForEach-Object { $_.Name }) -join "," }
$known = Known
Say "Its own folder is gone" (-not (Test-Path $own))
Add-AppxPackage $signed
. (Join-Path (Split-Path $PSScriptRoot) "hand.ps1")
$App = "shell:AppsFolder\$($p.PackageFamilyName)!Pervestiga"
Open-App
Start-Sleep 6
Say "It knows its notes again ($(Known))" ($known -and $known -eq (Known))
Picture "9-installed-again"
Get-Process Pervestiga -ErrorAction SilentlyContinue | Stop-Process -Force; Start-Sleep 2
Remove-AppxPackage $p.PackageFullName
exit $bad
