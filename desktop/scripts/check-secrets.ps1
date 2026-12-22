# Checks that no secret got into what is shipped: the staged program folder, or an unpacked installer.
#   - no configuration file but the desktop app's own (app\application.yml, which must equal desktop\app\application.yml)
#   - no .env, key or credentials file
#   - with -Marker: that text in no file, and in no entry of any JAR or zip inside (the release build plants a decoy
#     application.yml holding a marker before it builds, so a build that picks up local configuration fails here)
#
#   check-secrets.ps1                                  the staged folder in desktop\build\stage
#   check-secrets.ps1 -Path <folder> -Marker <text>
param([string]$Path, [string]$Marker)
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
if (-not $Path) { $Path = Join-Path $desktop "build\stage\Praxis Chess" }
if (-not (Test-Path $Path)) { throw "Nothing to check at $Path" }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$problems = New-Object System.Collections.Generic.List[string]
$root = (Resolve-Path $Path).Path

# File names that are never shipped. Checked inside archives too.
$forbidden = '(^|[\\/])(\.env(\..*)?|.*\.pem|.*\.p12|.*\.pfx|id_rsa.*|credentials\.json|secrets?\.ya?ml|application(-[^\\/]*)?\.(ya?ml|properties))$'
$shipped = Join-Path $root "app\application.yml"
$expected = Get-Content (Join-Path $desktop "app\application.yml") -Raw

function Test-Name([string]$name, [string]$where) {
  if ($name -match $forbidden) { $problems.Add("$where : $name") }
}

$markerBytes = if ($Marker) { [Text.Encoding]::UTF8.GetBytes($Marker) } else { $null }
function Test-Bytes([byte[]]$bytes, [string]$where) {
  if (-not $markerBytes) { return }
  # Latin-1 keeps one char per byte, so IndexOf finds the marker in text and binary files alike.
  $text = [Text.Encoding]::GetEncoding(28591).GetString($bytes)
  if ($text.IndexOf($Marker, [StringComparison]::Ordinal) -ge 0) { $problems.Add("marker in $where") }
}

$files = Get-ChildItem $root -Recurse -File
foreach ($f in $files) {
  $rel = $f.FullName.Substring($root.Length + 1)
  if ($f.FullName -eq $shipped) {
    if ((Get-Content $f.FullName -Raw) -ne $expected) { $problems.Add("$rel differs from desktop\app\application.yml") }
  } else {
    Test-Name $rel "file"
  }
  if ($f.Extension -in ".jar", ".zip") {
    $zip = [IO.Compression.ZipFile]::OpenRead($f.FullName)
    try {
      foreach ($e in $zip.Entries) {
        Test-Name $e.FullName $rel
        if ($markerBytes -and $e.Length -gt 0 -and $e.Length -lt 64MB) {
          $s = $e.Open(); $m = New-Object IO.MemoryStream
          try { $s.CopyTo($m) } finally { $s.Dispose() }
          Test-Bytes $m.ToArray() "$rel!$($e.FullName)"
        }
      }
    } finally { $zip.Dispose() }
  } elseif ($markerBytes -and $f.Length -lt 256MB) {
    Test-Bytes ([IO.File]::ReadAllBytes($f.FullName)) $rel
  }
}

if ($problems.Count) {
  Write-Host "Found what must not be shipped:" -ForegroundColor Red
  $problems | Select-Object -First 30 | ForEach-Object { Write-Host "  $_" }
  exit 1
}
Write-Host ("No secrets: {0} files checked in {1}{2}" -f $files.Count, $root, $(if ($Marker) { ", marker absent" } else { "" })) -ForegroundColor Green
