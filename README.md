<p align="center">
  <img src="docs/media/cover.jpg" width="100%" alt="XDisplay: your Android tablet as a second screen and pen display for Windows. The PC dashboard and the tablet's start screen, pasted on a dark board under a dusk sky.">
</p>

<p align="center">
  <a href="https://github.com/24f2006988/xdisplay-app/releases/latest"><b>Download</b></a>
  &nbsp;&nbsp;|&nbsp;&nbsp;
  <a href="docs/GUIDE.md">Full guide</a>
  &nbsp;&nbsp;|&nbsp;&nbsp;
  <a href="docs/GUIDE.md#troubleshooting">Troubleshooting</a>
  &nbsp;&nbsp;|&nbsp;&nbsp;
  <a href="https://github.com/24f2006988/xdisplay-app/issues/new">Report a problem</a>
</p>

XDisplay turns the Android tablet or phone you already own into a real second monitor for
Windows, and into a pen display for your drawing apps. Windows sees an ordinary extra screen: you
arrange it, drag windows onto it, and draw on it with real pen pressure and tilt.

Plug in a USB cable and switch on USB tethering, or use Wi-Fi. There's no USB debugging to enable,
no account to make, and nothing goes through the internet.

## Why it feels like a real monitor

There's no remote-desktop viewer or browser tab in the way. A virtual display driver gives Windows
a genuine extra screen at your tablet's own resolution and refresh rate. Your graphics card
captures and encodes it, the tablet's hardware decoder shows it, and on the PC a frame goes from
capture to cable in roughly 3 to 7 ms, depending on the tablet's resolution. When you draw, the tablet paints a preview stroke under the pen
straight away, so the line keeps up with your hand while the PC catches up.

## What you get

- **A real monitor.** Your tablet's exact resolution at 60 to 144 Hz, arranged in Windows display
  settings like any other screen.
- **A pen display.** Pressure, tilt, hover and the barrel button reach every app that supports
  Windows Ink. **Pen only** mode keeps your palm off the canvas.
- **Touch.** Tap, scroll, and pinch to zoom into part of the screen.
- **Shortcut keys** on the tablet for undo, redo, modifier keys and brush size.
- **USB that just works.** USB tethering works on every Android device, keeps your PC on its own
  internet, and reconnects by itself each time you plug in.
- **Wi-Fi.** PCs on the same network show up on their own.
- **Private.** A new tablet needs your PIN or your approval at the PC, and every connection is
  encrypted ([details](docs/GUIDE.md#security)).
- **Leaves nothing behind.** **End XDisplay** removes the extra screen and closes everything.

## Runs on

- **PC:** Windows 10 (version 1903 or newer) or Windows 11, 64-bit. Any recent NVIDIA, AMD or
  Intel graphics encodes in hardware.
- **Tablet or phone:** Android 8.0 or newer. A stylus is optional.

## Get started

1. **On the PC,** run `XDisplay-Setup-<version>.exe` from the
   [latest release](https://github.com/24f2006988/xdisplay-app/releases/latest). It installs the
   app and the display driver, and sets up Windows Firewall for USB and Wi-Fi.
2. **On the tablet,** install `XDisplay-<version>.apk` from the same release.
3. **Connect.** Plug in the cable, open XDisplay on the tablet, tap **Turn on USB tethering**, then
   tap your PC and type the PIN from the PC's dashboard. Next time, it connects by itself.

The tablet now shows up in **Settings > System > Display**: drag it to where it sits on your desk.
Wi-Fi, every setting and fixes for common problems are in the [full guide](docs/GUIDE.md).

## Help make it better

Found a bug? [Open an issue](https://github.com/24f2006988/xdisplay-app/issues/new) with your
Windows version, your tablet's model and the log files (Start menu > XDisplay > Log files). If
XDisplay saved you buying a second monitor or a pen display, star the repo so more people can find
it.

## Build it yourself

```powershell
.\scripts\build_release.ps1      # runs the tests, builds the APK, the Windows app and the installer into dist\
```

What you need installed, and how to build each part on its own, is in
[Building from source](docs/GUIDE.md#building-from-source). [ARCHITECTURE.md](ARCHITECTURE.md)
explains how it works.

## License

XDisplay is free software under the [GNU General Public License v3.0](LICENSE) or any later version:
anyone may use, study, share and change it, and shared changes stay under the same license.
Third-party components and their licenses, including the Young Serif and Libre Franklin fonts, are
listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
