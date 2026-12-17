// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! Strict untrusted `.pnk` v1 ZIP container reader, writer (for tests/tools), and canonical module digest calculator.

use std::collections::{BTreeMap, HashSet};

use crc32fast::Hasher as Crc32;
use miniz_oxide::deflate::compress_to_vec;
use miniz_oxide::inflate::decompress_to_vec_with_limit;
use sha2::{Digest, Sha256};

use crate::error::PnkError;
use crate::guard::validate_zero_game_data;

/// Maximum compressed `.pnk` archive size (64 MiB).
pub const MAX_ARCHIVE_BYTES: usize = 64 * 1024 * 1024;
/// Maximum total unpacked bytes across all archive entries (256 MiB).
pub const MAX_UNPACKED_BYTES: usize = 256 * 1024 * 1024;
/// Maximum unpacked bytes for any single manifest, TOML, signature, or TSV entry outside `shaders/` (16 MiB).
pub const MAX_MANIFEST_BYTES: usize = 16 * 1024 * 1024;
/// Maximum uncompressed size of one shader table (`shaders/**.tsv`). The tables are data the packer reads, never parsed here, and a
/// large game's shader map passes 16 MiB; the archive's own limits (MAX_ARCHIVE_BYTES packed, MAX_UNPACKED_BYTES in all) still bound them.
pub const MAX_TABLE_BYTES: usize = 64 * 1024 * 1024;
/// Maximum non-directory entries in a `.pnk` archive.
pub const MAX_ENTRIES: usize = 4096;
/// Maximum UTF-8 byte length of any archive entry path.
pub const MAX_PATH_BYTES: usize = 512;

/// Recognized top-level module names in a `.pnk` archive.
pub const KNOWN_MODULES: [&str; 10] = [
    "profile", "shaders", "seeds", "display", "presets", "ux", "content", "compat", "mods", "readers",
];

/// Lowercase hex SHA-256 digest of a byte slice.
pub fn sha256_hex(bytes: &[u8]) -> String {
    hex::encode(Sha256::digest(bytes))
}

/// Raw 32-byte SHA-256 digest of a byte slice.
pub fn sha256_bytes(bytes: &[u8]) -> [u8; 32] {
    Sha256::digest(bytes).into()
}

/// Maps an archive file path (other than `kit.toml`, `kit.sig`, and `kit.cert`) to its owning module name.
/// The `compat` module is `compat.toml` and the fix table's folder (`compat/`, see [`is_compat_file`]).
pub fn module_for_path(path: &str) -> Option<&'static str> {
    if path == "compat.toml" {
        return Some("compat");
    }
    let (head, rest) = path.split_once('/')?;
    if rest.is_empty() {
        return None;
    }
    if head == "compat" {
        return is_compat_file(rest).then_some("compat");
    }
    KNOWN_MODULES.iter().copied().find(|&m| m != "compat" && m == head)
}

/// A file of the fix table's folder `compat/`: the table `compat.tsv`, or a SPIR-V module its `spv_replace` rows name
/// (`<name>.spv`, the name of ASCII letters, digits, `.`, `_` and `-`, as the core's reader takes them). Nothing else,
/// and no subfolder: the core looks for the modules beside the table.
pub fn is_compat_file(name: &str) -> bool {
    if name == "compat.tsv" {
        return true;
    }
    name.strip_suffix(".spv")
        .is_some_and(|stem| !stem.is_empty() && stem.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b)))
}

/// Validates a `.pnk` archive entry path (forbids traversal, backslashes, leading slashes, control chars).
pub fn is_valid_entry_path(path: &str, allow_dir_slash: bool) -> bool {
    if path.is_empty() || path.len() > MAX_PATH_BYTES {
        return false;
    }
    if path.contains('\\') || path.starts_with('/') {
        return false;
    }
    if path.bytes().any(|b| b < 0x20 || b == 0x7F) {
        return false;
    }
    let trimmed = if allow_dir_slash {
        path.strip_suffix('/').unwrap_or(path)
    } else {
        path
    };
    if trimmed.is_empty() {
        return false;
    }
    trimmed
        .split('/')
        .all(|seg| !seg.is_empty() && seg != "." && seg != "..")
}

/// Computes the canonical SHA-256 hex digest of a sorted `(path, bytes)` list for one module.
pub fn canonical_module_digest(sorted_files: &[(&str, &[u8])]) -> String {
    let mut manifest = Vec::new();
    for &(path, bytes) in sorted_files {
        let digest = sha256_hex(bytes);
        manifest.extend_from_slice(digest.as_bytes());
        manifest.extend_from_slice(b"  ");
        manifest.extend_from_slice(path.as_bytes());
        manifest.push(b'\n');
    }
    sha256_hex(&manifest)
}

/// Computes canonical per-module SHA-256 digests from unsorted `(path, bytes)` kit entries.
pub fn canonical_tree_digest(files: &[(&str, &[u8])]) -> Result<BTreeMap<String, String>, PnkError> {
    let mut grouped: BTreeMap<String, Vec<(&str, &[u8])>> = BTreeMap::new();
    for &(path, bytes) in files {
        if !is_valid_entry_path(path, false) {
            return Err(PnkError::new("path", format!("invalid entry path {path:?}")));
        }
        validate_zero_game_data(path)?;
        if path == "kit.toml" || path == "kit.sig" || path == "kit.cert" {
            continue;
        }
        let module = module_for_path(path)
            .ok_or_else(|| PnkError::new("path", format!("{path:?} does not belong to a recognized .pnk module")))?;
        grouped.entry(module.to_string()).or_default().push((path, bytes));
    }
    let mut digests = BTreeMap::new();
    for (module, mut mod_files) in grouped {
        mod_files.sort_by(|(a, _), (b, _)| a.as_bytes().cmp(b.as_bytes()));
        digests.insert(module, canonical_module_digest(&mod_files));
    }
    Ok(digests)
}

/// Unpacked and structurally validated `.pnk` container.
#[derive(Debug, Clone)]
pub struct PnkContainer {
    pub entries: BTreeMap<String, Vec<u8>>,
}

impl PnkContainer {
    /// Raw bytes of `kit.toml`.
    pub fn kit_toml(&self) -> &[u8] {
        self.entries
            .get("kit.toml")
            .map(Vec::as_slice)
            .expect("validated container always has kit.toml")
    }

    /// Raw bytes of `kit.sig`, if present.
    pub fn kit_sig(&self) -> Option<&[u8]> {
        self.entries.get("kit.sig").map(Vec::as_slice)
    }

    /// Raw bytes of `kit.cert`, if present.
    pub fn kit_cert(&self) -> Option<&[u8]> {
        self.entries.get("kit.cert").map(Vec::as_slice)
    }

    /// Raw bytes of `compat.toml`, if present.
    pub fn compat_toml(&self) -> Option<&[u8]> {
        self.entries.get("compat.toml").map(Vec::as_slice)
    }

    /// Returns an entry by exact archive path.
    pub fn get(&self, path: &str) -> Option<&[u8]> {
        self.entries.get(path).map(Vec::as_slice)
    }

    /// Maps each module present in the archive to its canonical SHA-256 digest.
    pub fn module_digests(&self) -> Result<BTreeMap<String, String>, PnkError> {
        let mut grouped: BTreeMap<String, Vec<(&str, &[u8])>> = BTreeMap::new();
        for (path, bytes) in &self.entries {
            if path == "kit.toml" || path == "kit.sig" || path == "kit.cert" {
                continue;
            }
            let module = module_for_path(path).ok_or_else(|| {
                PnkError::new("path", format!("{path:?} does not belong to a recognized .pnk module"))
            })?;
            grouped
                .entry(module.to_string())
                .or_default()
                .push((path.as_str(), bytes.as_slice()));
        }
        let mut digests = BTreeMap::new();
        for (module, mut files) in grouped {
            files.sort_by(|(a, _), (b, _)| a.as_bytes().cmp(b.as_bytes()));
            digests.insert(module, canonical_module_digest(&files));
        }
        Ok(digests)
    }
}

#[derive(Debug, Clone)]
struct CdEntry {
    name: String,
    method: u16,
    flags: u16,
    ver_needed: u16,
    crc32: u32,
    comp_size: u32,
    uncomp_size: u32,
    local_offset: u32,
}

fn le_u16(b: &[u8], off: usize) -> Result<u16, PnkError> {
    b.get(off..off + 2)
        .and_then(|s| s.try_into().ok())
        .map(u16::from_le_bytes)
        .ok_or_else(|| PnkError::new("zip", "truncated u16 in ZIP header"))
}

fn le_u32(b: &[u8], off: usize) -> Result<u32, PnkError> {
    b.get(off..off + 4)
        .and_then(|s| s.try_into().ok())
        .map(u32::from_le_bytes)
        .ok_or_else(|| PnkError::new("zip", "truncated u32 in ZIP header"))
}

fn find_eocd(data: &[u8]) -> Result<usize, PnkError> {
    if data.len() < 22 {
        return Err(PnkError::new("zip", "file smaller than ZIP end-of-central-directory"));
    }
    let min_off = data.len().saturating_sub(22 + 0xFFFF);
    for pos in (min_off..=data.len() - 22).rev() {
        if &data[pos..pos + 4] == b"PK\x05\x06" {
            let comment_len = u16::from_le_bytes([data[pos + 20], data[pos + 21]]) as usize;
            if pos + 22 + comment_len == data.len() {
                return Ok(pos);
            }
        }
    }
    Err(PnkError::new(
        "zip",
        "missing or malformed ZIP end-of-central-directory",
    ))
}

fn parse_central_directory(data: &[u8]) -> Result<Vec<CdEntry>, PnkError> {
    let eocd = find_eocd(data)?;
    let disk = le_u16(data, eocd + 4)?;
    let cd_disk = le_u16(data, eocd + 6)?;
    let disk_entries = le_u16(data, eocd + 8)?;
    let total_entries = le_u16(data, eocd + 10)?;
    if disk != 0 || cd_disk != 0 || disk_entries != total_entries {
        return Err(PnkError::new("zip", "multi-disk ZIP archives are not supported"));
    }
    let cd_size = le_u32(data, eocd + 12)? as usize;
    let cd_offset = le_u32(data, eocd + 16)? as usize;
    let cd_end = cd_offset
        .checked_add(cd_size)
        .ok_or_else(|| PnkError::new("zip", "central directory overflow"))?;
    if cd_end > eocd {
        return Err(PnkError::new("zip", "central directory extends past EOCD"));
    }

    let mut out = Vec::with_capacity(total_entries as usize);
    let mut pos = cd_offset;
    for _ in 0..total_entries {
        if pos + 46 > cd_end || &data[pos..pos + 4] != b"PK\x01\x02" {
            return Err(PnkError::new("zip", "invalid central directory file header"));
        }
        let ver_needed = le_u16(data, pos + 6)?;
        let flags = le_u16(data, pos + 8)?;
        let method = le_u16(data, pos + 10)?;
        let crc32 = le_u32(data, pos + 16)?;
        let comp_size = le_u32(data, pos + 20)?;
        let uncomp_size = le_u32(data, pos + 24)?;
        let name_len = le_u16(data, pos + 28)? as usize;
        let extra_len = le_u16(data, pos + 30)? as usize;
        let comment_len = le_u16(data, pos + 32)? as usize;
        let disk_start = le_u16(data, pos + 34)?;
        let local_offset = le_u32(data, pos + 42)?;
        if disk_start != 0 {
            return Err(PnkError::new("zip", "multi-disk central directory entry refused"));
        }
        let name_start = pos + 46;
        let next_pos = name_start
            .checked_add(name_len)
            .and_then(|v| v.checked_add(extra_len))
            .and_then(|v| v.checked_add(comment_len))
            .ok_or_else(|| PnkError::new("zip", "central directory record overflow"))?;
        if next_pos > cd_end {
            return Err(PnkError::new("zip", "truncated central directory record"));
        }
        let name = std::str::from_utf8(&data[name_start..name_start + name_len])
            .map_err(|_| PnkError::new("path", "entry name is not valid UTF-8"))?
            .to_string();
        out.push(CdEntry {
            name,
            method,
            flags,
            ver_needed,
            crc32,
            comp_size,
            uncomp_size,
            local_offset,
        });
        pos = next_pos;
    }
    if pos != cd_end {
        return Err(PnkError::new("zip", "central directory length mismatch"));
    }
    Ok(out)
}

/// A shader table: a `.tsv` of the `shaders` module, which may be larger than a manifest (MAX_TABLE_BYTES).
pub fn is_shader_table(path: &str) -> bool {
    path.starts_with("shaders/") && path.ends_with(".tsv")
}

fn is_manifest_or_tsv(path: &str) -> bool {
    path == "kit.sig" || path == "kit.cert" || path.ends_with(".toml") || path.ends_with(".tsv")
}

fn read_checked_entry(
    data: &[u8],
    cd_end_limit: usize,
    entry: &CdEntry,
    occupied: &mut Vec<(usize, usize)>,
    total_unpacked: &mut usize,
) -> Result<Vec<u8>, PnkError> {
    if entry.ver_needed > 63 {
        return Err(PnkError::new(
            "zip",
            format!("{}: ZIP version {} > 63 unsupported", entry.name, entry.ver_needed),
        ));
    }
    if (entry.flags & 0x01) != 0 || (entry.flags & 0x20) != 0 || (entry.flags & 0x40) != 0 {
        return Err(PnkError::new(
            "zip",
            format!("{}: encrypted or patched entries are forbidden", entry.name),
        ));
    }
    if entry.method != 0 && entry.method != 8 {
        return Err(PnkError::new(
            "zip",
            format!("{}: unsupported compression method {}", entry.name, entry.method),
        ));
    }
    if entry.method == 0 && entry.comp_size != entry.uncomp_size {
        return Err(PnkError::new(
            "zip",
            format!("{}: stored entry size mismatch", entry.name),
        ));
    }
    let single_limit = if is_shader_table(&entry.name) {
        MAX_TABLE_BYTES
    } else if is_manifest_or_tsv(&entry.name) {
        MAX_MANIFEST_BYTES
    } else {
        MAX_UNPACKED_BYTES
    };
    let remaining = MAX_UNPACKED_BYTES.saturating_sub(*total_unpacked);
    let limit = single_limit.min(remaining);
    if (entry.uncomp_size as usize) > limit {
        return Err(PnkError::new(
            "size",
            format!("{}: exceeds unpacked limit of {} bytes", entry.name, limit),
        ));
    }

    let lfh = entry.local_offset as usize;
    let lfh_hdr_end = lfh
        .checked_add(30)
        .ok_or_else(|| PnkError::new("zip", "local header overflow"))?;
    if lfh_hdr_end > cd_end_limit || &data[lfh..lfh + 4] != b"PK\x03\x04" {
        return Err(PnkError::new(
            "zip",
            format!("{}: invalid local file header", entry.name),
        ));
    }
    let lfh_ver_needed = le_u16(data, lfh + 4)?;
    let lfh_flags = le_u16(data, lfh + 6)?;
    let lfh_method = le_u16(data, lfh + 8)?;
    let lfh_name_len = le_u16(data, lfh + 26)? as usize;
    let lfh_extra_len = le_u16(data, lfh + 28)? as usize;
    if lfh_ver_needed > 63 {
        return Err(PnkError::new(
            "zip",
            format!(
                "{}: local header ZIP version {} > 63 unsupported",
                entry.name, lfh_ver_needed
            ),
        ));
    }
    if lfh_method != entry.method || (lfh_flags & 0x01) != 0 || (lfh_flags & 0x20) != 0 || (lfh_flags & 0x40) != 0 {
        return Err(PnkError::new(
            "zip",
            format!("{}: local header flags/method mismatch", entry.name),
        ));
    }
    let lfh_name_end = lfh_hdr_end
        .checked_add(lfh_name_len)
        .ok_or_else(|| PnkError::new("zip", "local header filename overflow"))?;
    if lfh_name_end > cd_end_limit {
        return Err(PnkError::new(
            "zip",
            format!("{}: local header filename extends past data area", entry.name),
        ));
    }
    if &data[lfh_hdr_end..lfh_name_end] != entry.name.as_bytes() {
        return Err(PnkError::new(
            "zip",
            format!("{}: local header filename differs from central directory", entry.name),
        ));
    }
    let payload_start = lfh_name_end
        .checked_add(lfh_extra_len)
        .ok_or_else(|| PnkError::new("zip", "local header overflow"))?;
    let payload_end = payload_start
        .checked_add(entry.comp_size as usize)
        .ok_or_else(|| PnkError::new("zip", "payload range overflow"))?;
    if payload_end > cd_end_limit {
        return Err(PnkError::new(
            "zip",
            format!("{}: payload extends past end of data area", entry.name),
        ));
    }
    for &(s, e) in occupied.iter() {
        if lfh < e && s < payload_end {
            return Err(PnkError::new(
                "zip",
                format!("{}: overlapping ZIP entry byte range", entry.name),
            ));
        }
    }
    occupied.push((lfh, payload_end));

    let raw = &data[payload_start..payload_end];
    let unpacked = if entry.method == 0 {
        raw.to_vec()
    } else {
        decompress_to_vec_with_limit(raw, limit)
            .map_err(|e| PnkError::new("zip", format!("{}: deflate decompression failed: {:?}", entry.name, e)))?
    };
    if unpacked.len() != entry.uncomp_size as usize {
        return Err(PnkError::new(
            "zip",
            format!("{}: unpacked size differs from central directory", entry.name),
        ));
    }
    let mut crc = Crc32::new();
    crc.update(&unpacked);
    if crc.finalize() != entry.crc32 {
        return Err(PnkError::new("zip", format!("{}: CRC-32 mismatch", entry.name)));
    }
    *total_unpacked = total_unpacked
        .checked_add(unpacked.len())
        .ok_or_else(|| PnkError::new("size", "unpacked size overflow"))?;
    if *total_unpacked > MAX_UNPACKED_BYTES {
        return Err(PnkError::new(
            "size",
            format!("archive unpacked size exceeds {} bytes", MAX_UNPACKED_BYTES),
        ));
    }
    Ok(unpacked)
}

/// Opens and validates an untrusted `.pnk` ZIP archive in memory.
pub fn open_container(data: &[u8]) -> Result<PnkContainer, PnkError> {
    if data.len() > MAX_ARCHIVE_BYTES {
        return Err(PnkError::new(
            "size",
            format!("archive exceeds {} bytes", MAX_ARCHIVE_BYTES),
        ));
    }
    if !data.starts_with(b"PK\x03\x04") {
        return Err(PnkError::new(
            "zip",
            "archive must begin with local file header for kit.toml at offset 0",
        ));
    }
    let cd_entries = parse_central_directory(data)?;
    if cd_entries.is_empty() {
        return Err(PnkError::new("zip", "archive is empty"));
    }
    let first = &cd_entries[0];
    if first.name != "kit.toml" {
        return Err(PnkError::new("zip", "kit.toml must be the first ZIP entry"));
    }
    if first.local_offset != 0 {
        return Err(PnkError::new("zip", "kit.toml local header must start at offset 0"));
    }
    if first.method != 0 || (first.flags & 1) != 0 {
        return Err(PnkError::new(
            "zip",
            "kit.toml must be stored uncompressed (method 0) and unencrypted",
        ));
    }

    let sig_pos = cd_entries.iter().position(|e| e.name == "kit.sig");
    if let Some(pos) = sig_pos {
        if pos != 1 {
            return Err(PnkError::new(
                "zip",
                "kit.sig must be the second ZIP entry when present",
            ));
        }
        let sig_entry = &cd_entries[1];
        if sig_entry.method != 0 || (sig_entry.flags & 1) != 0 {
            return Err(PnkError::new(
                "zip",
                "kit.sig must be stored uncompressed (method 0) and unencrypted",
            ));
        }
    }

    if let Some(cert_pos) = cd_entries.iter().position(|e| e.name == "kit.cert") {
        if sig_pos != Some(1) {
            return Err(PnkError::new(
                "zip",
                "kit.cert requires kit.sig to be present as the second ZIP entry",
            ));
        }
        if cert_pos != 2 {
            return Err(PnkError::new(
                "zip",
                "kit.cert must be the third ZIP entry immediately following kit.sig",
            ));
        }
        let cert_entry = &cd_entries[2];
        if cert_entry.method != 0 || (cert_entry.flags & 1) != 0 {
            return Err(PnkError::new(
                "zip",
                "kit.cert must be stored uncompressed (method 0) and unencrypted",
            ));
        }
    }

    let eocd = find_eocd(data)?;
    let cd_offset = le_u32(data, eocd + 16)? as usize;

    let mut entries = BTreeMap::new();
    let mut seen_dirs = HashSet::new();
    let mut occupied = Vec::with_capacity(cd_entries.len());
    let mut total_unpacked = 0usize;
    let mut file_count = 0usize;

    for e in &cd_entries {
        if e.name.ends_with('/') {
            if !is_valid_entry_path(&e.name, true) {
                return Err(PnkError::new("path", format!("invalid directory path {:?}", e.name)));
            }
            if e.comp_size != 0 || e.uncomp_size != 0 {
                return Err(PnkError::new(
                    "zip",
                    format!("directory entry {:?} must have zero size", e.name),
                ));
            }
            if !seen_dirs.insert(e.name.clone()) {
                return Err(PnkError::new("zip", format!("duplicate directory entry {:?}", e.name)));
            }
            continue;
        }
        if !is_valid_entry_path(&e.name, false) {
            return Err(PnkError::new("path", format!("invalid entry path {:?}", e.name)));
        }
        validate_zero_game_data(&e.name)?;
        file_count += 1;
        if file_count > MAX_ENTRIES {
            return Err(PnkError::new(
                "size",
                format!("archive exceeds {} entries", MAX_ENTRIES),
            ));
        }
        if entries.contains_key(&e.name) {
            return Err(PnkError::new("zip", format!("duplicate entry {:?}", e.name)));
        }
        if e.name == "kit.sig" {
            let expected_sig_offset = occupied
                .first()
                .map(|&(_, end)| end)
                .ok_or_else(|| PnkError::new("zip", "kit.toml must precede kit.sig"))?;
            if (e.local_offset as usize) != expected_sig_offset {
                return Err(PnkError::new(
                    "zip",
                    format!(
                        "kit.sig local offset {} must immediately follow kit.toml end {}",
                        e.local_offset, expected_sig_offset
                    ),
                ));
            }
        }
        if e.name == "kit.cert" {
            let expected_cert_offset = occupied
                .get(1)
                .map(|&(_, end)| end)
                .ok_or_else(|| PnkError::new("zip", "kit.sig must precede kit.cert"))?;
            if (e.local_offset as usize) != expected_cert_offset {
                return Err(PnkError::new(
                    "zip",
                    format!(
                        "kit.cert local offset {} must immediately follow kit.sig end {}",
                        e.local_offset, expected_cert_offset
                    ),
                ));
            }
        }
        let bytes = read_checked_entry(data, cd_offset, e, &mut occupied, &mut total_unpacked)?;
        entries.insert(e.name.clone(), bytes);
    }

    Ok(PnkContainer { entries })
}

/// Builds a valid `.pnk` ZIP archive with `kit.toml` stored at offset 0 (method 0), optional `kit.sig` second
/// (method 0), optional `kit.cert` third (method 0, requires `kit.sig`), and remaining entries stored/deflated cleanly.
/// Rejects invalid entry paths and forbidden game/key payloads.
pub fn build_pnk_zip_with_cert(
    kit_toml: &[u8],
    kit_sig: Option<&[u8]>,
    kit_cert: Option<&[u8]>,
    payload_entries: &[(&str, &[u8], bool)],
) -> Result<Vec<u8>, PnkError> {
    if kit_cert.is_some() && kit_sig.is_none() {
        return Err(PnkError::new("zip", "kit.cert requires kit.sig"));
    }
    for &(name, _, _) in payload_entries {
        if !is_valid_entry_path(name, false) {
            return Err(PnkError::new("path", format!("invalid entry path {name:?}")));
        }
        if name == "kit.toml" || name == "kit.sig" || name == "kit.cert" {
            return Err(PnkError::new(
                "zip",
                format!("{name:?} cannot be passed in payload_entries"),
            ));
        }
        validate_zero_game_data(name)?;
    }

    let mut archive = Vec::new();
    struct Rec {
        name: String,
        method: u16,
        crc: u32,
        comp: u32,
        uncomp: u32,
        offset: u32,
    }
    let mut recs = Vec::new();

    let mut write_entry = |name: &str, raw: &[u8], deflate: bool| {
        let offset = archive.len() as u32;
        let mut crc_h = Crc32::new();
        crc_h.update(raw);
        let crc = crc_h.finalize();
        let (method, data) = if deflate {
            (8u16, compress_to_vec(raw, 6))
        } else {
            (0u16, raw.to_vec())
        };
        let comp = data.len() as u32;
        let uncomp = raw.len() as u32;
        let name_b = name.as_bytes();
        // Local file header
        archive.extend_from_slice(b"PK\x03\x04");
        archive.extend_from_slice(&20u16.to_le_bytes()); // version needed
        archive.extend_from_slice(&0u16.to_le_bytes()); // flags
        archive.extend_from_slice(&method.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes()); // time
        archive.extend_from_slice(&0u16.to_le_bytes()); // date
        archive.extend_from_slice(&crc.to_le_bytes());
        archive.extend_from_slice(&comp.to_le_bytes());
        archive.extend_from_slice(&uncomp.to_le_bytes());
        archive.extend_from_slice(&(name_b.len() as u16).to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes()); // extra len
        archive.extend_from_slice(name_b);
        archive.extend_from_slice(&data);
        recs.push(Rec {
            name: name.to_string(),
            method,
            crc,
            comp,
            uncomp,
            offset,
        });
    };

    write_entry("kit.toml", kit_toml, false);
    if let Some(sig) = kit_sig {
        write_entry("kit.sig", sig, false);
    }
    if let Some(cert) = kit_cert {
        write_entry("kit.cert", cert, false);
    }
    for &(name, raw, deflate) in payload_entries {
        write_entry(name, raw, deflate);
    }

    let cd_offset = archive.len() as u32;
    for r in &recs {
        let name_b = r.name.as_bytes();
        archive.extend_from_slice(b"PK\x01\x02");
        archive.extend_from_slice(&20u16.to_le_bytes()); // version made by
        archive.extend_from_slice(&20u16.to_le_bytes()); // version needed
        archive.extend_from_slice(&0u16.to_le_bytes()); // flags
        archive.extend_from_slice(&r.method.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&r.crc.to_le_bytes());
        archive.extend_from_slice(&r.comp.to_le_bytes());
        archive.extend_from_slice(&r.uncomp.to_le_bytes());
        archive.extend_from_slice(&(name_b.len() as u16).to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&0u32.to_le_bytes());
        archive.extend_from_slice(&r.offset.to_le_bytes());
        archive.extend_from_slice(name_b);
    }
    let cd_size = (archive.len() as u32) - cd_offset;
    let count = recs.len() as u16;
    archive.extend_from_slice(b"PK\x05\x06");
    archive.extend_from_slice(&0u16.to_le_bytes());
    archive.extend_from_slice(&0u16.to_le_bytes());
    archive.extend_from_slice(&count.to_le_bytes());
    archive.extend_from_slice(&count.to_le_bytes());
    archive.extend_from_slice(&cd_size.to_le_bytes());
    archive.extend_from_slice(&cd_offset.to_le_bytes());
    archive.extend_from_slice(&0u16.to_le_bytes());
    Ok(archive)
}

/// Builds a valid `.pnk` ZIP archive with `kit.toml` stored at offset 0 (method 0), optional `kit.sig` second (method 0),
/// and remaining entries stored/deflated cleanly. Rejects invalid entry paths and forbidden game/key payloads.
pub fn build_pnk_zip(
    kit_toml: &[u8],
    kit_sig: Option<&[u8]>,
    payload_entries: &[(&str, &[u8], bool)],
) -> Result<Vec<u8>, PnkError> {
    build_pnk_zip_with_cert(kit_toml, kit_sig, None, payload_entries)
}

/// Writes a `.pnk` archive with `kit.toml`, optional `kit.sig`, optional `kit.cert`, optional `compat.toml`,
/// and deflated payload files.
pub fn write_container_with_cert(
    kit_toml: &[u8],
    kit_sig: Option<&[u8]>,
    kit_cert: Option<&[u8]>,
    compat_toml: Option<&[u8]>,
    payload_entries: &[(&str, &[u8])],
) -> Result<Vec<u8>, PnkError> {
    let mut all = Vec::with_capacity(payload_entries.len() + usize::from(compat_toml.is_some()));
    if let Some(compat) = compat_toml {
        all.push(("compat.toml", compat, true));
    }
    for &(path, bytes) in payload_entries {
        all.push((path, bytes, true));
    }
    build_pnk_zip_with_cert(kit_toml, kit_sig, kit_cert, &all)
}

/// Writes a `.pnk` archive with `kit.toml`, optional `kit.sig`, optional `compat.toml`, and deflated payload files.
pub fn write_container(
    kit_toml: &[u8],
    kit_sig: Option<&[u8]>,
    compat_toml: Option<&[u8]>,
    payload_entries: &[(&str, &[u8])],
) -> Result<Vec<u8>, PnkError> {
    write_container_with_cert(kit_toml, kit_sig, None, compat_toml, payload_entries)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_shader_table_may_pass_the_manifest_limit_and_nothing_else_may() {
        let big = vec![b'a'; MAX_MANIFEST_BYTES + 1];
        let kit = b"format = \"pnk/1\"\n";
        let ok = build_pnk_zip(kit, None, &[("shaders/base/shader_map.tsv", big.as_slice(), true)]).unwrap();
        assert!(open_container(&ok).is_ok());
        for path in ["profile/game.tsv", "shaders/base/notes.toml", "profile/shader_map.tsv"] {
            let bad = build_pnk_zip(kit, None, &[(path, big.as_slice(), true)]).unwrap();
            assert!(open_container(&bad).is_err(), "{path}");
        }
        let too_big = vec![b'a'; MAX_TABLE_BYTES + 1];
        let bad = build_pnk_zip(kit, None, &[("shaders/base/shader_map.tsv", too_big.as_slice(), true)]).unwrap();
        assert!(open_container(&bad).is_err());
        assert!(is_shader_table("shaders/builds/abc/pso_pairs.tsv") && !is_shader_table("shaders.tsv"));
    }

    #[test]
    fn compat_folder_holds_the_fix_table_and_its_modules_only() {
        assert_eq!(module_for_path("compat.toml"), Some("compat"));
        assert_eq!(module_for_path("compat/compat.tsv"), Some("compat"));
        assert_eq!(module_for_path("compat/noise-fix_1.spv"), Some("compat"));
        for path in [
            "compat/notes.txt",
            "compat/a/b.spv",
            "compat/.spv",
            "compat/x y.spv",
            "compat/compat.tsv/x",
            "compat/",
        ] {
            assert_eq!(module_for_path(path), None, "{path}");
        }
        assert_eq!(module_for_path("profile/game.tsv"), Some("profile"));
    }

    fn build_raw_zip_for_test(entries: &[(&str, &[u8], bool)]) -> Vec<u8> {
        let mut archive = Vec::new();
        let mut recs = Vec::new();
        for &(name, raw, deflate) in entries {
            let offset = archive.len() as u32;
            let mut crc_h = Crc32::new();
            crc_h.update(raw);
            let crc = crc_h.finalize();
            let (method, data) = if deflate {
                (8u16, compress_to_vec(raw, 6))
            } else {
                (0u16, raw.to_vec())
            };
            let comp = data.len() as u32;
            let uncomp = raw.len() as u32;
            let name_b = name.as_bytes();
            archive.extend_from_slice(b"PK\x03\x04");
            archive.extend_from_slice(&20u16.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&method.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&crc.to_le_bytes());
            archive.extend_from_slice(&comp.to_le_bytes());
            archive.extend_from_slice(&uncomp.to_le_bytes());
            archive.extend_from_slice(&(name_b.len() as u16).to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(name_b);
            archive.extend_from_slice(&data);
            recs.push((name, method, crc, comp, uncomp, offset));
        }
        let cd_offset = archive.len() as u32;
        for (name, method, crc, comp, uncomp, offset) in &recs {
            let name_b = name.as_bytes();
            archive.extend_from_slice(b"PK\x01\x02");
            archive.extend_from_slice(&20u16.to_le_bytes());
            archive.extend_from_slice(&20u16.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&method.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&crc.to_le_bytes());
            archive.extend_from_slice(&comp.to_le_bytes());
            archive.extend_from_slice(&uncomp.to_le_bytes());
            archive.extend_from_slice(&(name_b.len() as u16).to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&0u16.to_le_bytes());
            archive.extend_from_slice(&0u32.to_le_bytes());
            archive.extend_from_slice(&offset.to_le_bytes());
            archive.extend_from_slice(name_b);
        }
        let cd_size = (archive.len() as u32) - cd_offset;
        let count = recs.len() as u16;
        archive.extend_from_slice(b"PK\x05\x06");
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive.extend_from_slice(&count.to_le_bytes());
        archive.extend_from_slice(&count.to_le_bytes());
        archive.extend_from_slice(&cd_size.to_le_bytes());
        archive.extend_from_slice(&cd_offset.to_le_bytes());
        archive.extend_from_slice(&0u16.to_le_bytes());
        archive
    }

    #[test]
    fn kit_cert_container_ordering_offsets_and_digest_exclusion() {
        let kit_toml = b"format = \"pnk/1\"\n";
        let kit_sig = b"# mncf-signature: ed25519 0123456789abcdef AAAA\n";
        let kit_cert = b"format = \"pnk-cert/1\"\n";
        let payload = [("profile/runtime.toml", b"format = \"pnk-runtime/1\"\n".as_slice(), true)];

        // Valid archive with kit.toml -> kit.sig -> kit.cert
        let archive = build_pnk_zip_with_cert(kit_toml, Some(kit_sig), Some(kit_cert), &payload).unwrap();
        let opened = open_container(&archive).unwrap();
        assert_eq!(opened.kit_sig(), Some(kit_sig.as_slice()));
        assert_eq!(opened.kit_cert(), Some(kit_cert.as_slice()));

        // kit.cert is excluded from module_digests() and canonical_tree_digest()
        let tree = canonical_tree_digest(&[
            ("kit.toml", kit_toml),
            ("kit.sig", kit_sig),
            ("kit.cert", kit_cert),
            ("profile/runtime.toml", payload[0].1),
        ])
        .unwrap();
        assert_eq!(opened.module_digests().unwrap(), tree);

        // Writer rejects kit.cert without kit.sig
        let err_no_sig = build_pnk_zip_with_cert(kit_toml, None, Some(kit_cert), &payload).unwrap_err();
        assert_eq!(err_no_sig.code, "zip");

        // Reader rejects kit.cert without kit.sig (e.g. if placed at index 1)
        let bad_order = build_raw_zip_for_test(&[("kit.toml", kit_toml, false), ("kit.cert", kit_cert, false)]);
        assert_eq!(open_container(&bad_order).unwrap_err().code, "zip");

        // Reader rejects kit.cert if placed after payload (wrong index)
        let bad_pos = build_raw_zip_for_test(&[
            ("kit.toml", kit_toml, false),
            ("kit.sig", kit_sig, false),
            ("profile/runtime.toml", payload[0].1, true),
            ("kit.cert", kit_cert, false),
        ]);
        assert_eq!(open_container(&bad_pos).unwrap_err().code, "zip");

        // Reader rejects deflated kit.cert
        let bad_deflate = build_raw_zip_for_test(&[
            ("kit.toml", kit_toml, false),
            ("kit.sig", kit_sig, false),
            ("kit.cert", kit_cert, true),
        ]);
        assert_eq!(open_container(&bad_deflate).unwrap_err().code, "zip");

        // Reader rejects non-contiguous local_offset for kit.cert (gap between kit.sig and kit.cert)
        let mut gapped = archive.clone();
        let eocd = find_eocd(&gapped).unwrap();
        let cd_off = le_u32(&gapped, eocd + 16).unwrap() as usize;
        let mut pos = cd_off;
        for _ in 0..2 {
            let nl = le_u16(&gapped, pos + 28).unwrap() as usize;
            let el = le_u16(&gapped, pos + 30).unwrap() as usize;
            let cl = le_u16(&gapped, pos + 32).unwrap() as usize;
            pos += 46 + nl + el + cl;
        }
        let orig_off = le_u32(&gapped, pos + 42).unwrap();
        gapped[pos + 42..pos + 46].copy_from_slice(&(orig_off + 1).to_le_bytes());
        assert_eq!(open_container(&gapped).unwrap_err().code, "zip");
    }
}
