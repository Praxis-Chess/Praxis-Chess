// Praxis Chess: the Windows window. It owns PostgreSQL and Java, and nothing else (Java owns Stockfish, Ollama and the
// backups).
//
// Start: one window per user (a second start brings this one forward). The loading page shows at once; behind it,
// the first run makes the database, then PostgreSQL starts, then Java, and the window waits until *this* Praxis
// answers (it passes Java a random id and checks it comes back). Then the window shows Praxis.
//
// Close: with nothing running, an orderly stop. With work running, Windows' own dialog: keep running in the tray,
// stop and close, or cancel. In the tray the work carries on, and a notification says when it has finished.
// Orderly stop: the app stops its jobs between games and shuts down, then `pg_ctl stop -m fast`. If the window is
// ended instead (a crash, Task Manager), Windows ends everything it started (a job object); PostgreSQL recovers at
// the next start, and a game cut off mid-analysis is reset to pending.
//
// `Praxis Chess.exe --quit` (from the installer, before an update) stops a running Praxis in order and waits for it.
//
// The page loaded from Praxis gets no Tauri permissions: the window is just a browser for 127.0.0.1. Links that
// leave Praxis open in the default browser.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod platform;
mod services;

use std::sync::atomic::{AtomicBool, AtomicU16, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use services::{log, Paths};
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::window::Color;
use tauri::{AppHandle, Manager, RunEvent, Theme, Url, WebviewUrl, WebviewWindow, WebviewWindowBuilder, Wry};

/// How long Praxis may take to answer before the window says so.
const START_LIMIT: Duration = Duration::from_secs(180);
/// After a restore was asked for: loading a large snapshot can take a while.
const RESTORE_LIMIT: Duration = Duration::from_secs(3600);
/// The app's exit code for "start me again" (to finish a restore): DesktopPreflight.RESTART.
const RESTART_CODE: i32 = 75;

struct Shell {
    paths: Mutex<Option<Paths>>,
    java: Mutex<Option<std::process::Child>>,
    db_started: AtomicBool,
    app_port: AtomicU16,
    db_port: AtomicU16,
    password: Mutex<Option<String>>,
    token: String,
    instance: String,
    /// A start is under way (one at a time).
    starting: AtomicBool,
    /// Praxis answers and the window shows it.
    ready: AtomicBool,
    /// Stopping for good: nothing new starts.
    closing: AtomicBool,
    /// The close dialog is open (closing again does nothing meanwhile).
    asking: AtomicBool,
    /// The work line in the tray menu, shown only while something runs.
    tray_work: Mutex<Option<(Menu<Wry>, MenuItem<Wry>, bool)>>,
}

/// What went wrong, in the player's words; `detail` goes to the log only.
struct Failure {
    title: &'static str,
    text: &'static str,
    detail: String,
}

const SAFE: &str = "Your games are safe: nothing was changed.";

fn fail(title: &'static str, text: &'static str, detail: impl Into<String>) -> Failure {
    Failure { title, text, detail: detail.into() }
}

fn page(app: &AppHandle, js: &str) {
    if let Some(w) = app.get_webview_window("main") {
        if is_loading_page(&w) {
            let _ = w.eval(js);
        }
    }
}

fn is_loading_page(w: &WebviewWindow) -> bool {
    w.url().map(|u| u.host_str() == Some("tauri.localhost") || u.scheme() == "tauri").unwrap_or(false)
}

/// Takes the window from Praxis back to its own page, in a given state ("restoring", or "error" with its words).
/// The state rides in the address, so the page shows it from its first frame.
fn show_loading(app: &AppHandle, state: &str, words: Option<(&str, &str)>) {
    let Some(w) = app.get_webview_window("main") else { return };
    let Ok(mut url) = Url::parse("http://tauri.localhost/index.html") else { return };
    {
        let mut q = url.query_pairs_mut();
        q.append_pair("state", state);
        if let Some((title, text)) = words {
            q.append_pair("title", title).append_pair("text", text);
        }
    }
    let _ = w.navigate(url);
}

// -- start -----------------------------------------------------------------------------------------------------------

fn launch(app: &AppHandle) -> Result<(), Failure> {
    let s = app.state::<Shell>();
    let p = services::resolve().map_err(|e| fail("Praxis could not start", "Its data folder could not be opened.", e.to_string()))?;
    *s.paths.lock().unwrap() = Some(p.clone());
    log(&format!("starting from {} with data in {}", p.program.display(), p.data_shown.display()));
    if let Some(f) = services::missing(&p) {
        return Err(fail("Praxis is incomplete", "Some of its files are missing. Installing Praxis again repairs it.",
                        format!("missing {}", f.display())));
    }

    let first = services::is_first_run(&p);
    if first {
        page(app, "window.praxis.firstRun()");
        log("first run: setting up");
    }
    let password = services::secret(&p, first)
        .map_err(|e| fail("The database could not start", "Its password file is missing from the data folder.", e.to_string()))?;
    if first {
        services::init_db(&p).map_err(|e| fail("Praxis could not be set up",
            "The database could not be created. Nothing else was changed on this computer.", e))?;
    }
    if s.closing.load(Ordering::SeqCst) {
        return Ok(());
    }

    let (app_port, db_port) = services::ports(&p).ok_or_else(|| fail("The database could not start",
        "Every port Praxis can use is taken by other programs. Your games are safe: nothing was changed.", "no free port"))?;
    s.app_port.store(app_port, Ordering::SeqCst);
    s.db_port.store(db_port, Ordering::SeqCst);

    let t0 = Instant::now();
    services::start_db(&p, db_port).map_err(|e| fail("The database could not start", SAFE, e))?;
    s.db_started.store(true, Ordering::SeqCst);
    log(&format!("database answers on {db_port} after {:.1} s", t0.elapsed().as_secs_f32()));
    services::ensure_database(&p, db_port, &password).map_err(|e| fail("The database could not start", SAFE, e))?;
    *s.password.lock().unwrap() = Some(password);
    if s.closing.load(Ordering::SeqCst) {
        return Ok(());
    }
    start_app(app, &p, START_LIMIT, "/")
}

/// Starts Java (the database already runs) and waits until this Praxis answers, then shows it at `land`.
fn start_app(app: &AppHandle, p: &Paths, limit: Duration, land: &str) -> Result<(), Failure> {
    let s = app.state::<Shell>();
    let app_port = s.app_port.load(Ordering::SeqCst);
    let db_port = s.db_port.load(Ordering::SeqCst);
    let password = s.password.lock().unwrap().clone().unwrap_or_default();
    let version = app.package_info().version.to_string();
    let launch =
        services::Launch { app_port, db_port, password: &password, token: &s.token, instance: &s.instance, version: &version };
    let child = services::start_java(p, &launch).map_err(|e| fail("Praxis could not start", SAFE, e.to_string()))?;
    *s.java.lock().unwrap() = Some(child);
    let t0 = Instant::now();
    loop {
        if s.closing.load(Ordering::SeqCst) {
            return Ok(());
        }
        if services::hello(app_port, &s.token, &s.instance) {
            break;
        }
        if let Some(c) = s.java.lock().unwrap().as_mut() {
            if let Ok(Some(status)) = c.try_wait() {
                return Err(fail("Praxis could not start", SAFE, format!("the app stopped while starting ({status}); see praxis.log and java-errors.log")));
            }
        }
        if t0.elapsed() > limit {
            return Err(fail("Praxis is taking too long to start",
                "It has not answered in time. Your games are safe: nothing was changed.",
                format!("no answer in {} s", limit.as_secs())));
        }
        std::thread::sleep(Duration::from_millis(400));
    }
    log(&format!("Praxis answers on {app_port} after {:.1} s", t0.elapsed().as_secs_f32()));
    s.ready.store(true, Ordering::SeqCst);
    if let (Some(w), Ok(url)) = (app.get_webview_window("main"), Url::parse(&format!("http://127.0.0.1:{app_port}{land}"))) {
        let _ = w.navigate(url);
    }
    Ok(())
}

/// The app stopped with RESTART_CODE: a restore was asked for in Settings. It runs as the app starts again, with
/// the database to itself; meanwhile the window says so. Afterwards the window lands on the Backups card, which
/// shows how it went.
fn restart_app(app: AppHandle) {
    let s = app.state::<Shell>();
    if s.closing.load(Ordering::SeqCst) || s.starting.swap(true, Ordering::SeqCst) {
        return;
    }
    log("the app asked to be started again (a restore)");
    show_loading(&app, "restoring", None);
    std::thread::spawn(move || {
        let p = app.state::<Shell>().paths.lock().unwrap().clone();
        let result = match p {
            Some(p) => start_app(&app, &p, RESTORE_LIMIT, "/settings#backups"),
            None => Err(fail("Praxis could not start", SAFE, "no paths after a restart")),
        };
        if let Err(f) = result {
            log(&format!("{}: {}", f.title, f.detail));
            show_loading(&app, "error", Some((f.title, f.text)));
        }
        app.state::<Shell>().starting.store(false, Ordering::SeqCst);
    });
}

/// Watches the app once it runs: a restart it asked for, or a stop nobody asked for (a crash), which the window
/// shows with Try again instead of a dead page.
fn watch_app(app: AppHandle) {
    std::thread::spawn(move || loop {
        std::thread::sleep(Duration::from_millis(500));
        let s = app.state::<Shell>();
        if s.closing.load(Ordering::SeqCst) {
            return;
        }
        if !s.ready.load(Ordering::SeqCst) {
            continue;
        }
        let ended = {
            let mut java = s.java.lock().unwrap();
            match java.as_mut().map(|c| c.try_wait()) {
                Some(Ok(Some(status))) => {
                    java.take();
                    Some(status.code())
                }
                _ => None,
            }
        };
        let Some(code) = ended else { continue };
        s.ready.store(false, Ordering::SeqCst);
        if s.closing.load(Ordering::SeqCst) {
            return;
        }
        if code == Some(RESTART_CODE) {
            restart_app(app.clone());
        } else {
            log(&format!("the app stopped unexpectedly (exit code {code:?}); see praxis.log and java-errors.log"));
            show_loading(&app, "error", Some(("Praxis stopped unexpectedly",
                "Your games are safe. Try again to start it afresh.")));
            show(&app);
        }
    });
}

fn start(app: AppHandle) {
    let s = app.state::<Shell>();
    if s.closing.load(Ordering::SeqCst) || s.starting.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::spawn(move || {
        if let Err(f) = launch(&app) {
            log(&format!("{}: {}", f.title, f.detail));
            let js = format!("window.praxis.error({}, {})", json(f.title), json(f.text));
            page(&app, &js);
        }
        app.state::<Shell>().starting.store(false, Ordering::SeqCst);
    });
}

fn json(s: &str) -> String {
    serde_json::to_string(s).unwrap_or_default()
}

/// "Try again": whatever the failed start left running is stopped, then a fresh start.
fn retry(app: AppHandle) {
    std::thread::spawn(move || {
        stop_all(&app);
        page(&app, "window.praxis.starting()");
        start(app);
    });
}

// -- stop ------------------------------------------------------------------------------------------------------------

/// Stops what this window started, Java first. Safe to call more than once.
fn stop_all(app: &AppHandle) {
    let s = app.state::<Shell>();
    s.ready.store(false, Ordering::SeqCst);
    let java = s.java.lock().unwrap().take();
    if let Some(child) = java {
        services::stop_java(child, s.app_port.load(Ordering::SeqCst), &s.token);
    }
    if s.db_started.swap(false, Ordering::SeqCst) {
        if let Some(p) = s.paths.lock().unwrap().clone() {
            services::stop_db(&p);
        }
    }
}

/// Stops for good and ends the window. The window disappears first; the stop takes a few seconds.
fn quit(app: AppHandle) {
    let s = app.state::<Shell>();
    if s.closing.swap(true, Ordering::SeqCst) {
        return;
    }
    log("closing");
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.hide();
    }
    std::thread::spawn(move || {
        stop_all(&app);
        app.exit(0);
    });
}

// -- close dialog, tray ----------------------------------------------------------------------------------------------

/// The dialog's words for what is running. `work` is what the app reported, first item first.
fn dialog_words(work: &[String]) -> (String, String) {
    let first = work.first().map(String::as_str).unwrap_or("");
    let tray = "In the tray it carries on and tells you when it has finished.";
    if let Some(counts) = first.strip_prefix("Analysing games, ") {
        return ("Praxis is still analysing your games".into(),
                format!("{counts} done. {tray} If you stop now, the finished games are kept and the rest wait for your next analysis."));
    }
    let title = match first {
        "Analysing games" | "Games waiting for analysis" => "Praxis is still analysing your games",
        "Updating the pattern report" => "Praxis is still updating your pattern report",
        "Writing commentary on your mistakes" => "Praxis is still writing commentary on your mistakes",
        "Syncing games from Chess.com" => "Praxis is still syncing your games from Chess.com",
        "Analysing a practice game" => "Praxis is still analysing your practice game",
        _ => "Praxis is still working",
    };
    (title.into(), format!("{tray} If you stop now, what is done so far is kept."))
}

/// The notification's words once the work is done.
fn finished_words(last: &str) -> &'static str {
    if last.starts_with("Analysing games") || last == "Games waiting for analysis" {
        "Your games are analysed."
    } else if last == "Updating the pattern report" {
        "Your pattern report is up to date."
    } else if last == "Writing commentary on your mistakes" {
        "The commentary on your mistakes is written."
    } else if last == "Syncing games from Chess.com" {
        "Your games from Chess.com are synced."
    } else if last == "Analysing a practice game" {
        "Your practice game is analysed."
    } else {
        "Everything you left running is done."
    }
}

fn on_close(app: AppHandle) {
    let s = app.state::<Shell>();
    if s.closing.load(Ordering::SeqCst) {
        return;
    }
    if !s.ready.load(Ordering::SeqCst) {
        return quit(app); // still starting, or failed: nothing of the player's is running
    }
    if s.asking.swap(true, Ordering::SeqCst) {
        return;
    }
    std::thread::spawn(move || {
        let s = app.state::<Shell>();
        let work = services::busy(s.app_port.load(Ordering::SeqCst), &s.token).unwrap_or_default();
        if work.is_empty() {
            s.asking.store(false, Ordering::SeqCst);
            return quit(app);
        }
        let (title, text) = dialog_words(&work);
        let owner = app.get_webview_window("main").and_then(|w| w.hwnd().ok()).map(|h| h.0);
        let choice = platform::ask_close(owner, &title, &text);
        s.asking.store(false, Ordering::SeqCst);
        match choice {
            platform::Choice::Tray => {
                log(&format!("kept running in the tray: {}", work.join("; ")));
                if let Some(w) = app.get_webview_window("main") {
                    let _ = w.hide();
                }
            }
            platform::Choice::Stop => quit(app),
            platform::Choice::Cancel => {}
        }
    });
}

fn show(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.show();
        let _ = w.unminimize();
        let _ = w.set_focus();
    }
}

fn tray(app: &tauri::App) -> tauri::Result<()> {
    let work = MenuItem::with_id(app, "work", "", false, None::<&str>)?;
    let open = MenuItem::with_id(app, "open", "Open Praxis", true, None::<&str>)?;
    let stop = MenuItem::with_id(app, "stop", "Stop Praxis", true, None::<&str>)?;
    let line = PredefinedMenuItem::separator(app)?;
    let menu = Menu::with_items(app, &[&open, &line, &stop])?;
    let mut b = TrayIconBuilder::with_id("main")
        .tooltip("Praxis Chess")
        .menu(&menu)
        .show_menu_on_left_click(false)
        .on_menu_event(|app, e| match e.id().as_ref() {
            "open" => show(app),
            "stop" => quit(app.clone()),
            _ => {}
        })
        .on_tray_icon_event(|t, e| {
            if let TrayIconEvent::Click { button: MouseButton::Left, button_state: MouseButtonState::Up, .. } = e {
                show(t.app_handle());
            }
        });
    if let Some(icon) = app.default_window_icon() {
        b = b.icon(icon.clone());
    }
    b.build(app)?;
    *app.state::<Shell>().tray_work.lock().unwrap() = Some((menu, work, false));
    Ok(())
}

/// Every few seconds while Praxis runs: the work line in the tray, and the notification when work left running in
/// the tray has finished.
fn watch_work(app: AppHandle) {
    std::thread::spawn(move || {
        let mut last: Vec<String> = Vec::new();
        loop {
            std::thread::sleep(Duration::from_secs(3));
            let s = app.state::<Shell>();
            if s.closing.load(Ordering::SeqCst) {
                return;
            }
            if !s.ready.load(Ordering::SeqCst) {
                continue;
            }
            let Some(work) = services::busy(s.app_port.load(Ordering::SeqCst), &s.token) else { continue };
            if work == last {
                continue;
            }
            if let Some((menu, item, shown)) = s.tray_work.lock().unwrap().as_mut() {
                if let Some(first) = work.first() {
                    let _ = item.set_text(first);
                    if !*shown && menu.insert(item, 0).is_ok() {
                        *shown = true;
                    }
                } else if *shown && menu.remove(item).is_ok() {
                    *shown = false;
                }
            }
            if let Some(t) = app.tray_by_id("main") {
                let tip = work.first().map(|w| format!("Praxis Chess: {w}")).unwrap_or_else(|| "Praxis Chess".into());
                let _ = t.set_tooltip(Some(tip));
            }
            let hidden = app.get_webview_window("main").map(|w| !w.is_visible().unwrap_or(true)).unwrap_or(false);
            if work.is_empty() && hidden {
                if let Some(first) = last.first() {
                    log("work left in the tray has finished");
                    if let Some(h) = app.get_webview_window("main").and_then(|w| w.hwnd().ok()) {
                        platform::notify(h.0, "Praxis has finished", finished_words(first));
                    }
                }
            }
            last = work;
        }
    });
}

/// Another start of Praxis rang: bring this window forward, or (from `--quit`) stop in order.
fn watch_doorbells(app: AppHandle, show_bell: usize, quit_bell: usize) {
    std::thread::spawn(move || loop {
        match platform::wait_bell(show_bell as _, quit_bell as _) {
            Some(platform::Bell::Show) => {
                let a = app.clone();
                let _ = app.run_on_main_thread(move || show(&a));
            }
            Some(platform::Bell::Quit) => {
                log("asked to quit (--quit)");
                quit(app.clone());
            }
            None => return,
        }
    });
}

// -- the window ------------------------------------------------------------------------------------------------------

fn is_praxis(url: &Url) -> bool {
    matches!(url.scheme(), "tauri" | "about" | "data" | "blob")
        || matches!(url.host_str(), Some("127.0.0.1") | Some("localhost") | Some("tauri.localhost") | Some("[::1]"))
}

/// Web and mail links only; anything else (file:, javascript:) is dropped.
fn open_link(url: &Url) {
    if matches!(url.scheme(), "http" | "https" | "mailto") {
        services::open_outside(url.as_str().as_ref());
    }
}

fn main_window(app: &tauri::App) -> tauri::Result<WebviewWindow> {
    let handle = app.handle().clone();
    WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()))
        .title("Praxis Chess")
        .inner_size(1280.0, 800.0)
        .min_inner_size(960.0, 600.0)
        .center()
        .maximized(true)
        .theme(Some(Theme::Dark))
        .background_color(Color(0, 0, 0, 255))
        .on_new_window(|url, _| {
            open_link(&url);
            tauri::webview::NewWindowResponse::Deny
        })
        .on_navigation(move |url| {
            // the loading page's two buttons
            if url.host_str() == Some("praxis.invalid") {
                let on_loading_page = handle.get_webview_window("main").map(|w| is_loading_page(&w)).unwrap_or(false);
                if on_loading_page {
                    match url.path() {
                        "/retry" => retry(handle.clone()),
                        "/logs" => {
                            if let Some(p) = handle.state::<Shell>().paths.lock().unwrap().as_ref() {
                                services::open_outside(p.data_shown.join("logs").as_os_str());
                            }
                        }
                        _ => {}
                    }
                }
                return false;
            }
            if is_praxis(url) {
                return true;
            }
            open_link(url);
            false
        })
        .build()
}

fn main() {
    let quit_asked = std::env::args().any(|a| a == "--quit");
    match platform::claim() {
        platform::Instance::Other(mutex) => {
            if quit_asked {
                platform::ring(platform::Bell::Quit);
                let gone = platform::wait_gone(mutex, Duration::from_secs(90));
                std::process::exit(if gone { 0 } else { 1 });
            }
            platform::ring(platform::Bell::Show);
            return;
        }
        platform::Instance::First if quit_asked => return, // nothing to stop
        platform::Instance::First => {}
    }
    let (show_bell, quit_bell) = platform::doorbells();
    let in_job = platform::join_job();

    let shell = Shell {
        paths: Mutex::new(None),
        java: Mutex::new(None),
        db_started: AtomicBool::new(false),
        app_port: AtomicU16::new(services::APP_PORT),
        db_port: AtomicU16::new(services::DB_PORT),
        password: Mutex::new(None),
        token: platform::random_hex(24),
        instance: platform::random_hex(12),
        starting: AtomicBool::new(false),
        ready: AtomicBool::new(false),
        closing: AtomicBool::new(false),
        asking: AtomicBool::new(false),
        tray_work: Mutex::new(None),
    };
    let (show_bell, quit_bell) = (show_bell as usize, quit_bell as usize);
    tauri::Builder::default()
        .manage(shell)
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                on_close(window.app_handle().clone());
            }
        })
        .setup(move |app| {
            main_window(app)?;
            tray(app)?;
            let handle = app.handle().clone();
            watch_doorbells(handle.clone(), show_bell, quit_bell);
            watch_work(handle.clone());
            watch_app(handle.clone());
            std::thread::spawn(move || {
                std::thread::sleep(Duration::from_millis(150)); // let the loading page paint first
                if !in_job {
                    log("could not join a job object: a crash may leave programs running");
                }
                start(handle);
            });
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building Praxis Chess")
        .run(|app, event| {
            if let RunEvent::Exit = event {
                stop_all(app); // a last safety net; normally all is stopped already
            }
        });
}
