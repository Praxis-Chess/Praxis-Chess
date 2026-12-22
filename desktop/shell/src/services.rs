//! What the window starts and stops: PostgreSQL and Java, from the program folder, with the data folder.

use std::fs;
use std::io::{self, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::OnceLock;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const NO_WINDOW: u32 = 0x0800_0000;
pub const APP_PORT: u16 = 8096;
pub const DB_PORT: u16 = 5436;
const DB_USER: &str = "praxis_chess_user";
const DB_NAME: &str = "praxis_chess";

// -- the window's own log -------------------------------------------------------------------------------------------

static LOG: OnceLock<PathBuf> = OnceLock::new();

/// One line in logs\window.log, with the time in UTC. Before the data folder is known, nowhere.
pub fn log(line: &str) {
    let Some(path) = LOG.get() else { return };
    let secs = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
    let (days, rest) = (secs / 86_400, secs % 86_400);
    let (y, m, d) = civil(days as i64);
    let stamp = format!("{y:04}-{m:02}-{d:02} {:02}:{:02}:{:02}Z", rest / 3600, rest % 3600 / 60, rest % 60);
    if let Ok(mut f) = fs::OpenOptions::new().create(true).append(true).open(path) {
        let _ = writeln!(f, "{stamp}  {line}");
    }
}

/// Days since 1970-01-01 to a calendar date (Howard Hinnant's algorithm).
fn civil(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (yoe + era * 400 + i64::from(m <= 2), m, d)
}

// -- folders --------------------------------------------------------------------------------------------------------

/// The two folders, as PostgreSQL and Java can read them.
#[derive(Clone)]
pub struct Paths {
    /// runtime\, pgsql\, engine\, app\
    pub program: PathBuf,
    /// config.json, secret, postgres\, backups\, logs\, tmp\
    pub data: PathBuf,
    /// The data folder by its real name, for Explorer.
    pub data_shown: PathBuf,
}

impl Paths {
    pub fn logs(&self) -> PathBuf {
        self.data.join("logs")
    }
    fn bin(&self, exe: &str) -> PathBuf {
        self.program.join("pgsql").join("bin").join(exe)
    }
}

/// The program folder: the one this window is in. `PRAXIS_PROGRAM_DIR` and `PRAXIS_DATA_DIR` are for development.
pub fn resolve() -> io::Result<Paths> {
    let program = match std::env::var_os("PRAXIS_PROGRAM_DIR") {
        Some(p) => PathBuf::from(p),
        None => std::env::current_exe()?.parent().map(Path::to_path_buf).unwrap_or_default(),
    };
    let data = match std::env::var_os("PRAXIS_DATA_DIR") {
        Some(p) => PathBuf::from(p),
        None => {
            let local = std::env::var_os("LOCALAPPDATA").ok_or_else(|| io::Error::other("LOCALAPPDATA is not set"))?;
            PathBuf::from(local).join("PraxisChessData")
        }
    };
    fs::create_dir_all(data.join("logs"))?;
    let _ = LOG.set(data.join("logs").join("window.log"));
    Ok(Paths { program: plain(&program, "program")?, data: plain(&data, "data")?, data_shown: data })
}

/// PostgreSQL and Java read paths in the system's 8-bit code page: an accented Windows username breaks initdb, a
/// Devanagari one breaks both. A folder link (junction) with a plain name in front of the real folder fixes every
/// case; Windows' short names do not. The links live in %ProgramData%\PraxisChess\links, which needs no admin rights.
fn plain(path: &Path, kind: &str) -> io::Result<PathBuf> {
    let text = path.to_string_lossy();
    if text.chars().all(|c| (' '..='~').contains(&c)) {
        return Ok(path.to_path_buf());
    }
    let base = std::env::var_os("ProgramData").map(PathBuf::from).unwrap_or_else(|| PathBuf::from(r"C:\ProgramData"));
    let links = base.join("PraxisChess").join("links");
    fs::create_dir_all(&links)?;
    let link = links.join(format!("{kind}-{:016x}", fnv(&text.to_lowercase())));
    if fs::symlink_metadata(&link).is_ok() {
        if same(&link, path) {
            return Ok(link);
        }
        fs::remove_dir(&link)?; // a link to somewhere else: removes the link only, never what it points to
    }
    // mklink by cmd, with both paths in variables: cmd reads them once and never interprets what is inside
    let status = Command::new("cmd.exe")
        .raw_arg("/d /c mklink /J \"%PRAXIS_LINK%\" \"%PRAXIS_TARGET%\"")
        .env("PRAXIS_LINK", &link)
        .env("PRAXIS_TARGET", path)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .creation_flags(NO_WINDOW)
        .status()?;
    if !status.success() || !same(&link, path) {
        return Err(io::Error::other(format!("could not link {} to {}", link.display(), path.display())));
    }
    log(&format!("linked {} to {}", link.display(), path.display()));
    Ok(link)
}

fn same(a: &Path, b: &Path) -> bool {
    matches!((fs::canonicalize(a), fs::canonicalize(b)), (Ok(x), Ok(y)) if x == y)
}

fn fnv(s: &str) -> u64 {
    s.bytes().fold(0xcbf2_9ce4_8422_2325u64, |h, b| (h ^ u64::from(b)).wrapping_mul(0x0100_0000_01b3))
}

/// What is missing from the program folder, if anything.
pub fn missing(p: &Paths) -> Option<PathBuf> {
    [
        p.bin("pg_ctl.exe"),
        p.bin("initdb.exe"),
        p.bin("psql.exe"),
        p.program.join(r"runtime\bin\java.exe"),
        p.program.join(r"engine\stockfish.exe"),
        p.program.join(r"app\praxis-chess.jar"),
        p.program.join(r"app\application.yml"),
    ]
    .into_iter()
    .find(|f| !f.exists())
}

// -- settings of the window ------------------------------------------------------------------------------------------

fn config(p: &Paths) -> serde_json::Value {
    fs::read_to_string(p.data.join("config.json"))
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_else(|| serde_json::json!({}))
}

fn save_config(p: &Paths, c: &serde_json::Value) {
    if let Ok(text) = serde_json::to_string_pretty(c) {
        let _ = fs::write(p.data.join("config.json"), text);
    }
}

/// The ports: the saved ones, or the next free ones, saved for next time.
pub fn ports(p: &Paths) -> Option<(u16, u16)> {
    let mut c = config(p);
    let saved = |key: &str, default: u16| c[key].as_u64().and_then(|v| u16::try_from(v).ok()).unwrap_or(default);
    let (app0, db0) = (saved("app_port", APP_PORT), saved("db_port", DB_PORT));
    let db = (db0..db0.saturating_add(20)).find(|&n| free(n))?;
    let app = (app0..app0.saturating_add(20)).find(|&n| n != db && free(n))?;
    if (app, db) != (app0, db0) || c.get("app_port").is_none() {
        c["app_port"] = app.into();
        c["db_port"] = db.into();
        save_config(p, &c);
        if (app, db) != (app0, db0) {
            log(&format!("ports {app0}/{db0} were taken; using {app}/{db}"));
        }
    }
    Some((app, db))
}

/// Free when nothing answers on it and it can be taken.
fn free(port: u16) -> bool {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    TcpStream::connect_timeout(&addr, Duration::from_millis(200)).is_err() && TcpListener::bind(addr).is_ok()
}

// -- running programs ------------------------------------------------------------------------------------------------

/// A program of ours, hidden, with only the environment it needs: a developer's SPRING_*, JAVA_TOOL_OPTIONS or PG*
/// variables must never reach the app. Temporary files go to the data folder, whose path is plain.
fn command(p: &Paths, exe: &Path) -> Command {
    let mut c = Command::new(exe);
    c.env_clear();
    for key in [
        "SystemRoot", "SystemDrive", "windir", "ComSpec", "PATHEXT", "OS", "NUMBER_OF_PROCESSORS",
        "PROCESSOR_ARCHITECTURE", "PROCESSOR_IDENTIFIER", "COMPUTERNAME", "USERNAME", "USERDOMAIN", "LOCALAPPDATA",
        "APPDATA", "ProgramData", "USERPROFILE", "HOMEDRIVE", "HOMEPATH", "ProgramFiles",
        // where the player's own Ollama keeps its models, if they moved them
        "OLLAMA_MODELS",
        // for scripts/check-ai.ps1: pretend this PC has no Ollama
        "PRAXIS_OLLAMA_SHARED", "PRAXIS_OLLAMA_INSTALLED",
    ] {
        if let Some(v) = std::env::var_os(key) {
            c.env(key, v);
        }
    }
    let system = std::env::var_os("SystemRoot").map(PathBuf::from).unwrap_or_else(|| PathBuf::from(r"C:\Windows"));
    c.env("PATH", format!("{};{}", p.bin("").display(), system.join("System32").display()));
    let tmp = p.data.join("tmp");
    let _ = fs::create_dir_all(&tmp);
    c.env("TEMP", &tmp).env("TMP", &tmp);
    c.stdin(Stdio::null()).creation_flags(NO_WINDOW);
    c
}

/// Runs a tool to its end, with what it printed (for the log).
fn run(mut c: Command, limit: Duration) -> io::Result<(bool, String)> {
    let mut child = c.stdout(Stdio::piped()).stderr(Stdio::piped()).spawn()?;
    let t0 = Instant::now();
    loop {
        if let Some(status) = child.try_wait()? {
            let mut text = String::new();
            if let Some(mut o) = child.stdout.take() {
                let _ = o.read_to_string(&mut text);
            }
            if let Some(mut e) = child.stderr.take() {
                let _ = e.read_to_string(&mut text);
            }
            return Ok((status.success(), text.trim().to_string()));
        }
        if t0.elapsed() > limit {
            let _ = child.kill();
            return Ok((false, format!("took over {} s", limit.as_secs())));
        }
        std::thread::sleep(Duration::from_millis(100));
    }
}

/// Runs a tool that may leave a server behind (pg_ctl start): no pipes, as the server would inherit them.
fn run_detached(mut c: Command, limit: Duration) -> io::Result<bool> {
    let mut child = c.stdout(Stdio::null()).stderr(Stdio::null()).spawn()?;
    let t0 = Instant::now();
    loop {
        if let Some(status) = child.try_wait()? {
            return Ok(status.success());
        }
        if t0.elapsed() > limit {
            let _ = child.kill();
            return Ok(false);
        }
        std::thread::sleep(Duration::from_millis(100));
    }
}

// -- the database ----------------------------------------------------------------------------------------------------

pub fn is_first_run(p: &Paths) -> bool {
    !p.data.join(r"postgres\PG_VERSION").exists()
}

/// The database password: made once, kept in the data folder.
pub fn secret(p: &Paths, make: bool) -> io::Result<String> {
    let file = p.data.join("secret");
    match fs::read_to_string(&file) {
        Ok(s) if !s.trim().is_empty() => Ok(s.trim().to_string()),
        _ if make => {
            let s = crate::platform::random_hex(24);
            fs::write(&file, &s)?;
            Ok(s)
        }
        _ => Err(io::Error::other("the database password file is missing")),
    }
}

/// First run: a new database cluster. Made beside the real folder and renamed at the end, so a cut-off attempt
/// never leaves a half-made database behind.
pub fn init_db(p: &Paths) -> Result<(), String> {
    let new = p.data.join("postgres.new");
    if new.exists() {
        fs::remove_dir_all(&new).map_err(|e| format!("could not clear postgres.new: {e}"))?;
    }
    let mut c = command(p, &p.bin("initdb.exe"));
    c.current_dir(&p.data).args([
        "-D", "postgres.new", "-U", DB_USER, "--pwfile", "secret", "-A", "scram-sha-256", "-E", "UTF8",
        "--locale-provider=builtin", "--builtin-locale=C.UTF-8",
    ]);
    let (ok, out) = run(c, Duration::from_secs(180)).map_err(|e| format!("initdb: {e}"))?;
    if !ok {
        return Err(format!("initdb failed: {out}"));
    }
    let conf = new.join("postgresql.conf");
    let mut f = fs::OpenOptions::new().append(true).open(&conf).map_err(|e| format!("postgresql.conf: {e}"))?;
    // The port is given at each start, as it can change. This computer only.
    writeln!(f, "\n# Praxis Chess\nlisten_addresses = '127.0.0.1'\nmax_connections = 30\nshared_buffers = 256MB")
        .map_err(|e| format!("postgresql.conf: {e}"))?;
    drop(f);
    fs::rename(&new, p.data.join("postgres")).map_err(|e| format!("could not rename postgres.new: {e}"))?;
    log("database created");
    Ok(())
}

/// Starts PostgreSQL and waits until it answers. A server of ours left running (an earlier window that could not
/// stop it) is stopped first.
pub fn start_db(p: &Paths, port: u16) -> Result<(), String> {
    let mut status = command(p, &p.bin("pg_ctl.exe"));
    status.current_dir(&p.data).args(["status", "-D", "postgres"]);
    if let Ok((true, _)) = run(status, Duration::from_secs(10)) {
        log("a database of ours was still running; stopping it first");
        stop_db(p);
    }
    let log_file = p.logs().join("postgres.log");
    if fs::metadata(&log_file).map(|m| m.len() > 10_000_000).unwrap_or(false) {
        let _ = fs::rename(&log_file, p.logs().join("postgres.old.log"));
    }
    let mut c = command(p, &p.bin("pg_ctl.exe"));
    c.current_dir(&p.data).args(["start", "-D", "postgres", "-l", r"logs\postgres.log", "-w", "-t", "60", "-o"])
        .arg(format!("-p {port}"));
    match run_detached(c, Duration::from_secs(90)) {
        Ok(true) => Ok(()),
        Ok(false) => Err("pg_ctl start failed; see postgres.log".into()),
        Err(e) => Err(format!("pg_ctl: {e}")),
    }
}

/// Makes the app's database if it is not there yet.
pub fn ensure_database(p: &Paths, port: u16, password: &str) -> Result<(), String> {
    let psql = |sql: &str| {
        let mut c = command(p, &p.bin("psql.exe"));
        c.current_dir(&p.data).env("PGPASSWORD", password).args([
            "-X", "-q", "-At", "-v", "ON_ERROR_STOP=1", "-h", "127.0.0.1", "-p", &port.to_string(), "-U", DB_USER,
            "-d", "postgres", "-c", sql,
        ]);
        run(c, Duration::from_secs(30))
    };
    let (ok, out) = psql(&format!("select 1 from pg_database where datname = '{DB_NAME}'")).map_err(|e| e.to_string())?;
    if !ok {
        return Err(format!("psql: {out}"));
    }
    if out != "1" {
        let (ok, out) = psql(&format!("create database {DB_NAME}")).map_err(|e| e.to_string())?;
        if !ok {
            return Err(format!("create database: {out}"));
        }
        log("app database created");
    }
    Ok(())
}

pub fn stop_db(p: &Paths) {
    let mut c = command(p, &p.bin("pg_ctl.exe"));
    c.current_dir(&p.data).args(["stop", "-D", "postgres", "-m", "fast", "-w", "-t", "30"]);
    match run(c, Duration::from_secs(45)) {
        Ok((true, _)) => log("database stopped"),
        Ok((false, out)) => log(&format!("database stop: {out}")),
        Err(e) => log(&format!("database stop: {e}")),
    }
}

// -- the app ---------------------------------------------------------------------------------------------------------

pub struct Launch<'a> {
    pub app_port: u16,
    pub db_port: u16,
    pub password: &'a str,
    pub token: &'a str,
    pub instance: &'a str,
    /// The installed version (the release tag's numbers): the app compares it with the latest release.
    pub version: &'a str,
}

/// Starts Praxis from app\, so the class cache made at build time (praxis.jsa) is used.
pub fn start_java(p: &Paths, l: &Launch) -> io::Result<Child> {
    let app = p.program.join("app");
    let errors = fs::File::create(p.logs().join("java-errors.log"))?;
    let tmp = p.data.join("tmp");
    let mut c = command(p, &p.program.join(r"runtime\bin\java.exe"));
    c.current_dir(&app)
        .arg("-XX:MaxRAMPercentage=25")
        .arg("-XX:SharedArchiveFile=praxis.jsa")
        .arg(format!("-Djava.io.tmpdir={}", tmp.display()))
        .args(["-jar", "praxis-chess.jar"])
        .env("SPRING_CONFIG_LOCATION", format!("file:{}", app.join("application.yml").display()))
        .env("PRAXIS_PORT", l.app_port.to_string())
        .env("PRAXIS_DB_PORT", l.db_port.to_string())
        .env("POSTGRES_PASSWORD", l.password)
        .env("PRAXIS_TOKEN", l.token)
        .env("PRAXIS_INSTANCE", l.instance)
        .env("PRAXIS_VERSION", l.version)
        .env("PRAXIS_ENGINE", p.program.join(r"engine\stockfish.exe"))
        .env("PRAXIS_BACKUPS", p.data.join("backups"))
        .env("PRAXIS_PG_BIN", p.program.join("pgsql").join("bin"))
        .env("PRAXIS_DATA", &p.data)
        .env("PRAXIS_LOGS", p.logs())
        .stdout(Stdio::null())
        .stderr(errors);
    let _ = fs::create_dir_all(p.data.join("backups"));
    c.spawn()
}

/// One HTTP request to the app; answers (status, body). HTTP/1.0, so the answer is never chunked.
pub fn http(port: u16, method: &str, path: &str, token: &str, wait: Duration) -> Option<(u16, String)> {
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let mut s = TcpStream::connect_timeout(&addr, Duration::from_millis(500)).ok()?;
    s.set_read_timeout(Some(wait)).ok()?;
    let req = format!(
        "{method} {path} HTTP/1.0\r\nHost: 127.0.0.1:{port}\r\nX-Praxis-Token: {token}\r\nContent-Length: 0\r\n\r\n"
    );
    s.write_all(req.as_bytes()).ok()?;
    let mut raw = Vec::new();
    s.read_to_end(&mut raw).ok()?;
    let text = String::from_utf8_lossy(&raw);
    let status = text.split_whitespace().nth(1)?.parse().ok()?;
    let body = text.split_once("\r\n\r\n").map(|(_, b)| b.to_string()).unwrap_or_default();
    Some((status, body))
}

/// True when the app that answers is the one this window started.
pub fn hello(port: u16, token: &str, instance: &str) -> bool {
    match http(port, "GET", "/api/desktop/hello", token, Duration::from_secs(3)) {
        Some((200, body)) => serde_json::from_str::<serde_json::Value>(&body)
            .map(|v| v["instance"].as_str() == Some(instance))
            .unwrap_or(false),
        _ => false,
    }
}

/// What is running, in words ("Analysing games, 12 of 40"); None when the app does not answer.
pub fn busy(port: u16, token: &str) -> Option<Vec<String>> {
    let (status, body) = http(port, "GET", "/api/desktop/busy", token, Duration::from_secs(3))?;
    if status != 200 {
        return None;
    }
    let v: serde_json::Value = serde_json::from_str(&body).ok()?;
    Some(v["work"].as_array()?.iter().filter_map(|w| w.as_str().map(String::from)).collect())
}

/// The orderly stop: the app stops its long jobs between games and shuts down (30 s at most), else it is ended.
pub fn stop_java(mut child: Child, port: u16, token: &str) {
    if let Ok(Some(_)) = child.try_wait() {
        return;
    }
    let asked = matches!(http(port, "POST", "/api/desktop/shutdown", token, Duration::from_secs(5)), Some((202, _)));
    let t0 = Instant::now();
    while asked && t0.elapsed() < Duration::from_secs(30) {
        if let Ok(Some(status)) = child.try_wait() {
            log(&format!("app stopped ({status}) in {:.1} s", t0.elapsed().as_secs_f32()));
            return;
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    log(if asked { "app did not stop within 30 s; ending it" } else { "app did not answer; ending it" });
    let _ = child.kill();
    let _ = child.wait();
}

/// Opens a folder or a web address with the desktop's own Explorer, outside this window's job.
pub fn open_outside(target: &std::ffi::OsStr) {
    let _ = Command::new("explorer.exe")
        .arg(target)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn();
}
