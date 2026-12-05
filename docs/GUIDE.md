# XDisplay guide

Everything about setting up and using XDisplay. For a short overview, see the [README](../README.md).

- [What you need](#what-you-need)
- [Install](#install)
- [Connect](#connect)
- [Using it](#using-it)
- [Ending XDisplay](#ending-xdisplay)
- [Troubleshooting](#troubleshooting)
- [Security](#security)
- [Building from source](#building-from-source)
- [Project layout](#project-layout)

## What you need

| Device | What it needs |
|---|---|
| PC | Windows 10 version 1903 or newer, or Windows 11, 64-bit. Graphics that can encode video in hardware is strongly recommended: any recent NVIDIA, AMD or Intel GPU. |
| Tablet or phone | Android 8.0 or newer (64-bit and 32-bit ARM, x86_64), and a USB cable. A stylus is optional. |
| For Wi-Fi | The PC and the tablet on the same network, and that network set to **Private** in Windows. 5 GHz Wi-Fi works best. |

## Install

1. **On the PC (once):** download `XDisplay-Setup-<version>.exe` from the
   [latest release](https://github.com/24f2006988/xdisplay-app/releases/latest) and run it. It
   installs the app and the virtual display driver, allows XDisplay through Windows Firewall on
   local networks only, and keeps USB tethering from taking over your PC's internet connection.
   Restart Windows only if it asks you to.
2. **On the tablet:** download `XDisplay-<version>.apk` from the same release and open it (allow
   "install unknown apps" when Android asks). The PC installer also puts a copy in
   `C:\Program Files\XDisplay\android\`.
3. **Start XDisplay on the PC** from the Start menu. It lives in the system tray; click the tray
   icon to open the dashboard, which shows the 6-digit PIN for pairing.

## Connect

### USB tethering (recommended)

Works on every Android phone and tablet, with no USB debugging or Developer options.

1. Plug the tablet into the PC with a USB cable.
2. Open XDisplay on the tablet and tap **Turn on USB tethering**. Android's tethering screen opens:
   switch **USB tethering** on and go back to XDisplay.
3. Your PC appears under **Connect with a USB cable**. Tap it and type the PIN shown on the PC's
   dashboard. You only do this once.

From then on, plug in and switch USB tethering on, and XDisplay connects by itself. Any other
Android device works the same way, with no extra setup on the PC.

### Wi-Fi

Open XDisplay on the tablet and tap your PC under **PCs on this Wi-Fi** (or type the PC's IP
address), then type the PIN once.

### Other USB modes

USB debugging (`adb reverse`) still works if you prefer it, as does the older per-device USB
accessory setup (**Legacy USB AOA setup** in the Start menu).

### Placing the screen

The tablet appears in Windows **Settings > System > Display** as an extra monitor. Drag it to
where the tablet sits next to your main screen.

## Using it

- Tap **Menu** on the tablet for settings: refresh rate, bitrate (**Auto** is best), **Pen only**
  (palm rejection), pen pressure curve, barrel button, and **Shortcut keys** (undo, redo,
  modifier keys and brush size for drawing apps).
- **Pinch** with two fingers to zoom into part of the screen; double-tap with two fingers to go
  back.
- Swipe **back twice** to return to the connection screen.
- To draw, move your drawing app's window onto the tablet's screen. Apps that support Windows Ink
  get pressure, tilt, hover and the barrel button.
- One device streams at a time. Connecting a second one takes over the screen, and the first one
  says which device took it.
- The dashboard's **Pen test** area shows the pointer position and pressure, so you can check input
  without opening an app.

## Ending XDisplay

Choose **End XDisplay** on the dashboard or in the tray menu. The tablet is told and stops
reconnecting, the extra screen is removed from Windows, and XDisplay closes without leaving
anything running. Closing the dashboard window only hides it in the tray.

## Troubleshooting

| Problem | Fix |
|---|---|
| USB tethering is on, but the tablet can't find the PC | Make sure XDisplay is running on the PC. Then run **USB Tethering & Wi-Fi setup** from the Start menu (or `XDisplay-USB-Tethering-Setup.cmd`) once as administrator, so Windows Firewall allows the USB link even when Windows calls it a "Public" network. |
| Turning on USB tethering drops the PC's internet | Run **USB Tethering & Wi-Fi setup** from the Start menu. It keeps your PC's own Wi-Fi or Ethernet ahead of USB tethering. |
| The tablet doesn't list the PC on Wi-Fi | Use the same Wi-Fi on both, and set the network to **Private** in Windows (Settings > Network & internet > Wi-Fi > your network). Run **Network troubleshooter** from the Start menu, or type the PC's IPv4 address on the tablet. |
| No extra monitor appears and the main screen is mirrored instead | The virtual display driver is missing or stopped. Run the installer again. |
| Wrong or lost PIN | On the dashboard, under **Pair a new tablet**, choose **New PIN**. |
| Picture is blurry or stutters on Wi-Fi | Use USB tethering, or 5 GHz Wi-Fi close to the router, with bitrate on **Auto**. |
| A window is stuck on a screen you can't see | Press `Win + P` and choose **PC screen only**, or start XDisplay and choose **End XDisplay**. |
| Installing the APK fails with "conflicts with an existing package" | An older build signed with a different key is installed. Uninstall XDisplay from the tablet first. |

Logs are in `%LOCALAPPDATA%\XDisplay\logs` (Start menu > XDisplay > Log files). Please attach them
when you [report a problem](https://github.com/24f2006988/xdisplay-app/issues/new).

## Security

- A new tablet has to prove it knows the PC's single-use 6-digit PIN (over Wi-Fi), or you approve
  it at the PC (over USB). Pairing pauses after five wrong PINs.
- Pairing uses a password-authenticated key exchange (SPAKE2), so the PIN is never sent and can't
  be guessed from captured traffic. After pairing, each tablet reconnects with its own 32-byte
  secret.
- Every packet afterwards is encrypted and authenticated with ChaCha20-Poly1305.
- The Windows Firewall rules apply only to `xdisplay-host.exe` on local subnets; public networks
  stay closed. There is no account and no server: nothing leaves your network.

## Building from source

You need [Rust](https://rustup.rs) (MSVC toolchain), Visual Studio Build Tools with the C++
workload, the Android SDK with the NDK, JDK 17, `cargo install cargo-ndk`, and
[Inno Setup 6](https://jrsoftware.org/isinfo.php) for the installer.

```powershell
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
.\scripts\build_release.ps1      # tests, APK, Windows app and installer -> dist\
```

Or piece by piece:

```powershell
cargo build --release -p xdisplay-host                 # Windows app: target\release\xdisplay-host.exe
cd client\native
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -P 26 -o ..\app\src\main\jniLibs build --release
cd ..
.\gradlew.bat assembleDebug                             # or assembleRelease with a keystore
```

Release APK signing reads a properties file (`storeFile`, `storePassword`, `keyAlias`,
`keyPassword`) from `XDISPLAY_KEYSTORE_PROPERTIES` or `client\keystore.properties`. Without one, the
release APK is unsigned. Keys are never committed.

From a source checkout, `setup.bat` installs the driver, USB tethering setup and firewall rules,
and `run_xdisplay.bat` / `run_xdisplay_wifi.bat` start the app. Release builds of the Windows app
have no console; `cargo run -p xdisplay-host` (debug) keeps one for logs.

Tests: `cargo test --workspace`, and `cargo test` in `client\native`. The end-to-end suites run with
`cargo run --release -p xdisplay-host --bin test_<name>_e2e` (`device_matrix`, `scenarios`,
`security`, `wireless`).

[ARCHITECTURE.md](../ARCHITECTURE.md) explains how the pieces fit together.

## Project layout

| Path | Contents |
|---|---|
| `host/` | Windows app (Rust): capture, encoding, transport, input, dashboard |
| `common/` | Protocol, input formats and pairing crypto shared by both sides |
| `client/app/` | Android app (Kotlin) |
| `client/native/` | Android engine (Rust): networking and hardware decoding |
| `driver/` | Display modes for the virtual display driver |
| `installer/` | Inno Setup script and the redistributed driver packages |
| `scripts/` | Build, setup and troubleshooting scripts |
| `docs/` | This guide and the README images |
