# Puts the program folder together, as the installer will lay it out:
#   Praxis Chess.exe   the window (desktop\shell)
#   runtime\ pgsql\ engine\ licenses\   from fetch-runtimes.ps1
#   app\               the app from build-jar.ps1, with the desktop settings (desktop\app\application.yml)
#
#   stage.ps1                     builds the window (release) and stages it in desktop\build\stage\Praxis Chess
#   stage.ps1 -To <folder>        stages it somewhere else, e.g. a folder with an accented or Devanagari name
#   stage.ps1 -DebugWindow        uses a debug build of the window: quicker to build, and it prints to a console
# Needs Rust (cargo) and the results of fetch-runtimes.ps1 and build-jar.ps1.
param([string]$To, [switch]$DebugWindow)
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
$build = Join-Path $desktop "build"
$shell = Join-Path $desktop "shell"
if (-not $To) { $To = Join-Path $build "stage\Praxis Chess" }

foreach ($need in "runtimes\pgsql\bin\pg_ctl.exe", "runtimes\runtime\bin\java.exe", "runtimes\engine\stockfish.exe",
                  "app\praxis-chess.jar", "app\praxis.jsa") {
  if (-not (Test-Path (Join-Path $build $need))) { throw "Missing build\${need}: run fetch-runtimes.ps1 and build-jar.ps1 first." }
}

# -- the window ---------------------------------------------------------------------------------------------------
$kind = if ($DebugWindow) { "debug" } else { "release" }
Push-Location $shell
try {
  $cargoArgs = @("build", "--locked")
  if (-not $DebugWindow) { $cargoArgs += "--release" }
  & cargo @cargoArgs
  if ($LASTEXITCODE) { throw "cargo build failed" }
} finally { Pop-Location }
$exe = Join-Path $shell "target\$kind\praxis-chess.exe"

# -- the folder ---------------------------------------------------------------------------------------------------
# robocopy /MIR copies only what changed, and removes what is no longer there. Exit codes below 8 mean success.
function Sync-Folder($from, $into) {
  robocopy $from $into /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
  if ($LASTEXITCODE -ge 8) { throw "robocopy $from failed ($LASTEXITCODE)" }
}
New-Item -ItemType Directory -Force $To | Out-Null
foreach ($d in "runtime", "pgsql", "engine", "licenses") { Sync-Folder (Join-Path $build "runtimes\$d") (Join-Path $To $d) }
Sync-Folder (Join-Path $build "app") (Join-Path $To "app")
Copy-Item (Join-Path $desktop "app\application.yml") (Join-Path $To "app\application.yml") -Force
New-Item -ItemType Directory -Force (Join-Path $To "licenses\inter-tight") | Out-Null
Copy-Item (Join-Path $shell "ui\fonts\OFL.txt") (Join-Path $To "licenses\inter-tight\OFL.txt") -Force
Copy-Item $exe (Join-Path $To "Praxis Chess.exe") -Force
# The JVM writes the class cache (praxis.jsa) read-only. Installed read-only, an update could not replace it and the
# uninstaller could not delete it, so nothing in the program folder is read-only.
Get-ChildItem $To -Recurse -File | Where-Object IsReadOnly | ForEach-Object { $_.IsReadOnly = $false }

# -- licences ------------------------------------------------------------------------------------------------------
# What comes with the app and under which licence, and every Rust crate inside the window with its own.
Copy-Item (Join-Path $shell "installer\THIRD-PARTY-NOTICES.txt") (Join-Path $To "licenses\THIRD-PARTY-NOTICES.txt") -Force
Push-Location $shell
try {
  $meta = cargo metadata --format-version 1 --locked --offline --filter-platform x86_64-pc-windows-msvc 2>$null | ConvertFrom-Json
} finally { Pop-Location }
if ($meta) {
  $lines = @("Rust crates in Praxis Chess.exe, with their licences (from Cargo.lock)", "")
  $lines += $meta.packages | Where-Object { $_.name -ne "praxis-chess-desktop" } | Sort-Object name, version |
    ForEach-Object { "{0} {1}  {2}  {3}" -f $_.name, $_.version, $(if ($_.license) { $_.license } else { "see " + $_.license_file }), $_.repository }
  [IO.File]::WriteAllLines((Join-Path $To "licenses\rust-crates.txt"), $lines)
}

$mb = [math]::Round(((Get-ChildItem $To -Recurse -File | Measure-Object Length -Sum).Sum / 1MB))
Write-Host "Staged in $To ($mb MB, $kind window)" -ForegroundColor Green
exit 0   # robocopy leaves 1 ("files copied") in $LASTEXITCODE
