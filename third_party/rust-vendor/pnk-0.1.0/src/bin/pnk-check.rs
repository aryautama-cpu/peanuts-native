// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! `pnk-check` CLI for inspecting, installing, compiling profiles, diffing `.pnk` v1 archives,
//! and verifying signed delegation/revocation/certificate manifests.

#![deny(unsafe_code)]

use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::Path;
use std::process::ExitCode;

use pnk::{compile_profile_file, diff_kit_impact_files, error_json, install_kit_file, probe_kit_file, to_json_string};
use pnk_format::{
    MAX_MANIFEST_BYTES, PnkError, TrustPolicy, check_date_window, is_valid_utc_date, key_id_hex,
    parse_and_verify_delegations, parse_and_verify_delegations_at, parse_and_verify_kit_cert,
    parse_and_verify_revocations, parse_ed25519_pubkey, parse_root_keys_bytes,
};
use serde::Serialize;

fn usage() -> &'static str {
    "Usage:
  pnk-check probe <kit.pnk> [--root-key <hex_or_toml>] [--date <YYYY-MM-DD>]
  pnk-check install <kit.pnk> <dest_dir> [--allow-tier2] [--root-key <hex_or_toml>] [--date <YYYY-MM-DD>]
  pnk-check compile-profile <runtime.toml> <out_profile.bin> [--baseline <u32>]
  pnk-check diff-impact <kit.pnk> <current_pack_dir> [--root-key <hex_or_toml>] [--date <YYYY-MM-DD>]
  pnk-check verify-delegations <delegations.toml> <root_pub_hex_or_toml> [--date <YYYY-MM-DD>]
  pnk-check verify-revocations <revocations.toml> <root_pub_hex_or_toml>
  pnk-check verify-cert <kit.cert> <root_pub_hex_or_toml> [--date <YYYY-MM-DD>]"
}

#[derive(Serialize)]
struct DelegationItemDto {
    key_id: String,
    role: String,
    scope_title_ids: Vec<String>,
    valid_from: Option<String>,
    expires_at: Option<String>,
}

#[derive(Serialize)]
struct VerifyDelegationsResult {
    ok: bool,
    count: usize,
    signed_by_root_key_ids: Vec<String>,
    delegations: Vec<DelegationItemDto>,
}

#[derive(Serialize)]
struct RevocationItemDto {
    key_id: String,
    revoked_on: Option<String>,
    reason: Option<String>,
}

#[derive(Serialize)]
struct VerifyRevocationsResult {
    ok: bool,
    count: usize,
    signed_by_root_key_ids: Vec<String>,
    revocations: Vec<RevocationItemDto>,
}

#[derive(Serialize)]
struct VerifyCertResult {
    ok: bool,
    delegated_key_id: String,
    role: String,
    scope_title_ids: Vec<String>,
    valid_from: Option<String>,
    expires_at: Option<String>,
    signed_by_root_key_id: String,
}

fn read_manifest_file(path: &Path, context: &str) -> Result<Vec<u8>, PnkError> {
    let meta = fs::metadata(path).map_err(|e| PnkError::new("io", format!("{context} ({}): {e}", path.display())))?;
    if !meta.is_file() {
        return Err(PnkError::new(
            "io",
            format!("{context} ({}): not a regular file", path.display()),
        ));
    }
    if meta.len() > MAX_MANIFEST_BYTES as u64 {
        return Err(PnkError::new(
            "size",
            format!("{context} ({}) exceeds {MAX_MANIFEST_BYTES} byte limit", path.display()),
        ));
    }
    fs::read(path).map_err(|e| PnkError::new("io", format!("{context} ({}): {e}", path.display())))
}

fn load_root_keys(arg: &str) -> Result<HashMap<String, [u8; 32]>, PnkError> {
    if let Ok(pk) = parse_ed25519_pubkey(arg.trim(), "root_key") {
        return Ok(HashMap::from([(key_id_hex(&pk), pk)]));
    }
    let bytes = read_manifest_file(Path::new(arg), "root_keys")?;
    parse_root_keys_bytes(&bytes)
}

fn parse_validated_date(val: &str) -> Result<String, PnkError> {
    if !is_valid_utc_date(val) {
        return Err(PnkError::new(
            "usage",
            format!("invalid --date {val:?}; expected YYYY-MM-DD"),
        ));
    }
    Ok(val.to_string())
}

fn parse_policy_flags(
    rest: &[String],
    policy: &mut TrustPolicy,
    mut allow_tier2: Option<&mut bool>,
    allow_root_key: bool,
) -> Result<(), PnkError> {
    let mut idx = 0usize;
    while idx < rest.len() {
        match rest[idx].as_str() {
            "--root-key" if allow_root_key => {
                let val = rest.get(idx + 1).ok_or_else(|| PnkError::new("usage", usage()))?;
                policy.root_keys.extend(load_root_keys(val)?);
                idx += 2;
            }
            "--date" => {
                let val = rest.get(idx + 1).ok_or_else(|| PnkError::new("usage", usage()))?;
                policy.now_utc_date = Some(parse_validated_date(val)?);
                idx += 2;
            }
            "--allow-tier2" => {
                let Some(flag) = allow_tier2.as_deref_mut() else {
                    return Err(PnkError::new("usage", usage()));
                };
                *flag = true;
                idx += 1;
            }
            _ => return Err(PnkError::new("usage", usage())),
        }
    }
    Ok(())
}

fn run() -> Result<String, PnkError> {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.is_empty() {
        return Err(PnkError::new("usage", usage()));
    }
    let mut policy = TrustPolicy::default();
    match args[0].as_str() {
        "probe" => {
            if args.len() < 2 {
                return Err(PnkError::new("usage", usage()));
            }
            parse_policy_flags(&args[2..], &mut policy, None, true)?;
            let res = probe_kit_file(Path::new(&args[1]), &policy, None)?;
            to_json_string(&res)
        }
        "install" => {
            if args.len() < 3 {
                return Err(PnkError::new("usage", usage()));
            }
            let mut allow_tier2 = false;
            parse_policy_flags(&args[3..], &mut policy, Some(&mut allow_tier2), true)?;
            let res = install_kit_file(Path::new(&args[1]), Path::new(&args[2]), &policy, allow_tier2)?;
            to_json_string(&res)
        }
        "compile-profile" => {
            if args.len() != 3 && args.len() != 5 {
                return Err(PnkError::new("usage", usage()));
            }
            let baseline = if args.len() == 5 {
                if args[3] != "--baseline" {
                    return Err(PnkError::new("usage", usage()));
                }
                let val: u32 = args[4]
                    .parse()
                    .map_err(|_| PnkError::new("usage", "baseline must be an unsigned 32-bit integer"))?;
                Some(val)
            } else {
                None
            };
            let res = compile_profile_file(Path::new(&args[1]), Path::new(&args[2]), baseline)?;
            to_json_string(&res)
        }
        "diff-impact" => {
            if args.len() < 3 {
                return Err(PnkError::new("usage", usage()));
            }
            parse_policy_flags(&args[3..], &mut policy, None, true)?;
            let res = diff_kit_impact_files(Path::new(&args[1]), Path::new(&args[2]), &policy)?;
            to_json_string(&res)
        }
        "verify-delegations" => {
            if args.len() < 3 {
                return Err(PnkError::new("usage", usage()));
            }
            parse_policy_flags(&args[3..], &mut policy, None, false)?;
            let bytes = read_manifest_file(Path::new(&args[1]), "verify_delegations")?;
            let root_keys = load_root_keys(&args[2])?;
            let doc = if let Some(date) = policy.now_utc_date.as_deref() {
                parse_and_verify_delegations_at(&bytes, &root_keys, &HashSet::new(), Some(date))?
            } else {
                parse_and_verify_delegations(&bytes, &root_keys, &HashSet::new())?
            };
            to_json_string(&VerifyDelegationsResult {
                ok: true,
                count: doc.entries.len(),
                signed_by_root_key_ids: doc.signed_by_root_key_ids,
                delegations: doc
                    .entries
                    .into_iter()
                    .map(|e| DelegationItemDto {
                        key_id: e.key_id,
                        role: e.role.as_str().to_string(),
                        scope_title_ids: e.scope_title_ids,
                        valid_from: e.valid_from,
                        expires_at: e.expires_at,
                    })
                    .collect(),
            })
        }
        "verify-revocations" => {
            if args.len() != 3 {
                return Err(PnkError::new("usage", usage()));
            }
            let bytes = read_manifest_file(Path::new(&args[1]), "verify_revocations")?;
            let root_keys = load_root_keys(&args[2])?;
            let doc = parse_and_verify_revocations(&bytes, &root_keys, &HashSet::new())?;
            to_json_string(&VerifyRevocationsResult {
                ok: true,
                count: doc.entries.len(),
                signed_by_root_key_ids: doc.signed_by_root_key_ids,
                revocations: doc
                    .entries
                    .into_iter()
                    .map(|e| RevocationItemDto {
                        key_id: e.key_id,
                        revoked_on: e.revoked_on,
                        reason: e.reason,
                    })
                    .collect(),
            })
        }
        "verify-cert" => {
            if args.len() < 3 {
                return Err(PnkError::new("usage", usage()));
            }
            parse_policy_flags(&args[3..], &mut policy, None, false)?;
            let bytes = read_manifest_file(Path::new(&args[1]), "verify_cert")?;
            let root_keys = load_root_keys(&args[2])?;
            let cert = parse_and_verify_kit_cert(&bytes, &root_keys, &HashSet::new())?;
            check_date_window(
                cert.valid_from.as_deref(),
                cert.expires_at.as_deref(),
                policy.now_utc_date.as_deref(),
                "kit.cert",
            )?;
            to_json_string(&VerifyCertResult {
                ok: true,
                delegated_key_id: cert.delegated_key_id,
                role: cert.role.as_str().to_string(),
                scope_title_ids: cert.scope_title_ids,
                valid_from: cert.valid_from,
                expires_at: cert.expires_at,
                signed_by_root_key_id: cert.signed_by_root_key_id,
            })
        }
        _ => Err(PnkError::new("usage", usage())),
    }
}

fn main() -> ExitCode {
    match run() {
        Ok(json) => {
            println!("{json}");
            ExitCode::SUCCESS
        }
        Err(err) => {
            eprintln!("{}", error_json(&err));
            ExitCode::FAILURE
        }
    }
}
