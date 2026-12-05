//! Loads the OpenH264 software encoder from Cisco's prebuilt binary.
//!
//! Cisco pays the H.264 (MPEG LA / Via LA) patent royalties only for its own prebuilt OpenH264
//! binaries, and only when the end user's machine downloads them from Cisco. A copy compiled from
//! source and shipped inside XDisplay would not be covered, so release builds contain no OpenH264
//! code: the first time the software fallback is needed (a PC without a usable hardware H.264
//! encoder), the DLL is fetched from `ciscobinary.openh264.org` into the user's local app data.
//! The `openh264` crate refuses to load any file whose SHA-256 is not a known Cisco release, so a
//! tampered download (the server is plain HTTP) is rejected.
//!
//! Developer builds can opt back into the compiled-in copy with the `openh264-source` feature.
//!
//! Required notice: "OpenH264 Video Codec provided by Cisco Systems, Inc."
#![cfg_attr(feature = "openh264-source", allow(dead_code, unused_imports))]

use anyhow::{anyhow, bail, Context, Result};
use openh264::OpenH264API;
use std::path::PathBuf;
use tracing::{info, warn};

/// Must match a Cisco release whose hash is listed in `openh264-sys2`'s `blobs/hashes.txt`.
const DLL_NAME: &str = "openh264-2.6.0-win64.dll";
const DOWNLOAD_URL: &str = "http://ciscobinary.openh264.org/openh264-2.6.0-win64.dll.bz2";
const DOWNLOAD_TIMEOUT_SECS: &str = "30";
/// Cisco's attribution, which must accompany any use of its binary.
pub const CISCO_NOTICE: &str = "OpenH264 Video Codec provided by Cisco Systems, Inc.";

/// Where the downloaded binary is kept: per user, so no administrator rights are needed.
fn dll_path() -> Option<PathBuf> {
    let base = std::env::var_os("LOCALAPPDATA")?;
    Some(PathBuf::from(base).join("XDisplay").join("codecs").join(DLL_NAME))
}

/// Returns the OpenH264 API, downloading Cisco's binary first if it is not present yet.
pub fn load_api() -> Result<OpenH264API> {
    #[cfg(feature = "openh264-source")]
    {
        return Ok(OpenH264API::from_source());
    }
    #[cfg(not(feature = "openh264-source"))]
    {
        let path = dll_path().ok_or_else(|| anyhow!("LOCALAPPDATA is not set"))?;
        if path.is_file() {
            match OpenH264API::from_blob_path(&path) {
                Ok(api) => {
                    info!("{CISCO_NOTICE} Loaded {}", path.display());
                    return Ok(api);
                }
                Err(e) => {
                    warn!("Discarding unusable OpenH264 binary {}: {e}", path.display());
                    let _ = std::fs::remove_file(&path);
                }
            }
        }
        download(&path)?;
        let api = OpenH264API::from_blob_path(&path).map_err(|e| {
            let _ = std::fs::remove_file(&path);
            anyhow!("downloaded OpenH264 binary was rejected: {e}")
        })?;
        info!("{CISCO_NOTICE} Downloaded and loaded {}", path.display());
        Ok(api)
    }
}

/// Fetches and unpacks Cisco's binary to `path` with Windows' own `curl.exe` (Windows 10 1803+).
fn download(path: &std::path::Path) -> Result<()> {
    use std::io::Read;
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;

    let dir = path.parent().context("codec path has no parent")?;
    std::fs::create_dir_all(dir).with_context(|| format!("creating {}", dir.display()))?;
    let compressed = path.with_extension("dll.bz2.part");

    info!("No hardware H.264 encoder; downloading Cisco's OpenH264 binary from {DOWNLOAD_URL}");
    let curl = std::env::var_os("SystemRoot")
        .map(|r| PathBuf::from(r).join("System32").join("curl.exe"))
        .filter(|p| p.is_file())
        .unwrap_or_else(|| PathBuf::from("curl.exe"));
    let status = std::process::Command::new(curl)
        .args(["--fail", "--silent", "--show-error", "--location", "--max-time", DOWNLOAD_TIMEOUT_SECS, "--output"])
        .arg(&compressed)
        .arg(DOWNLOAD_URL)
        .creation_flags(CREATE_NO_WINDOW)
        .status()
        .context("running curl.exe")?;
    if !status.success() {
        let _ = std::fs::remove_file(&compressed);
        bail!("downloading {DOWNLOAD_URL} failed ({status})");
    }

    let packed = std::fs::read(&compressed).context("reading the download")?;
    let _ = std::fs::remove_file(&compressed);
    let mut dll = Vec::new();
    bzip2::read::BzDecoder::new(&packed[..])
        .read_to_end(&mut dll)
        .context("unpacking the OpenH264 download")?;
    let tmp = path.with_extension("dll.part");
    std::fs::write(&tmp, &dll).with_context(|| format!("writing {}", tmp.display()))?;
    std::fs::rename(&tmp, path).with_context(|| format!("moving into {}", path.display()))?;
    Ok(())
}

#[cfg(all(test, not(feature = "openh264-source")))]
mod tests {
    use super::*;
    use openh264::encoder::{Encoder, EncoderConfig};
    use openh264::formats::{BgraSliceU8, YUVBuffer};

    /// Network test (downloads ~1 MB from Cisco):
    /// `cargo test -p xdisplay-host --bin xdisplay-host -- --ignored cisco`
    #[test]
    #[ignore]
    fn cisco_binary_downloads_verifies_and_encodes() {
        if let Some(p) = dll_path() {
            let _ = std::fs::remove_file(p);
        }
        let api = load_api().expect("download + hash check + load");
        let mut enc = Encoder::with_api_config(api, EncoderConfig::new()).expect("encoder");
        let bgra = vec![128u8; 64 * 64 * 4];
        let yuv = YUVBuffer::from_bgra8_source(BgraSliceU8::new(&bgra, (64, 64)));
        assert!(!enc.encode(&yuv).expect("encode").to_vec().is_empty());
        // A second call must reuse the cached binary.
        load_api().expect("cached load");
    }
}
