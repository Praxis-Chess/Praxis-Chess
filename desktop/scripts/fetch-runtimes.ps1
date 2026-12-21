# Downloads what the desktop app bundles (PostgreSQL, Stockfish, Java), checks each file against the
# SHA-256 pinned in desktop\runtimes.json, and trims it into desktop\build\runtimes.
#   fetch-runtimes.ps1            download what is missing, then build the runtimes
#   fetch-runtimes.ps1 -List      only show what would be downloaded
# Safe to run again: finished downloads are kept, interrupted ones resume. Writes only inside desktop\build.
param([switch]$List)
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
$build = Join-Path $desktop "build"
$downloads = Join-Path $build "downloads"
$out = Join-Path $build "runtimes"
$pins = Get-Content (Join-Path $desktop "runtimes.json") -Raw | ConvertFrom-Json
Add-Type -AssemblyName System.IO.Compression.FileSystem

if ($List) {
  foreach ($p in $pins.PSObject.Properties) {
    "{0,-10} {1,-12} {2,5} MB  {3}" -f $p.Name, $p.Value.version, [math]::Round($p.Value.bytes / 1MB), $p.Value.url
  }
  exit 0
}

function Get-Pinned($pin) {
  $file = Join-Path $downloads (Split-Path -Leaf $pin.url)
  if (-not (Test-Path $file)) {
    $part = "$file.part"
    Write-Host "Downloading $(Split-Path -Leaf $file) ($([math]::Round($pin.bytes / 1MB)) MB)"
    $have = 0; if (Test-Path $part) { $have = (Get-Item $part).Length }
    if ($have -lt $pin.bytes) {
      curl.exe --fail --location --silent --show-error --retry 3 --continue-at - --output $part $pin.url
      if ($LASTEXITCODE) { throw "Download failed ($LASTEXITCODE): $($pin.url)" }
    }
    Move-Item $part $file
  }
  $sha = (Get-FileHash $file -Algorithm SHA256).Hash.ToLower()
  if ($sha -ne $pin.sha256) { Remove-Item $file; throw "Checksum mismatch, file removed: $file (got $sha)" }
  return $file
}

# Extracts the entries $map returns a relative path for; $null skips an entry.
function Expand-Some($zip, $target, [scriptblock]$map) {
  $full = [IO.Path]::GetFullPath($target) + "\"
  $z = [IO.Compression.ZipFile]::OpenRead($zip)
  try {
    foreach ($e in $z.Entries) {
      if ($e.FullName.EndsWith("/")) { continue }
      $rel = & $map $e.FullName
      if (-not $rel) { continue }
      $to = [IO.Path]::GetFullPath((Join-Path $target $rel))
      if (-not $to.StartsWith($full)) { throw "Unsafe path in ${zip}: $($e.FullName)" }
      [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($to)) | Out-Null
      [IO.Compression.ZipFileExtensions]::ExtractToFile($e, $to, $true)
    }
  } finally { $z.Dispose() }
}

function Get-SizeMB($dir) { [math]::Round((Get-ChildItem $dir -Recurse -File | Measure-Object Length -Sum).Sum / 1MB) }

New-Item -ItemType Directory -Force $downloads, $out | Out-Null
$pgZip = Get-Pinned $pins.postgres
$sfZip = Get-Pinned $pins.stockfish
$jdkZip = Get-Pinned $pins.temurin

# Rebuilt from the checked downloads every time, so a half-finished run leaves nothing behind.
foreach ($d in "pgsql", "engine", "runtime", "licenses") {
  $p = Join-Path $out $d
  if (Test-Path $p) { Remove-Item $p -Recurse -Force }
}
$jdk = Join-Path $build "jdk"
if (Test-Path $jdk) { Remove-Item $jdk -Recurse -Force }
$licenses = Join-Path $out "licenses"
New-Item -ItemType Directory -Force $licenses | Out-Null

Write-Host "PostgreSQL: server and command-line tools only"
Expand-Some $pgZip (Join-Path $out "pgsql") {
  param($n)
  if ($n -match '(?i)pgadmin|stackbuilder|/wx[^/]*\.dll$|\.pdb$|\.lib$|^pgsql/share/(doc|man)/') { return $null }
  if ($n -match '^pgsql/(bin|lib|share)/') { return $n.Substring(6) }
  return $null
}
Expand-Some $pgZip (Join-Path $licenses "postgresql") {
  param($n)
  # The server's licence and its tools' third-party notices; pgAdmin and StackBuilder are not shipped.
  if ($n -match '(?i)^pgsql/[^/]*licen[sc]e[^/]*$' -and $n -notmatch '(?i)pgadmin|stackbuilder') { return $n.Substring(6) }
  return $null
}

Write-Host "Stockfish: the universal build picks the fastest code for the CPU at run time"
$engine = Join-Path $out "engine"
Expand-Some $sfZip $engine {
  param($n) if ($n -match '(?i)stockfish[^/]*\.exe$') { return "stockfish.exe" }; return $null
}
if (-not (Test-Path (Join-Path $engine "stockfish.exe"))) { throw "No stockfish .exe inside $sfZip" }
Expand-Some $sfZip (Join-Path $licenses "stockfish") {
  param($n) if ($n -match '(?i)/(copying\.txt|authors)$') { return (Split-Path -Leaf $n) }; return $null
}
[IO.File]::WriteAllText((Join-Path $licenses "stockfish\SOURCE.txt"),
  "Stockfish $($pins.stockfish.version), GNU GPL v3 (Copying.txt).`r`nSource: https://github.com/official-stockfish/Stockfish/tree/$($pins.stockfish.version)`r`n")

Write-Host "Java: a runtime with only the modules Praxis needs"
Expand-Some $jdkZip $jdk { param($n) return $n.Substring($n.IndexOf("/") + 1) }
$runtime = Join-Path $out "runtime"
$modules = "java.se,jdk.unsupported,jdk.crypto.ec,jdk.crypto.mscapi,jdk.localedata,jdk.zipfs,jdk.management"
& (Join-Path $jdk "bin\jlink.exe") --add-modules $modules --strip-debug --no-header-files --no-man-pages --compress zip-6 --generate-cds-archive --output $runtime
if ($LASTEXITCODE) { throw "jlink failed ($LASTEXITCODE)" }

# --generate-cds-archive: the base class archive the app's own class cache builds on (faster starts).
# A clean Windows has no Visual C++ runtime; PostgreSQL needs it, and Java ships it.
foreach ($dll in "vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll") {
  $from = Join-Path $runtime "bin\$dll"
  $to = Join-Path $out "pgsql\bin\$dll"
  if ((Test-Path $from) -and -not (Test-Path $to)) { Copy-Item $from $to }
}

Write-Host ""
foreach ($d in "pgsql", "engine", "runtime") { "{0,-8} {1,4} MB" -f $d, (Get-SizeMB (Join-Path $out $d)) }
