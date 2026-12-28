use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use chrono::Utc;
use flate2::read::DeflateDecoder;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::io::Read;

use crate::error::{AppError, AppResult};
use crate::profile::store as profile_store;
use crate::settings;
use crate::state::{
    AppPaths, AppSettings, DownloadProxyConfig, DownloadProxyMode, NetworkSwitchRule, ProfileMeta,
    ProfileSourceKind, WebDavConfig,
};

pub const BACKUP_FORMAT_V2: &str = "calibox-backup";
pub const BACKUP_FORMAT_ENCRYPTED: &str = "calibox-backup-encrypted";
pub const BACKUP_VERSION_V2: u32 = 2;
pub const BACKUP_KDF_PBKDF2: &str = "pbkdf2-hmac-sha256";
pub const BACKUP_CIPHER_CHACHA20: &str = "chacha20-poly1305";
pub const BACKUP_AAD_V2: &[u8] = b"calibox-backup-encrypted:v2";
pub const DEFAULT_PBKDF2_ITERATIONS: u32 = 210_000;
pub const MAX_WEBDAV_SNAPSHOTS: usize = 5;
const MAX_BACKUP_BYTES: usize = 64 * 1024 * 1024;

// ---------------------------------------------------------------------------
// Pure RFC 8439 ChaCha20-Poly1305 + RFC 8018 PBKDF2-HMAC-SHA256
// Identical byte-for-byte specification shared with Android BackupCrypto.kt.
// ---------------------------------------------------------------------------

pub fn sha256_hex(data: &[u8]) -> String {
    let digest = Sha256::digest(data);
    let mut out = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

pub fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut k_block = [0u8; 64];
    if key.len() > 64 {
        let hashed = Sha256::digest(key);
        k_block[..32].copy_from_slice(&hashed);
    } else {
        k_block[..key.len()].copy_from_slice(key);
    }
    let mut ipad = [0x36u8; 64];
    let mut opad = [0x5cu8; 64];
    for i in 0..64 {
        ipad[i] ^= k_block[i];
        opad[i] ^= k_block[i];
    }
    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(data);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    let outer_hash = outer.finalize();

    let mut out = [0u8; 32];
    out.copy_from_slice(&outer_hash);
    out
}

pub fn pbkdf2_hmac_sha256(password: &[u8], salt: &[u8], iterations: u32) -> AppResult<[u8; 32]> {
    if !(10_000..=5_000_000).contains(&iterations) {
        return Err(AppError::InvalidInput(
            "Unsupported backup KDF iteration count".to_string(),
        ));
    }
    // Single 32-byte block (block index = 1 big-endian)
    let mut salt_block = Vec::with_capacity(salt.len() + 4);
    salt_block.extend_from_slice(salt);
    salt_block.extend_from_slice(&1u32.to_be_bytes());

    let mut u = hmac_sha256(password, &salt_block);
    let mut t = u;
    for _ in 1..iterations {
        u = hmac_sha256(password, &u);
        for i in 0..32 {
            t[i] ^= u[i];
        }
    }
    Ok(t)
}

#[inline]
fn quarter_round(state: &mut [u32; 16], a: usize, b: usize, c: usize, d: usize) {
    state[a] = state[a].wrapping_add(state[b]);
    state[d] = (state[d] ^ state[a]).rotate_left(16);
    state[c] = state[c].wrapping_add(state[d]);
    state[b] = (state[b] ^ state[c]).rotate_left(12);
    state[a] = state[a].wrapping_add(state[b]);
    state[d] = (state[d] ^ state[a]).rotate_left(8);
    state[c] = state[c].wrapping_add(state[d]);
    state[b] = (state[b] ^ state[c]).rotate_left(7);
}

pub fn chacha20_block(key: &[u8; 32], counter: u32, nonce: &[u8; 12]) -> [u8; 64] {
    let mut state = [0u32; 16];
    state[0] = 0x6170_7865;
    state[1] = 0x3320_646e;
    state[2] = 0x7962_2d32;
    state[3] = 0x6b20_6574;
    for i in 0..8 {
        state[4 + i] = u32::from_le_bytes(key[i * 4..i * 4 + 4].try_into().unwrap());
    }
    state[12] = counter;
    for i in 0..3 {
        state[13 + i] = u32::from_le_bytes(nonce[i * 4..i * 4 + 4].try_into().unwrap());
    }

    let mut working = state;
    for _ in 0..10 {
        quarter_round(&mut working, 0, 4, 8, 12);
        quarter_round(&mut working, 1, 5, 9, 13);
        quarter_round(&mut working, 2, 6, 10, 14);
        quarter_round(&mut working, 3, 7, 11, 15);
        quarter_round(&mut working, 0, 5, 10, 15);
        quarter_round(&mut working, 1, 6, 11, 12);
        quarter_round(&mut working, 2, 7, 8, 13);
        quarter_round(&mut working, 3, 4, 9, 14);
    }

    let mut out = [0u8; 64];
    for i in 0..16 {
        let word = working[i].wrapping_add(state[i]).to_le_bytes();
        out[i * 4..i * 4 + 4].copy_from_slice(&word);
    }
    out
}

fn chacha20_xor(key: &[u8; 32], initial_counter: u32, nonce: &[u8; 12], data: &[u8]) -> Vec<u8> {
    let mut out = vec![0u8; data.len()];
    for (idx, chunk) in data.chunks(64).enumerate() {
        let block = chacha20_block(key, initial_counter.wrapping_add(idx as u32), nonce);
        let start = idx * 64;
        for j in 0..chunk.len() {
            out[start + j] = chunk[j] ^ block[j];
        }
    }
    out
}

/// RFC 8439 Poly1305 authenticator using 26-bit limbs in u64/u128.
pub fn poly1305_mac(key: &[u8; 32], msg: &[u8]) -> [u8; 16] {
    let t0 = u32::from_le_bytes(key[0..4].try_into().unwrap()) as u64;
    let t1 = u32::from_le_bytes(key[4..8].try_into().unwrap()) as u64;
    let t2 = u32::from_le_bytes(key[8..12].try_into().unwrap()) as u64;
    let t3 = u32::from_le_bytes(key[12..16].try_into().unwrap()) as u64;

    let r0 = t0 & 0x3ff_ffff;
    let r1 = ((t0 >> 26) | (t1 << 6)) & 0x3ff_ff03;
    let r2 = ((t1 >> 20) | (t2 << 12)) & 0x3ff_c0ff;
    let r3 = ((t2 >> 14) | (t3 << 18)) & 0x3f0_3fff;
    let r4 = (t3 >> 8) & 0x00f_ffff;

    let s1 = r1 * 5;
    let s2 = r2 * 5;
    let s3 = r3 * 5;
    let s4 = r4 * 5;

    let mut h0: u64 = 0;
    let mut h1: u64 = 0;
    let mut h2: u64 = 0;
    let mut h3: u64 = 0;
    let mut h4: u64 = 0;

    for chunk in msg.chunks(16) {
        let mut block = [0u8; 17];
        block[..chunk.len()].copy_from_slice(chunk);
        block[chunk.len()] = 1;
        let hibit = if chunk.len() == 16 { 1u64 << 24 } else { 0u64 };

        let m0 = u32::from_le_bytes(block[0..4].try_into().unwrap()) as u64;
        let m1 = u32::from_le_bytes(block[4..8].try_into().unwrap()) as u64;
        let m2 = u32::from_le_bytes(block[8..12].try_into().unwrap()) as u64;
        let m3 = u32::from_le_bytes(block[12..16].try_into().unwrap()) as u64;
        let m4 = (block[16] as u64) << 24;

        h0 += m0 & 0x3ff_ffff;
        h1 += ((m0 >> 26) | (m1 << 6)) & 0x3ff_ffff;
        h2 += ((m1 >> 20) | (m2 << 12)) & 0x3ff_ffff;
        h3 += ((m2 >> 14) | (m3 << 18)) & 0x3ff_ffff;
        h4 += (m3 >> 8)
            | if chunk.len() == 16 {
                hibit
            } else {
                m4 >> 24 << 24
            };

        let d0 = (h0 as u128) * (r0 as u128)
            + (h1 as u128) * (s4 as u128)
            + (h2 as u128) * (s3 as u128)
            + (h3 as u128) * (s2 as u128)
            + (h4 as u128) * (s1 as u128);
        let mut d1 = (h0 as u128) * (r1 as u128)
            + (h1 as u128) * (r0 as u128)
            + (h2 as u128) * (s4 as u128)
            + (h3 as u128) * (s3 as u128)
            + (h4 as u128) * (s2 as u128);
        let mut d2 = (h0 as u128) * (r2 as u128)
            + (h1 as u128) * (r1 as u128)
            + (h2 as u128) * (r0 as u128)
            + (h3 as u128) * (s4 as u128)
            + (h4 as u128) * (s3 as u128);
        let mut d3 = (h0 as u128) * (r3 as u128)
            + (h1 as u128) * (r2 as u128)
            + (h2 as u128) * (r1 as u128)
            + (h3 as u128) * (r0 as u128)
            + (h4 as u128) * (s4 as u128);
        let mut d4 = (h0 as u128) * (r4 as u128)
            + (h1 as u128) * (r3 as u128)
            + (h2 as u128) * (r2 as u128)
            + (h3 as u128) * (r1 as u128)
            + (h4 as u128) * (r0 as u128);

        let mut c = (d0 >> 26) as u64;
        h0 = (d0 as u64) & 0x3ff_ffff;
        d1 += c as u128;
        c = (d1 >> 26) as u64;
        h1 = (d1 as u64) & 0x3ff_ffff;
        d2 += c as u128;
        c = (d2 >> 26) as u64;
        h2 = (d2 as u64) & 0x3ff_ffff;
        d3 += c as u128;
        c = (d3 >> 26) as u64;
        h3 = (d3 as u64) & 0x3ff_ffff;
        d4 += c as u128;
        c = (d4 >> 26) as u64;
        h4 = (d4 as u64) & 0x3ff_ffff;
        h0 += c * 5;
        c = h0 >> 26;
        h0 &= 0x3ff_ffff;
        h1 += c;
    }

    let mut c = h1 >> 26;
    h1 &= 0x3ff_ffff;
    h2 += c;
    c = h2 >> 26;
    h2 &= 0x3ff_ffff;
    h3 += c;
    c = h3 >> 26;
    h3 &= 0x3ff_ffff;
    h4 += c;
    c = h4 >> 26;
    h4 &= 0x3ff_ffff;
    h0 += c * 5;
    c = h0 >> 26;
    h0 &= 0x3ff_ffff;
    h1 += c;

    let mut g0 = h0.wrapping_add(5);
    c = g0 >> 26;
    g0 &= 0x3ff_ffff;
    let mut g1 = h1.wrapping_add(c);
    c = g1 >> 26;
    g1 &= 0x3ff_ffff;
    let mut g2 = h2.wrapping_add(c);
    c = g2 >> 26;
    g2 &= 0x3ff_ffff;
    let mut g3 = h3.wrapping_add(c);
    c = g3 >> 26;
    g3 &= 0x3ff_ffff;
    let mut g4 = h4.wrapping_add(c).wrapping_sub(1u64 << 26);

    let mask = (g4 >> 63).wrapping_sub(1);
    g0 &= mask;
    g1 &= mask;
    g2 &= mask;
    g3 &= mask;
    g4 &= mask;
    let nmask = !mask;
    h0 = (h0 & nmask) | g0;
    h1 = (h1 & nmask) | g1;
    h2 = (h2 & nmask) | g2;
    h3 = (h3 & nmask) | g3;
    h4 = (h4 & nmask) | g4;

    let f0 = (h0 | (h1 << 26)) & 0xffff_ffff;
    let f1 = ((h1 >> 6) | (h2 << 20)) & 0xffff_ffff;
    let f2 = ((h2 >> 12) | (h3 << 14)) & 0xffff_ffff;
    let f3 = ((h3 >> 18) | (h4 << 8)) & 0xffff_ffff;

    let pad0 = u32::from_le_bytes(key[16..20].try_into().unwrap()) as u64;
    let pad1 = u32::from_le_bytes(key[20..24].try_into().unwrap()) as u64;
    let pad2 = u32::from_le_bytes(key[24..28].try_into().unwrap()) as u64;
    let pad3 = u32::from_le_bytes(key[28..32].try_into().unwrap()) as u64;

    let mut acc = f0 + pad0;
    let w0 = acc as u32;
    acc = (acc >> 32) + f1 + pad1;
    let w1 = acc as u32;
    acc = (acc >> 32) + f2 + pad2;
    let w2 = acc as u32;
    acc = (acc >> 32) + f3 + pad3;
    let w3 = acc as u32;

    let mut tag = [0u8; 16];
    tag[0..4].copy_from_slice(&w0.to_le_bytes());
    tag[4..8].copy_from_slice(&w1.to_le_bytes());
    tag[8..12].copy_from_slice(&w2.to_le_bytes());
    tag[12..16].copy_from_slice(&w3.to_le_bytes());
    tag
}

fn build_poly1305_input(aad: &[u8], ciphertext: &[u8]) -> Vec<u8> {
    let aad_pad = (16 - (aad.len() % 16)) % 16;
    let ct_pad = (16 - (ciphertext.len() % 16)) % 16;
    let mut mac_data = Vec::with_capacity(aad.len() + aad_pad + ciphertext.len() + ct_pad + 16);
    mac_data.extend_from_slice(aad);
    mac_data.resize(mac_data.len() + aad_pad, 0);
    mac_data.extend_from_slice(ciphertext);
    mac_data.resize(mac_data.len() + ct_pad, 0);
    mac_data.extend_from_slice(&(aad.len() as u64).to_le_bytes());
    mac_data.extend_from_slice(&(ciphertext.len() as u64).to_le_bytes());
    mac_data
}

pub fn aead_chacha20_poly1305_encrypt(
    key: &[u8; 32],
    nonce: &[u8; 12],
    aad: &[u8],
    plaintext: &[u8],
) -> Vec<u8> {
    let otk_block = chacha20_block(key, 0, nonce);
    let mut otk = [0u8; 32];
    otk.copy_from_slice(&otk_block[..32]);

    let mut ciphertext = chacha20_xor(key, 1, nonce, plaintext);
    let mac_input = build_poly1305_input(aad, &ciphertext);
    let tag = poly1305_mac(&otk, &mac_input);
    ciphertext.extend_from_slice(&tag);
    ciphertext
}

pub fn aead_chacha20_poly1305_decrypt(
    key: &[u8; 32],
    nonce: &[u8; 12],
    aad: &[u8],
    ciphertext_and_tag: &[u8],
) -> AppResult<Vec<u8>> {
    if ciphertext_and_tag.len() < 16 {
        return Err(AppError::InvalidInput(
            "Encrypted backup payload is truncated".to_string(),
        ));
    }
    let split = ciphertext_and_tag.len() - 16;
    let ciphertext = &ciphertext_and_tag[..split];
    let expected_tag = &ciphertext_and_tag[split..];

    let otk_block = chacha20_block(key, 0, nonce);
    let mut otk = [0u8; 32];
    otk.copy_from_slice(&otk_block[..32]);

    let mac_input = build_poly1305_input(aad, ciphertext);
    let actual_tag = poly1305_mac(&otk, &mac_input);
    let mut diff = 0u8;
    for i in 0..16 {
        diff |= actual_tag[i] ^ expected_tag[i];
    }
    if diff != 0 {
        return Err(AppError::InvalidInput(
            "Incorrect backup password or corrupted backup".to_string(),
        ));
    }
    Ok(chacha20_xor(key, 1, nonce, ciphertext))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EncryptedBackupEnvelope {
    pub format: String,
    pub version: u32,
    pub kdf: String,
    pub iterations: u32,
    pub cipher: String,
    pub salt: String,
    pub nonce: String,
    pub ciphertext: String,
}

pub fn encrypt_backup_payload(plaintext_json: &[u8], password: &str) -> AppResult<Vec<u8>> {
    let mut salt = [0u8; 16];
    let mut nonce = [0u8; 12];
    getrandom::fill(&mut salt)
        .map_err(|e| AppError::Core(format!("OS random generator failed: {e}")))?;
    getrandom::fill(&mut nonce)
        .map_err(|e| AppError::Core(format!("OS random generator failed: {e}")))?;
    encrypt_backup_payload_with_params(
        plaintext_json,
        password,
        &salt,
        &nonce,
        DEFAULT_PBKDF2_ITERATIONS,
    )
}

pub fn encrypt_backup_payload_with_params(
    plaintext_json: &[u8],
    password: &str,
    salt: &[u8; 16],
    nonce: &[u8; 12],
    iterations: u32,
) -> AppResult<Vec<u8>> {
    let key = pbkdf2_hmac_sha256(password.as_bytes(), salt, iterations)?;
    let ct = aead_chacha20_poly1305_encrypt(&key, nonce, BACKUP_AAD_V2, plaintext_json);
    let env = EncryptedBackupEnvelope {
        format: BACKUP_FORMAT_ENCRYPTED.to_string(),
        version: BACKUP_VERSION_V2,
        kdf: BACKUP_KDF_PBKDF2.to_string(),
        iterations,
        cipher: BACKUP_CIPHER_CHACHA20.to_string(),
        salt: B64.encode(salt),
        nonce: B64.encode(nonce),
        ciphertext: B64.encode(ct),
    };
    Ok(serde_json::to_vec_pretty(&env)?)
}

pub fn decrypt_backup_envelope(
    env: &EncryptedBackupEnvelope,
    password: Option<&str>,
) -> AppResult<Vec<u8>> {
    let pwd = password
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| {
            AppError::InvalidInput("Backup is encrypted; enter the backup password".to_string())
        })?;
    if env.version > BACKUP_VERSION_V2 {
        return Err(AppError::InvalidInput(
            "Backup was created by a newer version of Calibox".to_string(),
        ));
    }
    if env.kdf != BACKUP_KDF_PBKDF2 || env.cipher != BACKUP_CIPHER_CHACHA20 {
        return Err(AppError::InvalidInput(format!(
            "Unsupported backup encryption parameters: {} / {}",
            env.kdf, env.cipher
        )));
    }
    let salt = B64
        .decode(env.salt.trim())
        .map_err(|_| AppError::InvalidInput("Invalid encrypted backup salt".to_string()))?;
    let nonce_vec = B64
        .decode(env.nonce.trim())
        .map_err(|_| AppError::InvalidInput("Invalid encrypted backup nonce".to_string()))?;
    let nonce: [u8; 12] = nonce_vec
        .try_into()
        .map_err(|_| AppError::InvalidInput("Invalid encrypted backup nonce length".to_string()))?;
    let ct = B64
        .decode(env.ciphertext.trim())
        .map_err(|_| AppError::InvalidInput("Invalid encrypted backup ciphertext".to_string()))?;
    if ct.len() > MAX_BACKUP_BYTES {
        return Err(AppError::InvalidInput(
            "Backup payload exceeds 64 MiB limit".to_string(),
        ));
    }
    let key = pbkdf2_hmac_sha256(pwd.as_bytes(), &salt, env.iterations)?;
    aead_chacha20_poly1305_decrypt(&key, &nonce, BACKUP_AAD_V2, &ct)
}

// ---------------------------------------------------------------------------
// Cross-Platform Unified Backup Schema (calibox-backup v2 + v1 compatibility)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct SharedBackupSettingsV2 {
    pub language: Option<String>,
    pub theme_mode: Option<String>,
    pub accent_preset: Option<String>,
    pub pure_black: Option<bool>,
    pub custom_accent_hex: Option<String>,
    pub auto_update_profiles: Option<bool>,
    pub show_region_flags: Option<bool>,
    pub fold_relay_nodes: Option<bool>,
    pub unified_delay: Option<bool>,
    pub prepend_rules: Vec<String>,
    pub append_rules: Vec<String>,
    pub custom_yaml: Option<String>,
    pub auto_background_probe: Option<bool>,
    pub background_probe_interval_mins: Option<u32>,
    pub network_switch_rules: Vec<NetworkSwitchRule>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct BackupDeviceHintsV2 {
    pub desktop: Option<AppSettings>,
    pub android: Option<serde_json::Value>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupEnvelopeV2 {
    pub format: String,
    pub version: u32,
    pub exported_at: String,
    pub created_ms: i64,
    pub source_platform: String,
    pub active_profile_id: Option<String>,
    pub profiles: Vec<ProfileMeta>,
    pub yamls: HashMap<String, String>,
    #[serde(default)]
    pub profile_overrides: HashMap<String, String>,
    #[serde(default)]
    pub shared_settings: SharedBackupSettingsV2,
    #[serde(default)]
    pub device_hints: BackupDeviceHintsV2,
    #[serde(default)]
    pub checksums: HashMap<String, String>,
}

/// Legacy Desktop v1 JSON bundle.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct LegacyDesktopBundleV1 {
    version: u32,
    exported_at: String,
    settings: AppSettings,
    profiles: Vec<ProfileMeta>,
    yamls: HashMap<String, String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupRestoreResult {
    pub settings: AppSettings,
    pub imported_count: usize,
    pub skipped_profiles: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WebDavSnapshotInfo {
    pub file_name: String,
    pub modified_at: Option<String>,
    pub size: Option<u64>,
    pub encrypted: bool,
    pub is_latest: bool,
}

pub async fn build_v2_envelope(
    paths: &AppPaths,
    mut settings: AppSettings,
) -> AppResult<BackupEnvelopeV2> {
    settings.webdav.password.clear();
    settings.controller_secret.clear();
    if let Some(ref mut manual) = settings.manual_controller {
        manual.secret.clear();
    }

    let profiles = profile_store::list_profiles(paths).await?;
    let active_profile_id = profiles.iter().find(|p| p.active).map(|p| p.id.clone());
    let mut yamls = HashMap::new();
    let mut profile_overrides = HashMap::new();
    let mut checksums = HashMap::new();

    for p in &profiles {
        if let Ok(yaml) = profile_store::read_profile_yaml(paths, &p.id).await {
            checksums.insert(format!("yaml:{}", p.id), sha256_hex(yaml.as_bytes()));
            yamls.insert(p.id.clone(), yaml);
        }
        let ov_path = paths.profiles_dir.join(format!("{}.override.yaml", p.id));
        if ov_path.is_file() {
            if let Ok(ov) = tokio::fs::read_to_string(&ov_path).await {
                checksums.insert(format!("override:{}", p.id), sha256_hex(ov.as_bytes()));
                profile_overrides.insert(p.id.clone(), ov);
            }
        }
    }

    let shared_settings = SharedBackupSettingsV2 {
        language: Some(settings.language.clone()),
        theme_mode: Some(settings.theme_mode.clone()),
        accent_preset: Some(settings.accent_preset.clone()),
        pure_black: Some(settings.pure_black),
        custom_accent_hex: settings.custom_accent_hex.clone(),
        auto_update_profiles: Some(settings.auto_update_profiles),
        show_region_flags: Some(settings.show_region_flags),
        fold_relay_nodes: Some(settings.fold_relay_nodes),
        unified_delay: settings.config_overrides.unified_delay,
        prepend_rules: settings.config_overrides.prepend_rules.clone(),
        append_rules: settings.config_overrides.append_rules.clone(),
        custom_yaml: settings.config_overrides.custom_yaml.clone(),
        auto_background_probe: Some(settings.auto_background_probe),
        background_probe_interval_mins: Some(settings.background_probe_interval_mins),
        network_switch_rules: settings.network_switch_rules.clone(),
    };

    let android_hint_path = paths.data_dir.join(".android-backup-hints.json");
    let android_hint = if android_hint_path.is_file() {
        tokio::fs::read_to_string(&android_hint_path)
            .await
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
    } else {
        None
    };

    let now = Utc::now();
    Ok(BackupEnvelopeV2 {
        format: BACKUP_FORMAT_V2.to_string(),
        version: BACKUP_VERSION_V2,
        exported_at: now.to_rfc3339(),
        created_ms: now.timestamp_millis(),
        source_platform: "desktop".to_string(),
        active_profile_id,
        profiles,
        yamls,
        profile_overrides,
        shared_settings,
        device_hints: BackupDeviceHintsV2 {
            desktop: Some(settings),
            android: android_hint,
        },
        checksums,
    })
}

pub fn serialize_backup_bytes(
    envelope: &BackupEnvelopeV2,
    password: Option<&str>,
) -> AppResult<Vec<u8>> {
    let json = serde_json::to_vec_pretty(envelope)?;
    if let Some(pwd) = password.map(str::trim).filter(|s| !s.is_empty()) {
        encrypt_backup_payload(&json, pwd)
    } else {
        Ok(json)
    }
}

/// Minimal pure-Rust ZIP reader supporting Stored (0) and Deflate (8) entries so Desktop can
/// directly import legacy `calibox-android-backup.zip` backups without extra crates.
fn read_zip_entries(raw: &[u8]) -> AppResult<HashMap<String, Vec<u8>>> {
    if raw.len() > MAX_BACKUP_BYTES {
        return Err(AppError::InvalidInput(
            "Backup archive is too large".to_string(),
        ));
    }
    // Locate End of Central Directory (EOCD) signature 0x06054b50
    let min_eocd = 22usize;
    if raw.len() < min_eocd {
        return Err(AppError::InvalidInput("Truncated ZIP archive".to_string()));
    }
    let search_start = raw.len().saturating_sub(65557);
    let mut eocd_pos = None;
    for i in (search_start..=raw.len() - min_eocd).rev() {
        if raw[i..i + 4] == [0x50, 0x4b, 0x05, 0x06] {
            eocd_pos = Some(i);
            break;
        }
    }
    let eocd = eocd_pos
        .ok_or_else(|| AppError::InvalidInput("Invalid ZIP central directory".to_string()))?;
    let total_entries = u16::from_le_bytes(raw[eocd + 10..eocd + 12].try_into().unwrap()) as usize;
    let cd_offset = u32::from_le_bytes(raw[eocd + 16..eocd + 20].try_into().unwrap()) as usize;

    let mut pos = cd_offset;
    let mut total_uncompressed = 0usize;
    let mut out = HashMap::new();

    for _ in 0..total_entries {
        if pos + 46 > raw.len() || raw[pos..pos + 4] != [0x50, 0x4b, 0x01, 0x02] {
            return Err(AppError::InvalidInput(
                "Corrupted ZIP central directory entry".to_string(),
            ));
        }
        let method = u16::from_le_bytes(raw[pos + 10..pos + 12].try_into().unwrap());
        let comp_size = u32::from_le_bytes(raw[pos + 20..pos + 24].try_into().unwrap()) as usize;
        let name_len = u16::from_le_bytes(raw[pos + 28..pos + 30].try_into().unwrap()) as usize;
        let extra_len = u16::from_le_bytes(raw[pos + 30..pos + 32].try_into().unwrap()) as usize;
        let comment_len = u16::from_le_bytes(raw[pos + 32..pos + 34].try_into().unwrap()) as usize;
        let lfh_offset = u32::from_le_bytes(raw[pos + 42..pos + 46].try_into().unwrap()) as usize;

        if pos + 46 + name_len > raw.len() {
            return Err(AppError::InvalidInput("Truncated ZIP filename".to_string()));
        }
        let name = String::from_utf8(raw[pos + 46..pos + 46 + name_len].to_vec())
            .map_err(|_| AppError::InvalidInput("Non-UTF8 ZIP entry name".to_string()))?;
        pos += 46 + name_len + extra_len + comment_len;

        if name.ends_with('/') {
            continue;
        }
        if lfh_offset + 30 > raw.len()
            || raw[lfh_offset..lfh_offset + 4] != [0x50, 0x4b, 0x03, 0x04]
        {
            return Err(AppError::InvalidInput(
                "Invalid ZIP local file header".to_string(),
            ));
        }
        let lfh_name_len =
            u16::from_le_bytes(raw[lfh_offset + 26..lfh_offset + 28].try_into().unwrap()) as usize;
        let lfh_extra_len =
            u16::from_le_bytes(raw[lfh_offset + 28..lfh_offset + 30].try_into().unwrap()) as usize;
        let data_start = lfh_offset + 30 + lfh_name_len + lfh_extra_len;
        if data_start + comp_size > raw.len() {
            return Err(AppError::InvalidInput(
                "Truncated ZIP entry payload".to_string(),
            ));
        }
        let slice = &raw[data_start..data_start + comp_size];
        let data = match method {
            0 => slice.to_vec(),
            8 => {
                let mut decoder = DeflateDecoder::new(slice);
                let mut buf = Vec::new();
                decoder
                    .read_to_end(&mut buf)
                    .map_err(|e| AppError::InvalidInput(format!("Deflate error in {name}: {e}")))?;
                buf
            }
            other => {
                return Err(AppError::InvalidInput(format!(
                    "Unsupported ZIP compression method {other}"
                )))
            }
        };
        total_uncompressed = total_uncompressed.saturating_add(data.len());
        if total_uncompressed > MAX_BACKUP_BYTES {
            return Err(AppError::InvalidInput(
                "Backup uncompressed size exceeds limit".to_string(),
            ));
        }
        if out.insert(name.clone(), data).is_some() {
            return Err(AppError::InvalidInput(format!(
                "Duplicate ZIP entry: {name}"
            )));
        }
    }
    Ok(out)
}

fn parse_android_headers_text(raw: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for line in raw.lines() {
        if let Some((k, v)) = line.split_once(':') {
            let kt = k.trim();
            let vt = v.trim();
            if !kt.is_empty() {
                out.insert(kt.to_string(), vt.to_string());
            }
        }
    }
    out
}

fn parse_legacy_android_zip(raw: &[u8]) -> AppResult<BackupEnvelopeV2> {
    let mut entries = read_zip_entries(raw)?;
    let manifest_bytes = entries
        .remove("manifest.json")
        .ok_or_else(|| AppError::InvalidInput("Not a Calibox backup archive".to_string()))?;
    let manifest: serde_json::Value = serde_json::from_slice(&manifest_bytes)?;
    if manifest.get("format").and_then(|v| v.as_str()) != Some("calibox-android-backup") {
        return Err(AppError::InvalidInput(
            "Unrecognized ZIP backup format".to_string(),
        ));
    }
    let sums = manifest
        .get("files")
        .and_then(|v| v.as_object())
        .ok_or_else(|| AppError::InvalidInput("Backup manifest missing checksums".to_string()))?;
    if sums.len() != entries.len() {
        return Err(AppError::InvalidInput(
            "Backup archive is incomplete".to_string(),
        ));
    }
    for (name, data) in &entries {
        let expected = sums.get(name).and_then(|v| v.as_str()).unwrap_or("");
        if expected != sha256_hex(data) {
            return Err(AppError::InvalidInput(format!(
                "Checksum mismatch in backup entry: {name}"
            )));
        }
    }
    let profiles_idx_bytes = entries
        .get("profiles/profiles.json")
        .ok_or_else(|| AppError::InvalidInput("Backup has no profile list".to_string()))?;
    let profiles_idx: serde_json::Value = serde_json::from_slice(profiles_idx_bytes)?;
    let active_id = profiles_idx
        .get("active")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    let mut profiles = Vec::new();
    let mut yamls = HashMap::new();
    let mut profile_overrides = HashMap::new();
    let mut checksums = HashMap::new();

    if let Some(arr) = profiles_idx.get("profiles").and_then(|v| v.as_array()) {
        for item in arr {
            let id = item
                .get("id")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            if id.is_empty() {
                continue;
            }
            let name = item
                .get("name")
                .and_then(|v| v.as_str())
                .unwrap_or(&id)
                .to_string();
            let url_raw = item
                .get("url")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .trim()
                .to_string();
            let is_sub = !url_raw.is_empty();
            let headers = parse_android_headers_text(
                item.get("headers").and_then(|v| v.as_str()).unwrap_or(""),
            );
            let proxy_mode = match item
                .get("proxyMode")
                .and_then(|v| v.as_str())
                .unwrap_or("direct")
            {
                "vpn" | "core" => DownloadProxyMode::Core,
                "custom" => DownloadProxyMode::Custom,
                _ => DownloadProxyMode::Direct,
            };
            let custom_url = item
                .get("proxy")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(str::to_string);
            let updated_ms = item.get("updated").and_then(|v| v.as_i64()).unwrap_or(0);
            let updated_at = chrono::DateTime::from_timestamp_millis(updated_ms)
                .unwrap_or_else(Utc::now)
                .to_rfc3339();
            let interval_mins = item.get("interval").and_then(|v| v.as_u64()).unwrap_or(0);
            let update_interval_hours = if interval_mins > 0 {
                Some((interval_mins / 60).max(1))
            } else {
                None
            };

            let yaml_key = format!("profiles/{id}.yaml");
            let yaml_bytes = entries.get(&yaml_key).cloned().unwrap_or_default();
            let yaml_str = String::from_utf8(yaml_bytes)
                .map_err(|_| AppError::InvalidInput(format!("Profile {id} is not valid UTF-8")))?;
            let byte_size = yaml_str.len() as u64;
            checksums.insert(format!("yaml:{id}"), sha256_hex(yaml_str.as_bytes()));
            yamls.insert(id.clone(), yaml_str);

            let ov_key = format!("profiles/{id}.override.yaml");
            if let Some(ov_bytes) = entries.get(&ov_key) {
                if let Ok(ov_str) = String::from_utf8(ov_bytes.clone()) {
                    checksums.insert(format!("override:{id}"), sha256_hex(ov_str.as_bytes()));
                    profile_overrides.insert(id.clone(), ov_str);
                }
            }

            profiles.push(ProfileMeta {
                id: id.clone(),
                name,
                source: if is_sub {
                    ProfileSourceKind::Subscription
                } else {
                    ProfileSourceKind::Local
                },
                url: if is_sub { Some(url_raw) } else { None },
                headers,
                download_proxy: DownloadProxyConfig {
                    mode: proxy_mode,
                    custom_url,
                },
                updated_at,
                active: id == active_id,
                byte_size,
                subscription_info: None,
                update_interval_hours,
                auto_update: interval_mins > 0 || !is_sub,
            });
        }
    }

    let created_ms = manifest
        .get("created")
        .and_then(|v| v.as_i64())
        .unwrap_or_else(|| Utc::now().timestamp_millis());
    let exported_at = chrono::DateTime::from_timestamp_millis(created_ms)
        .unwrap_or_else(Utc::now)
        .to_rfc3339();

    let mut shared = SharedBackupSettingsV2::default();
    let mut android_hint = serde_json::Map::new();
    if let Some(prefs_bytes) = entries.get("prefs.json") {
        if let Ok(prefs_json) = serde_json::from_slice::<serde_json::Value>(prefs_bytes) {
            if let Some(ud) = prefs_json
                .get("unified_delay")
                .and_then(|v| v.get("value"))
                .and_then(|v| v.as_bool())
            {
                shared.unified_delay = Some(ud);
            }
            if let Some(fr) = prefs_json
                .get("fold_relay_variants")
                .and_then(|v| v.get("value"))
                .and_then(|v| v.as_bool())
            {
                shared.fold_relay_nodes = Some(fr);
            }
            android_hint.insert("prefs".to_string(), prefs_json);
        }
    }
    if let Some(opt_bytes) = entries.get("profile-options.json") {
        if let Ok(opt_json) = serde_json::from_slice::<serde_json::Value>(opt_bytes) {
            android_hint.insert("profileOptions".to_string(), opt_json);
        }
    }

    Ok(BackupEnvelopeV2 {
        format: BACKUP_FORMAT_V2.to_string(),
        version: 1,
        exported_at,
        created_ms,
        source_platform: "android".to_string(),
        active_profile_id: if active_id.is_empty() {
            None
        } else {
            Some(active_id)
        },
        profiles,
        yamls,
        profile_overrides,
        shared_settings: shared,
        device_hints: BackupDeviceHintsV2 {
            desktop: None,
            android: if android_hint.is_empty() {
                None
            } else {
                Some(serde_json::Value::Object(android_hint))
            },
        },
        checksums,
    })
}

pub fn decode_any_backup(raw: &[u8], password: Option<&str>) -> AppResult<BackupEnvelopeV2> {
    if raw.len() > MAX_BACKUP_BYTES {
        return Err(AppError::InvalidInput(
            "Backup file exceeds 64 MiB limit".to_string(),
        ));
    }
    if raw.starts_with(b"PK\x03\x04") {
        return parse_legacy_android_zip(raw);
    }
    let root: serde_json::Value = serde_json::from_slice(raw)
        .map_err(|e| AppError::InvalidInput(format!("Invalid backup format: {e}")))?;

    match root.get("format").and_then(|v| v.as_str()) {
        Some(BACKUP_FORMAT_ENCRYPTED) => {
            let enc: EncryptedBackupEnvelope = serde_json::from_value(root)?;
            let plain = decrypt_backup_envelope(&enc, password)?;
            decode_any_backup(&plain, None)
        }
        Some(BACKUP_FORMAT_V2) => {
            let ver = root.get("version").and_then(|v| v.as_u64()).unwrap_or(0);
            if ver > BACKUP_VERSION_V2 as u64 {
                return Err(AppError::InvalidInput(
                    "Backup was created by a newer version of Calibox".to_string(),
                ));
            }
            let env: BackupEnvelopeV2 = serde_json::from_value(root)?;
            Ok(env)
        }
        Some(other) => Err(AppError::InvalidInput(format!(
            "Unsupported backup format: {other}"
        ))),
        None => {
            // Legacy Desktop v1 JSON bundle
            let legacy: LegacyDesktopBundleV1 = serde_json::from_value(root)?;
            let active_profile_id = legacy
                .profiles
                .iter()
                .find(|p| p.active)
                .map(|p| p.id.clone());
            let shared = SharedBackupSettingsV2 {
                language: Some(legacy.settings.language.clone()),
                theme_mode: Some(legacy.settings.theme_mode.clone()),
                accent_preset: Some(legacy.settings.accent_preset.clone()),
                pure_black: Some(legacy.settings.pure_black),
                custom_accent_hex: legacy.settings.custom_accent_hex.clone(),
                auto_update_profiles: Some(legacy.settings.auto_update_profiles),
                show_region_flags: Some(legacy.settings.show_region_flags),
                fold_relay_nodes: Some(legacy.settings.fold_relay_nodes),
                unified_delay: legacy.settings.config_overrides.unified_delay,
                prepend_rules: legacy.settings.config_overrides.prepend_rules.clone(),
                append_rules: legacy.settings.config_overrides.append_rules.clone(),
                custom_yaml: legacy.settings.config_overrides.custom_yaml.clone(),
                auto_background_probe: Some(legacy.settings.auto_background_probe),
                background_probe_interval_mins: Some(
                    legacy.settings.background_probe_interval_mins,
                ),
                network_switch_rules: legacy.settings.network_switch_rules.clone(),
            };
            Ok(BackupEnvelopeV2 {
                format: BACKUP_FORMAT_V2.to_string(),
                version: legacy.version,
                exported_at: legacy.exported_at,
                created_ms: Utc::now().timestamp_millis(),
                source_platform: "desktop".to_string(),
                active_profile_id,
                profiles: legacy.profiles,
                yamls: legacy.yamls,
                profile_overrides: HashMap::new(),
                shared_settings: shared,
                device_hints: BackupDeviceHintsV2 {
                    desktop: Some(legacy.settings),
                    android: None,
                },
                checksums: HashMap::new(),
            })
        }
    }
}

pub fn apply_shared_settings_to_desktop(
    base: &mut AppSettings,
    shared: &SharedBackupSettingsV2,
    authoritative_override_lists: bool,
    authoritative_net_switch_rules: bool,
) {
    if let Some(ref v) = shared.language {
        base.language = v.clone();
    }
    if let Some(ref v) = shared.theme_mode {
        base.theme_mode = v.clone();
    }
    if let Some(ref v) = shared.accent_preset {
        base.accent_preset = v.clone();
    }
    if let Some(v) = shared.pure_black {
        base.pure_black = v;
    }
    if shared.custom_accent_hex.is_some() {
        base.custom_accent_hex = shared.custom_accent_hex.clone();
    }
    if let Some(v) = shared.auto_update_profiles {
        base.auto_update_profiles = v;
    }
    if let Some(v) = shared.show_region_flags {
        base.show_region_flags = v;
    }
    if let Some(v) = shared.fold_relay_nodes {
        base.fold_relay_nodes = v;
    }
    if shared.unified_delay.is_some() {
        base.config_overrides.unified_delay = shared.unified_delay;
    }
    if authoritative_override_lists || !shared.prepend_rules.is_empty() {
        base.config_overrides.prepend_rules = shared.prepend_rules.clone();
    }
    if authoritative_override_lists || !shared.append_rules.is_empty() {
        base.config_overrides.append_rules = shared.append_rules.clone();
    }
    if shared.custom_yaml.is_some() {
        base.config_overrides.custom_yaml = shared.custom_yaml.clone();
    }
    if let Some(v) = shared.auto_background_probe {
        base.auto_background_probe = v;
    }
    if let Some(v) = shared.background_probe_interval_mins {
        if v >= 1 {
            base.background_probe_interval_mins = v;
        }
    }
    if authoritative_net_switch_rules || !shared.network_switch_rules.is_empty() {
        base.network_switch_rules = shared.network_switch_rules.clone();
    }
}

pub fn validate_profile_yaml_basic(yaml: &str) -> bool {
    if yaml.trim().is_empty() {
        return false;
    }
    matches!(
        serde_yaml_ng::from_str::<serde_yaml_ng::Value>(yaml),
        Ok(serde_yaml_ng::Value::Mapping(_))
    )
}

pub fn verify_v2_entry_checksums(
    id: &str,
    yaml: &str,
    override_yaml: Option<&str>,
    checksums: &HashMap<String, String>,
) -> bool {
    if let Some(expected) = checksums.get(&format!("yaml:{id}")) {
        if expected != &sha256_hex(yaml.as_bytes()) {
            return false;
        }
    }
    if let (Some(ov), Some(expected_ov)) = (override_yaml, checksums.get(&format!("override:{id}")))
    {
        if expected_ov != &sha256_hex(ov.as_bytes()) {
            return false;
        }
    }
    true
}

pub async fn restore_v2_envelope<F, M>(
    paths: &AppPaths,
    envelope: BackupEnvelopeV2,
    existing_settings: Option<&AppSettings>,
    skip_invalid_profiles: bool,
    strip_overrides_fn: F,
    merge_settings_fn: M,
) -> AppResult<(AppSettings, usize, Vec<String>)>
where
    F: Fn(&mut Option<String>) -> AppResult<()>,
    M: Fn(&mut AppSettings, Option<&AppSettings>),
{
    let authoritative_override_lists =
        envelope.source_platform == "desktop" || envelope.device_hints.desktop.is_some();
    let authoritative_net_switch_rules = envelope.version >= BACKUP_VERSION_V2;
    let mut target_settings = if let Some(desktop) = envelope.device_hints.desktop {
        desktop
    } else {
        existing_settings.cloned().unwrap_or_default()
    };
    apply_shared_settings_to_desktop(
        &mut target_settings,
        &envelope.shared_settings,
        authoritative_override_lists,
        authoritative_net_switch_rules,
    );
    strip_overrides_fn(&mut target_settings.config_overrides.custom_yaml)?;
    merge_settings_fn(&mut target_settings, existing_settings);

    let mut seen = HashSet::new();
    let mut valid_profiles = Vec::new();
    let mut skipped_profiles = Vec::new();

    for mut p in envelope.profiles {
        let label = if p.name.trim().is_empty() {
            p.id.clone()
        } else {
            p.name.clone()
        };
        if let Err(e) = profile_store::validate_profile_id(&p.id) {
            if skip_invalid_profiles {
                skipped_profiles.push(label);
                continue;
            }
            return Err(e);
        }
        if !seen.insert(p.id.clone()) {
            if skip_invalid_profiles {
                skipped_profiles.push(label);
                continue;
            }
            return Err(AppError::InvalidInput(format!(
                "Duplicate profile id in backup: {}",
                p.id
            )));
        }
        let Some(yaml) = envelope.yamls.get(&p.id) else {
            if skip_invalid_profiles {
                skipped_profiles.push(label);
                continue;
            }
            return Err(AppError::InvalidInput(format!(
                "Backup missing YAML for profile: {}",
                p.id
            )));
        };
        let ov = envelope.profile_overrides.get(&p.id).map(String::as_str);
        if !verify_v2_entry_checksums(&p.id, yaml, ov, &envelope.checksums) {
            if skip_invalid_profiles {
                skipped_profiles.push(label);
                continue;
            }
            return Err(AppError::InvalidInput(format!(
                "Checksum verification failed for profile: {}",
                p.id
            )));
        }
        if !validate_profile_yaml_basic(yaml) {
            if skip_invalid_profiles {
                skipped_profiles.push(label);
                continue;
            }
            return Err(AppError::InvalidInput(format!(
                "Invalid YAML in profile: {}",
                label
            )));
        }
        p.byte_size = yaml.len() as u64;
        if let Some(ref active_id) = envelope.active_profile_id {
            if &p.id == active_id {
                p.active = true;
            }
        }
        valid_profiles.push(p);
    }

    if valid_profiles.is_empty() && !skipped_profiles.is_empty() {
        return Err(AppError::InvalidInput(format!(
            "All {} profile(s) in backup failed validation",
            skipped_profiles.len()
        )));
    }

    if !valid_profiles.is_empty() {
        let mut found_active = false;
        for p in &mut valid_profiles {
            if p.active {
                if !found_active {
                    found_active = true;
                } else {
                    p.active = false;
                }
            }
        }
        if !found_active {
            valid_profiles[0].active = true;
        }
    }

    for p in &valid_profiles {
        if let Some(yaml) = envelope.yamls.get(&p.id) {
            profile_store::write_profile_file_atomic(paths, &p.id, yaml).await?;
        }
        let ov_path = paths.profiles_dir.join(format!("{}.override.yaml", p.id));
        if let Some(ov) = envelope.profile_overrides.get(&p.id) {
            let mut sanitized_ov = Some(ov.clone());
            if strip_overrides_fn(&mut sanitized_ov).is_ok() {
                if let Some(clean_ov) = sanitized_ov {
                    tokio::task::spawn_blocking(move || {
                        settings::write_private_file_sync(&ov_path, clean_ov.as_bytes())
                    })
                    .await
                    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;
                } else if ov_path.is_file() {
                    let _ = tokio::fs::remove_file(&ov_path).await;
                }
            } else if !skip_invalid_profiles {
                return Err(AppError::InvalidInput(format!(
                    "Invalid override YAML for profile: {}",
                    p.id
                )));
            } else if ov_path.is_file() {
                let _ = tokio::fs::remove_file(&ov_path).await;
            }
        } else if ov_path.is_file() {
            let _ = tokio::fs::remove_file(&ov_path).await;
        }
    }

    // Remove orphan profile .yaml / .override.yaml files that are not part of the restored set
    let valid_ids: HashSet<&str> = valid_profiles.iter().map(|p| p.id.as_str()).collect();
    if let Ok(mut rd) = tokio::fs::read_dir(&paths.profiles_dir).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            let name = entry.file_name();
            let Some(name_str) = name.to_str() else {
                continue;
            };
            if name_str == "profiles.json" {
                continue;
            }
            let stem = name_str
                .strip_suffix(".override.yaml")
                .or_else(|| name_str.strip_suffix(".yaml"));
            if let Some(id) = stem {
                if !valid_ids.contains(id) {
                    let _ = tokio::fs::remove_file(entry.path()).await;
                }
            }
        }
    }

    if let Some(android_val) = envelope.device_hints.android {
        let hint_path = paths.data_dir.join(".android-backup-hints.json");
        if let Ok(bytes) = serde_json::to_vec_pretty(&android_val) {
            let _ = tokio::task::spawn_blocking(move || {
                settings::write_private_file_sync(&hint_path, &bytes)
            })
            .await;
        }
    }

    let count = valid_profiles.len();
    profile_store::save_profiles_index(paths, &valid_profiles).await?;
    let paths_for_save = paths.clone();
    let settings_for_save = target_settings.clone();
    tokio::task::spawn_blocking(move || {
        settings::save_settings(&paths_for_save, &settings_for_save)
    })
    .await
    .map_err(|e| AppError::Io(std::io::Error::other(e.to_string())))??;

    Ok((target_settings, count, skipped_profiles))
}

// ---------------------------------------------------------------------------
// WebDAV Snapshot Naming & Multistatus PROPFIND Parser
// ---------------------------------------------------------------------------

pub fn snapshot_filename(encrypted: bool) -> String {
    let stamp = Utc::now().format("%Y%m%d-%H%M%S");
    if encrypted {
        format!("calibox-backup-{stamp}.enc.json")
    } else {
        format!("calibox-backup-{stamp}.v2.json")
    }
}

pub fn is_snapshot_filename(name: &str) -> bool {
    name.starts_with("calibox-backup-")
        && (name.ends_with(".v2.json") || name.ends_with(".enc.json"))
        && !name.contains('/')
        && !name.contains('\\')
        && !name.contains("..")
}

fn extract_xml_tag_case_insensitive(block: &str, local_name: &str) -> Option<String> {
    let lower = block.to_ascii_lowercase();
    let target_open = format!(":{local_name}");
    let bare_open = format!("<{local_name}");

    let mut search_from = 0usize;
    while search_from < lower.len() {
        let rel = lower[search_from..].find('<')?;
        let idx = search_from + rel;
        let rest = &lower[idx..];
        let matched = if rest.starts_with(&bare_open) {
            let after = rest.as_bytes().get(bare_open.len()).copied();
            matches!(after, Some(b'>' | b' ' | b'\t' | b'\r' | b'\n'))
        } else if let Some(colon_rel) = rest.find(&target_open) {
            let prefix = &rest[1..colon_rel];
            let after = rest.as_bytes().get(colon_rel + target_open.len()).copied();
            !prefix.is_empty()
                && prefix
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || c == b'_' || c == b'-')
                && matches!(after, Some(b'>' | b' ' | b'\t' | b'\r' | b'\n'))
        } else {
            false
        };
        if matched {
            let open_end = idx + rest.find('>')? + 1;
            // Find matching closing tag </...local_name>
            let tail_lower = &lower[open_end..];
            let mut close_search = 0usize;
            while let Some(c_rel) = tail_lower[close_search..].find("</") {
                let c_idx = close_search + c_rel;
                let c_rest = &tail_lower[c_idx + 2..];
                if let Some(gt) = c_rest.find('>') {
                    let tag_name = c_rest[..gt].trim();
                    let bare_match = tag_name == local_name;
                    let ns_match = tag_name
                        .rsplit_once(':')
                        .is_some_and(|(_, ln)| ln == local_name);
                    if bare_match || ns_match {
                        return Some(block[open_end..open_end + c_idx].trim().to_string());
                    }
                    close_search = c_idx + 2 + gt + 1;
                } else {
                    break;
                }
            }
        }
        search_from = idx + 1;
    }
    None
}

fn percent_decode_path_segment(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (
                (bytes[i + 1] as char).to_digit(16),
                (bytes[i + 2] as char).to_digit(16),
            ) {
                out.push(((hi << 4) | lo) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8(out).unwrap_or_else(|_| raw.to_string())
}
pub fn parse_webdav_propfind_snapshots(
    xml: &str,
    primary_file_name: &str,
) -> Vec<WebDavSnapshotInfo> {
    let lower = xml.to_ascii_lowercase();
    let mut items = Vec::new();
    let mut seen = HashSet::new();
    let mut pos = 0usize;

    while let Some(rel) = lower[pos..].find("response") {
        let tag_start = pos + rel;
        // Must be preceded by `<` or `<ns:`
        let before = &lower[..tag_start];
        let Some(lt) = before.rfind('<') else {
            pos = tag_start + 8;
            continue;
        };
        let prefix = &lower[lt + 1..tag_start];
        if !prefix.is_empty()
            && !(prefix.ends_with(':')
                && prefix[..prefix.len() - 1]
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || c == b'_' || c == b'-'))
        {
            pos = tag_start + 8;
            continue;
        }
        let after_char = lower.as_bytes().get(tag_start + 8).copied();
        if !matches!(after_char, Some(b'>' | b' ' | b'\t' | b'\r' | b'\n')) {
            pos = tag_start + 8;
            continue;
        }
        let Some(gt_rel) = lower[tag_start..].find('>') else {
            break;
        };
        let body_start = tag_start + gt_rel + 1;
        // Find closing response>
        let mut body_end = None;
        let mut c_pos = body_start;
        while let Some(c_rel) = lower[c_pos..].find("response>") {
            let cand = c_pos + c_rel;
            let pre = &lower[..cand];
            if let Some(clt) = pre.rfind("</") {
                let c_prefix = &lower[clt + 2..cand];
                if c_prefix.is_empty()
                    || (c_prefix.ends_with(':')
                        && c_prefix[..c_prefix.len() - 1]
                            .bytes()
                            .all(|c| c.is_ascii_alphanumeric() || c == b'_' || c == b'-'))
                {
                    body_end = Some((clt, cand + 9));
                    break;
                }
            }
            c_pos = cand + 9;
        }
        let Some((end_idx, next_pos)) = body_end else {
            break;
        };
        let block = &xml[body_start..end_idx];
        pos = next_pos;

        let Some(href) = extract_xml_tag_case_insensitive(block, "href") else {
            continue;
        };
        let trimmed_href = href.trim().trim_end_matches('/');
        if trimmed_href.is_empty() {
            continue;
        }
        let raw_base = trimmed_href
            .rsplit('/')
            .next()
            .unwrap_or(trimmed_href)
            .split('?')
            .next()
            .unwrap_or("");
        let file_name = percent_decode_path_segment(raw_base);
        let is_latest = file_name == primary_file_name;
        let is_legacy_zip = file_name == "calibox-android-backup.zip";
        if !is_latest && !is_legacy_zip && !is_snapshot_filename(&file_name) {
            continue;
        }
        if !seen.insert(file_name.clone()) {
            continue;
        }
        let modified_at = extract_xml_tag_case_insensitive(block, "getlastmodified");
        let size = extract_xml_tag_case_insensitive(block, "getcontentlength")
            .and_then(|s| s.trim().parse::<u64>().ok());
        let encrypted = file_name.ends_with(".enc.json");
        items.push(WebDavSnapshotInfo {
            file_name,
            modified_at,
            size,
            encrypted,
            is_latest,
        });
    }

    items.sort_by(|a, b| {
        b.is_latest
            .cmp(&a.is_latest)
            .then_with(|| b.file_name.cmp(&a.file_name))
    });
    items
}

pub fn snapshots_to_prune(items: &[WebDavSnapshotInfo], keep: usize) -> Vec<String> {
    let mut snapshots: Vec<&str> = items
        .iter()
        .filter(|i| !i.is_latest && is_snapshot_filename(&i.file_name))
        .map(|i| i.file_name.as_str())
        .collect();
    snapshots.sort_unstable_by(|a, b| b.cmp(a));
    snapshots
        .into_iter()
        .skip(keep)
        .map(str::to_string)
        .collect()
}

pub fn validate_webdav_snapshot_name(name: &str) -> AppResult<&str> {
    let trimmed = name.trim();
    if trimmed.is_empty()
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.contains("..")
    {
        return Err(AppError::InvalidInput(
            "Invalid WebDAV snapshot filename".to_string(),
        ));
    }
    Ok(trimmed)
}

pub fn resolve_snapshot_url(
    dir_url: &str,
    snapshot_name: &str,
    _cfg: &WebDavConfig,
) -> AppResult<String> {
    let clean = validate_webdav_snapshot_name(snapshot_name)?;
    Ok(format!("{}{}", dir_url, clean))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex_to_bytes(hex: &str) -> Vec<u8> {
        let cleaned: String = hex.chars().filter(|c| !c.is_whitespace()).collect();
        (0..cleaned.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&cleaned[i..i + 2], 16).unwrap())
            .collect()
    }

    #[test]
    fn rfc8439_poly1305_and_aead_vectors_match() {
        // RFC 8439 Section 2.5.2 Poly1305 test vector
        let poly_key: [u8; 32] =
            hex_to_bytes("85d6be7857556d337f4452fe42d506a80103808afb0db2fd4abff6af4149f51b")
                .try_into()
                .unwrap();
        let poly_msg = b"Cryptographic Forum Research Group";
        let poly_tag = poly1305_mac(&poly_key, poly_msg);
        assert_eq!(
            poly_tag,
            hex_to_bytes("a8061dc1305136c6c22b8baf0c0127a9").as_slice()
        );

        // RFC 8439 Section 2.8.2 AEAD ChaCha20-Poly1305 test vector
        let key: [u8; 32] =
            hex_to_bytes("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
                .try_into()
                .unwrap();
        let nonce: [u8; 12] = hex_to_bytes("070000004041424344454647").try_into().unwrap();
        let aad = hex_to_bytes("50515253c0c1c2c3c4c5c6c7");
        let plaintext = b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";

        let encrypted = aead_chacha20_poly1305_encrypt(&key, &nonce, &aad, plaintext);
        let expected_ct = hex_to_bytes(
            "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6\
             3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36\
             92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc\
             3ff4def08e4b7a9de576d26586cec64b6116\
             1ae10b594f09e26a7e902ecbd0600691",
        );
        assert_eq!(encrypted, expected_ct);

        let decrypted = aead_chacha20_poly1305_decrypt(&key, &nonce, &aad, &encrypted).unwrap();
        assert_eq!(decrypted, plaintext);

        // Tampered byte must reject authentication
        let mut tampered = encrypted.clone();
        tampered[10] ^= 0x01;
        assert!(aead_chacha20_poly1305_decrypt(&key, &nonce, &aad, &tampered).is_err());
    }

    #[test]
    fn cross_platform_encrypted_envelope_deterministic_vector_and_roundtrip() {
        let salt: [u8; 16] = *b"calibox-salt-001";
        let nonce: [u8; 12] = *b"caliboxnonce";
        let derived = pbkdf2_hmac_sha256(b"correct-horse-battery", &salt, 12_000).unwrap();
        assert_eq!(
            derived.as_slice(),
            hex_to_bytes("ddcc2e82b6b9e00d9ef987d6874aea2163b19a5a459f6e252116f7c9f14f44c0")
                .as_slice()
        );
        assert_eq!(
            sha256_hex(&derived),
            "baa32aabf92cb57ee245438c8958e610be056538d70f83ae91cfe42c6c041c14"
        );

        let sample = br#"{"format":"calibox-backup","version":2,"createdMs":1700000000000,"exportedAt":"2026-12-28T00:00:00Z","sourcePlatform":"desktop","activeProfileId":null,"profiles":[],"yamls":{}}"#;
        let encrypted_bytes = encrypt_backup_payload_with_params(
            sample,
            "correct-horse-battery",
            &salt,
            &nonce,
            12_000,
        )
        .unwrap();

        // Missing password rejected
        assert!(decode_any_backup(&encrypted_bytes, None).is_err());
        // Wrong password rejected
        assert!(decode_any_backup(&encrypted_bytes, Some("wrong-pass")).is_err());
        // Correct password succeeds
        let decoded = decode_any_backup(&encrypted_bytes, Some("correct-horse-battery")).unwrap();
        assert_eq!(decoded.format, BACKUP_FORMAT_V2);
        assert_eq!(decoded.version, 2);
    }

    #[test]
    fn parses_webdav_propfind_and_prunes_beyond_5_snapshots() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
          <D:response><D:href>/dav/calibox/</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup.json</D:href><D:propstat><D:prop><D:getcontentlength>4096</D:getcontentlength></D:prop></D:propstat></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261221-100000.v2.json</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261222-100000.v2.json</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261223-100000.enc.json</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261224-100000.enc.json</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261225-100000.enc.json</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261226-100000.enc.json</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261227-100000.enc.json</D:href></D:response>
          <D:response><D:href>/dav/calibox/unrelated-notes.txt</D:href></D:response>
        </D:multistatus>"#;

        let parsed = parse_webdav_propfind_snapshots(xml, "calibox-backup.json");
        assert_eq!(parsed.len(), 8); // 1 latest + 7 snapshots
        assert!(parsed[0].is_latest);
        assert_eq!(parsed[0].size, Some(4096));
        assert!(parsed[1].encrypted);

        let prune = snapshots_to_prune(&parsed, MAX_WEBDAV_SNAPSHOTS);
        assert_eq!(
            prune,
            vec![
                "calibox-backup-20261222-100000.v2.json".to_string(),
                "calibox-backup-20261221-100000.v2.json".to_string(),
            ]
        );

        // Literal '+' and legacy Android ZIP recognition in PROPFIND
        let plus_xml = r#"<?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
          <D:response><D:href>/dav/calibox/calibox-android-backup.zip</D:href></D:response>
          <D:response><D:href>/dav/calibox/calibox-backup-20261227+100000.enc.json</D:href></D:response>
        </D:multistatus>"#;
        let plus_parsed = parse_webdav_propfind_snapshots(plus_xml, "calibox-backup.json");
        assert_eq!(plus_parsed.len(), 2);
        assert!(plus_parsed
            .iter()
            .any(|s| s.file_name == "calibox-android-backup.zip"));
        assert!(plus_parsed
            .iter()
            .any(|s| s.file_name == "calibox-backup-20261227+100000.enc.json"));
    }

    #[tokio::test]
    async fn restore_v2_skips_corrupted_profile_cleans_orphans_and_preserves_desktop_rules_on_android_import(
    ) {
        use crate::state::{DownloadProxyConfig, NetworkSwitchRule, ProfileSourceKind};

        let root =
            std::env::temp_dir().join(format!("calibox-backup-restore-{}", uuid::Uuid::new_v4()));
        let paths = AppPaths {
            config_dir: root.join("config"),
            data_dir: root.join("data"),
            profiles_dir: root.join("data/profiles"),
            work_dir: root.join("data/work"),
        };
        paths.ensure_dirs().unwrap();

        // Seed an orphan file that should be removed on restore
        std::fs::write(
            paths.profiles_dir.join("stale-orphan.yaml"),
            "outbounds: []\n",
        )
        .unwrap();
        std::fs::write(
            paths.profiles_dir.join("stale-orphan.override.yaml"),
            "dns:\n  enable: true\n",
        )
        .unwrap();

        let mut existing = AppSettings::default();
        existing.config_overrides.prepend_rules =
            vec!["DOMAIN-SUFFIX,home.arpa,DIRECT".to_string()];
        existing.network_switch_rules.push(NetworkSwitchRule {
            id: "old-rule".to_string(),
            name: "Old".to_string(),
            enabled: true,
            transport: "wifi".to_string(),
            cidr: "10.0.0.0/8".to_string(),
            gateway: String::new(),
            ssid: String::new(),
            fingerprint: String::new(),
            target_kind: "group".to_string(),
            target_name: "Proxy".to_string(),
            choice: "DIRECT".to_string(),
            fallback_choice: String::new(),
        });

        let good_yaml = "outbounds:\n  - name: DIRECT\n    type: direct\n";
        let bad_yaml = "outbounds:\n  - name: BAD\n    type: direct\n";
        let mut yamls = HashMap::new();
        yamls.insert("good-1".to_string(), good_yaml.to_string());
        yamls.insert("bad-2".to_string(), bad_yaml.to_string());

        let mut overrides = HashMap::new();
        overrides.insert(
            "good-1".to_string(),
            "external-controller: 0.0.0.0:9999\ndns:\n  enable: true\n".to_string(),
        );

        let mut checksums = HashMap::new();
        checksums.insert("yaml:good-1".to_string(), sha256_hex(good_yaml.as_bytes()));
        checksums.insert(
            "override:good-1".to_string(),
            sha256_hex(overrides["good-1"].as_bytes()),
        );
        // Deliberately wrong checksum for bad-2
        checksums.insert("yaml:bad-2".to_string(), "0000deadbeef".to_string());

        let mk_meta = |id: &str, name: &str| ProfileMeta {
            id: id.to_string(),
            name: name.to_string(),
            source: ProfileSourceKind::Local,
            url: None,
            headers: HashMap::new(),
            download_proxy: DownloadProxyConfig::default(),
            updated_at: "2026-12-28T00:00:00Z".to_string(),
            active: id == "bad-2",
            byte_size: 0,
            subscription_info: None,
            update_interval_hours: None,
            auto_update: false,
        };

        let env = BackupEnvelopeV2 {
            format: BACKUP_FORMAT_V2.to_string(),
            version: BACKUP_VERSION_V2,
            exported_at: "2026-12-28T00:00:00Z".to_string(),
            created_ms: 1_700_000_000_000,
            source_platform: "android".to_string(),
            active_profile_id: Some("bad-2".to_string()),
            profiles: vec![
                mk_meta("good-1", "Good Profile"),
                mk_meta("bad-2", "Corrupted Profile"),
            ],
            yamls,
            profile_overrides: overrides,
            shared_settings: SharedBackupSettingsV2 {
                prepend_rules: Vec::new(),
                network_switch_rules: Vec::new(),
                ..Default::default()
            },
            device_hints: BackupDeviceHintsV2::default(),
            checksums,
        };

        let strip_fn = |yaml_opt: &mut Option<String>| -> AppResult<()> {
            if let Some(raw) = yaml_opt.clone() {
                let mut val: serde_yaml_ng::Value = serde_yaml_ng::from_str(&raw)
                    .map_err(|e| AppError::InvalidInput(e.to_string()))?;
                if let Some(map) = val.as_mapping_mut() {
                    map.retain(|k, _| k.as_str() != Some("external-controller"));
                    *yaml_opt = Some(serde_yaml_ng::to_string(&val).unwrap());
                }
            }
            Ok(())
        };

        let (merged, count, skipped) = restore_v2_envelope(
            &paths,
            env,
            Some(&existing),
            true,
            strip_fn,
            |_target, _prev| {},
        )
        .await
        .unwrap();

        assert_eq!(count, 1);
        assert_eq!(skipped, vec!["Corrupted Profile".to_string()]);
        // Orphan files cleaned
        assert!(!paths.profiles_dir.join("stale-orphan.yaml").exists());
        assert!(!paths
            .profiles_dir
            .join("stale-orphan.override.yaml")
            .exists());
        // Override file sanitized
        let saved_ov =
            std::fs::read_to_string(paths.profiles_dir.join("good-1.override.yaml")).unwrap();
        assert!(!saved_ov.contains("9999") && saved_ov.contains("dns:"));
        // Fresh Android v2 import keeps Desktop prepend_rules but syncs v2 network_switch_rules = []
        assert_eq!(
            merged.config_overrides.prepend_rules,
            vec!["DOMAIN-SUFFIX,home.arpa,DIRECT".to_string()]
        );
        assert!(merged.network_switch_rules.is_empty());

        let _ = std::fs::remove_dir_all(&root);
    }
}
