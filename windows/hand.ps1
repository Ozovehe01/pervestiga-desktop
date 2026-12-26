# A person at the computer, for the scripts that try the app: the keys, the mouse, and pictures of the screen in $To.
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
$keys = New-Object -ComObject WScript.Shell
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
[DllImport("kernel32.dll")] public static extern bool GetProcessMitigationPolicy(System.IntPtr process, int policy, out uint flags, System.IntPtr size);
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
public static void Press(int x, int y) { SetCursorPos(x, y); System.Threading.Thread.Sleep(400); mouse_event(2, 0, 0, 0, System.UIntPtr.Zero); System.Threading.Thread.Sleep(80); mouse_event(4, 0, 0, 0, System.UIntPtr.Zero); System.Threading.Thread.Sleep(800); }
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
function Front-App($seconds) {
    foreach ($n in 1..$seconds) { Start-Sleep 1; if ((Get-Process Pervestiga -ErrorAction SilentlyContinue) -and $keys.AppActivate("Pervestiga")) { Start-Sleep 5; [void]$keys.AppActivate("Pervestiga"); Start-Sleep 1; return $true } }
    $false
}
function Open-App {
    Start-Process $App
    [void](Front-App 60)
}
function Wait-For($what, $seconds, [scriptblock]$done) {
    foreach ($n in 1..$seconds) { if (& $done) { Write-Host "$what, after $n s"; return $true }; Start-Sleep 1 }
    Write-Host "NOT: $what, in $seconds s"; $false
}

