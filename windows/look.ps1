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
# The keys go down and up one after the other, as a hand presses them. SendKeys sends all of them in the same instant, and then
# a Ctrl is lost now and then: 3 of 120 in the app, 8 of 480 in Windows' own text box. Of 120 pressed this way, none was.
Add-Type -Name Hand -Namespace Look -MemberDefinition @'
[DllImport("user32.dll")] public static extern void keybd_event(byte key, byte scan, uint flags, System.UIntPtr extra);
[DllImport("user32.dll")] public static extern uint MapVirtualKey(uint key, uint kind);
[DllImport("user32.dll")] public static extern System.IntPtr GetForegroundWindow();
[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowText(System.IntPtr w, System.Text.StringBuilder s, int max);
[DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern short VkKeyScan(char letter);
public static void Key(byte key, bool up, int rest = 40) { keybd_event(key, (byte)MapVirtualKey(key, 0), up ? 2u : 0u, System.UIntPtr.Zero); System.Threading.Thread.Sleep(rest); }
public static void Type(string text) {
    foreach (char c in text) {
        short k = VkKeyScan(c); byte key = (byte)(k & 0xff); bool shift = (k & 0x100) != 0;
        if (k == -1 || (k & 0x600) != 0) throw new System.Exception("No plain key writes " + c);
        if (shift) Key(0x10, false, 15);
        Key(key, false, 15); Key(key, true, 15);
        if (shift) Key(0x10, true, 15);
    }
}
[StructLayout(LayoutKind.Sequential)] public struct Box { public int Left, Top, Right, Bottom; }
[DllImport("user32.dll")] public static extern bool GetClientRect(System.IntPtr w, out Box b);
[DllImport("user32.dll")] public static extern int MapWindowPoints(System.IntPtr from, System.IntPtr to, ref Box b, uint points);
[DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
[DllImport("user32.dll")] public static extern void mouse_event(uint what, int x, int y, uint data, System.UIntPtr extra);
public static Box Inside() { Box b; System.IntPtr w = GetForegroundWindow(); GetClientRect(w, out b); MapWindowPoints(w, System.IntPtr.Zero, ref b, 2); return b; }
public static void Drag(int x, int y, int to) {
    SetCursorPos(x, y); System.Threading.Thread.Sleep(300); mouse_event(2, 0, 0, 0, System.UIntPtr.Zero);
    for (int i = 1; i <= 20; i++) { SetCursorPos(x + (to - x) * i / 20, y); System.Threading.Thread.Sleep(20); }
    System.Threading.Thread.Sleep(200); mouse_event(4, 0, 0, 0, System.UIntPtr.Zero); System.Threading.Thread.Sleep(1200);
}
public static string Front() { var s = new System.Text.StringBuilder(200); GetWindowText(GetForegroundWindow(), s, 200); return s.ToString(); }
'@
function Hold([byte]$first, [byte]$second, $rest = 400) {
    foreach ($k in ($first, $false), ($second, $false), ($second, $true), ($first, $true)) { [Look.Hand]::Key($k[0], $k[1]) }
    Start-Sleep -Milliseconds $rest
}
function Letters($text, $rest = 400) { [Look.Hand]::Type($text); Start-Sleep -Milliseconds $rest }
function Enter($rest = 400) { [Look.Hand]::Key(0x0D, $false); [Look.Hand]::Key(0x0D, $true); Start-Sleep -Milliseconds $rest }
$ctrl = 0x11; $alt = 0x12
function Paste($text) { Set-Clipboard -Value $text; Start-Sleep -Milliseconds 300; Write-Host "Pasting in: $([Look.Hand]::Front())"; Hold $ctrl 0x56 600 }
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
$p = Open-App
Picture "8-dark"
Get-Process Pervestiga -ErrorAction SilentlyContinue | Stop-Process -Force
Get-ChildItem $notes -Recurse -Depth 3 -Force | Where-Object { $_.FullName -notmatch '\\\.venv\\' } | ForEach-Object { $_.FullName }
exit $bad
