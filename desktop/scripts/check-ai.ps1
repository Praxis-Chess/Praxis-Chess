# Checks the desktop app's AI set-up for real, from the staged program folder (stage.ps1), with test data folders of
# its own. Downloads for real: Ollama (1.8 GB) and the models (3.8 GB), into desktop\build\check-ai, deleted at the end.
#   1. An installed Ollama (this PC's own): Praxis starts it on its own port with the player's models, uses them,
#      and stops it again. Skipped when this PC has none.
#   2. A PC with no Ollama (pretended): "Set up AI" downloads Ollama and the models; the download is cut off half-way
#      and resumes; a Docker snapshot is imported; one mistake gets the trained model's commentary; "Remove AI files"
#      takes it all away again.
#   check-ai.ps1                          both
#   check-ai.ps1 -Only installed          only 1 (no downloads)
#   check-ai.ps1 -Backup <file.sql.gz>    the snapshot for step 2 (default: the newest in backups\dev)
# Run it from this computer's terminal.
param([ValidateSet("both", "installed", "none")][string]$Only = "both", [string]$Backup)
$ErrorActionPreference = "Continue"
$desktop = Split-Path -Parent $PSScriptRoot
$root = Split-Path -Parent $desktop
$build = Join-Path $desktop "build"
$exe = Join-Path $build "stage\Praxis Chess\Praxis Chess.exe"
$base = Join-Path $build "check-ai"
if (-not (Test-Path $exe)) { throw "Run stage.ps1 first." }
if (-not $Backup) {
  $Backup = Get-ChildItem (Join-Path $root "backups\dev\praxis-*.sql.gz") -ErrorAction SilentlyContinue |
    Sort-Object Name | Select-Object -Last 1 -ExpandProperty FullName
}
$script:failed = 0

function Report([string]$name, [bool]$ok, [string]$detail = "") {
  if ($ok) { Write-Host ("  PASS  {0,-42} {1}" -f $name, $detail) -ForegroundColor Green }
  else { Write-Host ("  FAIL  {0,-42} {1}" -f $name, $detail) -ForegroundColor Red; $script:failed++ }
}

function Wait-Line([string]$log, [string]$pattern, [int]$after, [int]$seconds) {
  $watch = [Diagnostics.Stopwatch]::StartNew()
  while ($watch.Elapsed.TotalSeconds -lt $seconds) {
    if (Test-Path $log) {
      $hit = @(Get-Content $log) | Select-Object -Skip $after | Where-Object { $_ -match $pattern } | Select-Object -First 1
      if ($hit) { return $hit }
    }
    Start-Sleep -Milliseconds 500
  }
  return $null
}

function Get-LineCount([string]$log) { if (Test-Path $log) { @(Get-Content $log).Count } else { 0 } }

# Starts the window with a data folder and extra variables; waits until Praxis answers. Returns its port.
function Start-Praxis([string]$data, [hashtable]$vars = @{}) {
  $log = Join-Path $data "logs\window.log"
  $after = Get-LineCount $log
  $saved = @{}
  $vars["PRAXIS_DATA_DIR"] = $data
  foreach ($k in $vars.Keys) { $saved[$k] = [Environment]::GetEnvironmentVariable($k); [Environment]::SetEnvironmentVariable($k, $vars[$k]) }
  try { $null = Start-Process $exe -PassThru } finally { foreach ($k in $saved.Keys) { [Environment]::SetEnvironmentVariable($k, $saved[$k]) } }
  $line = Wait-Line $log "Praxis answers on (\d+)|could not|incomplete|taking too long" $after 300
  if ($line -match "Praxis answers on (\d+)") { return [int]$Matches[1] }
  Write-Host "    $line"
  return 0
}

function Stop-Praxis([string]$data) {
  $p = Start-Process $exe -ArgumentList "--quit" -PassThru
  $null = $p.WaitForExit(120000)
}

function Get-Plan([int]$port) { Invoke-RestMethod "http://127.0.0.1:$port/api/setup/ai" }

function Test-Port([int]$port) {
  [bool](Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue)
}

if (Test-Path $base) { Remove-Item $base -Recurse -Force }
try {
  # -- 1. the Ollama installed on this PC ---------------------------------------------------------------------------
  $installed = Join-Path $env:LOCALAPPDATA "Programs\Ollama\ollama.exe"
  if ($Only -ne "none") {
    Write-Host "`nThe Ollama installed on this PC" -ForegroundColor Cyan
    if (-not (Test-Path $installed)) {
      Write-Host "  SKIP  none installed"
    } elseif (Test-Port 11434) {
      Write-Host "  SKIP  it is running already (Praxis would use it as it is, and never stop it)"
    } else {
      $data = Join-Path $base "installed"
      $port = Start-Praxis $data
      Report "Praxis answers" ($port -gt 0)
      if ($port) {
        $plan = $null
        for ($i = 0; $i -lt 60; $i++) { $plan = Get-Plan $port; if ($plan.ollama.running) { break }; Start-Sleep 1 }
        Report "it starts the installed Ollama" ($plan.ollama.source -eq "INSTALLED" -and $plan.ollama.running) "version $($plan.ollama.version), port 11436"
        Report "with the player's models: nothing to download" ($plan.state -eq "ready") "$($plan.downloads.Count) download(s)"
        $s = Invoke-RestMethod "http://127.0.0.1:$port/api/setup/status"
        $ai = $s.checks | Where-Object key -eq "ollama"
        Report "the AI check is green" ($ai.state -eq "OK") $ai.detail
        Stop-Praxis $data
        Start-Sleep 2
        Report "and stops it with Praxis" (-not (Test-Port 11436))
      }
    }
  }

  # -- 2. a PC with no Ollama ----------------------------------------------------------------------------------------
  if ($Only -ne "installed") {
    Write-Host "`nA PC with no Ollama" -ForegroundColor Cyan
    $data = Join-Path $base "none"
    $none = @{ PRAXIS_OLLAMA_SHARED = "http://127.0.0.1:9"; PRAXIS_OLLAMA_INSTALLED = "none" }
    $port = Start-Praxis $data $none
    Report "Praxis answers" ($port -gt 0)
    if (-not $port) { throw "Praxis did not start" }
    $plan = Get-Plan $port
    $names = ($plan.downloads | ForEach-Object { "$($_.name) $([math]::Round($_.bytes / 1e9, 1)) GB" }) -join ", "
    Report "asks before downloading anything" ($plan.state -eq "needed" -and $plan.downloads.Count -ge 2 -and -not (Test-Path (Join-Path $data "downloads"))) $names

    if ($Backup) {
      $log = Join-Path $data "logs\window.log"
      $after = Get-LineCount $log
      $code = & curl.exe -s -o NUL -w "%{http_code}" -F "file=@$Backup" "http://127.0.0.1:$port/api/backups/import"
      $ready = Wait-Line $log "Praxis answers on|could not|stopped unexpectedly" $after 600
      Report "a Docker snapshot is imported" ($code -eq "202" -and $ready -match "Praxis answers") (Split-Path -Leaf $Backup)
    }

    # Set up AI, cut off half-way through Ollama's download, then again.
    $null = Invoke-RestMethod -Method Post "http://127.0.0.1:$port/api/setup/ai/start"
    $zip = Join-Path $data "downloads\ollama-windows-amd64-0.40.25.zip"
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while ($watch.Elapsed.TotalMinutes -lt 30 -and (-not (Test-Path $zip) -or (Get-Item $zip).Length -lt 400MB)) {
      Start-Sleep 2
      $now = Get-Plan $port
      if ($now.state -ne "working") { Write-Host "    stopped early: $(($now.rows | ForEach-Object { "$($_.name) $($_.state) $($_.message)" }) -join '; ')"; break }
    }
    $cut = if (Test-Path $zip) { (Get-Item $zip).Length } else { 0 }
    Stop-Praxis $data
    Report "the download is cut off half-way" ($cut -gt 0) ("{0:n0} MB kept" -f ($cut / 1MB))
    $port = Start-Praxis $data $none
    $null = Invoke-RestMethod -Method Post "http://127.0.0.1:$port/api/setup/ai/start"
    $first = $null
    for ($i = 0; $i -lt 30; $i++) {
      Start-Sleep 1
      $first = (Get-Plan $port).rows | Where-Object name -eq "Ollama"
      if ($first.completed -gt 0) { break }
    }
    Report "it resumes where it stopped" ($first.completed -ge $cut -and $cut -gt 0) ("{0:n0} MB at the first look" -f ($first.completed / 1MB))

    $watch = [Diagnostics.Stopwatch]::StartNew()
    do { Start-Sleep 5; $plan = Get-Plan $port } while ($plan.state -eq "working" -and $watch.Elapsed.TotalMinutes -lt 120)
    $rows = ($plan.rows | ForEach-Object { "$($_.name): $($_.state)" }) -join ", "
    Report "every download is checked and ready" ($plan.state -eq "ready") $(if ($plan.error) { $plan.error } else { $rows })
    Report "Praxis's own Ollama runs it" ($plan.ollama.source -eq "PRIVATE" -and $plan.ollama.version -eq "0.40.25") "version $($plan.ollama.version)"
    Report "the archive is deleted after unpacking" (-not (Test-Path $zip))

    # One checked commentary: one mistake of the imported games is marked as never commented, then the library job
    # writes it with the trained model.
    if ($Backup -and $plan.state -eq "ready") {
      $config = Get-Content (Join-Path $data "config.json") | ConvertFrom-Json
      $env:PGPASSWORD = (Get-Content (Join-Path $data "secret") -Raw).Trim()
      $psql = Join-Path (Split-Path -Parent $exe) "pgsql\bin\psql.exe"
      $id = & $psql -X -At -h 127.0.0.1 -p $config.db_port -U praxis_chess_user -d praxis_chess -c "select id from mistake_evidence where graph_json is not null and rule_diagnosis_json is not null order by move_number limit 1"
      # In this throwaway copy: every other mistake counts as commented, so exactly one model run follows.
      $done = "update mistake_evidence set commentary_model = 'praxis-grid-2b-r3' where commentary_model is distinct from 'praxis-grid-2b-r3'"
      & $psql -X -q -h 127.0.0.1 -p $config.db_port -U praxis_chess_user -d praxis_chess -c $done *> $null
      $mark = "update mistake_evidence set commentary_model = 'none', commentary = null where id = '$id'"
      & $psql -X -q -h 127.0.0.1 -p $config.db_port -U praxis_chess_user -d praxis_chess -c $mark *> $null
      # Only when that is all the job would do: no diagnosis to build or rebuild with the engine, one commentary.
      $job = Invoke-RestMethod "http://127.0.0.1:$port/api/diagnosis/library"
      if ($job.stale -eq 0 -and $job.missing -eq 0 -and $job.uncommented -eq 1) {
        $null = Invoke-RestMethod -Method Post "http://127.0.0.1:$port/api/diagnosis/library"
        $watch = [Diagnostics.Stopwatch]::StartNew()
        $row = $null
        do {
          Start-Sleep 5
          $row = & $psql -X -At -F "|" -h 127.0.0.1 -p $config.db_port -U praxis_chess_user -d praxis_chess -c "select commentary_model, commentary_verified, left(commentary, 120) from mistake_evidence where id = '$id'"
        } while (($row -notmatch "^praxis-grid") -and $watch.Elapsed.TotalMinutes -lt 15)
        $parts = "$row".Split("|")
        Report "one mistake gets the trained commentary" ($parts[0] -like "praxis-grid*" -and $parts[2].Length -gt 20) ("verified: {0}; `"{1}…`"" -f $parts[1], $parts[2])
      } else {
        # The job would first run the engine over older diagnoses: not part of this check. Ask the model once instead.
        $body = @{ model = "praxis-grid-2b-r3"; prompt = "White played Qxb7?? and lost the queen to Rb8. Explain the mistake in one sentence."; stream = $false } | ConvertTo-Json
        $r = Invoke-RestMethod -Method Post "http://127.0.0.1:11436/api/generate" -Body $body -ContentType "application/json" -TimeoutSec 600
        Report "the trained model answers (one run)" ("$($r.response)".Length -gt 10) ("the library job would rebuild {0} diagnoses first; answer: `"{1}…`"" -f ($job.stale + $job.missing), "$($r.response)".Substring(0, [math]::Min(100, "$($r.response)".Length)))
      }
      Remove-Item env:PGPASSWORD
    }

    # Remove AI files.
    $before = (Get-Plan $port).removable
    $null = Invoke-RestMethod -Method Post "http://127.0.0.1:$port/api/setup/ai/remove"
    $after = Get-Plan $port
    Report "Remove AI files takes it all away" (-not (Test-Path (Join-Path $data "ollama")) -and -not (Test-Path (Join-Path $data "models")) -and $after.state -eq "needed") ("{0:n1} GB freed" -f ($before / 1e9))
    Report "and stops Praxis's own Ollama" (-not (Test-Port 11436))
    Stop-Praxis $data
  }
} finally {
  if (Test-Path $base) {
    Start-Sleep 3
    Remove-Item $base -Recurse -Force -ErrorAction SilentlyContinue
  }
}

Write-Host ""
if ($script:failed) { Write-Host "$script:failed check(s) failed" -ForegroundColor Red; exit 1 }
Write-Host "All checks passed" -ForegroundColor Green
