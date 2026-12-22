# Checks the desktop app's backups against a real PostgreSQL: the bundled one, in a throwaway database of its own.
#   - a snapshot made by the Docker install restores here, with every row
#   - a new snapshot is written, a second one with no change is not, the test restore passes
#   - a damaged file is refused and the live data stays as it was
#   - the safety snapshot a restore takes first undoes it
#   - a snapshot made here loads into Docker's PostgreSQL (postgres:17-alpine), with every row
#
#   check-backups.ps1                                    the newest Docker snapshot in backups\dev
#   check-backups.ps1 -DockerBackup <file.sql.gz>        another one
#   check-backups.ps1 -Classes "<dir or jar>;<lib>\*"    the app's classes; default the build in desktop\build\app
# Run it from this computer's terminal. It never touches your Praxis data: it works in desktop\build\check-backups,
# deleted at the end (it holds a copy of the snapshot).
param([string]$DockerBackup, [string]$Classes, [int]$Port = 5438)
$ErrorActionPreference = "Stop"
$desktop = Split-Path -Parent $PSScriptRoot
$root = Split-Path -Parent $desktop
$build = Join-Path $desktop "build"
$bin = Join-Path $build "runtimes\pgsql\bin"
$java = Join-Path $build "runtimes\runtime\bin\java.exe"
if (-not $Classes) { $Classes = (Join-Path $build "app\praxis-chess.jar") + ";" + (Join-Path $build "app\lib\*") }
if (-not $DockerBackup) {
  $DockerBackup = Get-ChildItem (Join-Path $root "backups\dev\praxis-*.sql.gz") -ErrorAction SilentlyContinue |
    Sort-Object Name | Select-Object -Last 1 -ExpandProperty FullName
}
if (-not $DockerBackup -or -not (Test-Path $DockerBackup)) { throw "No Docker snapshot found: pass -DockerBackup <file>." }
# From here, programs that write to stderr are not errors: their exit codes are checked instead.
$ErrorActionPreference = "Continue"
$script:failed = 0

function Report([string]$name, [bool]$ok, [string]$detail = "") {
  if ($ok) { Write-Host ("  PASS  {0,-44} {1}" -f $name, $detail) -ForegroundColor Green }
  else { Write-Host ("  FAIL  {0,-44} {1}" -f $name, $detail) -ForegroundColor Red; $script:failed++ }
}

$base = Join-Path $build "check-backups"
if (Test-Path $base) { Remove-Item $base -Recurse -Force }
$pg = Join-Path $base "pg"
$dir = Join-Path $base "backups"
New-Item -ItemType Directory -Force $dir | Out-Null
$password = -join ((1..24) | ForEach-Object { "{0:x2}" -f (Get-Random -Maximum 256) })
[IO.File]::WriteAllText((Join-Path $base "secret"), $password)

$saved = @{}
foreach ($k in "PRAXIS_BACKUPS", "PRAXIS_PG_BIN", "PRAXIS_DB_PORT", "POSTGRES_PASSWORD", "PGPASSWORD") {
  $saved[$k] = [Environment]::GetEnvironmentVariable($k)
}
$env:PRAXIS_BACKUPS = $dir; $env:PRAXIS_PG_BIN = $bin; $env:PRAXIS_DB_PORT = "$Port"; $env:POSTGRES_PASSWORD = $password
$env:PGPASSWORD = $password

# One engine command; its one line of JSON, as an object.
function Invoke-Engine([string[]]$arguments) {
  $out = & $java -cp $Classes com.praxis.service.backup.BackupCli @arguments 2>$null
  $line = @($out) | Where-Object { $_ -like "{*" } | Select-Object -Last 1
  return @{ code = $LASTEXITCODE; json = $(if ($line) { $line | ConvertFrom-Json } else { $null }) }
}

function ConvertTo-Map($obj) {
  $m = [ordered]@{}
  if ($obj) { foreach ($p in $obj.PSObject.Properties | Sort-Object Name) { $m[$p.Name] = [long]$p.Value } }
  return $m
}

function Compare-Map($a, $b) {
  $diff = @()
  foreach ($k in $a.Keys) { if ($b[$k] -ne $a[$k]) { $diff += "${k}: $($a[$k]) vs $($b[$k])" } }
  return $diff
}

$psql = Join-Path $bin "psql.exe"
$started = $false
$container = $null
try {
  # -- a throwaway database, as the window makes it -----------------------------------------------------------
  & (Join-Path $bin "initdb.exe") -D $pg -U praxis_chess_user --pwfile (Join-Path $base "secret") -A scram-sha-256 `
    -E UTF8 --locale-provider=builtin --builtin-locale=C.UTF-8 *> (Join-Path $base "initdb.log")
  if ($LASTEXITCODE) { throw "initdb failed; see $base\initdb.log" }
  # Not "& pg_ctl start": the server it leaves running keeps the redirected output open, and PowerShell would wait.
  $p = Start-Process (Join-Path $bin "pg_ctl.exe") -WindowStyle Hidden -PassThru -ArgumentList `
    "start -D `"$pg`" -l `"$(Join-Path $base 'postgres.log')`" -o `"-p $Port -c listen_addresses=127.0.0.1`" -w -t 60"
  $null = $p.Handle
  if (-not $p.WaitForExit(90000) -or $p.ExitCode) { throw "PostgreSQL did not start; see $base\postgres.log" }
  $started = $true
  & $psql -X -q -h 127.0.0.1 -p $Port -U praxis_chess_user -d postgres -c "create database praxis_chess" *> $null

  # -- a Docker snapshot restores here ---------------------------------------------------------------------------
  Write-Host "`nA Docker snapshot, restored here" -ForegroundColor Cyan
  $dockerName = Split-Path -Leaf $DockerBackup
  Copy-Item $DockerBackup $dir
  if (Test-Path "$DockerBackup.sha256") { Copy-Item "$DockerBackup.sha256" $dir }
  $null = Invoke-Engine @("import")
  $want = ConvertTo-Map (Invoke-Engine @("file-counts", $dockerName)).json
  $r = Invoke-Engine @("restore", $dockerName)
  Report "restore of $dockerName" ($r.code -eq 0 -and $r.json.ok) $(if ($r.json.error) { $r.json.error } else { "undo: $($r.json.undo)" })
  $got = ConvertTo-Map (Invoke-Engine @("counts")).json
  $diff = Compare-Map $want $got
  $rows = ($want.Values | Measure-Object -Sum).Sum
  Report "every row is there" ($want.Count -gt 0 -and $diff.Count -eq 0) $(if ($diff) { $diff -join "; " } else { "$rows rows in $($want.Count) tables" })
  $firstUndo = $r.json.undo

  # -- snapshots ------------------------------------------------------------------------------------------------
  Write-Host "`nSnapshots" -ForegroundColor Cyan
  $s1 = Invoke-Engine @("snapshot", "manual")
  $s1ok = $s1.code -eq 0 -and $s1.json.ok -and -not $s1.json.unchanged -and (Test-Path (Join-Path $dir $s1.json.file))
  Report "a snapshot is written" $s1ok "$($s1.json.file)"
  Start-Sleep -Seconds 1
  $s2 = Invoke-Engine @("snapshot", "manual")
  Report "no change: no new file" ($s2.json.ok -and $s2.json.unchanged -and $s2.json.file -eq $s1.json.file) "points to $($s2.json.file)"
  $sha = (Get-Content (Join-Path $dir "$($s1.json.file).sha256")).Split(" ")[0]
  $real = (Get-FileHash (Join-Path $dir $s1.json.file) -Algorithm SHA256).Hash.ToLower()
  Report "checksum file matches" ($sha -eq $real)
  $v = Invoke-Engine @("verify", $s1.json.file)
  $vline = Get-Content (Join-Path $dir "verify.jsonl") | Select-Object -Last 1 | ConvertFrom-Json
  Report "test restore passes" ($v.code -eq 0 -and $vline.ok) "$($vline.tables) tables, $($vline.rows) rows"
  $status = Get-Content (Join-Path $dir "status.json") | ConvertFrom-Json
  Report "status.json says what happened" ($status.last_check_result -eq "unchanged" -and $status.last_verify_ok) ""
  $index = @(Get-Content (Join-Path $dir "index.jsonl") | ConvertFrom-Json)
  Report "index has every snapshot" ($index.Count -eq 3) (($index | ForEach-Object { "$($_.file) $($_.reason)" }) -join ", ")

  # -- a damaged file is refused ---------------------------------------------------------------------------------
  Write-Host "`nA damaged file" -ForegroundColor Cyan
  $bytes = [IO.File]::ReadAllBytes((Join-Path $dir $s1.json.file))
  $bad = "praxis-20000101-000000.sql.gz"
  [IO.File]::WriteAllBytes((Join-Path $dir $bad), $bytes[0..($bytes.Length - 200)])
  $before = ConvertTo-Map (Invoke-Engine @("counts")).json
  $r = Invoke-Engine @("restore", $bad)
  Report "is refused" ($r.code -ne 0 -and -not $r.json.ok) $r.json.error
  $after = ConvertTo-Map (Invoke-Engine @("counts")).json
  Report "live data untouched" ((Compare-Map $before $after).Count -eq 0 -and $after.Count -gt 0)
  Remove-Item (Join-Path $dir $bad)

  # -- undo -------------------------------------------------------------------------------------------------------
  Write-Host "`nUndo" -ForegroundColor Cyan
  $r = Invoke-Engine @("restore", $firstUndo)
  $empty = ConvertTo-Map (Invoke-Engine @("counts")).json
  Report "the safety snapshot undoes the restore" ($r.json.ok -and $empty.Count -eq 0) "back to the empty database"

  # -- a desktop snapshot loads in Docker ---------------------------------------------------------------------------
  Write-Host "`nA desktop snapshot, loaded by Docker's PostgreSQL" -ForegroundColor Cyan
  if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Report "Docker" $false "not installed: skipped"
  } else {
    $want = ConvertTo-Map (Invoke-Engine @("file-counts", $s1.json.file)).json
    # The commands go in a file beside the snapshot: quotes passed through "docker exec" do not survive PowerShell.
    $sh = @"
until pg_isready -q -U postgres; do sleep 1; done
sleep 2
createdb -U postgres x || exit 1
gunzip -c /b/$($s1.json.file) | psql -q -v ON_ERROR_STOP=1 -U postgres -d x > /dev/null || exit 1
psql -At -U postgres -d x -c "select table_name || ' ' || (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from public.%I', table_name), false, true, '')))[1]::text from information_schema.tables where table_schema = 'public' and table_type = 'BASE TABLE' order by 1"
"@
    [IO.File]::WriteAllText((Join-Path $dir "check.sh"), $sh.Replace("`r`n", "`n"))
    $container = (& docker run -d --rm -e POSTGRES_HOST_AUTH_METHOD=trust -v "${dir}:/b:ro" postgres:17-alpine).Trim()
    $lines = & docker exec $container sh /b/check.sh 2>&1
    $got = [ordered]@{}
    foreach ($l in $lines) { if ("$l" -match '^(\S+) (\d+)$') { $got[$Matches[1]] = [long]$Matches[2] } }
    $diff = Compare-Map $want $got
    Report "loads with every row" ($got.Count -gt 0 -and $diff.Count -eq 0) $(if ($got.Count -eq 0) { ($lines | Select-Object -Last 3) -join " " } elseif ($diff) { $diff -join "; " } else { "$(($got.Values | Measure-Object -Sum).Sum) rows in $($got.Count) tables" })
  }
} finally {
  if ($container) { & docker stop $container *> $null }
  if ($started) { & (Join-Path $bin "pg_ctl.exe") stop -D $pg -m fast -w *> $null }
  foreach ($k in $saved.Keys) { [Environment]::SetEnvironmentVariable($k, $saved[$k]) }
  if (Test-Path $base) { Remove-Item $base -Recurse -Force -ErrorAction SilentlyContinue }
}

Write-Host ""
if ($script:failed) { Write-Host "$script:failed check(s) failed" -ForegroundColor Red; exit 1 }
Write-Host "All checks passed" -ForegroundColor Green
