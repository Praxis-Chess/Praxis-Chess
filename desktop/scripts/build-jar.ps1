# Builds the app JAR for the desktop app from the last COMMIT: your own application.yml is not in git, so it
# cannot end up inside.
#   build-jar.ps1                 from the last commit (what a release uses)
#   build-jar.ps1 -WorkingTree    from your uncommitted files too, for testing; still only files git would
#                                 commit, so ignored ones (application.yml, .env) stay out
# Needs Node.js and the runtimes from fetch-runtimes.ps1. Result: desktop\build\app (the app, unpacked, with its
# class cache). Starts Java once to make that cache: from this computer's terminal, not from a sandboxed shell.
param([switch]$WorkingTree)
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
if ($WorkingTree) {
  # Tracked and new files, as git would commit them; deleted ones are skipped.
  $files = git -C $root ls-files --cached --others --exclude-standard -- backend frontend
  if ($LASTEXITCODE) { throw "git ls-files failed" }
  foreach ($f in $files) {
    $from = Join-Path $root $f
    if (-not (Test-Path -LiteralPath $from -PathType Leaf)) { continue }
    $to = Join-Path $src $f
    [IO.Directory]::CreateDirectory((Split-Path -Parent $to)) | Out-Null
    Copy-Item -LiteralPath $from $to
  }
  Write-Host "Building the working tree on $(git -C $root log -1 --format='%h') (not a release build)"
} else {
  $zip = Join-Path $build "src.zip"
  git -C $root archive --format=zip -o $zip HEAD backend frontend
  if ($LASTEXITCODE) { throw "git archive failed" }
  [IO.Compression.ZipFile]::ExtractToDirectory($zip, $src)
  Remove-Item $zip
  Write-Host "Building commit $(git -C $root log -1 --format='%h %s')"
}
if (Test-Path (Join-Path $src "backend\src\main\resources\application.yml")) { throw "application.yml would be built in: refusing" }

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
# Unpacked (Spring Boot's "extract" layout: a small praxis-chess.jar beside lib\): classes load straight from
# files, and the class cache the app writes on its first stop can hold them, so later starts are faster.
$app = Join-Path $build "app"
if (Test-Path $app) { Remove-Item $app -Recurse -Force }
& (Join-Path $jdk "bin\java.exe") -Djarmode=tools -jar $jar.FullName extract --destination $app
if ($LASTEXITCODE) { throw "Could not unpack the JAR" }
# One name whatever the version, for the window and the scripts that start it.
Get-ChildItem (Join-Path $app "praxis-chess-*.jar") | Rename-Item -NewName "praxis-chess.jar"

# The class cache: one start of the app records the classes it loads into app\praxis.jsa, and every later start
# maps them in at once (about 12 s instead of 20). Made here, not on the player's computer, where recording makes
# the first start take over a minute. Needs a database for that one start: a throwaway one, then deleted.
# It must be made by the Java runtime that ships, and is used only when the app starts from app\ with
# "-XX:SharedArchiveFile=praxis.jsa -jar praxis-chess.jar".
$runtime = Join-Path $build "runtimes"
$java = Join-Path $runtime "runtime\bin\java.exe"
$pgBin = Join-Path $runtime "pgsql\bin"
if (-not (Test-Path $java) -or -not (Test-Path (Join-Path $pgBin "postgres.exe"))) { throw "Run fetch-runtimes.ps1 first: the class cache is made with the runtimes that ship." }
$db = Join-Path $build "cache-db"
if (Test-Path $db) { Remove-Item $db -Recurse -Force }
$port = 5437
& (Join-Path $pgBin "initdb.exe") -D $db -U praxis_chess_user -A trust -E UTF8 --locale-provider=builtin --builtin-locale=C.UTF-8 --no-sync | Out-Null
if ($LASTEXITCODE) { throw "initdb failed for the class-cache database" }
$p = Start-Process (Join-Path $pgBin "pg_ctl.exe") "start -D `"$db`" -l `"$db\pg.log`" -w -t 60 -o `"-p $port -h 127.0.0.1`"" -WindowStyle Hidden -PassThru
$null = $p.Handle; $p.WaitForExit()
if ($p.ExitCode) { throw "The class-cache database did not start" }
try {
  & (Join-Path $pgBin "psql.exe") -X -q -h 127.0.0.1 -p $port -U praxis_chess_user -d postgres -c "create database praxis_chess"
  $keep = @{}
  $vars = @{ SPRING_CONFIG_LOCATION = "file:$desktop\app\application.yml"; PRAXIS_DB_PORT = "$port"; PRAXIS_PORT = "0"
             POSTGRES_PASSWORD = ""; PRAXIS_LOGS = $db; PRAXIS_OLLAMA_URL = "http://127.0.0.1:1"
             PRAXIS_ENGINE = (Join-Path $runtime "engine\stockfish.exe"); JAVA_HOME = "" }
  foreach ($k in $vars.Keys) { $keep[$k] = [Environment]::GetEnvironmentVariable($k); [Environment]::SetEnvironmentVariable($k, $vars[$k]) }
  $t = Start-Process $java "-XX:ArchiveClassesAtExit=praxis.jsa -Dspring.context.exit=onRefresh -jar praxis-chess.jar" -WorkingDirectory $app -WindowStyle Hidden -PassThru
  $null = $t.Handle
  if (-not $t.WaitForExit(300000)) { $t.Kill(); throw "The class-cache run took over 5 minutes" }
  foreach ($k in $keep.Keys) { [Environment]::SetEnvironmentVariable($k, $keep[$k]) }
  if ($t.ExitCode -or -not (Test-Path (Join-Path $app "praxis.jsa"))) { throw "The class cache was not made (exit $($t.ExitCode)); see $db\praxis.log" }
} finally {
  $s = Start-Process (Join-Path $pgBin "pg_ctl.exe") "stop -D `"$db`" -m fast -w" -WindowStyle Hidden -PassThru
  $null = $s.Handle; $s.WaitForExit()
}
Remove-Item $db -Recurse -Force
"Built desktop\build\app ({0} MB JAR, unpacked, class cache {1} MB), no configuration inside" -f `
  [math]::Round($jar.Length / 1MB), [math]::Round((Get-Item (Join-Path $app "praxis.jsa")).Length / 1MB)
