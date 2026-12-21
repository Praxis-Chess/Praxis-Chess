//! The few Windows calls Tauri does not offer: one window per user, a job object that takes our programs down with
//! the window, the native close dialog, the "finished" notification and random bytes.

use std::ffi::c_void;
use std::time::Duration;

use windows_sys::Win32::Foundation::{GetLastError, ERROR_ALREADY_EXISTS, HANDLE, HWND, WAIT_ABANDONED, WAIT_OBJECT_0};
use windows_sys::Win32::Security::Cryptography::{BCryptGenRandom, BCRYPT_USE_SYSTEM_PREFERRED_RNG};
use windows_sys::Win32::System::JobObjects::{
    AssignProcessToJobObject, CreateJobObjectW, JobObjectExtendedLimitInformation, SetInformationJobObject,
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
};
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Threading::{
    CreateEventW, CreateMutexW, GetCurrentProcess, OpenEventW, SetEvent, WaitForMultipleObjects, WaitForSingleObject,
    EVENT_MODIFY_STATE, INFINITE,
};
use windows_sys::Win32::UI::Controls::{
    TaskDialogIndirect, TASKDIALOGCONFIG, TASKDIALOG_BUTTON, TDCBF_CANCEL_BUTTON, TDF_ALLOW_DIALOG_CANCELLATION,
    TDF_POSITION_RELATIVE_TO_WINDOW,
};
use windows_sys::Win32::UI::Shell::{
    Shell_NotifyIconW, NIF_ICON, NIF_INFO, NIF_TIP, NIIF_LARGE_ICON, NIIF_USER, NIM_ADD, NIM_DELETE, NOTIFYICONDATAW,
};
use windows_sys::Win32::UI::WindowsAndMessaging::{AllowSetForegroundWindow, LoadIconW, ASFW_ANY};

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

/// Copies text into a fixed buffer of a Windows structure, cut short if needed, always ending in a zero.
fn fill(buf: &mut [u16], s: &str) {
    let mut n = 0;
    for (i, c) in s.encode_utf16().take(buf.len() - 1).enumerate() {
        buf[i] = c;
        n = i + 1;
    }
    buf[n] = 0;
}

const MUTEX: &str = "Local\\PraxisChess.Window";
const SHOW: &str = "Local\\PraxisChess.Show";
const QUIT: &str = "Local\\PraxisChess.Quit";

pub enum Instance {
    /// This is the only Praxis window of this user.
    First,
    /// Another one is open; its mutex, to wait for it to end.
    Other(HANDLE),
}

/// One Praxis window per user session. The mutex stays held until this process ends.
pub fn claim() -> Instance {
    let name = wide(MUTEX);
    // SAFETY: plain Win32 calls with valid, zero-terminated names; the handle is kept for the life of the process.
    unsafe {
        let m = CreateMutexW(std::ptr::null(), 1, name.as_ptr());
        if !m.is_null() && GetLastError() == ERROR_ALREADY_EXISTS {
            return Instance::Other(m);
        }
    }
    Instance::First
}

/// The first window's two doorbells, made before anyone can ring them.
pub fn doorbells() -> (HANDLE, HANDLE) {
    let (s, q) = (wide(SHOW), wide(QUIT));
    // SAFETY: as above; auto-reset events, kept for the life of the process.
    unsafe { (CreateEventW(std::ptr::null(), 0, 0, s.as_ptr()), CreateEventW(std::ptr::null(), 0, 0, q.as_ptr())) }
}

pub enum Bell {
    Show,
    Quit,
}

/// Waits for another start of Praxis to ring: Show (double-click while open) or Quit (`--quit`, from the installer).
pub fn wait_bell(show: HANDLE, quit: HANDLE) -> Option<Bell> {
    let handles = [show, quit];
    // SAFETY: both handles stay open for the life of the process.
    let r = unsafe { WaitForMultipleObjects(2, handles.as_ptr(), 0, INFINITE) };
    match r {
        x if x == WAIT_OBJECT_0 => Some(Bell::Show),
        x if x == WAIT_OBJECT_0 + 1 => Some(Bell::Quit),
        _ => None,
    }
}

/// Rings the first window. For Show, it is also allowed to come to the front.
pub fn ring(bell: Bell) -> bool {
    let name = wide(match bell {
        Bell::Show => SHOW,
        Bell::Quit => QUIT,
    });
    // SAFETY: plain Win32 calls; the event handle is only used here.
    unsafe {
        AllowSetForegroundWindow(ASFW_ANY);
        let e = OpenEventW(EVENT_MODIFY_STATE, 0, name.as_ptr());
        if e.is_null() {
            return false;
        }
        SetEvent(e) != 0
    }
}

/// Waits until the other window has ended (its mutex is released or abandoned).
pub fn wait_gone(mutex: HANDLE, limit: Duration) -> bool {
    // SAFETY: the handle came from CreateMutexW in `claim`.
    let r = unsafe { WaitForSingleObject(mutex, limit.as_millis() as u32) };
    r == WAIT_OBJECT_0 || r == WAIT_ABANDONED
}

/// Puts this process in a job that ends with it: if the window is ended (a crash, Task Manager), Windows ends
/// PostgreSQL, Java and Stockfish too, as they are started from here and so join the same job.
/// Outside programs (the browser, Explorer) are opened through `explorer.exe`, which hands them to the desktop's
/// own Explorer and ends at once, so they never belong to this job.
pub fn join_job() -> bool {
    // SAFETY: the job handle is deliberately never closed: closing it is what ends the job.
    unsafe {
        let job = CreateJobObjectW(std::ptr::null(), std::ptr::null());
        if job.is_null() {
            return false;
        }
        let mut info: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = std::mem::zeroed();
        info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        let ok = SetInformationJobObject(
            job,
            JobObjectExtendedLimitInformation,
            &info as *const _ as *const c_void,
            std::mem::size_of::<JOBOBJECT_EXTENDED_LIMIT_INFORMATION>() as u32,
        );
        ok != 0 && AssignProcessToJobObject(job, GetCurrentProcess()) != 0
    }
}

pub enum Choice {
    Tray,
    Stop,
    Cancel,
}

/// The close dialog: Windows' own, so it still works when the page is stuck.
pub fn ask_close(owner: Option<*mut c_void>, instruction: &str, content: &str) -> Choice {
    const TRAY: i32 = 100;
    const STOP: i32 = 101;
    let title = wide("Praxis Chess");
    let main = wide(instruction);
    let text = wide(content);
    let tray = wide("Keep running in the tray");
    let stop = wide("Stop and close");
    let buttons = [
        TASKDIALOG_BUTTON { nButtonID: TRAY, pszButtonText: tray.as_ptr() },
        TASKDIALOG_BUTTON { nButtonID: STOP, pszButtonText: stop.as_ptr() },
    ];
    // SAFETY: every pointer in the config outlives the call; the rest of the structure is zero, which Windows
    // reads as "not set".
    unsafe {
        let mut c: TASKDIALOGCONFIG = std::mem::zeroed();
        c.cbSize = std::mem::size_of::<TASKDIALOGCONFIG>() as u32;
        c.hwndParent = owner.unwrap_or(std::ptr::null_mut()) as HWND;
        c.dwFlags = TDF_ALLOW_DIALOG_CANCELLATION | TDF_POSITION_RELATIVE_TO_WINDOW;
        c.dwCommonButtons = TDCBF_CANCEL_BUTTON;
        c.pszWindowTitle = title.as_ptr();
        c.pszMainInstruction = main.as_ptr();
        c.pszContent = text.as_ptr();
        c.cButtons = buttons.len() as u32;
        c.pButtons = buttons.as_ptr();
        c.nDefaultButton = TRAY;
        let mut pressed = 0i32;
        let hr = TaskDialogIndirect(&c, &mut pressed, std::ptr::null_mut(), std::ptr::null_mut());
        match (hr, pressed) {
            (0, TRAY) => Choice::Tray,
            (0, STOP) => Choice::Stop,
            _ => Choice::Cancel,
        }
    }
}

/// A Windows notification ("Praxis has finished"), from a short-lived notification-area entry of its own, removed
/// again after a while; the tray icon itself is Tauri's.
pub fn notify(owner: *mut c_void, title: &str, text: &str) {
    const ID: u32 = 0x5052_4158; // "PRAX"
    // SAFETY: the structure is filled in full before each call; the icon is the program's own (resource 32512,
    // where Tauri puts it).
    unsafe {
        let mut n: NOTIFYICONDATAW = std::mem::zeroed();
        n.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
        n.hWnd = owner as HWND;
        n.uID = ID;
        n.uFlags = NIF_INFO | NIF_ICON | NIF_TIP;
        n.hIcon = LoadIconW(GetModuleHandleW(std::ptr::null()), 32512usize as *const u16);
        n.hBalloonIcon = n.hIcon;
        n.dwInfoFlags = NIIF_USER | NIIF_LARGE_ICON;
        fill(&mut n.szTip, "Praxis Chess");
        fill(&mut n.szInfoTitle, title);
        fill(&mut n.szInfo, text);
        if Shell_NotifyIconW(NIM_ADD, &n) == 0 {
            return;
        }
        let owner = owner as usize;
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_secs(12));
            let mut d: NOTIFYICONDATAW = std::mem::zeroed();
            d.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
            d.hWnd = owner as HWND;
            d.uID = ID;
            Shell_NotifyIconW(NIM_DELETE, &d);
        });
    }
}

/// Random bytes from Windows, as hex: database password, launch token, instance id.
pub fn random_hex(bytes: usize) -> String {
    let mut buf = vec![0u8; bytes];
    // SAFETY: the buffer is as long as stated.
    let status = unsafe {
        BCryptGenRandom(std::ptr::null_mut(), buf.as_mut_ptr(), buf.len() as u32, BCRYPT_USE_SYSTEM_PREFERRED_RNG)
    };
    assert_eq!(status, 0, "Windows gave no random bytes");
    buf.iter().map(|b| format!("{b:02x}")).collect()
}
