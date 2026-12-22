# Checks the window from a staged program folder (stage.ps1), with a test data folder of its own:
#   first start (the database is made), the app answers on 127.0.0.1 only, a second start leaves one window,
#   "--quit" stops everything in order, a second start is quicker, ending the window in Task Manager style takes
#   PostgreSQL and Java with it, and the next start recovers.
#   check-window.ps1                        the staged folder in desktop\build\stage
#   check-window.ps1 -Names all             also from folders named with an accent and in Devanagari
#   check-window.ps1 -Names odd             only those two
#   check-window.ps1 -Program <folder>      an installed copy instead of the staged one
#   check-window.ps1 -Backup <file.sql.gz>  in the plain folder, also imports this Docker snapshot through Settings
#                                           and checks the window restarts the app to restore it (default: the
#                                           newest in backups\dev, if any; -Backup none to skip)
# Run it from this computer's terminal: Java cannot start inside a sandboxed shell. It never touches your real data
# (%LOCALAPPDATA%\PraxisChessData): the data goes to desktop\build\check.
param([ValidateSet("plain", "odd", "all")][string]$Names = "plain", [string]$Backup, [string]$Program)
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
$build = Join-Path $desktop "build"
$stage = if ($Program) { $Program } else { Join-Path $build "stage\Praxis Chess" }
if (-not (Test-Path (Join-Path $stage "Praxis Chess.exe"))) { throw "No Praxis Chess.exe in $stage. Run stage.ps1 first." }
if (-not $Backup) {
  $Backup = Get-ChildItem (Join-Path (Split-Path -Parent $desktop) "backups\dev\praxis-*.sql.gz") -ErrorAction SilentlyContinue |
    Sort-Object Name | Select-Object -Last 1 -ExpandProperty FullName
}
if ($Backup -eq "none") { $Backup = $null }
$script:failed = 0

function Report([string]$name, [bool]$ok, [string]$detail = "") {
  if ($ok) { Write-Host ("  PASS  {0,-38} {1}" -f $name, $detail) -ForegroundColor Green }
  else { Write-Host ("  FAIL  {0,-38} {1}" -f $name, $detail) -ForegroundColor Red; $script:failed++ }
}

# Our processes: those whose program file is inside the program folder, or one of the folder links (looked up each
# time: the window makes its link at the first start).
function Get-Ours([string]$program) {
  $roots = Get-Roots $program
  Get-CimInstance Win32_Process | Where-Object {
    $exe = $_.ExecutablePath
    $exe -and ($roots | Where-Object { $exe.StartsWith($_, [StringComparison]::OrdinalIgnoreCase) })
  }
}

function Get-Roots([string]$program) {
  $roots = @($program)
  $links = Join-Path $env:ProgramData "PraxisChess\links"
  if (Test-Path $links) { $roots += (Get-ChildItem $links -Directory | ForEach-Object FullName) }
  return $roots
}

function Wait-Line([string]$log, [string]$pattern, [int]$after, [int]$seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $seconds) {
    if (Test-Path $log) {
      $lines = @(Get-Content $log)
      $hit = $lines | Select-Object -Skip $after | Where-Object { $_ -match $pattern } | Select-Object -First 1
      if ($hit) { return @{ line = $hit; seconds = $watch.Elapsed.TotalSeconds } }
    }
    Start-Sleep -Milliseconds 300
  }
  return $null
}

function Get-LineCount([string]$log) { if (Test-Path $log) { @(Get-Content $log).Count } else { 0 } }

function Start-Window([string]$exe, [string]$data, [string[]]$arguments = @()) {
  $env:PRAXIS_DATA_DIR = $data
  try {
    if ($arguments) { return Start-Process $exe -ArgumentList $arguments -PassThru }
    return Start-Process $exe -PassThru
  } finally { Remove-Item env:PRAXIS_DATA_DIR }
}

function Wait-Gone([string]$roots, [int]$seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $seconds) {
    if (-not (Get-Ours $roots)) { return $true }
    Start-Sleep -Milliseconds 300
  }
  return $false
}

function Invoke-Case([string]$label, [string]$program, [string]$data) {
  Write-Host "`n$label" -ForegroundColor Cyan
  $exe = Join-Path $program "Praxis Chess.exe"
  $log = Join-Path $data "logs\window.log"
  if (Test-Path $data) { Remove-Item $data -Recurse -Force }
  $roots = $program
  if (Get-Ours $roots) { Report "nothing of ours running before" $false "stop it first"; return }

  # -- first start ---------------------------------------------------------------------------------------------
  $w = Start-Window $exe $data
  $ready = Wait-Line $log "Praxis answers on|could not|incomplete|taking too long" 0 300
  $ok = $ready -and $ready.line -match "Praxis answers on (\d+)"
  Report "first start: Praxis answers" $ok $(if ($ready) { "{0:n1} s; {1}" -f $ready.seconds, ($ready.line -replace '^\S+\s+\S*\s+', '') } else { "nothing in 300 s" })
  if (-not $ok) { if (Test-Path $log) { Get-Content $log -Tail 8 }; Stop-Process -Id $w.Id -Force -ErrorAction SilentlyContinue; return }
  $port = [int]$Matches[1]
  $config = Get-Content (Join-Path $data "config.json") | ConvertFrom-Json
  Report "ports saved" ($config.app_port -eq $port -and $config.db_port) "app $($config.app_port), database $($config.db_port)"
  Report "database made on first run" (Test-Path (Join-Path $data "postgres\PG_VERSION"))
  $s = Invoke-RestMethod "http://127.0.0.1:$port/api/setup/status"
  Report "app is the desktop install" ($s.install -eq "desktop")
  foreach ($key in "database", "stockfish") {
    $c = $s.checks | Where-Object { $_.key -eq $key }
    Report "check: $key" ($c.state -eq "OK") $c.detail
  }
  $open = Get-NetTCPConnection -State Listen -LocalPort $config.app_port, $config.db_port -ErrorAction SilentlyContinue |
    Where-Object { $_.LocalAddress -notin "127.0.0.1", "::1" }
  Report "closed to the network" (-not $open) "127.0.0.1 only"
  Report "refused without the window's token" ((& curl.exe -s -o NUL -w "%{http_code}" "http://127.0.0.1:$port/api/desktop/hello") -eq "403")
  $names = (Get-Ours $roots | ForEach-Object Name | Sort-Object -Unique) -join ", "
  Report "Java and PostgreSQL run" ($names -match "java" -and $names -match "postgres") $names

  # -- a second start --------------------------------------------------------------------------------------------
  $second = Start-Window $exe $data
  $done = $second.WaitForExit(10000)
  Report "a second start leaves one window" ($done -and -not $w.HasExited) "the second ended at once"

  # -- --quit, as the installer does it ----------------------------------------------------------------------------
  $watch = [Diagnostics.Stopwatch]::StartNew()
  $q = Start-Window $exe $data @("--quit")
  $quitDone = $q.WaitForExit(120000)
  Report "--quit stops it in order" ($quitDone -and $q.ExitCode -eq 0 -and $w.HasExited) ("{0:n1} s" -f $watch.Elapsed.TotalSeconds)
  Report "nothing left running" (Wait-Gone $roots 10) ((Get-Ours $roots | ForEach-Object Name) -join ", ")
  $wlog = Get-Content $log -Raw
  Report "app stopped itself" ($wlog -match "app stopped \(exit code: 0\)") ""
  Report "database stopped in order" ($wlog -match "database stopped")

  # -- second start: no setup ---------------------------------------------------------------------------------------
  $after = Get-LineCount $log
  $w = Start-Window $exe $data
  $ready = Wait-Line $log "Praxis answers on|could not|incomplete|taking too long" $after 300
  Report "second start: Praxis answers" ($ready -and $ready.line -match "Praxis answers") $(if ($ready) { "{0:n1} s" -f $ready.seconds })
  $again = (Get-Content $log | Select-Object -Skip $after) -match "first run"
  Report "no setup the second time" (-not $again)

  # -- Settings → Backups → Import: the app restarts, the window waits, the restore lands ---------------------------
  if ($Backup -and $label -eq "Plain folder") {
    $after = Get-LineCount $log
    $code = & curl.exe -s -o NUL -w "%{http_code}" -F "file=@$Backup" "http://127.0.0.1:$port/api/backups/import"
    Report "import is accepted" ($code -eq "202") "HTTP $code, $(Split-Path -Leaf $Backup)"
    $restart = Wait-Line $log "asked to be started again" $after 30
    Report "the window restarts the app" ($null -ne $restart)
    $ready = Wait-Line $log "Praxis answers on|could not|stopped unexpectedly|taking too long" $after 600
    Report "Praxis answers after the restore" ($ready -and $ready.line -match "Praxis answers") $(if ($ready) { "{0:n1} s" -f $ready.seconds })
    $b = Invoke-RestMethod "http://127.0.0.1:$port/api/backups"
    Report "the restore says it worked" ($b.last_restore.ok -eq $true) "undo: $($b.last_restore.undo)"
    $games = @(Invoke-RestMethod "http://127.0.0.1:$port/api/games")
    if ($games.Count -eq 1 -and $games[0] -is [array]) { $games = $games[0] }
    $player = Invoke-RestMethod "http://127.0.0.1:$port/api/settings/player"
    Report "the games are there, under their player" ($games.Count -gt 0 -and $player.username) "$($games.Count) games, $($player.username) ($($player.source))"
    $snaps = @($b.snapshots | ForEach-Object reason)
    Report "the data from before was saved first" ($snaps -contains "before-restore" -and $snaps -contains "imported") ($snaps -join ", ")
  }

  # -- the window is ended (crash, Task Manager) ----------------------------------------------------------------------
  Stop-Process -Id $w.Id -Force
  Report "ending the window ends ours too" (Wait-Gone $roots 15) ((Get-Ours $roots | ForEach-Object Name) -join ", ")
  $after = Get-LineCount $log
  $w = Start-Window $exe $data
  $ready = Wait-Line $log "Praxis answers on|could not|incomplete|taking too long" $after 300
  Report "next start recovers" ($ready -and $ready.line -match "Praxis answers") $(if ($ready) { "{0:n1} s" -f $ready.seconds })
  $q = Start-Window $exe $data @("--quit")
  $null = $q.WaitForExit(120000)
  Report "and stops again" (Wait-Gone $roots 15)
}

$cases = @()
if ($Names -ne "odd") { $cases += @{ label = "Plain folder"; folder = "plain" } }
if ($Names -ne "plain") {
  $cases += @{ label = "Accented folder"; folder = "Zo$([char]0x00EB) Test" }
  $cases += @{ label = "Devanagari folder"; folder = "$([char]0x0926)$([char]0x0947)$([char]0x0935) Test" }
}
foreach ($c in $cases) {
  $base = Join-Path $build "check\$($c.folder)"
  $program = $stage
  if ($c.folder -ne "plain") {
    # a copy of the staged folder under the odd name, so the program and the data both need links
    $program = Join-Path $base "Praxis Chess"
    robocopy $stage $program /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
    if ($LASTEXITCODE -ge 8) { throw "copy to $program failed" }
  }
  Invoke-Case $c.label $program (Join-Path $base "PraxisChessData")
}

Write-Host ""
if ($script:failed) { Write-Host "$script:failed check(s) failed" -ForegroundColor Red; exit 1 }
Write-Host "All checks passed" -ForegroundColor Green
