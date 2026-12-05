# Third-party software

XDisplay itself is licensed under the GNU General Public License v3.0 or later (see `LICENSE`).
It includes or redistributes the following third-party components, each under its own license.

## Redistributed with the Windows installer

| Component | Use | License | Source |
|---|---|---|---|
| Virtual Display Driver (MttVDD) 25.7.23, signed driver package | Gives Windows the extra monitor that is streamed to the device | MIT (`installer/redist/vdd/LICENSE.txt`) | https://github.com/VirtualDrivers/Virtual-Display-Driver |

## Compiled in

The Windows host and the Android native library are built from Rust crates published on
crates.io. All of them are under permissive licenses compatible with the GPL-3.0 (MIT,
Apache-2.0, BSD-2-Clause, BSD-3-Clause, Zlib, Unlicense, Unicode-3.0). Notable ones:

| Crate | Use | License |
|---|---|---|
| `windows`, `windows-capture` | Win32 / Windows Graphics Capture bindings | MIT OR Apache-2.0 / MIT |
| `tokio` | Async networking on the host | MIT |
| `openh264` (Rust bindings only; built without the OpenH264 source) | Loads Cisco's OpenH264 binary for the software fallback (see below) | BSD-2-Clause |
| `bzip2` | Unpacks Cisco's OpenH264 download | MIT OR Apache-2.0 |
| `rusb` / `libusb1-sys` (statically links libusb) | USB accessory mode | MIT; libusb itself is LGPL-2.1-or-later (see below) |
| `spake2`, `chacha20poly1305`, `sha2`, `hkdf` | Pairing and encryption | MIT OR Apache-2.0 |
| `jni`, `ndk`, `android_logger` | Android integration | MIT OR Apache-2.0 |

Run `cargo tree -e normal --format "{p} {l}"` in the repository root or in `client/native` for
the complete list.

The Android app uses AndroidX Core (`androidx.core:core-ktx`, Apache-2.0).

The Android app and the Windows host bundle the Young Serif typeface, Copyright 2023 The Young
Serif Project Authors (https://github.com/noirblancrouge/YoungSerif), under the SIL Open Font
License 1.1 (`client/fonts/OFL-YoungSerif.txt`, `host/assets/fonts/OFL.txt`).

The Android app bundles the Libre Franklin typeface, Copyright 2020 The Libre Franklin Project
Authors (https://github.com/googlefonts/Libre-Franklin), under the SIL Open Font License 1.1
(`client/fonts/OFL-LibreFranklin.txt`).

## libusb (LGPL-2.1-or-later)

The Windows host statically links libusb (https://libusb.info, source:
https://github.com/libusb/libusb) through `libusb1-sys`. LGPL-2.1 section 3 allows a work that
uses the library to be distributed under the GPL, and XDisplay's complete source, including the
exact libusb version it builds (pinned in `Cargo.lock`), is public, so you can rebuild and relink
the host against a modified libusb. The LGPL-2.1 text is at
https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html.

## H.264 / HEVC and OpenH264

The hardware encoders and decoders XDisplay uses are provided, and licensed, by the GPU and device
makers through Windows Media Foundation and Android MediaCodec.

Release builds contain no OpenH264 code. Only on a PC without a usable hardware H.264 encoder,
the host downloads Cisco's prebuilt binary (`openh264-2.6.0-win64.dll`) directly from
`ciscobinary.openh264.org` into `%LOCALAPPDATA%\XDisplay\codecs` and loads it only if its SHA-256
matches Cisco's release. Cisco's H.264 patent license applies to that binary when it is
downloaded this way (https://www.openh264.org/BINARY_LICENSE.txt). Delete that folder to remove it.

OpenH264 Video Codec provided by Cisco Systems, Inc.
