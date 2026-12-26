param([int]$Guard)
$env:USERPROFILE = [Environment]::GetFolderPath("UserProfile"); $env:HOMEPATH = $env:USERPROFILE.Substring(2)
$env:APPDATA = "$env:USERPROFILE\AppData\Roaming"; $env:LOCALAPPDATA = "$env:USERPROFILE\AppData\Local"; $env:TEMP = $env:TMP = "$env:LOCALAPPDATA\Temp"
$null = New-Item -ItemType Directory -Force $env:TEMP
Get-ChildItem env: | Where-Object { $_.Name -like "UV_*" -or $_.Name -like "JAVA_*" -or $_.Name -like "PSModulePath" } | ForEach-Object { Remove-Item "env:$($_.Name)" }
$env:UV_PYTHON_PREFERENCE = "only-managed"
$env:PATH = "$env:SystemRoot\System32;$env:SystemRoot;$env:SystemRoot\System32\WindowsPowerShell\v1.0"
if ($Guard) { Add-Type -Namespace Pv -Name Guard -MemberDefinition '[DllImport("kernel32.dll")] public static extern bool SetProcessMitigationPolicy(int policy, ref uint flags, System.IntPtr size);'
$f = [uint32]1; "Guarded: $([Pv.Guard]::SetProcessMitigationPolicy(16, [ref]$f, [IntPtr]4))" }
$uv = (Get-ChildItem C:\pv-guard\app -Recurse -Filter "uv*.exe" | Select-Object -First 1).FullName; "uv: $uv"; & $uv --version
$w = "$env:TEMP\w$Guard"; $null = New-Item -ItemType Directory -Force $w; Set-Location $w
function Step($what, [scriptblock]$b) { "--- $what"; $ErrorActionPreference = "Continue"; & $b 2>&1 | ForEach-Object { "  $_" } | Select-Object -First 25; "  => $LASTEXITCODE" }
Step "venv by version" { & $uv --color never venv --no-project --allow-existing --relocatable --python 3.14 .venv }
$dir = & $uv python dir; "dir: $dir"; cmd /c dir $dir
$real = Get-ChildItem $dir -Directory | Where-Object Name -Match "^cpython-3\.\d+\.\d+" | Select-Object -First 1; "real: $($real.FullName)"
$v = [regex]::Match($real.Name, "\d+\.\d+\.\d+").Value
function Whole($how, $python) { $e = ".v-$how"
  Step "$how venv" { & $uv --color never venv --no-project --allow-existing --relocatable --python $python $e }
  (Get-Content "$e\pyvenv.cfg")[0]
  Step "$how install" { & $uv --color never pip install --python "$e\Scripts\python.exe" numpy }
  Step "$how numpy" { & "$e\Scripts\python.exe" -c "import numpy,sys; print(numpy.__version__, sys.base_prefix)" } }
Whole "version" $v
Whole "name" $real.Name
cmd /c rmdir "$dir\cpython-3.14-windows-x86_64-none"; "link there: $(Test-Path "$dir\cpython-3.14-windows-x86_64-none")"
Whole "nolink" "$($real.FullName)\python.exe"
