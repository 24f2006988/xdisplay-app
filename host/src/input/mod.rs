pub mod cursor_tracker;
pub mod keyboard_injector;
pub mod pointer_injector;

pub use cursor_tracker::spawn_cursor_tracker;
pub use keyboard_injector::KeyboardInjector;
pub use pointer_injector::PointerInjector;

/// Test harnesses set `XDISPLAY_NO_INPUT_INJECTION=1` (before the first event) so driving the
/// real transport server never moves the cursor, clicks, draws or types on the user's desktop.
pub fn injection_disabled() -> bool {
    static DISABLED: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    *DISABLED.get_or_init(|| std::env::var_os("XDISPLAY_NO_INPUT_INJECTION").is_some_and(|v| v == "1"))
}
