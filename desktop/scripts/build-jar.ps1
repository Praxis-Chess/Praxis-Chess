# Builds the app JAR for the desktop app from the last COMMIT, never from the working folder:
# your own application.yml is not in git, so it cannot end up inside.
# Needs Node.js, and the JDK that fetch-runtimes.ps1 unpacks. Result: desktop\build\app\praxis-chess.jar
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
$root = Split-Path -Parent $desktop
$build = Join-Path $desktop "build"
$src = Join-Path $build "src"
$jdk = Join-Path $build "jdk"
if (-not (Test-Path (Join-Path $jdk "bin\javac.exe"))) { throw "Run fetch-runtimes.ps1 first: it unpacks the JDK this build uses." }
Add-Type -AssemblyName System.IO.Compression.FileSystem

if (Test-Path $src) { Remove-Item $src -Recurse -Force }
New-Item -ItemType Directory -Force $src, (Join-Path $build "app") | Out-Null
$zip = Join-Path $build "src.zip"
git -C $root archive --format=zip -o $zip HEAD backend frontend
if ($LASTEXITCODE) { throw "git archive failed" }
[IO.Compression.ZipFile]::ExtractToDirectory($zip, $src)
Remove-Item $zip
if (Test-Path (Join-Path $src "backend\src\main\resources\application.yml")) { throw "application.yml is in git: refusing to build" }
Write-Host "Building commit $(git -C $root log -1 --format='%h %s')"

Push-Location (Join-Path $src "frontend")
try {
  npm.cmd ci --no-audit --no-fund --loglevel=error
  if ($LASTEXITCODE) { throw "npm ci failed" }
  npm.cmd run build
  if ($LASTEXITCODE) { throw "The frontend build failed" }
} finally { Pop-Location }

$oldHome = $env:JAVA_HOME
$env:JAVA_HOME = $jdk
Push-Location (Join-Path $src "backend")
try {
  .\mvnw.cmd -B -q -DskipTests "-Dskip.npm" "-Dskip.installnodenpm" package
  if ($LASTEXITCODE) { throw "The Maven build failed" }
} finally { Pop-Location; $env:JAVA_HOME = $oldHome }

$jar = Get-ChildItem (Join-Path $src "backend\target\praxis-chess-*.jar") | Select-Object -First 1
$z = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
try {
  $names = $z.Entries | ForEach-Object { $_.FullName }
  $bad = $names | Where-Object { $_ -match '(^|/)(application(-[^/]*)?\.(yml|yaml|properties)|\.env[^/]*)$' }
  if ($bad) { throw "The JAR holds configuration it must not: $($bad -join ', ')" }
  if ($names -notcontains "BOOT-INF/classes/static/index.html") { throw "The JAR has no web app inside" }
} finally { $z.Dispose() }
Copy-Item $jar.FullName (Join-Path $build "app\praxis-chess.jar") -Force
"Built desktop\build\app\praxis-chess.jar ({0} MB), no configuration inside" -f [math]::Round($jar.Length / 1MB)
