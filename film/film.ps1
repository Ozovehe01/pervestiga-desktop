# Films the installed app on a real Windows while an experiment is done in it, for the demo video. $To gets film.mkv and marks.txt.
param([string]$App, [string]$To)
$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force $To | Out-Null
Expand-Archive "$PSScriptRoot\seed.zip" "$env:RUNNER_TEMP\seed" -Force
Copy-Item "$env:RUNNER_TEMP\seed\Pervestiga" $env:USERPROFILE -Recurse -Force
$own = "$env:LOCALAPPDATA\Pervestiga"; New-Item -ItemType Directory -Force $own | Out-Null
Copy-Item "$env:RUNNER_TEMP\seed\notes" $own -Recurse -Force; Copy-Item "$env:RUNNER_TEMP\seed\settings.json" $own -Force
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
$w = [Look.Hand]::Inside(); $wide = $w.Right - $w.Left; Write-Host "Inside: $($w.Left) $($w.Top) $($w.Right) $($w.Bottom)"
function P($x, $y) { Go ([int]($w.Left + $x * $scale)) ([int]($w.Top + $y * $scale)) }
try {
    Mark "write"
    P 640 235; [Look.Hand]::Press([System.Windows.Forms.Cursor]::Position.X, [System.Windows.Forms.Cursor]::Position.Y)
    Say "Two spirals of points, wound round each other. How many layers does it take to tell them apart?"
    Enter 200; Enter 200
    Say "I expect three." 700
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
    Start-Sleep 5; Mark "terminal"
    Hold $ctrl 0xC0 3500
    Say "dir" 300; Enter 2500; Say "python widths.py" 400; Enter 1000; Mark "widths"; Start-Sleep 14; Mark "widths-done"
    Hold $ctrl 0xC0 900; Mark "folder"
    Start-Process explorer.exe "`"$note`""; Start-Sleep 5; Mark "folder-open"; Start-Sleep 3
    Get-Process explorer | Where-Object MainWindowTitle | ForEach-Object { [void]$_.CloseMainWindow() }; Start-Sleep 2
    [void]$keys.AppActivate("Pervestiga"); Start-Sleep 1; Mark "link"
    P 640 262; [Look.Hand]::Press([System.Windows.Forms.Cursor]::Position.X, [System.Windows.Forms.Cursor]::Position.Y); Tap 0x23
    Enter 200; Enter 200; Say "Next: [[How narrow" 1500; Mark "link-list"; Enter 1500; Mark "linked"
    foreach ($k in ($ctrl, 0x10, 0x47)) { [Look.Hand]::Key($k, $false) }; foreach ($k in (0x47, 0x10, $ctrl)) { [Look.Hand]::Key($k, $true) }
    Start-Sleep 5; Mark "map"
    P 700 420; P 820 330; P 620 300; Start-Sleep 2; Mark "end"
} finally {
    Start-Sleep 1; Stop-Process -Id $f.Id; Start-Sleep 2; Get-Item "$To\film.mkv" | Select-Object Length
    Get-ChildItem $note -Recurse -File -ErrorAction SilentlyContinue | Where-Object FullName -NotMatch "\\.venv" | ForEach-Object { $_.FullName.Substring($note.Length) }
    Get-Content "$note\note.md" -ErrorAction SilentlyContinue
}
