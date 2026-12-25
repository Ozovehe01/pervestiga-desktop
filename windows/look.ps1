# Uses the packed app as a person does, with its keys, and keeps pictures of what it shows.
#   look.ps1 <Pervestiga.exe> <folder for the pictures> [the folder the app keeps its records in]
param([string]$App, [string]$To, [string]$Own = (Join-Path $env:LOCALAPPDATA "Pervestiga"))
$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force $To | Out-Null
$notes = Join-Path $env:USERPROFILE "Pervestiga"
. (Join-Path $PSScriptRoot "hand.ps1")

$bad = 0
Open-App
Picture "1-first"
Hold $ctrl 0x4E 1500
Letters "Does salt speed up rust?"
Enter
Letters "Ten nails in water, ten in salt water."
Hold $alt 0x0D 1200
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
Hold $ctrl 0x0D 1500
$note = Join-Path $notes "Does salt speed up rust"
if (-not (Wait-For "The code was pasted" 20 { (Get-Content "$note\cells\cell-1.py" -Raw -ErrorAction SilentlyContinue) -match "matplotlib" })) { $bad++ }
Picture "2-running"
if (-not (Wait-For "The cell ran" 240 { Test-Path "$note\results\ran.txt" })) { $bad++ }
Start-Sleep 4
Picture "3-ran"
# The line between the note and the terminal goes where the mouse goes, and at the window's edge the terminal is folded.
function Left() { Get-Content (Join-Path $own "settings.json") -Raw | ConvertFrom-Json }
$w = [Look.Hand]::Inside(); $room = $w.Right - $w.Left - 248 - 5; $line = [int]($w.Right - $room * 0.42 - 3); $y = [int](($w.Top + $w.Bottom) / 2)
[Look.Hand]::Drag($line, $y, $line + 150)
$moved = (0.42 - (Left).across) * $room
Write-Host "The line was dragged 150, and went $([math]::Round($moved))"; if ([math]::Abs($moved - 150) -gt 4) { $bad++ }
Picture "3b-moved"
[Look.Hand]::Drag($line + 150, $y, $w.Right - 20)
Write-Host "At the edge the terminal is open: $((Left).terminal)"; if ((Left).terminal) { $bad++ }
Picture "3c-folded"
# So is the list of notes, at its own edge. A button in its place opens it.
[Look.Hand]::Drag($w.Left + 250, $y, $w.Left + 20)
Write-Host "At the edge the list is open: $((Left).list)"; if ((Left).list) { $bad++ }
Picture "3d-list-folded"
[Look.Hand]::Drag($w.Left + 22, $w.Top + 24, $w.Left + 22)
Write-Host "Its button pressed, the list is open: $((Left).list)"; if (-not (Left).list) { $bad++ }
Hold $ctrl 0xC0 1000
Paste 'python -c "import sys; print(''é ✓ 日本'', sys.prefix)"'
Enter 3000
Letters "dir > data\seen.txt; dir"
Enter 2000
if (-not (Wait-For "The terminal is in the note's folder" 60 { Test-Path "$note\data\seen.txt" })) { $bad++ }
Start-Sleep 2
Picture "4-terminal"
Letters "ping -t 127.0.0.1"
Enter 3000
Picture "5-program"
Hold $ctrl 0x43 1500
Letters "exit"
Enter 2500
Picture "6-closed"
Hold $alt 0x73 4000
Picture "7-after"
if (-not (Wait-For "The app closed" 20 { -not (Get-Process Pervestiga -ErrorAction SilentlyContinue) })) { $bad++; Get-Process Pervestiga | Stop-Process -Force }

$f = Join-Path $own "settings.json"
Get-Content $f
(Get-Content $f -Raw) -replace '"theme":"System"', '"theme":"Dark"' | Set-Content $f
Open-App
Picture "8-dark"
Get-Process Pervestiga -ErrorAction SilentlyContinue | Stop-Process -Force
Get-ChildItem $notes -Recurse -Depth 3 -Force | Where-Object { $_.FullName -notmatch '\\\.venv\\' } | ForEach-Object { $_.FullName }
exit $bad
