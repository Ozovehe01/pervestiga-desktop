# Makes the Microsoft Store's package of the app. It isn't signed: the Store does that.
#   pack.ps1 <the folder with Pervestiga.exe> <version> <the package>
param([string]$App, [string]$Version, [string]$To)
$ErrorActionPreference = "Stop"
$kit = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin\10.*\x64\makeappx.exe" | Sort-Object { [version]$_.Directory.Parent.Name } | Select-Object -Last 1 | ForEach-Object { $_.DirectoryName }
$id = Get-Content (Join-Path $PSScriptRoot "identity.json") -Raw | ConvertFrom-Json
# The Store wants a first number above 0, and the fourth for itself: 0.1.35 is 1.1.35.0 there, and 1.0.50 will be 2.0.50.0.
$v = [version]$Version; $its = "$($v.Major + 1).$($v.Minor).$($v.Build).0"
$dir = Join-Path $env:RUNNER_TEMP "package"
Remove-Item $dir -Recurse -Force -ErrorAction SilentlyContinue
Copy-Item $App $dir -Recurse
Copy-Item (Join-Path $PSScriptRoot "images") $dir -Recurse
$m = Get-Content (Join-Path $PSScriptRoot "AppxManifest.xml") -Raw
foreach ($p in @{ "@name" = $id.name; "@publisher`"" = "$($id.publisher)`""; "@publisherName" = $id.publisherName; "@version" = $its }.GetEnumerator()) { $m = $m.Replace($p.Key, $p.Value) }
Set-Content (Join-Path $dir "AppxManifest.xml") $m -Encoding utf8
function Run($what) { & (Join-Path $kit $what) @args | Select-Object -Last 4; if ($LASTEXITCODE) { throw "$what ended with $LASTEXITCODE" } }
# The index of the pictures' sizes, so that Windows takes the one that fits.
$config = Join-Path $env:RUNNER_TEMP "pri.xml"
Run makepri.exe createconfig /cf $config /dq en-US /o
Run makepri.exe new /pr $dir /cf $config /mn (Join-Path $dir "AppxManifest.xml") /of (Join-Path $dir "resources.pri") /o
Run makeappx.exe pack /d $dir /p $To /o
Write-Host "$To, version $its, $([math]::Round((Get-Item $To).Length / 1MB)) MB, as $($id.name) of $($id.publisher)$(if (-not $id.reserved) { ', a name that is not reserved in the Store yet' })"
