# Uses the packed app as a person does, with its keys, and keeps pictures of what it shows.
#   look.ps1 <Pervestiga.exe> <folder for the pictures>
param([string]$App, [string]$To)
$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
New-Item -ItemType Directory -Force $To | Out-Null
$keys = New-Object -ComObject WScript.Shell
$own = Join-Path $env:LOCALAPPDATA "Pervestiga"
$notes = Join-Path $env:USERPROFILE "Pervestiga"
try { Set-DisplayResolution -Width 1600 -Height 900 -Force } catch { Write-Host "The screen stays as it is: $_" }

function Picture($name) {
    $b = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds
    $i = New-Object System.Drawing.Bitmap $b.Width, $b.Height
    $g = [System.Drawing.Graphics]::FromImage($i)
    $g.CopyFromScreen($b.Location, [System.Drawing.Point]::Empty, $b.Size)
    $i.Save((Join-Path $To "$name.png")); $g.Dispose(); $i.Dispose()
}
function Press($k, $rest = 400) { $keys.SendKeys($k); Start-Sleep -Milliseconds $rest }
function Paste($text) { Set-Clipboard -Value $text; Start-Sleep -Milliseconds 300; Press "^v" 600 }
function Open-App {
    $p = Start-Process $App -PassThru
    foreach ($n in 1..60) { Start-Sleep 1; if ($keys.AppActivate("Pervestiga")) { break } }
    Start-Sleep 5; [void]$keys.AppActivate("Pervestiga"); Start-Sleep 1
    $p
}
function Wait-For($what, $seconds, [scriptblock]$done) {
    foreach ($n in 1..$seconds) { if (& $done) { Write-Host "$what, after $n s"; return $true }; Start-Sleep 1 }
    Write-Host "NOT: $what, in $seconds s"; $false
}

$bad = 0
$p = Open-App
Picture "1-first"
Press "^n" 1500
Press "Does salt speed up rust?"
Press "{ENTER}"
Press "Ten nails in water, ten in salt water."
Press "%{ENTER}" 1200
Paste @'
import matplotlib.pyplot as plt
days = [0, 2, 4, 6, 8, 10]
print("day   water    salt")
for d in days: print(f"{d:>3}   {d*0.4:>5.1f}   {d*1.3:>5.1f}")
plt.plot(days, [d*0.4 for d in days], marker="o", label="water")
plt.plot(days, [d*1.3 for d in days], marker="o", label="salt")
plt.ylabel("rust, mg"); plt.legend(); plt.show()
open("results/ran.txt", "w").write("yes")
'@
Press "^{ENTER}" 1500
Picture "2-running"
$note = Join-Path $notes "Does salt speed up rust"
if (-not (Wait-For "The cell ran" 240 { Test-Path "$note\results\ran.txt" })) { $bad++ }
Start-Sleep 4
Picture "3-ran"
Press "^``" 1000
Paste 'python -c "import sys; print(''é ✓ 日本'', sys.prefix)"'
Press "{ENTER}" 3000
Press "dir > data\seen.txt; dir{ENTER}" 2000
if (-not (Wait-For "The terminal is in the note's folder" 60 { Test-Path "$note\data\seen.txt" })) { $bad++ }
Start-Sleep 2
Picture "4-terminal"
Press "ping -t 127.0.0.1{ENTER}" 3000
Picture "5-program"
Press "^c" 1500
Press "exit{ENTER}" 2500
Picture "6-closed"
Press "%{F4}" 4000
Picture "7-after"
if (-not (Wait-For "The app closed" 20 { -not (Get-Process Pervestiga -ErrorAction SilentlyContinue) })) { $bad++; Get-Process Pervestiga | Stop-Process -Force }

$f = Join-Path $own "settings.json"
Get-Content $f
(Get-Content $f -Raw) -replace '"theme":"System"', '"theme":"Dark"' | Set-Content $f
$p = Open-App
Picture "8-dark"
Get-Process Pervestiga -ErrorAction SilentlyContinue | Stop-Process -Force
Get-ChildItem $notes -Recurse -Depth 3 -Force | Where-Object { $_.FullName -notmatch '\\\.venv\\' } | ForEach-Object { $_.FullName }
exit $bad
