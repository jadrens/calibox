fn extract_package_json_version(raw: &str) -> Option<String> {
    let idx = raw.find("\"version\"")?;
    let after_key = &raw[idx + "\"version\"".len()..];
    let colon = after_key.find(':')?;
    let after_colon = after_key[colon + 1..].trim_start();
    let rest = after_colon.strip_prefix('"')?;
    let end = rest.find('"')?;
    Some(rest[..end].trim().to_string())
}

fn main() {
    println!("cargo:rerun-if-changed=../package.json");
    let pkg_raw = std::fs::read_to_string("../package.json")
        .expect("Failed to read ../package.json for single version source");
    let pkg_version = extract_package_json_version(&pkg_raw)
        .expect("Failed to parse \"version\" from ../package.json");
    let cargo_version = env!("CARGO_PKG_VERSION");
    assert_eq!(
        pkg_version, cargo_version,
        "Version mismatch: package.json has {pkg_version}, Cargo.toml has {cargo_version}"
    );
    println!("cargo:rustc-env=CALIBOX_DESKTOP_VERSION={pkg_version}");
    println!("cargo:rerun-if-changed=../../core.sha256");
    let sums = std::fs::read_to_string("../../core.sha256").expect("Failed to read core.sha256");
    let core_version = sums
        .split_once("calibox-core-")
        .and_then(|(_, rest)| rest.split_once("-android-"))
        .map(|(version, _)| version)
        .expect("core.sha256 has no version");
    println!("cargo:rustc-env=CALIBOX_CORE_VERSION={core_version}");
    // Set by scripts/build-release.sh, so that updates come from the same edition of the core.
    println!("cargo:rerun-if-env-changed=CALIBOX_EDITION");
    let edition = std::env::var("CALIBOX_EDITION").unwrap_or_default();
    println!("cargo:rustc-env=CALIBOX_EDITION={edition}");
    tauri_build::build();
}
