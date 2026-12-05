fn main() {
    let target = std::env::var("TARGET").unwrap_or_default();
    if target.contains("android") {
        println!("cargo:rustc-link-lib=mediandk");
        println!("cargo:rustc-link-lib=android");
        println!("cargo:rustc-link-lib=log");
        // Guarantee 16 KB ELF LOAD alignment on 64-bit Android ABIs (Android 15+ / Google Play).
        if target.starts_with("aarch64-") || target.starts_with("x86_64-") {
            println!("cargo:rustc-link-arg=-Wl,-z,max-page-size=16384");
        }
    }
}
