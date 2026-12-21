# Proof of concept: runs Praxis from the bundled parts alone. No Docker, no installed Java, no IntelliJ.
#   poc.ps1                          a folder with a space in its name
#   poc.ps1 -Names accent            "Zoe Test" with an accent        (Windows usernames like this exist)
#   poc.ps1 -Names nonlatin          a name in Devanagari
#   poc.ps1 -Names all               all three, one after another
#   poc.ps1 -Backup <file.sql.gz>    also loads a Docker backup and compares its row counts
#   poc.ps1 -Open                    opens the app in the browser and waits for Enter before stopping
# Needs fetch-runtimes.ps1 and build-jar.ps1 first. Everything happens in desktop\build\poc, on ports 8096 and
# 5436; your own database and app are not touched. No AI model runs: Ollama is pointed at nothing.
param(
  [ValidateSet("space", "accent", "nonlatin", "all")] [string]$Names = "space",
  [string]$Backup = "",
  [switch]$Open
)
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
$root = Split-Path -Parent $desktop
$build = Join-Path $desktop "build"
$AppPort = 8096
$DbPort = 5436
$script:failed = 0

Add-Type -AssemblyName System.IO.Compression
function Report($name, $ok, $detail = "") {
  if ($ok) { Write-Host ("  PASS  {0,-34} {1}" -f $name, $detail) -ForegroundColor Green }
  else { Write-Host ("  FAIL  {0,-34} {1}" -f $name, $detail) -ForegroundColor Red; $script:failed++ }
}

# PostgreSQL and Java read paths in the system's 8-bit code page: "Zoe" with an accent breaks initdb, and Devanagari
# breaks both. A folder link with a plain name in front of the real folder fixes every case. (Windows' short names,
# like "ZOTEST~1", do not: Java still fails on Devanagari, and many drives have them switched off.)
function Get-SafePath([string]$path, [string]$linkName) {
  if ($path -notmatch '[^\x20-\x7E]') { return $path }
  $link = Join-Path $build "poc\links\$linkName"
  New-Item -ItemType Directory -Force (Split-Path -Parent $link) | Out-Null
  if (Test-Path $link) { [IO.Directory]::Delete($link) }   # removes the link, never what it points to
  New-Item -ItemType Junction -Path $link -Target $path | Out-Null
  return $link
}

# Runs a program hidden and waits for it alone. Not Start-Process -Wait: that also waits for the server pg_ctl leaves running.
function Invoke-Hidden($exe, [string]$arguments, $cwd, [int]$seconds = 120) {
  $p = Start-Process -FilePath $exe -ArgumentList $arguments -WorkingDirectory $cwd -WindowStyle Hidden -PassThru
  $null = $p.Handle   # without this, ExitCode stays empty
  if (-not $p.WaitForExit($seconds * 1000)) { $p.Kill(); throw "$(Split-Path -Leaf $exe) took over $seconds s" }
  return $p.ExitCode
}

# Runs a tool and returns its output; optional text stream for standard input.
function Invoke-Tool($exe, [string]$arguments, $cwd, [IO.Stream]$stdin = $null) {
  $i = New-Object Diagnostics.ProcessStartInfo $exe, $arguments
  $i.WorkingDirectory = $cwd; $i.UseShellExecute = $false; $i.CreateNoWindow = $true
  $i.RedirectStandardOutput = $true; $i.RedirectStandardError = $true; $i.RedirectStandardInput = $true
  $p = [Diagnostics.Process]::Start($i)
  $out = $p.StandardOutput.ReadToEndAsync(); $err = $p.StandardError.ReadToEndAsync()
  try { if ($stdin) { $stdin.CopyTo($p.StandardInput.BaseStream) } } catch [IO.IOException] { }   # it stopped early; its exit code says why
  try { $p.StandardInput.Close() } catch [IO.IOException] { }
  $p.WaitForExit()
  return @{ code = $p.ExitCode; out = $out.Result.Trim(); err = $err.Result.Trim() }
}

function Test-PortFree([int]$port) {
  return -not (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue)
}

function Invoke-Case([string]$label, [string]$folder) {
  Write-Host "`n$label" -ForegroundColor Cyan
  $base = Join-Path $build "poc\$folder"
  if (Test-Path $base) { Remove-Item $base -Recurse -Force }
  $realProgram = Join-Path $base "Praxis Chess"
  $realData = Join-Path $base "PraxisChessData"
  New-Item -ItemType Directory -Force $realProgram, $realData, (Join-Path $realData "config"), (Join-Path $realData "logs"),
    (Join-Path $realData "backups") | Out-Null
  foreach ($d in "pgsql", "engine", "runtime") { Copy-Item (Join-Path $build "runtimes\$d") $realProgram -Recurse }
  Copy-Item (Join-Path $build "app") $realProgram -Recurse

  $program = Get-SafePath $realProgram "program"
  $data = Get-SafePath $realData "data"
  $bin = Join-Path $program "pgsql\bin"
  $java = $null
  $started = $false
  $script:player = ""
  $saved = @{}
  try {
    # -- database ------------------------------------------------------------------
    $bytes = New-Object byte[] 24
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $password = ($bytes | ForEach-Object { $_.ToString("x2") }) -join ""
    [IO.File]::WriteAllText((Join-Path $data "secret"), $password)
    $r = Invoke-Tool (Join-Path $bin "initdb.exe") ("-D postgres -U praxis_chess_user --pwfile secret -A scram-sha-256 " +
      "-E UTF8 --locale-provider=builtin --builtin-locale=C.UTF-8") $data
    Report "database created" ($r.code -eq 0) $(if ($r.code) { ($r.err -split "`n")[-1] })
    if ($r.code) { return }
    [IO.File]::AppendAllText((Join-Path $data "postgres\postgresql.conf"),
      "`nport = $DbPort`nlisten_addresses = '127.0.0.1'`nmax_connections = 30`nshared_buffers = 256MB`n")

    $watch = [Diagnostics.Stopwatch]::StartNew()
    $code = Invoke-Hidden (Join-Path $bin "pg_ctl.exe") "start -D postgres -l logs\postgres.log -w -t 60" $data
    $started = $code -eq 0
    Report "database started" $started ("{0:n1} s" -f $watch.Elapsed.TotalSeconds)
    if (-not $started) { Get-Content (Join-Path $data "logs\postgres.log") -Tail 5; return }

    $saved["PGPASSWORD"] = $env:PGPASSWORD; $env:PGPASSWORD = $password
    $conn = "-X -h 127.0.0.1 -p $DbPort -U praxis_chess_user"
    $psql = Join-Path $bin "psql.exe"
    $r = Invoke-Tool $psql "$conn -d postgres -v ON_ERROR_STOP=1 -c `"create database praxis_chess`"" $data
    if ($r.code) { Report "app database" $false $r.err; return }

    # -- a Docker backup -------------------------------------------------------------
    if ($Backup) {
      $file = (Resolve-Path $Backup).Path
      $in = New-Object IO.Compression.GZipStream ([IO.File]::OpenRead($file)), ([IO.Compression.CompressionMode]::Decompress)
      try { $r = Invoke-Tool $psql "$conn -d praxis_chess -q -v ON_ERROR_STOP=1" $data $in } finally { $in.Dispose() }
      Report "Docker backup loads" ($r.code -eq 0) $(if ($r.code) { ($r.err -split "`n")[0] } else { Split-Path -Leaf $file })
      $index = Join-Path (Split-Path -Parent $file) "index.jsonl"
      if ($r.code -eq 0 -and (Test-Path $index)) {
        $line = Get-Content $index | Where-Object { $_ -like "*$(Split-Path -Leaf $file)*" } | Select-Object -First 1
        if ($line) {
          $wrong = @(); $total = 0; $tables = 0
          foreach ($t in ($line | ConvertFrom-Json).rows.PSObject.Properties) {
            $n = (Invoke-Tool $psql "$conn -d praxis_chess -At -c `"select count(*) from public.$($t.Name)`"" $data).out
            $tables++; $total += [long]$t.Value
            if ([string]$t.Value -ne $n) { $wrong += "$($t.Name): $($t.Value) became $n" }
          }
          Report "every row is there" ($wrong.Count -eq 0) $(if ($wrong) { $wrong -join "; " } else { "$total rows in $tables tables" })
        }
      }
      # A dev backup may hold no Chess.com username: the dev setup keeps it in application.yml. The games say whose they
      # are, so the app is given that name, as the Phase 4 import will have to do.
      $q = "select coalesce((select chess_com_username from app_settings limit 1), " +
           "(select username from games group by username order by count(*) desc limit 1))"
      $script:player = (Invoke-Tool $psql "$conn -d praxis_chess -At -c `"$q`"" $data).out
    }

    # -- the app -------------------------------------------------------------------
    # The Docker settings, with the few that differ on a PC laid over them. Phase 2 gives the desktop its own file.
    Copy-Item (Join-Path $root "docker\app\application.yml") (Join-Path $data "config\application.yml")
    [IO.File]::WriteAllText((Join-Path $data "config\application-desktop.yml"), @"
server:
  address: 127.0.0.1
  port: $AppPort
spring:
  datasource:
    url: jdbc:postgresql://127.0.0.1:$DbPort/praxis_chess?ApplicationName=praxis-chess
praxis-chess:
  stockfish:
    path: `${PRAXIS_ENGINE}
  backup:
    dir: `${PRAXIS_BACKUPS}
    requests-dir: ""
logging:
  file:
    name: logs/praxis.log
"@)
    $vars = @{
      SPRING_PROFILES_ACTIVE = "desktop"; POSTGRES_PASSWORD = $password; PRAXIS_OLLAMA_URL = "http://127.0.0.1:1"
      PRAXIS_ENGINE = (Join-Path $program "engine\stockfish.exe"); PRAXIS_BACKUPS = (Join-Path $data "backups")
      JAVA_HOME = ""; PRAXIS_SETUP_DIR = ""; CHESS_COM_USERNAME = $script:player
    }
    foreach ($k in $vars.Keys) { $saved[$k] = [Environment]::GetEnvironmentVariable($k); Set-Item "env:$k" $vars[$k] }

    $watch.Restart()
    $jar = Join-Path $program "app\praxis-chess.jar"
    $java = Start-Process (Join-Path $program "runtime\bin\java.exe") "-XX:MaxRAMPercentage=25 -jar `"$jar`"" -WorkingDirectory $data -WindowStyle Hidden -PassThru
    $null = $java.Handle
    $url = "http://127.0.0.1:$AppPort"
    $up = $false
    while (-not $up -and -not $java.HasExited -and $watch.Elapsed.TotalSeconds -lt 120) {
      Start-Sleep -Milliseconds 400
      try { $up = (Invoke-RestMethod "$url/actuator/health" -TimeoutSec 3).status -eq "UP" } catch { }
    }
    Report "app started" $up ("{0:n1} s" -f $watch.Elapsed.TotalSeconds)
    if (-not $up) {
      $log = Join-Path $data "logs\praxis.log"
      if (Test-Path $log) { Select-String -Path $log -Pattern "ERROR|Caused by|Exception" | Select-Object -Last 8 | ForEach-Object { "        " + $_.Line } }
      return
    }

    $s = Invoke-RestMethod "$url/api/setup/status"
    foreach ($key in "database", "stockfish") {
      $c = $s.checks | Where-Object { $_.key -eq $key }
      Report "check: $key" ($c.state -eq "OK") $c.detail
    }
    $c = $s.checks | Where-Object { $_.key -eq "ollama" }
    Report "works without Ollama" ($c.state -eq "WARN") "reported, not fatal"
    Report "web page is served" ((Invoke-WebRequest "$url/progress" -UseBasicParsing).Content -match 'id="root"')
    if ($Backup) {
      $games = @(Invoke-RestMethod "$url/api/games")
      if ($games.Count -eq 1 -and $games[0] -is [array]) { $games = $games[0] }
      Report "your games are listed" ($games.Count -gt 0) "$($games.Count) games"
    }

    $open = Get-NetTCPConnection -State Listen -LocalPort $AppPort, $DbPort | Where-Object { $_.LocalAddress -notin "127.0.0.1", "::1" }
    Report "closed to the network" (-not $open) "127.0.0.1 only"
    $mem = { param($ids) [math]::Round((Get-Process -Id $ids -ErrorAction SilentlyContinue | Measure-Object WorkingSet64 -Sum).Sum / 1MB) }
    Write-Host ("        memory: app {0} MB" -f (& $mem $java.Id))

    if ($Open) { Start-Process $url; Read-Host "`n  Praxis is open in your browser. Press Enter here to stop it" | Out-Null }
  } finally {
    # Phase 2 adds an orderly stop for the app; here it is simply ended, which the database survives.
    if ($java -and -not $java.HasExited) { & taskkill.exe /PID $java.Id /T /F | Out-Null; $java.WaitForExit(10000) | Out-Null }
    if ($started) {
      $code = Invoke-Hidden (Join-Path $bin "pg_ctl.exe") "stop -D postgres -m fast -w -t 60" $data
      Report "database stopped" ($code -eq 0)
    }
    foreach ($k in $saved.Keys) { [Environment]::SetEnvironmentVariable($k, $saved[$k]) }
  }
  Start-Sleep -Seconds 1
  $left = Get-Process java, postgres, stockfish -ErrorAction SilentlyContinue | Where-Object {
    $_.Path -and ($_.Path.StartsWith($program) -or $_.Path.StartsWith($realProgram)) }
  Report "nothing left running" (-not $left) ($left.ProcessName -join ", ")
}

foreach ($need in "runtimes\pgsql\bin\postgres.exe", "runtimes\engine\stockfish.exe", "runtimes\runtime\bin\java.exe", "app\praxis-chess.jar") {
  if (-not (Test-Path (Join-Path $build $need))) { throw "Missing desktop\build\$need. Run fetch-runtimes.ps1, then build-jar.ps1." }
}
foreach ($p in $AppPort, $DbPort) { if (-not (Test-PortFree $p)) { throw "Port $p is in use. Close what uses it and try again." } }
if ($Backup -and -not (Test-Path $Backup)) { throw "No such backup: $Backup" }
Write-Host ("Docker is {0}; the proof of concept does not use it." -f $(if (Get-Process "com.docker.backend" -ErrorAction SilentlyContinue) { "running" } else { "off" }))

$all = [ordered]@{
  space    = @("Folder with a space", "Praxis Test")
  accent   = @("Folder with an accent", "Zo$([char]0x00EB) Test")
  nonlatin = @("Folder in Devanagari", ((0x0930, 0x0915, 0x094D, 0x0937, 0x093F, 0x0924 | ForEach-Object { [char]$_ }) -join "") + " Test")
}
foreach ($k in $all.Keys) { if ($Names -eq "all" -or $Names -eq $k) { Invoke-Case $all[$k][0] $all[$k][1] } }

Write-Host ""
if ($script:failed) { Write-Host "$($script:failed) check(s) failed. Logs: desktop\build\poc\<folder>\PraxisChessData\logs" -ForegroundColor Red; exit 1 }
Write-Host "All checks passed." -ForegroundColor Green
