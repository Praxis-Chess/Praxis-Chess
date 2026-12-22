# Checks the installer the way a player meets it: silent install, start, an update over a running copy, uninstall.
# The player's data must survive the update and the uninstall.
#   check-installer.ps1                            the newest installer in desktop\build\installer
#   check-installer.ps1 -Installer <setup.exe>
# It installs for this Windows user, into desktop\build\check-installer, with a test data folder there; the
# uninstall at the end also removes the Start-menu and desktop shortcuts and the entry in Installed apps.
# Meant for the release build (a fresh Windows runner); on your own PC, close any Praxis Chess first.
param([string]$Installer)
$ErrorActionPreference = "Continue"
$desktop = Split-Path -Parent $PSScriptRoot
$build = Join-Path $desktop "build"
if (-not $Installer) {
  $Installer = Get-ChildItem (Join-Path $build "installer\*-setup.exe") -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime | Select-Object -Last 1 -ExpandProperty FullName
}
if (-not $Installer -or -not (Test-Path $Installer)) { throw "No installer: run build-installer.ps1 first." }
$base = Join-Path $build "check-installer"
$dir = Join-Path $base "Praxis Chess"
$data = Join-Path $base "data"
$exe = Join-Path $dir "Praxis Chess.exe"
$script:failed = 0

function Report([string]$name, [bool]$ok, [string]$detail = "") {
  if ($ok) { Write-Host ("  PASS  {0,-40} {1}" -f $name, $detail) -ForegroundColor Green }
  else { Write-Host ("  FAIL  {0,-40} {1}" -f $name, $detail) -ForegroundColor Red; $script:failed++ }
}

function Install {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  # /D= must come last and unquoted, as NSIS reads it: one string, which neither PowerShell quotes
  $p = Start-Process $Installer -ArgumentList "/S /D=$dir" -PassThru
  $null = $p.WaitForExit(600000)
  return @{ code = $p.ExitCode; seconds = $watch.Elapsed.TotalSeconds }
}

function Start-Praxis {
  $log = Join-Path $data "logs\window.log"
  $after = if (Test-Path $log) { @(Get-Content $log).Count } else { 0 }
  $env:PRAXIS_DATA_DIR = $data
  try { $null = Start-Process $exe -PassThru } finally { Remove-Item env:PRAXIS_DATA_DIR }
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt 300) {
    if (Test-Path $log) {
      $hit = @(Get-Content $log) | Select-Object -Skip $after | Where-Object { $_ -match "Praxis answers on (\d+)|could not|incomplete" } | Select-Object -First 1
      if ($hit) { return $hit }
    }
    Start-Sleep -Milliseconds 500
  }
  return $null
}

function Get-Ours {
  Get-CimInstance Win32_Process | Where-Object { $_.ExecutablePath -and $_.ExecutablePath.StartsWith($dir, [StringComparison]::OrdinalIgnoreCase) }
}

if (Test-Path $base) { Remove-Item $base -Recurse -Force }
New-Item -ItemType Directory -Force $base | Out-Null
Write-Host "`n$(Split-Path -Leaf $Installer) ($([math]::Round((Get-Item $Installer).Length / 1MB)) MB)" -ForegroundColor Cyan

# -- install --------------------------------------------------------------------------------------------------------
$r = Install
$files = "Praxis Chess.exe", "runtime\bin\java.exe", "pgsql\bin\pg_ctl.exe", "engine\stockfish.exe", "app\praxis-chess.jar",
  "app\praxis.jsa", "app\application.yml", "licenses\THIRD-PARTY-NOTICES.txt", "uninstall.exe"
$missing = $files | Where-Object { -not (Test-Path (Join-Path $dir $_)) }
Report "silent install" ($r.code -eq 0 -and -not $missing) $(if ($missing) { "missing: $($missing -join ', ')" } else { "{0:n0} s" -f $r.seconds })
$menu = Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs"
Report "a Start-menu shortcut" ([bool](Get-ChildItem $menu -Recurse -Filter "Praxis Chess*.lnk" -ErrorAction SilentlyContinue))

# -- start, from the installed folder ---------------------------------------------------------------------------------
$hit = Start-Praxis
Report "it starts and sets itself up" ($hit -match "Praxis answers") $hit
Report "the data folder is separate" ((Test-Path (Join-Path $data "postgres\PG_VERSION")) -and -not (Test-Path (Join-Path $dir "postgres")))

# -- an update over the running copy: the installer stops it first ----------------------------------------------------
$r = Install
Start-Sleep 3
Report "an update installs over a running copy" ($r.code -eq 0 -and -not (Get-Ours)) ("{0:n0} s, it was stopped first" -f $r.seconds)
$wlog = Get-Content (Join-Path $data "logs\window.log") -Raw
Report "and stopped it in order" ($wlog -match "asked to quit" -and $wlog -match "database stopped")
$hit = Start-Praxis
$again = ((Get-Content (Join-Path $data "logs\window.log")) -match "first run").Count
Report "the data is kept after the update" ($hit -match "Praxis answers" -and $again -eq 1) "set up once, not again"

# -- uninstall ------------------------------------------------------------------------------------------------------
$p = Start-Process (Join-Path $dir "uninstall.exe") -ArgumentList "/S" -PassThru
$null = $p.WaitForExit(120000)
$watch = [Diagnostics.Stopwatch]::StartNew()
while ((Test-Path $exe) -and $watch.Elapsed.TotalSeconds -lt 120) { Start-Sleep 1 }   # it runs on from a copy in %TEMP%
Start-Sleep 2
Report "uninstall removes the program" (-not (Test-Path $exe) -and -not (Get-Ours))
Report "and stops Praxis first" ((Get-Content (Join-Path $data "logs\window.log") -Raw) -match "(?s)asked to quit.*asked to quit")
Report "and keeps the data" (Test-Path (Join-Path $data "postgres\PG_VERSION"))
Report "and removes the shortcut" (-not (Get-ChildItem $menu -Recurse -Filter "Praxis Chess*.lnk" -ErrorAction SilentlyContinue))

Remove-Item $base -Recurse -Force -ErrorAction SilentlyContinue
Write-Host ""
if ($script:failed) { Write-Host "$script:failed check(s) failed" -ForegroundColor Red; exit 1 }
Write-Host "All checks passed" -ForegroundColor Green
