use std::io::{BufRead, BufReader};
use std::ffi::OsStr;
use std::net::Ipv4Addr;
use std::os::windows::ffi::OsStrExt;
use std::os::windows::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant};
use tracing::{info, warn};

use windows::core::PCWSTR;
use windows::Win32::Foundation::{COLORREF, HWND, LPARAM, LRESULT, POINT, RECT, SIZE, WPARAM};
use windows::Win32::Graphics::Dwm::{DwmSetWindowAttribute, DWMWINDOWATTRIBUTE};
use windows::Win32::Graphics::Gdi::{
    BeginPaint, BitBlt, CreateCompatibleBitmap, CreateCompatibleDC, CreateFontW, CreatePen,
    CreateSolidBrush, DeleteDC, DeleteObject, DrawTextW, Ellipse, EndPaint, FillRect,
    AddFontMemResourceEx, GetStockObject, GetTextExtentPoint32W, InvalidateRect, LineTo, MoveToEx,
    Polygon, SelectObject, SetDIBitsToDevice, SetGraphicsMode, SetWorldTransform, GM_ADVANCED, XFORM, BITMAPINFO, BITMAPINFOHEADER, BI_RGB, DIB_RGB_COLORS,
    SetBkMode, SetTextColor, DRAW_TEXT_FORMAT, DT_CENTER, DT_END_ELLIPSIS, DT_LEFT, DT_NOPREFIX,
    DT_RIGHT, DT_SINGLELINE, DT_VCENTER, HDC, HFONT, NULL_PEN, PAINTSTRUCT, PS_SOLID, SRCCOPY,
    TRANSPARENT,
};
use windows::Win32::UI::Shell::{
    Shell_NotifyIconW, NIF_ICON, NIF_MESSAGE, NIF_TIP, NIM_ADD, NIM_DELETE, NOTIFYICONDATAW,
};
use windows::Win32::UI::WindowsAndMessaging::{
    CreatePopupMenu, CreateWindowExW, DefWindowProcW, DestroyMenu, DestroyWindow, IsWindowVisible,
    DispatchMessageW, GetClientRect, GetCursorPos, GetMessageW, InsertMenuW, KillTimer, LoadIconW,
    PostMessageW, PostQuitMessage, RegisterClassW, SetForegroundWindow, SetTimer, ShowWindow, TrackPopupMenu,
    RegisterWindowMessageW, TranslateMessage, HICON, HMENU, IDI_APPLICATION, MF_BYPOSITION, MF_GRAYED, MF_SEPARATOR, MF_STRING,
    MSG, SW_HIDE, SW_RESTORE, TPM_BOTTOMALIGN, TPM_LEFTALIGN, TPM_RIGHTBUTTON,
    WINDOW_EX_STYLE, WINDOW_STYLE, WM_CLOSE, WM_COMMAND, WM_DESTROY, WM_ENDSESSION, WM_LBUTTONDBLCLK, WM_LBUTTONDOWN,
    WM_DPICHANGED, WM_ERASEBKGND, WM_LBUTTONUP, WM_MOUSEMOVE, WM_NULL, WM_PAINT, WM_RBUTTONUP, WM_TIMER, WM_USER, WNDCLASSW,
    MessageBoxW, IDYES, MB_ICONQUESTION, MB_YESNO, WS_CAPTION, WS_MINIMIZEBOX, WS_OVERLAPPED, WS_SYSMENU,
    WS_VISIBLE,
};

use crate::shared::{HostShared, LinkKind};
use crate::transport::{lan_addresses, usb_tether_addresses};

const CREATE_NO_WINDOW: u32 = 0x08000000;
const WM_TRAYICON: u32 = WM_USER + 100;
const TIMER_TELEMETRY: usize = 1;
/// Resource id of the application icon embedded by build.rs.
const APP_ICON_ID: usize = 1;

/// "TaskbarCreated": Explorer broadcasts it after it restarts, when every tray icon must be added again.
static TASKBAR_CREATED: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

unsafe fn app_icon() -> HICON {
    let hinstance = windows::Win32::System::LibraryLoader::GetModuleHandleW(None)
        .map(|h| windows::Win32::Foundation::HINSTANCE(h.0))
        .unwrap_or_default();
    LoadIconW(hinstance, PCWSTR(APP_ICON_ID as *const u16))
        .or_else(|_| LoadIconW(None, IDI_APPLICATION))
        .unwrap_or_default()
}

unsafe fn tray_icon_data(hwnd: HWND) -> NOTIFYICONDATAW {
    let mut nid: NOTIFYICONDATAW = std::mem::zeroed();
    nid.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
    nid.hWnd = hwnd;
    nid.uID = 1;
    nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
    nid.uCallbackMessage = WM_TRAYICON;
    nid.hIcon = app_icon();
    let tip_wide = to_wide_null("XDisplay - running");
    let copy_len = tip_wide.len().min(nid.szTip.len());
    nid.szTip[..copy_len].copy_from_slice(&tip_wide[..copy_len]);
    nid
}

// Menu IDs
const ID_TRAY_DASHBOARD: usize = 1000;
const ID_TRAY_STATUS: usize = 1001;
const ID_TRAY_ADB_REVERSE: usize = 1002;
const ID_TRAY_EXIT: usize = 1003;

// Button Action Identifiers
#[derive(Clone, Copy, PartialEq, Eq)]
enum ActionId {
    Fps60,
    Fps90,
    Fps120,
    BitrateAuto,
    Bitrate15,
    Bitrate25,
    Bitrate35,
    Bitrate50,
    RunAdbReverse,
    OpenDisplaySettings,
    RequestKeyframe,
    MinimizeToTray,
    NewPin,
    ForgetTablets,
    /// Cleans up (tablet told, monitor detached, adb mapping removed) and quits.
    EndXDisplay,
}

struct ButtonDef {
    id: ActionId,
    rect: RECT,
    label: &'static str,
    active: bool,
}

fn to_wide_null(s: &str) -> Vec<u16> {
    OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
}

const fn rgb(r: u8, g: u8, b: u8) -> COLORREF {
    COLORREF((r as u32) | ((g as u32) << 8) | ((b as u32) << 16))
}

#[link(name = "user32")]
extern "system" {
    /// Exported by user32 since Windows XP (undocumented but stable): a MessageBox that
    /// closes itself after `milliseconds`, returning 32000.
    fn MessageBoxTimeoutW(hwnd: HWND, text: PCWSTR, caption: PCWSTR, style: u32, language: u16, milliseconds: u32) -> i32;
}

/// Asks the user whether a tablet that just appeared on USB may use this PC. Blocks until the
/// user answers or `USB_APPROVAL_TIMEOUT` passes (then: no). "No" is the default button, so a
/// stray Enter does not admit anything.
pub fn usb_approval_prompt(device_name: &str) -> bool {
    use windows::Win32::UI::WindowsAndMessaging::{
        IDYES, MB_DEFBUTTON2, MB_ICONWARNING, MB_SETFOREGROUND, MB_TOPMOST, MB_YESNO,
    };
    let text = to_wide_null(&format!(
        "A tablet named \"{device_name}\" connected over USB and wants to use this PC: \
         see its screen and control the keyboard, mouse and pen.\n\n\
         Allow it?\n\n\
         Choose Yes only if you just connected your own tablet. Any app installed on a tablet \
         can use its USB link. You will only be asked once per tablet; \"Forget tablets\" on \
         the dashboard revokes it.\n\n\
         (No answer within {} seconds counts as No.)",
        crate::transport::pairing::USB_APPROVAL_TIMEOUT.as_secs()
    ));
    let caption = to_wide_null("XDisplay: allow new USB tablet?");
    let style = (MB_YESNO | MB_ICONWARNING | MB_DEFBUTTON2 | MB_TOPMOST | MB_SETFOREGROUND).0;
    let ms = crate::transport::pairing::USB_APPROVAL_TIMEOUT.as_millis() as u32;
    let answer = unsafe {
        MessageBoxTimeoutW(HWND::default(), PCWSTR(text.as_ptr()), PCWSTR(caption.as_ptr()), style, 0, ms)
    };
    answer == IDYES.0
}

fn find_adb_executable() -> Option<std::path::PathBuf> {
    // 1. App-relative paths (portable / installed bundle)
    if let Ok(exe_path) = std::env::current_exe() {
        if let Some(exe_dir) = exe_path.parent() {
            for sub in [r"tools\adb.exe", r"platform-tools\adb.exe", "adb.exe"] {
                let candidate = exe_dir.join(sub);
                if candidate.exists() {
                    return Some(candidate);
                }
            }
        }
    }
    // 2. Android SDK standard locations
    if let Ok(local_app_data) = std::env::var("LOCALAPPDATA") {
        let sdk_adb = std::path::Path::new(&local_app_data).join(r"Android\Sdk\platform-tools\adb.exe");
        if sdk_adb.exists() {
            return Some(sdk_adb);
        }
        // 3. WinGet package directory (e.g. Google.PlatformTools)
        let winget_dir = std::path::Path::new(&local_app_data).join(r"Microsoft\WinGet\Packages");
        if winget_dir.exists() {
            if let Ok(entries) = std::fs::read_dir(&winget_dir) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    if path.is_dir() {
                        let candidate = path.join(r"platform-tools\adb.exe");
                        if candidate.exists() {
                            return Some(candidate);
                        }
                    }
                }
            }
        }
    }
    if let Ok(android_home) = std::env::var("ANDROID_HOME") {
        let sdk_adb = std::path::Path::new(&android_home).join(r"platform-tools\adb.exe");
        if sdk_adb.exists() {
            return Some(sdk_adb);
        }
    }
    if let Ok(android_root) = std::env::var("ANDROID_SDK_ROOT") {
        let sdk_adb = std::path::Path::new(&android_root).join(r"platform-tools\adb.exe");
        if sdk_adb.exists() {
            return Some(sdk_adb);
        }
    }
    None
}

fn adb_command() -> Command {
    if let Some(path) = find_adb_executable() {
        Command::new(path)
    } else {
        Command::new("adb")
    }
}

/// Maps the tablet's `127.0.0.1:59100` to the port the host really listens on.
pub fn run_adb_reverse(host_port: u16) -> bool {
    match adb_command()
        .args(["reverse", "tcp:59100", &format!("tcp:{host_port}")])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
    {
        Ok(out) if out.status.success() => {
            info!("ADB port forwarding verified: reverse tcp:59100 tcp:{host_port} OK");
            true
        }
        Ok(out) => {
            let stderr = String::from_utf8_lossy(&out.stderr);
            warn!("ADB reverse command returned non-zero: {}", stderr.trim());
            false
        }
        Err(e) => {
            warn!("Failed to execute 'adb reverse': {}", e);
            false
        }
    }
}

pub fn spawn_adb_watcher(shared: Arc<HostShared>) {
    thread::Builder::new()
        .name("xdisplay-adb-device-tracker".into())
        .spawn(move || {
            // `adb track-devices` is an event stream maintained by the ADB server.  In
            // contrast to repeatedly spawning `adb devices`, it is idle while the USB
            // topology is unchanged and wakes this thread only for an attach/detach.
            info!("ADB device tracker started (event-driven)");
            let mut last_devices = Vec::new();
            // A restarted host loses the reverse mapping but sees no device-set change, so
            // map once up front instead of waiting for an attach event.
            run_adb_reverse(shared.tcp_port.load(Ordering::Relaxed));
            while shared.is_running.load(Ordering::Relaxed) {
                let mut command = adb_command();
                let Ok(mut child) = command
                    .arg("track-devices")
                    .creation_flags(CREATE_NO_WINDOW)
                    .stdout(Stdio::piped())
                    .stderr(Stdio::null())
                    .spawn()
                else {
                    // ADB is optional; retry infrequently if it is installed after the host.
                    thread::sleep(Duration::from_secs(10));
                    continue;
                };

                ADB_TRACKER_PID.store(child.id(), Ordering::SeqCst);
                let Some(stdout) = child.stdout.take() else {
                    let _ = child.kill();
                    let _ = child.wait();
                    thread::sleep(Duration::from_secs(10));
                    continue;
                };
                let mut current = Vec::new();
                for line in BufReader::new(stdout).lines() {
                    let Ok(line) = line else { break };
                    if line.is_empty() {
                        if !current.is_empty() && current != last_devices {
                            info!("Android device set changed: {:?}; configuring ADB reverse", current);
                            run_adb_reverse(shared.tcp_port.load(Ordering::Relaxed));
                        }
                        last_devices = std::mem::take(&mut current);
                    } else {
                        let parts: Vec<_> = line.split_whitespace().collect();
                        if parts.len() >= 2 && parts[1] == "device" {
                            current.push(parts[0].to_owned());
                        }
                    }
                }
                let _ = child.kill();
                let _ = child.wait();
                if shared.is_running.load(Ordering::Relaxed) {
                    // Only recover from an exited ADB server; this is not a device poll.
                    thread::sleep(Duration::from_secs(2));
                }
            }
            info!("ADB device tracker stopped");
        })
        .expect("Failed to spawn ADB device tracker thread");
}

// Global reference for Win32 message procedure
static GLOBAL_SHARED: OnceLock<Arc<HostShared>> = OnceLock::new();
static GLOBAL_STATUS_MSG: Mutex<Option<String>> = Mutex::new(None);
static TEST_STYLUS_POS: Mutex<Option<(i32, i32, f32)>> = Mutex::new(None);
struct CachedAddresses {
    at: Instant,
    tethers: Vec<Ipv4Addr>,
    lans: Vec<Ipv4Addr>,
}

static CACHED_LAN_ADDRS: Mutex<Option<CachedAddresses>> = Mutex::new(None);

fn cached_network_addresses() -> (Vec<Ipv4Addr>, Vec<Ipv4Addr>) {
    const TTL: Duration = Duration::from_secs(2);
    let mut cache = CACHED_LAN_ADDRS.lock().unwrap_or_else(|e| e.into_inner());
    if let Some(ref entry) = *cache {
        if entry.at.elapsed() < TTL {
            return (entry.tethers.clone(), entry.lans.clone());
        }
    }
    let tethers = usb_tether_addresses();
    let lans: Vec<Ipv4Addr> = lan_addresses().into_iter().filter(|ip| !tethers.contains(ip)).collect();
    *cache = Some(CachedAddresses { at: Instant::now(), tethers: tethers.clone(), lans: lans.clone() });
    (tethers, lans)
}

unsafe fn confirm_end(hwnd: HWND) -> bool {
    let text = to_wide_null(
        "End XDisplay?\n\nThe tablet disconnects, its screen is taken off this PC, and XDisplay closes. \
         Start XDisplay again to reconnect.",
    );
    let title = to_wide_null("XDisplay");
    MessageBoxW(hwnd, PCWSTR(text.as_ptr()), PCWSTR(title.as_ptr()), MB_YESNO | MB_ICONQUESTION) == IDYES
}

/// Ends XDisplay and leaves nothing behind: the tablet is told (so it stops reconnecting), the
/// tablet's monitor is taken off the desktop, the adb port mapping and the adb device tracker
/// are removed, and the tray icon goes before the process exits.
unsafe fn end_xdisplay(hwnd: HWND) -> ! {
    info!("End XDisplay: cleaning up");
    let _ = ShowWindow(hwnd, SW_HIDE);
    if let Some(shared) = GLOBAL_SHARED.get() {
        shared.host_ending.notify_one();
        let deadline = Instant::now() + Duration::from_millis(1500);
        while !shared.host_end_delivered.load(Ordering::SeqCst) && Instant::now() < deadline {
            thread::sleep(Duration::from_millis(20));
        }
        shared.is_running.store(false, Ordering::SeqCst);
        shared.client_connected.store(false, Ordering::SeqCst);
    }
    let _ = KillTimer(hwnd, TIMER_TELEMETRY);
    let nid = tray_icon_data(hwnd);
    let _ = Shell_NotifyIconW(NIM_DELETE, &nid);
    crate::capture::virtual_display::detach();
    remove_adb_reverse();
    let tracker = ADB_TRACKER_PID.swap(0, Ordering::SeqCst);
    if tracker != 0 {
        let _ = Command::new("taskkill")
            .args(["/PID", &tracker.to_string(), "/F"])
            .creation_flags(CREATE_NO_WINDOW)
            .output();
    }
    info!("End XDisplay: done");
    // Let the log thread write the last lines out.
    thread::sleep(Duration::from_millis(150));
    PostQuitMessage(0);
    std::process::exit(0);
}

/// The `adb track-devices` child, so ending XDisplay does not leave it running.
static ADB_TRACKER_PID: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

/// Undoes `run_adb_reverse` on every attached tablet.
fn remove_adb_reverse() {
    match adb_command().args(["reverse", "--remove", "tcp:59100"]).creation_flags(CREATE_NO_WINDOW).output() {
        Ok(out) if out.status.success() => info!("Removed the adb reverse mapping"),
        Ok(_) => {} // no tablet attached, or the mapping was already gone
        Err(_) => {} // adb not installed
    }
}

fn set_status(msg: impl Into<String>) {
    *GLOBAL_STATUS_MSG.lock().unwrap_or_else(|e| e.into_inner()) = Some(msg.into());
}

pub fn spawn_gui_dashboard(shared: Arc<HostShared>, show_window: bool) {
    let _ = GLOBAL_SHARED.set(shared.clone());
    set_status("Plug in the tablet with USB tethering on, or open XDisplay on it over Wi-Fi.");

    thread::Builder::new()
        .name("xdisplay-gui-dashboard".into())
        .spawn(move || {
            crate::shared::attach_to_default_desktop();
            unsafe {
                let hinstance = windows::Win32::System::LibraryLoader::GetModuleHandleW(None)
                    .map(|h| windows::Win32::Foundation::HINSTANCE(h.0))
                    .unwrap_or_default();
                let class_name = to_wide_null("XDisplayDashboardClass");
                let wnd_class = WNDCLASSW {
                    lpfnWndProc: Some(dashboard_window_proc),
                    hInstance: hinstance,
                    hIcon: app_icon(),
                    lpszClassName: PCWSTR(class_name.as_ptr()),
                    ..Default::default()
                };

                let _ = RegisterClassW(&wnd_class);

                // Sized for the monitor's DPI right after creation (see `fit_to_dpi`).
                let win_w = 760;
                let win_h = 742;
                let title = to_wide_null("XDisplay");
                let visible = if show_window { WS_VISIBLE } else { WINDOW_STYLE(0) };

                let hwnd = match CreateWindowExW(
                    WINDOW_EX_STYLE(0),
                    PCWSTR(class_name.as_ptr()),
                    PCWSTR(title.as_ptr()),
                    WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX | visible,
                    150,
                    120,
                    win_w,
                    win_h,
                    HWND(std::ptr::null_mut()),
                    HMENU(std::ptr::null_mut()),
                    hinstance,
                    None,
                ) {
                    Ok(h) => h,
                    Err(e) => {
                        warn!("Failed to create XDisplay dashboard window: {}", e);
                        return;
                    }
                };
                fit_to_dpi(hwnd, windows::Win32::UI::HiDpi::GetDpiForWindow(hwnd), None);

                // Dark title bar in the night sky's colour (Windows 11; ignored on 10).
                let dark_mode: i32 = 1;
                let _ = DwmSetWindowAttribute(
                    hwnd,
                    DWMWINDOWATTRIBUTE(20), // DWMWA_USE_IMMERSIVE_DARK_MODE
                    &dark_mode as *const _ as *const _,
                    std::mem::size_of::<i32>() as u32,
                );
                for (attr, color) in [(35, SKY_TOP), (36, ON_BOARD)] {
                    // DWMWA_CAPTION_COLOR, DWMWA_TEXT_COLOR
                    let _ = DwmSetWindowAttribute(
                        hwnd,
                        DWMWINDOWATTRIBUTE(attr),
                        &color as *const _ as *const _,
                        std::mem::size_of::<COLORREF>() as u32,
                    );
                }

                // System tray icon (added again whenever Explorer restarts).
                let taskbar_created = to_wide_null("TaskbarCreated");
                TASKBAR_CREATED.store(RegisterWindowMessageW(PCWSTR(taskbar_created.as_ptr())), Ordering::Relaxed);
                let nid = tray_icon_data(hwnd);
                let _ = Shell_NotifyIconW(NIM_ADD, &nid);
                info!("XDisplay dashboard & tray icon initialized");

                // The dashboard is diagnostic UI, not a render surface. Refresh it at 1 Hz and
                // suppress invalidations while it is minimized to the tray.
                SetTimer(hwnd, TIMER_TELEMETRY, 1000, None);

                let mut msg = MSG::default();
                while shared.is_running.load(Ordering::Relaxed)
                    && GetMessageW(&mut msg, HWND(std::ptr::null_mut()), 0, 0).as_bool()
                {
                    let _ = TranslateMessage(&msg);
                    DispatchMessageW(&msg);
                }

                let _ = KillTimer(hwnd, TIMER_TELEMETRY);
                let _ = Shell_NotifyIconW(NIM_DELETE, &nid);
                let _ = DestroyWindow(hwnd);
                info!("XDisplay dashboard closed");
            }
        })
        .expect("Failed to spawn GUI dashboard thread");
}

unsafe extern "system" fn dashboard_window_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    let taskbar_created = TASKBAR_CREATED.load(Ordering::Relaxed);
    if taskbar_created != 0 && msg == taskbar_created {
        let nid = tray_icon_data(hwnd);
        let _ = Shell_NotifyIconW(NIM_ADD, &nid);
        return LRESULT(0);
    }
    match msg {
        // Windows is shutting down or the user is signing out: take the tablet monitor off the
        // desktop now, because the process is ended without running the normal exit path.
        WM_ENDSESSION => {
            if wparam.0 != 0 {
                if let Some(shared) = GLOBAL_SHARED.get() {
                    shared.is_running.store(false, Ordering::SeqCst);
                }
                crate::capture::virtual_display::detach();
            }
            LRESULT(0)
        }
        WM_TRAYICON => {
            let event = (lparam.0 & 0xFFFF) as u32;
            if event == WM_RBUTTONUP {
                show_tray_menu(hwnd);
            } else if event == WM_LBUTTONDBLCLK || event == WM_LBUTTONUP {
                let _ = ShowWindow(hwnd, SW_RESTORE);
                let _ = SetForegroundWindow(hwnd);
            }
            LRESULT(0)
        }
        WM_TIMER => {
            if wparam.0 == TIMER_TELEMETRY && IsWindowVisible(hwnd).as_bool() {
                let _ = InvalidateRect(hwnd, None, false);
            }
            LRESULT(0)
        }
        WM_PAINT => {
            let mut ps = PAINTSTRUCT::default();
            let hdc = BeginPaint(hwnd, &mut ps);
            paint_buffered(hwnd, hdc, &ps.rcPaint);
            let _ = EndPaint(hwnd, &ps);
            LRESULT(0)
        }
        // The whole client area is repainted from an off-screen buffer; letting Windows erase
        // it first is what made the dashboard flash on every telemetry tick.
        WM_ERASEBKGND => LRESULT(1),
        // Moved to a monitor with another scale: take the size Windows suggests, which keeps the
        // layout the same size relative to the text around it.
        WM_DPICHANGED => {
            let dpi = (wparam.0 & 0xFFFF) as u32;
            let suggested = &*(lparam.0 as *const RECT);
            fit_to_dpi(hwnd, dpi, Some((suggested.left, suggested.top)));
            LRESULT(0)
        }
        WM_LBUTTONDOWN => {
            let (x, y) = to_layout(hwnd, lparam);
            handle_click(hwnd, x, y);
            LRESULT(0)
        }
        WM_MOUSEMOVE => {
            let (x, y) = to_layout(hwnd, lparam);
            // Check if cursor is inside the test canvas area
            if (TEST_BOX.left..=TEST_BOX.right).contains(&x) && (TEST_BOX.top..=TEST_BOX.bottom).contains(&y) {
                let pressure = if (wparam.0 & 0x0001) != 0 { 0.85f32 } else { 0.25f32 };
                let next = Some((x, y, pressure));
                let mut pos = TEST_STYLUS_POS.lock().unwrap_or_else(|e| e.into_inner());
                if *pos != next {
                    *pos = next;
                    drop(pos);
                    let _ = InvalidateRect(hwnd, None, false);
                }
            }
            LRESULT(0)
        }
        WM_COMMAND => {
            let cmd_id = wparam.0 & 0xFFFF;
            match cmd_id {
                ID_TRAY_DASHBOARD => {
                    let _ = ShowWindow(hwnd, SW_RESTORE);
                    let _ = SetForegroundWindow(hwnd);
                }
                ID_TRAY_ADB_REVERSE => {
                    let port = GLOBAL_SHARED.get().map_or(59100, |s| s.tcp_port.load(Ordering::Relaxed));
                    run_adb_reverse(port);
                    set_status(format!("Ran adb reverse for port {port}."));
                    let _ = InvalidateRect(hwnd, None, false);
                }
                ID_TRAY_EXIT => {
                    end_xdisplay(hwnd);
                }
                _ => {}
            }
            LRESULT(0)
        }
        WM_CLOSE => {
            // Minimize to system tray instead of exiting
            let _ = ShowWindow(hwnd, SW_HIDE);
            LRESULT(0)
        }
        WM_DESTROY => {
            PostQuitMessage(0);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}

unsafe fn show_tray_menu(hwnd: HWND) {
    let menu = match CreatePopupMenu() {
        Ok(m) => m,
        Err(_) => return,
    };

    let title = to_wide_null("XDisplay");
    let dash_str = to_wide_null("Open XDisplay");
    let adb_str = to_wide_null("Run adb reverse");
    let exit_str = to_wide_null("End XDisplay");

    let _ = InsertMenuW(menu, 0, MF_BYPOSITION | MF_GRAYED, ID_TRAY_STATUS, PCWSTR(title.as_ptr()));
    let _ = InsertMenuW(menu, 1, MF_BYPOSITION | MF_SEPARATOR, 0, PCWSTR::null());
    let _ = InsertMenuW(menu, 2, MF_BYPOSITION | MF_STRING, ID_TRAY_DASHBOARD, PCWSTR(dash_str.as_ptr()));
    let _ = InsertMenuW(menu, 3, MF_BYPOSITION | MF_STRING, ID_TRAY_ADB_REVERSE, PCWSTR(adb_str.as_ptr()));
    let _ = InsertMenuW(menu, 4, MF_BYPOSITION | MF_SEPARATOR, 0, PCWSTR::null());
    let _ = InsertMenuW(menu, 5, MF_BYPOSITION | MF_STRING, ID_TRAY_EXIT, PCWSTR(exit_str.as_ptr()));

    let mut cursor = POINT::default();
    let _ = GetCursorPos(&mut cursor);
    let _ = SetForegroundWindow(hwnd);
    let _ = TrackPopupMenu(
        menu,
        TPM_BOTTOMALIGN | TPM_LEFTALIGN | TPM_RIGHTBUTTON,
        cursor.x,
        cursor.y,
        0,
        hwnd,
        None,
    );
    let _ = PostMessageW(hwnd, WM_NULL, WPARAM(0), LPARAM(0));
    let _ = DestroyMenu(menu);
}

unsafe fn draw_text_helper(
    hdc: HDC,
    text: &str,
    rect: &RECT,
    format: windows::Win32::Graphics::Gdi::DRAW_TEXT_FORMAT,
) {
    let mut wide = to_wide_null(text);
    let mut r = *rect;
    // DT_NOPREFIX: a literal '&' (e.g. "Extension & Stylus") must not be eaten as a mnemonic.
    let _ = DrawTextW(hdc, &mut wide, &mut r as *mut _, format | DT_NOPREFIX);
}

/// Renders the dashboard into a memory bitmap and blits only the invalidated region, so the
/// window never shows a half-drawn frame.
unsafe fn paint_buffered(hwnd: HWND, hdc: HDC, dirty: &RECT) {
    let mut client = RECT::default();
    let _ = GetClientRect(hwnd, &mut client);
    let (w, h) = (client.right - client.left, client.bottom - client.top);
    if w <= 0 || h <= 0 {
        return;
    }

    let mem_dc = CreateCompatibleDC(hdc);
    let bitmap = CreateCompatibleBitmap(hdc, w, h);
    if mem_dc.is_invalid() || bitmap.is_invalid() {
        // Out of GDI resources: draw directly rather than show nothing.
        paint_dashboard(hwnd, hdc);
        let _ = DeleteObject(bitmap);
        let _ = DeleteDC(mem_dc);
        return;
    }

    let old_bitmap = SelectObject(mem_dc, bitmap);
    paint_dashboard(hwnd, mem_dc);
    let _ = BitBlt(
        hdc,
        dirty.left,
        dirty.top,
        dirty.right - dirty.left,
        dirty.bottom - dirty.top,
        mem_dc,
        dirty.left,
        dirty.top,
        SRCCOPY,
    );
    SelectObject(mem_dc, old_bitmap);
    let _ = DeleteObject(bitmap);
    let _ = DeleteDC(mem_dc);
}

// ---------------------------------------------------------------------------------------------
// Look: a cut-paper collage (see collage.rs). Torn newsprint scraps on a warm black board; the
// one thing to do next sits on ochre; the dusk horizon across the top lights up while a tablet
// is streaming. Keep the colours in step with client/app/src/main/java/com/xdisplay/Ui.kt.
// ---------------------------------------------------------------------------------------------

const fn c(v: crate::collage::Rgb) -> COLORREF {
    rgb(v.0, v.1, v.2)
}
const BOARD: COLORREF = c(crate::collage::BOARD);
const NEWSPRINT: COLORREF = c(crate::collage::NEWSPRINT);
const OCHRE: COLORREF = c(crate::collage::OCHRE);
const INK: COLORREF = c(crate::collage::INK);
const INK_FADED: COLORREF = c(crate::collage::INK_FADED);
const RUST: COLORREF = c(crate::collage::RUST);
const FIBRE: COLORREF = c(crate::collage::FIBRE);
const ON_BOARD: COLORREF = c(crate::collage::ON_BOARD);
const ON_BOARD_MUTED: COLORREF = c(crate::collage::ON_BOARD_MUTED);
const SKY_TOP: COLORREF = c(crate::collage::SKY_TOP);

// Layout (client pixels). One left edge, a second column for facts about this PC.
const LEFT: i32 = 28;
const RIGHT: i32 = 716;
const COL2: i32 = 404;
const VALUE_X: i32 = LEFT + 118;
const HEADER_H: i32 = 90;
const PAIR_Y: i32 = 112;
const STREAM_Y: i32 = 300;
const PEN_Y: i32 = 490;
const ACTION_Y: i32 = 614;
const STATUS_Y: i32 = 658;
/// The client area the layout is drawn for, at 100% scale. Everything is drawn in these units
/// and scaled to the real client size, so the dashboard looks the same at any display scale.
const DESIGN_W: i32 = 744;
const DESIGN_H: i32 = 700;

/// Device pixels per layout unit.
unsafe fn ui_scale(hwnd: HWND) -> f32 {
    let mut r = RECT::default();
    let _ = GetClientRect(hwnd, &mut r);
    let w = (r.right - r.left).max(1) as f32;
    let h = (r.bottom - r.top).max(1) as f32;
    (w / DESIGN_W as f32).min(h / DESIGN_H as f32).max(0.5)
}

/// A mouse position in layout units.
unsafe fn to_layout(hwnd: HWND, lparam: LPARAM) -> (i32, i32) {
    let s = ui_scale(hwnd);
    let x = (lparam.0 & 0xFFFF) as i16 as f32;
    let y = ((lparam.0 >> 16) & 0xFFFF) as i16 as f32;
    ((x / s) as i32, (y / s) as i32)
}

/// Sizes the window so its client area is the layout at `dpi`.
unsafe fn fit_to_dpi(hwnd: HWND, dpi: u32, at: Option<(i32, i32)>) {
    use windows::Win32::UI::HiDpi::AdjustWindowRectExForDpi;
    use windows::Win32::UI::WindowsAndMessaging::{GetWindowRect, SetWindowPos, SWP_NOACTIVATE, SWP_NOZORDER};
    let dpi = if dpi == 0 { 96 } else { dpi };
    let scale = dpi as f32 / 96.0;
    let mut r = RECT { left: 0, top: 0, right: (DESIGN_W as f32 * scale).round() as i32, bottom: (DESIGN_H as f32 * scale).round() as i32 };
    let _ = AdjustWindowRectExForDpi(&mut r, WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX, false, WINDOW_EX_STYLE(0), dpi);
    let (x, y) = at.unwrap_or_else(|| {
        let mut w = RECT::default();
        let _ = GetWindowRect(hwnd, &mut w);
        (w.left, w.top)
    });
    let _ = SetWindowPos(hwnd, None, x, y, r.right - r.left, r.bottom - r.top, SWP_NOZORDER | SWP_NOACTIVATE);
    let _ = InvalidateRect(hwnd, None, false);
}

/// Pen test area; the mouse handler and the painter must agree on it.
const TEST_BOX: RECT = RECT { left: LEFT, top: PEN_Y + 32, right: RIGHT, bottom: PEN_Y + 92 };

/// The paper behind the text: scraps for the pairing, this-PC, stream and pen sections.
fn scraps(pin_is_next: bool) -> [crate::collage::Scrap; 4] {
    use crate::collage::{Scrap, NEWSPRINT as N, OCHRE as O};
    [
        Scrap { left: LEFT - 14, top: PAIR_Y - 14, right: COL2 - 22, bottom: PAIR_Y + 168, color: if pin_is_next { O } else { N }, seed: 101, tear: 5 },
        Scrap { left: COL2 - 10, top: PAIR_Y - 8, right: RIGHT + 14, bottom: PAIR_Y + 168, color: N, seed: 102, tear: 5 },
        Scrap { left: LEFT - 14, top: STREAM_Y - 14, right: RIGHT + 14, bottom: STREAM_Y + 172, color: N, seed: 103, tear: 5 },
        Scrap { left: LEFT - 14, top: PEN_Y - 14, right: RIGHT + 14, bottom: PEN_Y + 106, color: N, seed: 104, tear: 5 },
    ]
}

/// The rendered paper, reused until the window size or what it shows changes.
struct PaperCache {
    key: (i32, i32, bool, bool),
    pixels: Vec<u32>,
}
static PAPER_CACHE: Mutex<Option<PaperCache>> = Mutex::new(None);

unsafe fn draw_paper(hdc: HDC, w: i32, h: i32, live: bool, pin_is_next: bool) {
    let mut cache = PAPER_CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let key = (w, h, live, pin_is_next);
    if cache.as_ref().map(|c| c.key) != Some(key) {
        // The paper is rendered at device resolution, so torn edges and grain stay sharp.
        let s = w as f32 / DESIGN_W as f32;
        let k = |v: i32| (v as f32 * s).round() as i32;
        let scaled: Vec<_> = scraps(pin_is_next)
            .iter()
            .map(|c| crate::collage::Scrap { left: k(c.left), top: k(c.top), right: k(c.right), bottom: k(c.bottom), tear: k(c.tear).max(2), ..*c })
            .collect();
        let pixels = crate::collage::render(w, h, k(HEADER_H), if live { 1.0 } else { 0.0 }, &scaled);
        *cache = Some(PaperCache { key, pixels });
    }
    let Some(paper) = cache.as_ref() else { return };
    let info = BITMAPINFO {
        bmiHeader: BITMAPINFOHEADER {
            biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
            biWidth: w,
            biHeight: -h, // top-down rows
            biPlanes: 1,
            biBitCount: 32,
            biCompression: BI_RGB.0,
            ..Default::default()
        },
        ..Default::default()
    };
    let _ = SetDIBitsToDevice(
        hdc, 0, 0, w as u32, h as u32, 0, 0, 0, h as u32,
        paper.pixels.as_ptr() as *const _, &info, DIB_RGB_COLORS,
    );
}

/// Registers the bundled Young Serif for this process only (nothing is installed).
fn ensure_display_font() {
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| unsafe {
        static FONT: &[u8] = include_bytes!("../assets/fonts/YoungSerif-Regular.ttf");
        let mut count = 0u32;
        let handle = AddFontMemResourceEx(FONT.as_ptr() as *const _, FONT.len() as u32, None, &mut count);
        if handle.is_invalid() || count == 0 {
            warn!("Could not load the bundled Young Serif font; headings use a system face");
        }
    });
}

struct Fonts {
    title: HFONT,
    heading: HFONT,
    body: HFONT,
    body_strong: HFONT,
    small: HFONT,
    pin: HFONT,
}

impl Fonts {
    unsafe fn new() -> Self {
        ensure_display_font();
        // Young Serif is bundled; Franklin Gothic ships with Windows. A missing face falls back
        // to the default one, which still lays out correctly.
        Fonts {
            title: create_font("Young Serif", 36),
            heading: create_font("Young Serif", 20),
            body: create_font("Franklin Gothic Book", 17),
            body_strong: create_font("Franklin Gothic Demi", 17),
            small: create_font("Franklin Gothic Book", 15),
            pin: create_font("Young Serif", 50),
        }
    }

    unsafe fn delete(&self) {
        for f in [self.title, self.heading, self.body, self.body_strong, self.small, self.pin] {
            let _ = DeleteObject(f);
        }
    }
}

unsafe fn create_font(face: &str, size: i32) -> HFONT {
    let font_name = to_wide_null(face);
    CreateFontW(
        -size, // negative: character height, so sizes match across faces
        0,
        0,
        0,
        400,
        0,
        0,
        0,
        0,
        0,
        0,
        5, // CLEARTYPE_QUALITY
        0,
        PCWSTR(font_name.as_ptr()),
    )
}

unsafe fn text(hdc: HDC, font: HFONT, color: COLORREF, s: &str, rect: RECT, format: DRAW_TEXT_FORMAT) {
    SelectObject(hdc, font);
    SetTextColor(hdc, color);
    draw_text_helper(hdc, s, &rect, format);
}

/// One line, left aligned, vertically centred in a row of `h` pixels starting at `y`.
unsafe fn line(hdc: HDC, font: HFONT, color: COLORREF, s: &str, x: i32, y: i32, right: i32, h: i32) {
    text(hdc, font, color, s, RECT { left: x, top: y, right, bottom: y + h }, DT_LEFT | DT_SINGLELINE | DT_VCENTER | DT_END_ELLIPSIS);
}

unsafe fn text_width(hdc: HDC, font: HFONT, s: &str) -> i32 {
    SelectObject(hdc, font);
    let wide: Vec<u16> = OsStr::new(s).encode_wide().collect();
    let mut size = SIZE::default();
    let _ = GetTextExtentPoint32W(hdc, &wide, &mut size);
    size.cx
}

unsafe fn fill_rect(hdc: HDC, rect: &RECT, color: COLORREF) {
    let brush = CreateSolidBrush(color);
    FillRect(hdc, rect, brush);
    let _ = DeleteObject(brush);
}

unsafe fn fill_polygon(hdc: HDC, pts: &[POINT], color: COLORREF) {
    let brush = CreateSolidBrush(color);
    let old_brush = SelectObject(hdc, brush);
    let old_pen = SelectObject(hdc, GetStockObject(NULL_PEN));
    let _ = Polygon(hdc, pts);
    SelectObject(hdc, old_brush);
    SelectObject(hdc, old_pen);
    let _ = DeleteObject(brush);
}

/// A button: a small torn paper chip with a shadow under it. Each label tears its own way.
unsafe fn draw_chip(hdc: HDC, r: &RECT, fill: COLORREF, shadow: COLORREF, label: &str) {
    let seed = label.bytes().fold(7u32, |h, b| h.wrapping_mul(31).wrapping_add(b as u32));
    let scrap = crate::collage::Scrap { left: r.left, top: r.top, right: r.right, bottom: r.bottom, color: (0, 0, 0), seed, tear: 3 };
    let pts: Vec<POINT> = crate::collage::torn_polygon(&scrap).into_iter().map(|(x, y)| POINT { x, y }).collect();
    let shifted: Vec<POINT> = pts.iter().map(|p| POINT { x: p.x + 1, y: p.y + 2 }).collect();
    fill_polygon(hdc, &shifted, shadow);
    fill_polygon(hdc, &pts, fill);
}

/// Faint graph-paper rules inside the pen test area, like the pencil marks on an ochre sheet.
unsafe fn draw_graph_paper(hdc: HDC, r: &RECT) {
    let fine = CreatePen(PS_SOLID, 1, rgb(198, 184, 158));
    let old_pen = SelectObject(hdc, fine);
    let mut x = r.left;
    while x <= r.right {
        let _ = MoveToEx(hdc, x, r.top, None);
        let _ = LineTo(hdc, x, r.bottom);
        x += 16;
    }
    let mut y = r.top;
    while y <= r.bottom {
        let _ = MoveToEx(hdc, r.left, y, None);
        let _ = LineTo(hdc, r.right, y);
        y += 16;
    }
    SelectObject(hdc, old_pen);
    let _ = DeleteObject(fine);
}

unsafe fn paint_dashboard(hwnd: HWND, hdc: HDC) {
    let mut rect = RECT::default();
    let _ = GetClientRect(hwnd, &mut rect);
    SetBkMode(hdc, TRANSPARENT);

    let Some(shared) = GLOBAL_SHARED.get() else {
        fill_rect(hdc, &rect, BOARD);
        return;
    };

    let is_connected = shared.client_connected.load(Ordering::Relaxed);
    let cur_fps = shared.target_fps.load(Ordering::Relaxed);
    let cur_mbps = shared.target_bitrate_kbps.load(Ordering::Relaxed) / 1000;
    let (disp_w, disp_h, disp_hz, disp_left, disp_top) = {
        let d = shared.display.lock().unwrap_or_else(|e| e.into_inner());
        (d.width, d.height, d.refresh_hz, d.left, d.top)
    };
    let paired = shared.pairing.device_names();
    // Nothing paired yet: the PIN is the next thing the user needs, so it sits on ochre.
    let pin_is_next = !is_connected && paired.is_empty();

    let session = shared.session.lock().unwrap_or_else(|e| e.into_inner()).clone();
    let (status, live) = match (&session, is_connected) {
        (Some(info), true) => {
            let name: String = info.device_name.chars().take(18).collect();
            let link = match info.link {
                LinkKind::UsbCable => "USB cable",
                LinkKind::UsbTether => "USB tethering",
                LinkKind::Wifi => "Wi-Fi",
            };
            (format!("Streaming to {name} over {link}"), true)
        }
        (_, true) => ("Streaming to a tablet".to_string(), true),
        _ => ("Waiting for a tablet".to_string(), false),
    };

    // The paper: board, horizon (lit while streaming) and the section scraps, in device pixels.
    draw_paper(hdc, rect.right - rect.left, rect.bottom - rect.top, live, pin_is_next);
    // Everything else is drawn in layout units and scaled by GDI, which keeps text crisp.
    let s = ui_scale(hwnd);
    SetGraphicsMode(hdc, GM_ADVANCED);
    let _ = SetWorldTransform(hdc, &XFORM { eM11: s, eM12: 0.0, eM21: 0.0, eM22: s, eDx: 0.0, eDy: 0.0 });

    let f = Fonts::new();
    let old_font = SelectObject(hdc, f.body);

    // Header on the horizon: the name on the left, what is happening on the right, in words.
    line(hdc, f.title, ON_BOARD, "XDisplay", LEFT, 14, 240, 46);
    let status_w = text_width(hdc, f.body_strong, &status);
    text(
        hdc, f.body_strong, ON_BOARD, &status,
        RECT { left: 250, top: 26, right: RIGHT, bottom: 50 },
        DT_RIGHT | DT_SINGLELINE | DT_VCENTER | DT_END_ELLIPSIS,
    );
    let dot_x = (RIGHT - status_w - 18).max(236);
    let dot = CreateSolidBrush(if live { OCHRE } else { ON_BOARD_MUTED });
    let old_brush = SelectObject(hdc, dot);
    let old_pen = SelectObject(hdc, GetStockObject(NULL_PEN));
    let _ = Ellipse(hdc, dot_x, 33, dot_x + 10, 43);
    SelectObject(hdc, old_brush);
    SelectObject(hdc, old_pen);
    let _ = DeleteObject(dot);

    // Pairing (left scrap) and facts about this PC (right scrap).
    line(hdc, f.heading, INK, "Pair a new tablet", LEFT, PAIR_Y, COL2 - 34, 28);
    let pin = shared.pairing.pin();
    let pin_text = if pin.len() == 6 { format!("{} {}", &pin[..3], &pin[3..]) } else { pin };
    line(hdc, f.pin, INK, &pin_text, LEFT, PAIR_Y + 28, COL2 - 34, 72);
    let (hint, hint_color) = match shared.pairing.pairing_paused() {
        Some(left) => (format!("Paused for {}s after wrong PINs. New PIN starts again.", left.as_secs().max(1)), RUST),
        None => ("Type it on the tablet once. USB asks you here.".to_string(), if pin_is_next { INK } else { INK_FADED }),
    };
    line(hdc, f.small, hint_color, &hint, LEFT, PAIR_Y + 100, COL2 - 34, 20);

    line(hdc, f.heading, INK, "This PC", COL2 + 6, PAIR_Y, RIGHT, 28);
    let (tether_addrs, lan_addrs) = cached_network_addresses();
    let mut fact_y = PAIR_Y + 38;
    let mut fact = |label: &str, value: &str, color: COLORREF| {
        line(hdc, f.small, INK_FADED, label, COL2 + 6, fact_y, COL2 + 110, 22);
        line(hdc, f.body, color, value, COL2 + 114, fact_y, RIGHT, 22);
        fact_y += 27;
    };
    if let Some(a) = tether_addrs.first() {
        fact("USB tethering", &a.to_string(), INK);
    }
    if lan_addrs.is_empty() {
        if tether_addrs.is_empty() {
            fact("Network", "Not connected yet", INK_FADED);
        }
    } else {
        let list = lan_addrs.iter().take(2).map(|a| a.to_string()).collect::<Vec<_>>().join(", ");
        fact("Network", &list, INK);
    }
    let paired_text = match paired.len() {
        0 => "None yet".to_string(),
        1 => paired[0].clone(),
        n => format!("{} and {} more", paired[0], n - 1),
    };
    fact("Paired", &paired_text, if paired.is_empty() { INK_FADED } else { INK });
    fact("Port", &shared.tcp_port.load(Ordering::Relaxed).to_string(), INK);

    // Stream
    line(hdc, f.heading, INK, "Stream", LEFT, STREAM_Y, RIGHT, 28);
    let row = |y: i32, label: &str| line(hdc, f.small, INK_FADED, label, LEFT, y, VALUE_X - 8, 28);
    row(STREAM_Y + 36, "Tablet screen");
    line(hdc, f.body, INK, &format!("{disp_w} × {disp_h} at {disp_hz} Hz, placed at {disp_left}, {disp_top}"), VALUE_X, STREAM_Y + 36, RIGHT, 28);
    row(STREAM_Y + 64, "Video");
    let mode = if shared.bitrate_is_auto() { "Auto, now " } else { "" };
    line(hdc, f.body, INK, &format!("{mode}{cur_mbps} Mbps at {cur_fps} fps, GPU encoder"), VALUE_X, STREAM_Y + 64, RIGHT, 28);
    row(STREAM_Y + 98, "Frame rate");
    row(STREAM_Y + 134, "Bitrate");

    // Pen test: a sheet of graph paper.
    line(hdc, f.heading, INK, "Pen test", LEFT, PEN_Y, RIGHT, 28);
    fill_rect(hdc, &TEST_BOX, rgb(232, 222, 202));
    draw_graph_paper(hdc, &TEST_BOX);
    let stylus_pos = *TEST_STYLUS_POS.lock().unwrap_or_else(|e| e.into_inner());
    let test_info = match stylus_pos {
        Some((x, y, p)) => format!("Pointer at {}, {} with pressure {:.2}", x - TEST_BOX.left, y - TEST_BOX.top, p),
        None => "Move the mouse or the tablet's pen across this sheet to check input.".to_string(),
    };
    line(hdc, f.body, INK, &test_info, TEST_BOX.left + 14, TEST_BOX.top + 6, TEST_BOX.right - 14, 26);
    line(
        hdc, f.small, INK_FADED,
        "To draw on the tablet, move the drawing app's window onto the tablet's screen.",
        TEST_BOX.left + 14, TEST_BOX.top + 32, TEST_BOX.right - 14, 22,
    );
    if let Some((x, y, p)) = stylus_pos {
        let r = 3 + (p * 6.0) as i32;
        let brush = CreateSolidBrush(INK);
        let old_brush = SelectObject(hdc, brush);
        let old_pen = SelectObject(hdc, GetStockObject(NULL_PEN));
        let _ = Ellipse(hdc, x - r, y - r, x + r, y + r);
        SelectObject(hdc, old_brush);
        SelectObject(hdc, old_pen);
        let _ = DeleteObject(brush);
    }

    // Buttons: torn chips. A selected choice is ochre; on the bare board they are newsprint;
    // ending XDisplay is the one rust chip.
    for btn in get_buttons(shared) {
        let on_board = btn.rect.top >= ACTION_Y;
        let (fill, shadow, ink) = if btn.id == ActionId::EndXDisplay {
            (RUST, rgb(10, 7, 6), FIBRE)
        } else if btn.active {
            (OCHRE, rgb(150, 120, 60), INK)
        } else if on_board {
            (NEWSPRINT, rgb(10, 7, 6), INK)
        } else if pin_is_next && btn.rect.top < STREAM_Y {
            (NEWSPRINT, rgb(176, 136, 30), INK)
        } else {
            (FIBRE, rgb(176, 162, 136), INK)
        };
        draw_chip(hdc, &btn.rect, fill, shadow, btn.label);
        let font = if btn.active || btn.id == ActionId::EndXDisplay { f.body_strong } else { f.body };
        text(hdc, font, ink, btn.label, btn.rect, DT_CENTER | DT_SINGLELINE | DT_VCENTER);
    }

    let status_msg = GLOBAL_STATUS_MSG.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some(status_msg) = status_msg {
        line(hdc, f.small, ON_BOARD_MUTED, &status_msg, LEFT, STATUS_Y, RIGHT, 22);
    }

    SelectObject(hdc, old_font);
    f.delete();
    let _ = SetWorldTransform(hdc, &XFORM { eM11: 1.0, eM12: 0.0, eM21: 0.0, eM22: 1.0, eDx: 0.0, eDy: 0.0 });
}

fn get_buttons(shared: &HostShared) -> Vec<ButtonDef> {
    let cur_fps = shared.target_fps.load(Ordering::Relaxed);
    let manual_mbps = shared.manual_bitrate_kbps.load(Ordering::Relaxed) / 1000;

    let chip = |x: i32, y: i32, w: i32| RECT { left: x, top: y, right: x + w, bottom: y + 30 };
    let fps_y = STREAM_Y + 97;
    let rate_y = STREAM_Y + 133;
    let pair_y = PAIR_Y + 126;
    let mut x = VALUE_X;
    let mut next = |w: i32| {
        let left = x;
        x += w + 8;
        left
    };
    let (f60, f90, f120) = (next(70), next(70), next(70));
    x = VALUE_X;
    let mut next = |w: i32| {
        let left = x;
        x += w + 8;
        left
    };
    let (b_auto, b15, b25, b35, b50) = (next(70), next(86), next(86), next(86), next(86));

    vec![
        ButtonDef { id: ActionId::Fps60, rect: chip(f60, fps_y, 70), label: "60 Hz", active: cur_fps == 60 },
        ButtonDef { id: ActionId::Fps90, rect: chip(f90, fps_y, 70), label: "90 Hz", active: cur_fps == 90 },
        ButtonDef { id: ActionId::Fps120, rect: chip(f120, fps_y, 70), label: "120 Hz", active: cur_fps == 120 },
        ButtonDef { id: ActionId::BitrateAuto, rect: chip(b_auto, rate_y, 70), label: "Auto", active: manual_mbps == 0 },
        ButtonDef { id: ActionId::Bitrate15, rect: chip(b15, rate_y, 86), label: "15 Mbps", active: manual_mbps == 15 },
        ButtonDef { id: ActionId::Bitrate25, rect: chip(b25, rate_y, 86), label: "25 Mbps", active: manual_mbps == 25 },
        ButtonDef { id: ActionId::Bitrate35, rect: chip(b35, rate_y, 86), label: "35 Mbps", active: manual_mbps == 35 },
        ButtonDef { id: ActionId::Bitrate50, rect: chip(b50, rate_y, 86), label: "50 Mbps", active: manual_mbps == 50 },
        ButtonDef { id: ActionId::NewPin, rect: chip(LEFT, pair_y, 96), label: "New PIN", active: false },
        ButtonDef { id: ActionId::ForgetTablets, rect: chip(LEFT + 104, pair_y, 132), label: "Forget tablets", active: false },
        ButtonDef { id: ActionId::OpenDisplaySettings, rect: chip(LEFT, ACTION_Y, 136), label: "Display settings", active: false },
        ButtonDef { id: ActionId::RequestKeyframe, rect: chip(LEFT + 144, ACTION_Y, 124), label: "Resend picture", active: false },
        ButtonDef { id: ActionId::RunAdbReverse, rect: chip(LEFT + 276, ACTION_Y, 132), label: "Run adb reverse", active: false },
        ButtonDef { id: ActionId::MinimizeToTray, rect: chip(RIGHT - 264, ACTION_Y, 112), label: "Hide to tray", active: false },
        ButtonDef { id: ActionId::EndXDisplay, rect: chip(RIGHT - 140, ACTION_Y, 140), label: "End XDisplay", active: false },
    ]
}

unsafe fn handle_click(hwnd: HWND, x: i32, y: i32) {
    let shared = match GLOBAL_SHARED.get() {
        Some(s) => s,
        None => return,
    };

    let buttons = get_buttons(shared);
    for btn in buttons {
        if x >= btn.rect.left && x <= btn.rect.right && y >= btn.rect.top && y <= btn.rect.bottom {
            match btn.id {
                ActionId::Fps60 => shared.choose_fps(60),
                ActionId::Fps90 => shared.choose_fps(90),
                ActionId::Fps120 => shared.choose_fps(120),
                ActionId::BitrateAuto => {
                    shared.choose_auto_bitrate();
                }
                ActionId::Bitrate15 => {
                    shared.choose_bitrate_kbps(15000);
                }
                ActionId::Bitrate25 => {
                    shared.choose_bitrate_kbps(25000);
                }
                ActionId::Bitrate35 => {
                    shared.choose_bitrate_kbps(35000);
                }
                ActionId::Bitrate50 => {
                    shared.choose_bitrate_kbps(50000);
                }
                ActionId::RunAdbReverse => {
                    let port = shared.tcp_port.load(Ordering::Relaxed);
                    let ok = run_adb_reverse(port);
                    set_status(if ok {
                        format!("adb reverse is set up for port {port}.")
                    } else {
                        "adb reverse didn't work. Check that the tablet is plugged in with USB debugging on.".to_string()
                    });
                }
                ActionId::OpenDisplaySettings => {
                    let url = to_wide_null("ms-settings:display");
                    let verb = to_wide_null("open");
                    let _ = windows::Win32::UI::Shell::ShellExecuteW(
                        hwnd,
                        PCWSTR(verb.as_ptr()),
                        PCWSTR(url.as_ptr()),
                        PCWSTR::null(),
                        PCWSTR::null(),
                        windows::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL,
                    );
                    set_status("Opened Windows display settings.");
                }
                ActionId::RequestKeyframe => {
                    shared.request_idr.store(true, Ordering::SeqCst);
                    set_status("Sent a fresh picture to the tablet.");
                }
                ActionId::MinimizeToTray => {
                    let _ = ShowWindow(hwnd, SW_HIDE);
                }
                ActionId::NewPin => {
                    shared.pairing.rotate_pin();
                    set_status("Made a new PIN. Tablets you already paired keep working.");
                }
                ActionId::ForgetTablets => {
                    let count = shared.pairing.device_count();
                    if count == 0 {
                        set_status("No paired tablets to forget.");
                    } else {
                        let text = to_wide_null(&format!(
                            "Forget {count} paired tablet(s)? They will need the PIN again over Wi-Fi, or your approval again over USB."
                        ));
                        let title = to_wide_null("XDisplay");
                        let answer = MessageBoxW(hwnd, PCWSTR(text.as_ptr()), PCWSTR(title.as_ptr()), MB_YESNO | MB_ICONQUESTION);
                        if answer == IDYES {
                            shared.pairing.forget_all();
                            set_status("Forgot all paired tablets.");
                        }
                    }
                }
                ActionId::EndXDisplay => {
                    if confirm_end(hwnd) {
                        end_xdisplay(hwnd);
                    }
                }
            }
            let _ = InvalidateRect(hwnd, None, false);
            break;
        }
    }
}
