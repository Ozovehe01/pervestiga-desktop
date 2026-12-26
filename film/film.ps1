# Films the installed app on a real Windows while an experiment is done in it, for the demo video. $To gets film.mkv and marks.txt.
param([string]$App, [string]$To)
$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force $To | Out-Null
Expand-Archive "$PSScriptRoot\seed.zip" "$env:RUNNER_TEMP\seed" -Force
Copy-Item "$env:RUNNER_TEMP\seed\Pervestiga" $env:USERPROFILE -Recurse -Force
$own = "$env:LOCALAPPDATA\Pervestiga"; New-Item -ItemType Directory -Force $own | Out-Null
Copy-Item "$env:RUNNER_TEMP\seed\notes" $own -Recurse -Force; Copy-Item "$env:RUNNER_TEMP\seed\settings.json" $own -Force
foreach ($k in "AppsUseLightTheme", "SystemUsesLightTheme") { Set-ItemProperty HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Themes\Personalize $k 0 -Type DWord }
Set-ItemProperty HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Search SearchboxTaskbarMode 0 -Type DWord -ErrorAction SilentlyContinue
Get-Process explorer | Stop-Process -Force; Start-Sleep 6
foreach ($d in "PowerShell", "WindowsPowerShell") { $f = Join-Path ([Environment]::GetFolderPath("MyDocuments")) $d; New-Item -ItemType Directory -Force $f | Out-Null; 'function prompt { "$(Split-Path -Leaf (Get-Location))> " }' | Set-Content "$f\Microsoft.PowerShell_profile.ps1" }
. (Join-Path $PSScriptRoot "..\windows\hand.ps1")
foreach ($r in (2560, 1440), (1920, 1080)) { try { Set-DisplayResolution -Width $r[0] -Height $r[1] -Force; Start-Sleep 2; if ([System.Windows.Forms.Screen]::PrimaryScreen.Bounds.Width -eq $r[0]) { break } } catch { Write-Host "$_" } }
$screen = [System.Windows.Forms.Screen]::PrimaryScreen.Bounds; Write-Host "The screen: $screen"
$scale = [math]::Round($screen.Width / 1370, 2); $env:JAVA_TOOL_OPTIONS = "-Dsun.java2d.uiScale=$scale"
$note = "$env:USERPROFILE\Pervestiga\Small networks\How many layers for a spiral"
Open-App; Start-Sleep 5; Picture "0"
$f = Start-Process ffmpeg -ArgumentList "-nostdin -hide_banner -loglevel error -y -f gdigrab -framerate 30 -draw_mouse 1 -i desktop -c:v libx264 -preset ultrafast -crf 12 -pix_fmt yuv444p `"$To\film.mkv`"" -PassThru -NoNewWindow
Start-Sleep 3; $t0 = $f.StartTime
function Mark($n) { $s = "{0:n2} {1}" -f ((Get-Date) - $t0).TotalSeconds, $n; Write-Host $s; Add-Content "$To\marks.txt" $s; Picture ("m-" + ($n -replace '\W', '-')) }
# A hand's pace, and the pointer goes there as a hand takes it.
function Say($text, $rest = 500) { foreach ($c in $text.ToCharArray()) { [Look.Hand]::Type("$c"); Start-Sleep -Milliseconds (Get-Random -Min 12 -Max 42) }; Start-Sleep -Milliseconds $rest }
function Go($x, $y) { $p = [System.Windows.Forms.Cursor]::Position; foreach ($i in 1..36) { $k = $i / 36; $e = $k * $k * (3 - 2 * $k); [void][Look.Hand]::SetCursorPos([int]($p.X + ($x - $p.X) * $e), [int]($p.Y + ($y - $p.Y) * $e)); Start-Sleep -Milliseconds 14 }; Start-Sleep -Milliseconds 250 }
function Tap([byte]$k, $n = 1) { foreach ($i in 1..$n) { [Look.Hand]::Key($k, $false); [Look.Hand]::Key($k, $true); Start-Sleep -Milliseconds 90 } }
[void]$keys.AppActivate("Pervestiga"); Start-Sleep 1; Write-Host "In front: $([Look.Hand]::Front())"
$w = [Look.Hand]::Inside(); $wide = $w.Right - $w.Left; Write-Host "Inside: $($w.Left) $($w.Top) $($w.Right) $($w.Bottom)"
function Press($x, $y) { P $x $y; $c = [System.Windows.Forms.Cursor]::Position; [Look.Hand]::Press($c.X, $c.Y) }
function Roll($n) { foreach ($i in 1..[math]::Abs($n)) { [Look.Hand]::mouse_event(0x800, 0, 0, [uint32]([int64](120 * [math]::Sign($n)) -band 0xffffffffL), [UIntPtr]::Zero); Start-Sleep -Milliseconds 60 } }
function P($x, $y) { Go ([int]($w.Left + $x * $scale)) ([int]($w.Top + $y * $scale)) }
try {
    Mark "write"
    Press 520 180; Start-Sleep -Milliseconds 500; P 1150 480
    Say "Two spirals of points, wound round each other. How many layers does it take to tell them apart?"
    Enter 200; Enter 200
    Say "I expect three." 1500
    if (-not (Wait-For "The words are in the note" 10 { (Get-Content "$note\note.md" -Raw) -match "expect three" })) { Mark "no-words"; throw "Nothing was written" }
    Mark "code"
    Hold $alt 0x0D 1300
    $lines = 'from spirals import score, show, train', '', 'nets = [train(layers) for layers in (1, 2, 3)]', 'print("layers  right")', 'for net in nets: print(f"{net.layers:>6}  {score(net):.3f}")', 'show(nets)'
    foreach ($l in $lines) { if ($l) { Set-Clipboard -Value $l; Start-Sleep -Milliseconds 120; Hold $ctrl 0x56 380 }; if ($l -ne $lines[-1]) { Enter 160 } }
    Start-Sleep 1; Mark "run"
    Hold $ctrl 0x0D 1500; Mark "running"
    [void](Wait-For "The cell ran" 300 { Get-ChildItem "$note\results" -Recurse -Filter "figure-1*" -ErrorAction SilentlyContinue }); Mark "ran"
    Start-Sleep 5; Mark "result"
    Tap 0x26 3; Tap 0x23; Tap 0x25 2; Start-Sleep -Milliseconds 500; Mark "change"
    Tap 0x08; Start-Sleep -Milliseconds 300; Say "4" 300; Mark "changed"
    $before = (Get-ChildItem "$note\results" -Recurse -Filter "figure-1*" | Select-Object -First 1).LastWriteTime
    [void](Wait-For "It ran again by itself" 60 { (Get-ChildItem "$note\results" -Recurse -Filter "figure-1*" -ErrorAction SilentlyContinue | Select-Object -First 1).LastWriteTime -gt $before }); Mark "again"
    Start-Sleep 5; Mark "top"; P 900 400; Roll 30; Start-Sleep 1; Press 517 144; Start-Sleep 1; Mark "marked"
    P 1150 480; Start-Sleep 1; Mark "terminal"
    Hold $ctrl 0xC0 3500
    Say "dir -Name" 300; Enter 2500; Say "python widths.py" 400; Enter 1000; Mark "widths"; Start-Sleep 14; Mark "widths-done"
    Hold $ctrl 0xC0 900; Mark "folder"
    Start-Process explorer.exe "`"$note`""; Start-Sleep 5; Mark "folder-open"; Start-Sleep 3
    Get-Process explorer | Where-Object MainWindowTitle | ForEach-Object { [void]$_.CloseMainWindow() }; Start-Sleep 2
    [void]$keys.AppActivate("Pervestiga"); Start-Sleep 1; Mark "link"
    Press 330 243; Hold $ctrl 0x23 300; P 800 500
    Enter 200; Enter 200; Say "Next: [[How narrow" 1500; Mark "link-list"; Enter 1500; Mark "linked"
    foreach ($k in ($ctrl, 0x10, 0x47)) { [Look.Hand]::Key($k, $false) }; foreach ($k in (0x47, 0x10, $ctrl)) { [Look.Hand]::Key($k, $true) }
    Start-Sleep 5; Mark "map"
    Press 1345 634; Press 1345 634; Mark "map-near"; P 760 430; Start-Sleep 1; P 840 330; Start-Sleep 2; Mark "end"
} finally {
    Start-Sleep 1; Stop-Process -Id $f.Id; Start-Sleep 2; Get-Item "$To\film.mkv" | Select-Object Length
    Get-ChildItem $note -Recurse -File -ErrorAction SilentlyContinue | Where-Object FullName -NotMatch "\\.venv" | ForEach-Object { $_.FullName.Substring($note.Length) }
    Get-Content "$note\note.md" -ErrorAction SilentlyContinue
}
