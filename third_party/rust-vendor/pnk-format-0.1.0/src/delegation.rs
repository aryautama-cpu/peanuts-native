// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! Two-level PKI primitives: offline root master keys, `delegations.toml` (`pnk-delegations/1`),
//! `revocations.toml` (`pnk-revocations/1`), inline `kit.cert` (`pnk-cert/1`), and `# mncf-signature:` TOML trailers.

use std::collections::{HashMap, HashSet};

use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use toml::Value;

use crate::container::sha256_bytes;
use crate::error::PnkError;
use crate::manifest::{TomlTable, decode_strict_utf8_lf, is_hex, opt_str, opt_str_list, parse_strict_toml, req_str};
use crate::trust::{SIG_PREFIX, format_signature_line, key_id_hex, verify_sig_lines};

/// Authorized role for a delegated signing key.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DelegationRole {
    OfficialCatalog,
    TrustedCi,
    Maintainer,
}

impl DelegationRole {
    /// Parses a delegation role string (`official_catalog`, `trusted_ci`, `maintainer`).
    pub fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "official_catalog" => Self::OfficialCatalog,
            "trusted_ci" => Self::TrustedCi,
            "maintainer" => Self::Maintainer,
            _ => return None,
        })
    }

    /// Canonical snake_case role name.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::OfficialCatalog => "official_catalog",
            Self::TrustedCi => "trusted_ci",
            Self::Maintainer => "maintainer",
        }
    }
}

/// One delegated signing key entry in `delegations.toml` (`pnk-delegations/1`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DelegationEntry {
    pub key_id: String,
    pub pubkey: [u8; 32],
    pub role: DelegationRole,
    pub scope_title_ids: Vec<String>,
    pub valid_from: Option<String>,
    pub expires_at: Option<String>,
    pub note: Option<String>,
}

/// Signed `delegations.toml` (`pnk-delegations/1`) document.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DelegationsDoc {
    pub entries: Vec<DelegationEntry>,
    pub signed_by_root_key_ids: Vec<String>,
    /// Monotonic document serial for rollback protection; `0` when the field is absent.
    pub serial: u64,
}

/// One revoked key record in `revocations.toml` (`pnk-revocations/1`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RevocationEntry {
    pub key_id: String,
    pub revoked_on: Option<String>,
    pub reason: Option<String>,
}

/// Signed `revocations.toml` (`pnk-revocations/1`) document.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RevocationsDoc {
    pub entries: Vec<RevocationEntry>,
    pub signed_by_root_key_ids: Vec<String>,
    /// Monotonic document serial for rollback protection; `0` when the field is absent.
    pub serial: u64,
}

impl RevocationsDoc {
    /// Collects all revoked 16-char lower-case hex key IDs into a `HashSet`.
    pub fn key_id_set(&self) -> HashSet<String> {
        self.entries.iter().map(|e| e.key_id.clone()).collect()
    }
}

/// Inline single-key delegation certificate (`kit.cert`, `pnk-cert/1`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KitCert {
    pub delegated_pubkey: [u8; 32],
    pub delegated_key_id: String,
    pub role: DelegationRole,
    pub scope_title_ids: Vec<String>,
    pub valid_from: Option<String>,
    pub expires_at: Option<String>,
    pub signed_by_root_key_id: String,
}

/// Validates a strict `YYYY-MM-DD` UTC calendar date string.
pub fn is_valid_utc_date(s: &str) -> bool {
    let b = s.as_bytes();
    if b.len() != 10 || b[4] != b'-' || b[7] != b'-' {
        return false;
    }
    let digits_ok = b[..4]
        .iter()
        .chain(&b[5..7])
        .chain(&b[8..10])
        .all(|c| c.is_ascii_digit());
    if !digits_ok {
        return false;
    }
    let Ok(year) = s[0..4].parse::<u32>() else {
        return false;
    };
    let Ok(month) = s[5..7].parse::<u32>() else {
        return false;
    };
    let Ok(day) = s[8..10].parse::<u32>() else {
        return false;
    };
    if year == 0 || !(1..=12).contains(&month) {
        return false;
    }
    let is_leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
    let max_day = match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            if is_leap {
                29
            } else {
                28
            }
        }
        _ => return false,
    };
    (1..=max_day).contains(&day)
}

/// Parses an Ed25519 public key encoded as 64 hex digits or 32-byte base64 and validates it on the curve.
pub fn parse_ed25519_pubkey(raw: &str, scope: &str) -> Result<[u8; 32], PnkError> {
    let bytes: [u8; 32] = if is_hex(raw, 64, 64, false) {
        let decoded = hex::decode(raw)
            .map_err(|e| PnkError::new(format!("schema:{scope}"), format!("{scope}: invalid hex pubkey: {e}")))?;
        decoded
            .try_into()
            .map_err(|_| PnkError::new(format!("schema:{scope}"), format!("{scope}: pubkey must be 32 bytes")))?
    } else {
        STANDARD
            .decode(raw)
            .ok()
            .and_then(|v| <[u8; 32]>::try_from(v).ok())
            .ok_or_else(|| {
                PnkError::new(
                    format!("schema:{scope}"),
                    format!("{scope} must be a 64-hex or 32-byte base64 Ed25519 public key"),
                )
            })?
    };
    VerifyingKey::from_bytes(&bytes).map_err(|e| {
        PnkError::new(
            format!("schema:{scope}"),
            format!("{scope} is not a valid Ed25519 public key: {e}"),
        )
    })?;
    Ok(bytes)
}

fn parse_opt_date(t: &TomlTable, key: &str, scope: &str) -> Result<Option<String>, PnkError> {
    let Some(val) = opt_str(t, key, scope)? else {
        return Ok(None);
    };
    if !is_valid_utc_date(val) {
        return Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a valid YYYY-MM-DD UTC date, got {val:?}"),
        ));
    }
    Ok(Some(val.to_string()))
}

fn validate_date_window(valid_from: Option<&str>, expires_at: Option<&str>, scope: &str) -> Result<(), PnkError> {
    if let (Some(vf), Some(ea)) = (valid_from, expires_at)
        && vf > ea
    {
        return Err(PnkError::new(
            format!("schema:{scope}.expires_at"),
            format!("{scope}: valid_from ({vf}) cannot be after expires_at ({ea})"),
        ));
    }
    Ok(())
}

fn parse_scope_title_ids(t: &TomlTable, scope: &str) -> Result<Vec<String>, PnkError> {
    let ids = opt_str_list(t, "scope_title_ids", scope)?;
    for tid in &ids {
        if !is_hex(tid, 16, 16, false) {
            return Err(PnkError::new(
                format!("schema:{scope}.scope_title_ids"),
                format!("{scope}.scope_title_ids entry {tid:?} must be 16 hex digits"),
            ));
        }
    }
    Ok(ids)
}

fn parse_serial(t: &TomlTable, context: &str) -> Result<u64, PnkError> {
    match t.get("serial") {
        None => Ok(0),
        Some(Value::Integer(i)) if *i >= 0 => Ok(*i as u64),
        Some(_) => Err(PnkError::new(
            format!("schema:{context}.serial"),
            format!("{context}: serial must be a non-negative integer"),
        )),
    }
}

/// Accepts a newly read `delegations.toml` / `revocations.toml` only if its `serial` is not lower than the
/// highest serial the reader has stored, so an older validly signed document cannot be replayed. Equal serials
/// pass (idempotent re-reads); two different documents with the same serial are not detected.
pub fn check_serial_not_rolled_back(serial: u64, highest_seen: u64, what: &str) -> Result<(), PnkError> {
    if serial < highest_seen {
        return Err(PnkError::new(
            "rollback",
            format!("{what} serial {serial} is older than the last accepted serial {highest_seen}"),
        ));
    }
    Ok(())
}

fn parse_key_id_matching_pubkey(
    t: &TomlTable,
    key_id_field: &str,
    pubkey_field: &str,
    scope: &str,
) -> Result<(String, [u8; 32]), PnkError> {
    let key_id = req_str(t, key_id_field, scope)?;
    if !is_hex(key_id, 16, 16, true) {
        return Err(PnkError::new(
            format!("schema:{scope}.{key_id_field}"),
            format!("{scope}.{key_id_field} must be 16 lower-case hex digits"),
        ));
    }
    let pk_raw = req_str(t, pubkey_field, scope)?;
    let pubkey = parse_ed25519_pubkey(pk_raw, &format!("{scope}.{pubkey_field}"))?;
    let expected = key_id_hex(&pubkey);
    if key_id != expected {
        return Err(PnkError::new(
            format!("schema:{scope}.{key_id_field}"),
            format!("{scope}.{key_id_field} ({key_id}) does not match SHA-256({pubkey_field}) ({expected})"),
        ));
    }
    Ok((key_id.to_string(), pubkey))
}

fn extract_array_of_tables<'a>(
    doc: &'a TomlTable,
    plural: &str,
    singular: &str,
    context: &str,
) -> Result<&'a [Value], PnkError> {
    match (doc.get(plural), doc.get(singular)) {
        (Some(_), Some(_)) => Err(PnkError::new(
            format!("schema:{context}"),
            format!("{context} cannot define both [[{plural}]] and [[{singular}]]"),
        )),
        (Some(v), None) => v.as_array().map(Vec::as_slice).ok_or_else(|| {
            PnkError::new(
                format!("schema:{plural}"),
                format!("[[{plural}]] must be an array of tables"),
            )
        }),
        (None, Some(v)) => v.as_array().map(Vec::as_slice).ok_or_else(|| {
            PnkError::new(
                format!("schema:{singular}"),
                format!("[[{singular}]] must be an array of tables"),
            )
        }),
        (None, None) => Ok(&[]),
    }
}

/// Signs exact UTF-8 LF `body_toml` bytes by computing `SHA-256(body)` and appending a `# mncf-signature:` trailer.
pub fn sign_signed_toml(seed: &[u8; 32], body_toml: &[u8]) -> Result<Vec<u8>, PnkError> {
    let _ = decode_strict_utf8_lf(body_toml, "signed_toml")?;
    let mut out = body_toml.to_vec();
    if !out.is_empty() && !out.ends_with(b"\n") {
        out.push(b'\n');
    }
    let signing_key = SigningKey::from_bytes(seed);
    let digest = sha256_bytes(&out);
    let sig: Signature = signing_key.sign(&digest);
    let line = format_signature_line(&signing_key.verifying_key().to_bytes(), &sig.to_bytes());
    out.extend_from_slice(line.as_bytes());
    Ok(out)
}

/// Decodes strict UTF-8 LF without BOM, splits trailing `# mncf-signature:` lines, and verifies `SHA-256(body)`.
///
/// Returns `(body_str, verified_key_ids)` where `verified_key_ids` lists all `allowed_keys` IDs that verified.
/// Fails with `"encoding"` on BOM/CR/invalid UTF-8, `"revoked"` if any trailer key ID is revoked, or `"signature"`
/// on missing/malformed trailer lines or failed cryptographic verification for a key in `allowed_keys`.
pub fn verify_signed_toml<'a>(
    bytes: &'a [u8],
    allowed_keys: &HashMap<String, [u8; 32]>,
    revoked_key_ids: &HashSet<String>,
) -> Result<(&'a str, Vec<String>), PnkError> {
    let text = decode_strict_utf8_lf(bytes, "signed_toml")?;
    let scan = text.strip_suffix('\n').unwrap_or(text);

    let mut sig_start = scan.len();
    let mut sig_lines_rev = Vec::new();
    let mut pos = scan.len();
    loop {
        let line_start = match scan[..pos].rfind('\n') {
            Some(idx) => idx + 1,
            None => 0,
        };
        let line = &scan[line_start..pos];
        if line.starts_with(SIG_PREFIX) {
            sig_lines_rev.push(line);
            sig_start = line_start;
            if line_start == 0 {
                break;
            }
            pos = line_start - 1;
        } else {
            break;
        }
    }

    if sig_lines_rev.is_empty() {
        return Err(PnkError::new("signature", "missing # mncf-signature trailer"));
    }
    sig_lines_rev.reverse();

    let body = &text[..sig_start];
    let digest = sha256_bytes(body.as_bytes());
    let outcome = verify_sig_lines(
        &sig_lines_rev,
        &digest,
        |kid| allowed_keys.get(kid).copied(),
        revoked_key_ids,
    )?;
    if outcome.any_revoked {
        return Err(PnkError::new("revoked", "signed TOML references a revoked signing key"));
    }

    Ok((body, outcome.verified_ids))
}

/// Validates `valid_from <= now_utc_date <= expires_at` when any date bound is set.
///
/// Rejects dated certificates/delegations when `now_utc_date` is `None` so date windows cannot be bypassed.
pub fn check_date_window(
    valid_from: Option<&str>,
    expires_at: Option<&str>,
    now_utc_date: Option<&str>,
    subject: &str,
) -> Result<(), PnkError> {
    if valid_from.is_none() && expires_at.is_none() {
        return Ok(());
    }
    let Some(now) = now_utc_date else {
        return Err(PnkError::new(
            "expired",
            format!("{subject} specifies validity dates; verification requires current UTC date (`now_utc_date`)"),
        ));
    };
    if !is_valid_utc_date(now) {
        return Err(PnkError::new(
            "date",
            format!("invalid now_utc_date {now:?}; expected YYYY-MM-DD"),
        ));
    }
    if let Some(vf) = valid_from
        && now < vf
    {
        return Err(PnkError::new(
            "expired",
            format!("{subject} is not valid until {vf} (current date {now})"),
        ));
    }
    if let Some(ea) = expires_at
        && now > ea
    {
        return Err(PnkError::new(
            "expired",
            format!("{subject} expired on {ea} (current date {now})"),
        ));
    }
    Ok(())
}

/// Parses and verifies a signed `delegations.toml` (`pnk-delegations/1`) document against `root_keys`,
/// enforcing optional date windows when `now_utc_date` is set (or rejecting dated entries if `enforce_dates` is true).
pub fn parse_and_verify_delegations_at(
    bytes: &[u8],
    root_keys: &HashMap<String, [u8; 32]>,
    revoked_key_ids: &HashSet<String>,
    now_utc_date: Option<&str>,
) -> Result<DelegationsDoc, PnkError> {
    if let Some(now) = now_utc_date
        && !is_valid_utc_date(now)
    {
        return Err(PnkError::new(
            "date",
            format!("invalid now_utc_date {now:?}; expected YYYY-MM-DD"),
        ));
    }
    let doc = parse_and_verify_delegations(bytes, root_keys, revoked_key_ids)?;
    for entry in &doc.entries {
        check_date_window(
            entry.valid_from.as_deref(),
            entry.expires_at.as_deref(),
            now_utc_date,
            &format!("delegation {}", entry.key_id),
        )?;
    }
    Ok(doc)
}

/// Parses and verifies a signed `delegations.toml` (`pnk-delegations/1`) document against `root_keys`.
pub fn parse_and_verify_delegations(
    bytes: &[u8],
    root_keys: &HashMap<String, [u8; 32]>,
    revoked_key_ids: &HashSet<String>,
) -> Result<DelegationsDoc, PnkError> {
    let (body, verified_ids) = verify_signed_toml(bytes, root_keys, revoked_key_ids)?;
    if verified_ids.is_empty() {
        return Err(PnkError::new(
            "signature",
            "delegations document is not signed by a trusted root key",
        ));
    }
    let doc = parse_strict_toml(body.as_bytes(), "pnk-delegations/1", "delegations.toml")?;
    let items = extract_array_of_tables(&doc, "delegations", "delegation", "delegations.toml")?;

    let mut entries = Vec::with_capacity(items.len());
    let mut seen_ids = HashSet::with_capacity(items.len());
    for (idx, item) in items.iter().enumerate() {
        let scope = format!("delegations[{idx}]");
        let t = item
            .as_table()
            .ok_or_else(|| PnkError::new("schema:delegations", format!("{scope} must be a table")))?;
        let (key_id, pubkey) = parse_key_id_matching_pubkey(t, "key_id", "pubkey", &scope)?;
        if !seen_ids.insert(key_id.clone()) {
            return Err(PnkError::new(
                "schema:delegations.key_id",
                format!("duplicate delegation entry for key_id {key_id}"),
            ));
        }
        let role_str = req_str(t, "role", &scope)?;
        let role = DelegationRole::parse(role_str).ok_or_else(|| {
            PnkError::new(
                format!("schema:{scope}.role"),
                format!("unknown delegation role {role_str:?}"),
            )
        })?;
        let scope_title_ids = parse_scope_title_ids(t, &scope)?;
        let valid_from = parse_opt_date(t, "valid_from", &scope)?;
        let expires_at = parse_opt_date(t, "expires_at", &scope)?;
        validate_date_window(valid_from.as_deref(), expires_at.as_deref(), &scope)?;
        let note = opt_str(t, "note", &scope)?.map(str::to_string);
        entries.push(DelegationEntry {
            key_id,
            pubkey,
            role,
            scope_title_ids,
            valid_from,
            expires_at,
            note,
        });
    }

    Ok(DelegationsDoc {
        entries,
        signed_by_root_key_ids: verified_ids,
        serial: parse_serial(&doc, "delegations.toml")?,
    })
}

/// Parses and verifies a signed `revocations.toml` (`pnk-revocations/1`) document against `root_keys`.
pub fn parse_and_verify_revocations(
    bytes: &[u8],
    root_keys: &HashMap<String, [u8; 32]>,
    revoked_key_ids: &HashSet<String>,
) -> Result<RevocationsDoc, PnkError> {
    let (body, verified_ids) = verify_signed_toml(bytes, root_keys, revoked_key_ids)?;
    if verified_ids.is_empty() {
        return Err(PnkError::new(
            "signature",
            "revocations document is not signed by a trusted root key",
        ));
    }
    let doc = parse_strict_toml(body.as_bytes(), "pnk-revocations/1", "revocations.toml")?;
    let items = extract_array_of_tables(&doc, "revocations", "revocation", "revocations.toml")?;

    let mut entries = Vec::with_capacity(items.len());
    let mut seen_ids = HashSet::with_capacity(items.len());
    for (idx, item) in items.iter().enumerate() {
        let scope = format!("revocations[{idx}]");
        let t = item
            .as_table()
            .ok_or_else(|| PnkError::new("schema:revocations", format!("{scope} must be a table")))?;
        let key_id = req_str(t, "key_id", &scope)?;
        if !is_hex(key_id, 16, 16, true) {
            return Err(PnkError::new(
                format!("schema:{scope}.key_id"),
                format!("{scope}.key_id must be 16 lower-case hex digits"),
            ));
        }
        if !seen_ids.insert(key_id.to_string()) {
            return Err(PnkError::new(
                "schema:revocations.key_id",
                format!("duplicate revocation entry for key_id {key_id}"),
            ));
        }
        let revoked_on = parse_opt_date(t, "revoked_on", &scope)?;
        let reason = opt_str(t, "reason", &scope)?.map(str::to_string);
        entries.push(RevocationEntry {
            key_id: key_id.to_string(),
            revoked_on,
            reason,
        });
    }

    Ok(RevocationsDoc {
        entries,
        signed_by_root_key_ids: verified_ids,
        serial: parse_serial(&doc, "revocations.toml")?,
    })
}

/// Inspects a `kit.cert` (`pnk-cert/1`) document, returning `(cert, root_trusted)`.
///
/// Always rejects malformed syntax, BOM/CR, invalid keys/dates, tampered signatures against `root_keys`,
/// or revoked root/delegated keys. When the signing root key is simply absent from `root_keys`, returns
/// `Ok((cert, false))` so callers can choose whether to error or leave the kit unpromoted.
pub(crate) fn inspect_kit_cert(
    bytes: &[u8],
    root_keys: &HashMap<String, [u8; 32]>,
    revoked_key_ids: &HashSet<String>,
) -> Result<(KitCert, bool), PnkError> {
    let (body, verified_ids) = verify_signed_toml(bytes, root_keys, revoked_key_ids)?;
    let doc = parse_strict_toml(body.as_bytes(), "pnk-cert/1", "kit.cert")?;
    let (delegated_key_id, delegated_pubkey) =
        parse_key_id_matching_pubkey(&doc, "delegated_key_id", "delegated_pubkey", "cert")?;

    if revoked_key_ids.contains(&delegated_key_id) {
        return Err(PnkError::new(
            "revoked",
            format!("kit.cert delegated key {delegated_key_id} is revoked"),
        ));
    }

    let role_str = req_str(&doc, "role", "cert")?;
    let role = DelegationRole::parse(role_str)
        .ok_or_else(|| PnkError::new("schema:cert.role", format!("unknown delegation role {role_str:?}")))?;
    let scope_title_ids = parse_scope_title_ids(&doc, "cert")?;
    let valid_from = parse_opt_date(&doc, "valid_from", "cert")?;
    let expires_at = parse_opt_date(&doc, "expires_at", "cert")?;
    validate_date_window(valid_from.as_deref(), expires_at.as_deref(), "cert")?;

    let declared_root = opt_str(&doc, "signed_by_root_key_id", "cert")?;
    if let Some(root_id) = declared_root
        && !is_hex(root_id, 16, 16, true)
    {
        return Err(PnkError::new(
            "schema:cert.signed_by_root_key_id",
            "cert.signed_by_root_key_id must be 16 lower-case hex digits",
        ));
    }

    let root_trusted = !verified_ids.is_empty();
    let signed_by_root_key_id = if root_trusted {
        if let Some(declared) = declared_root {
            if !verified_ids.iter().any(|id| id == declared) {
                return Err(PnkError::new(
                    "signature",
                    format!("kit.cert signed_by_root_key_id ({declared}) does not match verifying root signature"),
                ));
            }
            declared.to_string()
        } else {
            verified_ids[0].clone()
        }
    } else {
        declared_root.unwrap_or_default().to_string()
    };

    Ok((
        KitCert {
            delegated_pubkey,
            delegated_key_id,
            role,
            scope_title_ids,
            valid_from,
            expires_at,
            signed_by_root_key_id,
        },
        root_trusted,
    ))
}

/// Parses and verifies an inline `kit.cert` (`pnk-cert/1`) certificate against `root_keys` and `revoked_key_ids`.
pub fn parse_and_verify_kit_cert(
    bytes: &[u8],
    root_keys: &HashMap<String, [u8; 32]>,
    revoked_key_ids: &HashSet<String>,
) -> Result<KitCert, PnkError> {
    let (cert, root_trusted) = inspect_kit_cert(bytes, root_keys, revoked_key_ids)?;
    if !root_trusted {
        return Err(PnkError::new(
            "signature",
            "kit.cert is not signed by a trusted root key",
        ));
    }
    Ok(cert)
}

/// Formats and validates an unsigned `kit.cert` (`pnk-cert/1`) TOML body.
pub fn format_kit_cert_toml(
    delegated_pubkey: &[u8; 32],
    role: DelegationRole,
    scope_title_ids: &[&str],
    valid_from: Option<&str>,
    expires_at: Option<&str>,
) -> Result<String, PnkError> {
    VerifyingKey::from_bytes(delegated_pubkey).map_err(|e| {
        PnkError::new(
            "schema:cert.delegated_pubkey",
            format!("cert.delegated_pubkey is not a valid Ed25519 public key: {e}"),
        )
    })?;
    for tid in scope_title_ids {
        if !is_hex(tid, 16, 16, false) {
            return Err(PnkError::new(
                "schema:cert.scope_title_ids",
                format!("cert.scope_title_ids entry {tid:?} must be 16 hex digits"),
            ));
        }
    }
    if let Some(vf) = valid_from
        && !is_valid_utc_date(vf)
    {
        return Err(PnkError::new(
            "schema:cert.valid_from",
            format!("cert.valid_from must be a valid YYYY-MM-DD UTC date, got {vf:?}"),
        ));
    }
    if let Some(ea) = expires_at
        && !is_valid_utc_date(ea)
    {
        return Err(PnkError::new(
            "schema:cert.expires_at",
            format!("cert.expires_at must be a valid YYYY-MM-DD UTC date, got {ea:?}"),
        ));
    }
    validate_date_window(valid_from, expires_at, "cert")?;

    let mut out = format!(
        "format = \"pnk-cert/1\"\ndelegated_key_id = \"{}\"\ndelegated_pubkey = \"{}\"\nrole = \"{}\"\n",
        key_id_hex(delegated_pubkey),
        STANDARD.encode(delegated_pubkey),
        role.as_str()
    );
    if !scope_title_ids.is_empty() {
        let quoted: Vec<String> = scope_title_ids.iter().map(|s| format!("\"{s}\"")).collect();
        out.push_str(&format!("scope_title_ids = [{}]\n", quoted.join(", ")));
    }
    if let Some(vf) = valid_from {
        out.push_str(&format!("valid_from = \"{vf}\"\n"));
    }
    if let Some(ea) = expires_at {
        out.push_str(&format!("expires_at = \"{ea}\"\n"));
    }
    Ok(out)
}

/// Builds and signs a `kit.cert` (`pnk-cert/1`) using an offline root Ed25519 secret seed.
pub fn sign_kit_cert(
    root_seed: &[u8; 32],
    delegated_pubkey: &[u8; 32],
    role: DelegationRole,
    scope_title_ids: &[&str],
    valid_from: Option<&str>,
    expires_at: Option<&str>,
) -> Result<Vec<u8>, PnkError> {
    let body = format_kit_cert_toml(delegated_pubkey, role, scope_title_ids, valid_from, expires_at)?;
    sign_signed_toml(root_seed, body.as_bytes())
}

fn toml_str(s: &str) -> String {
    Value::String(s.to_string()).to_string()
}

fn push_opt(out: &mut String, key: &str, val: Option<&str>) {
    if let Some(v) = val {
        out.push_str(&format!("{key} = {}\n", toml_str(v)));
    }
}

/// Formats an unsigned `delegations.toml` (`pnk-delegations/1`) body; sign it with [`sign_signed_toml`].
pub fn format_delegations_toml(serial: u64, entries: &[DelegationEntry]) -> String {
    let mut out = format!("format = \"pnk-delegations/1\"\nserial = {serial}\n");
    for e in entries {
        out.push_str(&format!(
            "\n[[delegations]]\nkey_id = {}\npubkey = \"{}\"\nrole = \"{}\"\n",
            toml_str(&e.key_id),
            STANDARD.encode(e.pubkey),
            e.role.as_str()
        ));
        if !e.scope_title_ids.is_empty() {
            let quoted: Vec<String> = e.scope_title_ids.iter().map(|s| toml_str(s)).collect();
            out.push_str(&format!("scope_title_ids = [{}]\n", quoted.join(", ")));
        }
        push_opt(&mut out, "valid_from", e.valid_from.as_deref());
        push_opt(&mut out, "expires_at", e.expires_at.as_deref());
        push_opt(&mut out, "note", e.note.as_deref());
    }
    out
}

/// Formats an unsigned `revocations.toml` (`pnk-revocations/1`) body; sign it with [`sign_signed_toml`].
pub fn format_revocations_toml(serial: u64, entries: &[RevocationEntry]) -> String {
    let mut out = format!("format = \"pnk-revocations/1\"\nserial = {serial}\n");
    for e in entries {
        out.push_str(&format!("\n[[revocations]]\nkey_id = {}\n", toml_str(&e.key_id)));
        push_opt(&mut out, "revoked_on", e.revoked_on.as_deref());
        push_opt(&mut out, "reason", e.reason.as_deref());
    }
    out
}

/// Parses root Ed25519 public keys from either raw hex/base64 text or a TOML key config
/// (`pubkey = "..."`, `keys = [...]`, `root_keys = [...]`, or `[root_keys]` table).
pub fn parse_root_keys_bytes(bytes: &[u8]) -> Result<HashMap<String, [u8; 32]>, PnkError> {
    let text = decode_strict_utf8_lf(bytes, "root_keys")?;
    let trimmed = text.trim();
    if let Ok(pk) = parse_ed25519_pubkey(trimmed, "root_keys") {
        return Ok(HashMap::from([(key_id_hex(&pk), pk)]));
    }

    let doc: Value = toml::from_str(text).map_err(|e| PnkError::new("toml", format!("root_keys: {e}")))?;
    let tbl = doc
        .as_table()
        .ok_or_else(|| PnkError::new("toml", "root_keys: root must be a table"))?;
    let mut out = HashMap::new();

    if let Some(pk_s) = opt_str(tbl, "pubkey", "root_keys")? {
        let pk = parse_ed25519_pubkey(pk_s, "root_keys.pubkey")?;
        out.insert(key_id_hex(&pk), pk);
    }

    for arr_key in ["root_keys", "keys"] {
        match tbl.get(arr_key) {
            None => {}
            Some(Value::Array(arr)) => {
                for (idx, item) in arr.iter().enumerate() {
                    let s = item.as_str().ok_or_else(|| {
                        PnkError::new(
                            format!("schema:root_keys.{arr_key}"),
                            format!("{arr_key}[{idx}] must be a string"),
                        )
                    })?;
                    let pk = parse_ed25519_pubkey(s, &format!("root_keys.{arr_key}[{idx}]"))?;
                    out.insert(key_id_hex(&pk), pk);
                }
            }
            Some(Value::Table(sub)) if arr_key == "root_keys" => {
                for (kid, val) in sub {
                    let s = val.as_str().ok_or_else(|| {
                        PnkError::new(
                            "schema:root_keys",
                            format!("root_keys.{kid} must be a public key string"),
                        )
                    })?;
                    let pk = parse_ed25519_pubkey(s, &format!("root_keys.{kid}"))?;
                    let derived = key_id_hex(&pk);
                    if !is_hex(kid, 16, 16, true) || kid != &derived {
                        return Err(PnkError::new(
                            "schema:root_keys",
                            format!("root_keys key {kid:?} does not match derived key_id {derived}"),
                        ));
                    }
                    out.insert(derived, pk);
                }
            }
            Some(_) => {
                return Err(PnkError::new(
                    format!("schema:root_keys.{arr_key}"),
                    format!("{arr_key} has unsupported TOML type"),
                ));
            }
        }
    }

    if out.is_empty() {
        return Err(PnkError::new(
            "schema:root_keys",
            "no Ed25519 root public keys found in root_keys configuration",
        ));
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn utc_date_validation_checks_calendar_and_format() {
        assert!(is_valid_utc_date("2026-01-01"));
        assert!(is_valid_utc_date("2024-02-29")); // leap year
        assert!(is_valid_utc_date("2000-02-29")); // 400-year leap
        assert!(!is_valid_utc_date("2025-02-29")); // non-leap
        assert!(!is_valid_utc_date("1900-02-29")); // 100-year non-leap
        assert!(!is_valid_utc_date("2026-04-31"));
        assert!(!is_valid_utc_date("2026-13-01"));
        assert!(!is_valid_utc_date("2026-00-10"));
        assert!(!is_valid_utc_date("2026-01-00"));
        assert!(!is_valid_utc_date("2026-1-1"));
        assert!(!is_valid_utc_date("0000-01-01"));
        assert!(!is_valid_utc_date("2026/01/01"));
    }

    #[test]
    fn delegations_and_revocations_sign_parse_verify_roundtrips() {
        let root_seed = [1u8; 32];
        let root_vk = SigningKey::from_bytes(&root_seed).verifying_key().to_bytes();
        let root_kid = key_id_hex(&root_vk);
        let root_keys = HashMap::from([(root_kid.clone(), root_vk)]);

        let del1_vk = SigningKey::from_bytes(&[2u8; 32]).verifying_key().to_bytes();
        let del1_kid = key_id_hex(&del1_vk);
        let del2_vk = SigningKey::from_bytes(&[3u8; 32]).verifying_key().to_bytes();
        let del2_kid = key_id_hex(&del2_vk);

        let del_body = format!(
            "format = \"pnk-delegations/1\"\n\
             \n\
             [[delegations]]\n\
             key_id = \"{del1_kid}\"\n\
             pubkey = \"{}\"\n\
             role = \"official_catalog\"\n\
             scope_title_ids = [\"0100000000010000\"]\n\
             valid_from = \"2026-01-01\"\n\
             expires_at = \"2027-01-01\"\n\
             note = \"Catalog release signer\"\n\
             \n\
             [[delegations]]\n\
             key_id = \"{del2_kid}\"\n\
             pubkey = \"{}\"\n\
             role = \"trusted_ci\"\n",
            STANDARD.encode(del1_vk),
            hex::encode(del2_vk),
        );
        let signed_del = sign_signed_toml(&root_seed, del_body.as_bytes()).unwrap();
        let doc = parse_and_verify_delegations(&signed_del, &root_keys, &HashSet::new()).unwrap();
        assert_eq!(doc.signed_by_root_key_ids, vec![root_kid.clone()]);
        assert_eq!(doc.entries.len(), 2);
        assert_eq!(doc.entries[0].key_id, del1_kid);
        assert_eq!(doc.entries[0].role, DelegationRole::OfficialCatalog);
        assert_eq!(doc.entries[0].scope_title_ids, vec!["0100000000010000"]);
        assert_eq!(doc.entries[0].valid_from.as_deref(), Some("2026-01-01"));
        assert_eq!(doc.entries[0].expires_at.as_deref(), Some("2027-01-01"));
        assert_eq!(doc.entries[0].note.as_deref(), Some("Catalog release signer"));
        assert_eq!(doc.entries[1].key_id, del2_kid);
        assert_eq!(doc.entries[1].role, DelegationRole::TrustedCi);

        // Tampering delegations body must fail signature check
        let mut tampered = signed_del.clone();
        tampered[35] ^= 0x01;
        let err = parse_and_verify_delegations(&tampered, &root_keys, &HashSet::new()).unwrap_err();
        assert_eq!(err.code, "signature");

        // Revocations roundtrip
        let rev_body = format!(
            "format = \"pnk-revocations/1\"\n\
             \n\
             [[revocations]]\n\
             key_id = \"{del2_kid}\"\n\
             revoked_on = \"2026-06-15\"\n\
             reason = \"CI runner rotated\"\n"
        );
        let signed_rev = sign_signed_toml(&root_seed, rev_body.as_bytes()).unwrap();
        let rev_doc = parse_and_verify_revocations(&signed_rev, &root_keys, &HashSet::new()).unwrap();
        assert_eq!(rev_doc.signed_by_root_key_ids, vec![root_kid.clone()]);
        assert_eq!(rev_doc.entries.len(), 1);
        assert_eq!(rev_doc.entries[0].key_id, del2_kid);
        assert_eq!(rev_doc.entries[0].revoked_on.as_deref(), Some("2026-06-15"));
        assert!(rev_doc.key_id_set().contains(&del2_kid));

        // Revoked root key must fail revocations verification
        let err_rev_root =
            parse_and_verify_revocations(&signed_rev, &root_keys, &HashSet::from([root_kid])).unwrap_err();
        assert_eq!(err_rev_root.code, "revoked");
    }

    #[test]
    fn delegations_and_revocations_writers_roundtrip_through_parsers() {
        let root_seed = [6u8; 32];
        let root_vk = SigningKey::from_bytes(&root_seed).verifying_key().to_bytes();
        let root_keys = HashMap::from([(key_id_hex(&root_vk), root_vk)]);
        let del_vk = SigningKey::from_bytes(&[7u8; 32]).verifying_key().to_bytes();
        let entries = vec![
            DelegationEntry {
                key_id: key_id_hex(&del_vk),
                pubkey: del_vk,
                role: DelegationRole::Maintainer,
                scope_title_ids: vec!["0100000000010000".into(), "0100000000020000".into()],
                valid_from: Some("2026-01-01".into()),
                expires_at: Some("2027-01-01".into()),
                note: Some("say \"hi\" \\ o/ #not-a-comment".into()),
            },
            DelegationEntry {
                key_id: key_id_hex(&root_vk),
                pubkey: root_vk,
                role: DelegationRole::TrustedCi,
                scope_title_ids: vec![],
                valid_from: None,
                expires_at: None,
                note: None,
            },
        ];
        let signed = sign_signed_toml(&root_seed, format_delegations_toml(7, &entries).as_bytes()).unwrap();
        let doc = parse_and_verify_delegations(&signed, &root_keys, &HashSet::new()).unwrap();
        assert_eq!(doc.entries, entries);
        assert_eq!(doc.serial, 7);

        let empty = sign_signed_toml(&root_seed, format_delegations_toml(0, &[]).as_bytes()).unwrap();
        assert!(
            parse_and_verify_delegations(&empty, &root_keys, &HashSet::new())
                .unwrap()
                .entries
                .is_empty()
        );

        let revs = vec![
            RevocationEntry {
                key_id: key_id_hex(&del_vk),
                revoked_on: Some("2026-06-01".into()),
                reason: Some("lost 'laptop' \"x\"".into()),
            },
            RevocationEntry {
                key_id: "0123456789abcdef".into(),
                revoked_on: None,
                reason: None,
            },
        ];
        let signed = sign_signed_toml(&root_seed, format_revocations_toml(3, &revs).as_bytes()).unwrap();
        let doc = parse_and_verify_revocations(&signed, &root_keys, &HashSet::new()).unwrap();
        assert_eq!(doc.entries, revs);
        assert_eq!(doc.serial, 3);

        // Older documents without `serial` read as 0; a negative serial is rejected.
        let legacy = sign_signed_toml(&root_seed, b"format = \"pnk-revocations/1\"\n").unwrap();
        assert_eq!(
            parse_and_verify_revocations(&legacy, &root_keys, &HashSet::new())
                .unwrap()
                .serial,
            0
        );
        let negative = sign_signed_toml(&root_seed, b"format = \"pnk-delegations/1\"\nserial = -1\n").unwrap();
        assert_eq!(
            parse_and_verify_delegations(&negative, &root_keys, &HashSet::new())
                .unwrap_err()
                .code,
            "schema:delegations.toml.serial"
        );

        // The serial is covered by the root signature.
        let s = String::from_utf8(signed.clone())
            .unwrap()
            .replacen("serial = 3", "serial = 9", 1);
        assert_eq!(
            parse_and_verify_revocations(s.as_bytes(), &root_keys, &HashSet::new())
                .unwrap_err()
                .code,
            "signature"
        );

        // Readers refuse a document older than the highest serial they stored.
        check_serial_not_rolled_back(3, 3, "revocations.toml").unwrap();
        check_serial_not_rolled_back(4, 3, "revocations.toml").unwrap();
        assert_eq!(
            check_serial_not_rolled_back(2, 3, "revocations.toml").unwrap_err().code,
            "rollback"
        );
    }

    #[test]
    fn kit_cert_and_root_keys_parser_edge_cases() {
        let root_seed = [4u8; 32];
        let root_vk = SigningKey::from_bytes(&root_seed).verifying_key().to_bytes();
        let root_kid = key_id_hex(&root_vk);
        let root_keys = HashMap::from([(root_kid.clone(), root_vk)]);

        let del_vk = SigningKey::from_bytes(&[5u8; 32]).verifying_key().to_bytes();
        let cert_bytes = sign_kit_cert(
            &root_seed,
            &del_vk,
            DelegationRole::Maintainer,
            &["0100000000010000"],
            Some("2026-01-01"),
            Some("2026-12-31"),
        )
        .unwrap();
        let cert = parse_and_verify_kit_cert(&cert_bytes, &root_keys, &HashSet::new()).unwrap();
        assert_eq!(cert.delegated_key_id, key_id_hex(&del_vk));
        assert_eq!(cert.role, DelegationRole::Maintainer);
        assert_eq!(cert.signed_by_root_key_id, root_kid);

        // parse_root_keys_bytes supports raw hex, base64, and TOML table/array
        let parsed_hex = parse_root_keys_bytes(hex::encode(root_vk).as_bytes()).unwrap();
        assert_eq!(parsed_hex.get(&root_kid), Some(&root_vk));
        let toml_cfg = format!("root_keys = [\"{}\"]\n", STANDARD.encode(root_vk));
        let parsed_toml = parse_root_keys_bytes(toml_cfg.as_bytes()).unwrap();
        assert_eq!(parsed_toml.get(&root_kid), Some(&root_vk));

        // format_kit_cert_toml validates scope_title_ids and dates
        assert_eq!(
            format_kit_cert_toml(&del_vk, DelegationRole::Maintainer, &["bad"], None, None)
                .unwrap_err()
                .code,
            "schema:cert.scope_title_ids"
        );
        assert_eq!(
            format_kit_cert_toml(&del_vk, DelegationRole::Maintainer, &[], Some("2026-02-29"), None)
                .unwrap_err()
                .code,
            "schema:cert.valid_from"
        );
        assert_eq!(
            format_kit_cert_toml(
                &del_vk,
                DelegationRole::Maintainer,
                &[],
                Some("2026-12-31"),
                Some("2026-01-01")
            )
            .unwrap_err()
            .code,
            "schema:cert.expires_at"
        );
    }
}
