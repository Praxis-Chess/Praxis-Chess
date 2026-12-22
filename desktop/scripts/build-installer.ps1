# Builds the Windows installer from the staged program folder (stage.ps1): a per-user NSIS installer, no admin
# rights, with Start-menu and desktop shortcuts; it fetches WebView2 if the PC lacks it.
#   build-installer.ps1                  version from desktop\shell\tauri.conf.json
#   build-installer.ps1 -Version 1.6.0   the release's version (numbers only)
# Result: desktop\build\installer\Praxis-Chess-<version>-setup.exe and its .sha256.
# Needs Node.js (for the Tauri CLI, run with npx). The first build fetches Tauri's NSIS toolset from GitHub.
param([string]$Version)
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
$build = Join-Path $desktop "build"
$shell = Join-Path $desktop "shell"
$stage = Join-Path $build "stage\Praxis Chess"
$cli = "@tauri-apps/cli@2.13.0"   # the same Tauri as Cargo.lock
$limitMB = 300

foreach ($need in "runtime\bin\java.exe", "pgsql\bin\pg_ctl.exe", "engine\stockfish.exe", "app\praxis-chess.jar",
                  "app\application.yml", "licenses\THIRD-PARTY-NOTICES.txt") {
  if (-not (Test-Path (Join-Path $stage $need))) { throw "Missing $need in the staged folder: run stage.ps1 first." }
}
if (-not $Version) { $Version = (Get-Content (Join-Path $shell "tauri.conf.json") -Raw | ConvertFrom-Json).version }
if ($Version -notmatch '^\d+\.\d+\.\d+$') { throw "Version must be numbers only, like 1.6.0 (got $Version)" }

# The version goes in a config file of its own: JSON on a PowerShell 5.1 command line loses its quotes.
$versionFile = Join-Path $build "installer-version.json"
[IO.File]::WriteAllText($versionFile, "{ `"version`": `"$Version`" }")

# Tauri copies the staged folders next to the built window before packing them. The class cache (praxis.jsa) is
# read-only, so a second build cannot overwrite the copy: start from none.
foreach ($copied in "runtime", "pgsql", "engine", "app", "licenses") {
  $old = Join-Path $shell "target\release\$copied"
  if (Test-Path $old) {
    Get-ChildItem $old -Recurse -File | Where-Object IsReadOnly | ForEach-Object { $_.IsReadOnly = $false }
    Remove-Item $old -Recurse -Force
  }
}

Push-Location $shell
try {
  & npx --yes $cli build --bundles nsis --config tauri.installer.json --config $versionFile
  if ($LASTEXITCODE) { throw "tauri build failed" }
} finally { Pop-Location }

$made = Get-ChildItem (Join-Path $shell "target\release\bundle\nsis\*-setup.exe") | Sort-Object LastWriteTime | Select-Object -Last 1
if (-not $made) { throw "No installer was made" }
$out = Join-Path $build "installer"
New-Item -ItemType Directory -Force $out | Out-Null
$name = "Praxis-Chess-$Version-setup.exe"
$target = Join-Path $out $name
Copy-Item $made.FullName $target -Force
$sha = (Get-FileHash $target -Algorithm SHA256).Hash.ToLower()
[IO.File]::WriteAllText("$target.sha256", "$sha  $name`n")

$mb = [math]::Round((Get-Item $target).Length / 1MB)
Write-Host "Built $target ($mb MB)" -ForegroundColor Green
Write-Host "SHA-256 $sha"
if ($mb -gt $limitMB) { Write-Host "Larger than $limitMB MB" -ForegroundColor Red; exit 1 }
exit 0
