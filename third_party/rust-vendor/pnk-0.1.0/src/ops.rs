// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! Pure-Rust high-level kit operations matching the 4-function `PackNative` JNI contract
//! (`probe_kit_*`, `install_kit_file`, `compile_profile_file`, `diff_kit_impact_files`).

#![deny(unsafe_code)]

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use pnk_format::container::is_valid_entry_path;
use pnk_format::{
    BaselineCompatibility, BaselineWindow, ChangeKind, CompatConfidence, CompatStatus, KitManifest, MAX_ARCHIVE_BYTES,
    MAX_MANIFEST_BYTES, ModuleDigest, PnkError, SignatureState, TrustPolicy, TrustTier, UpdateImpact, diff_kits,
    parse_kit_manifest, validate_zero_game_data,
};
use pnk_profile::{compile_profile_bin, convert_game_tsv, parse_runtime_toml, verify_profile_bin};
use serde::Serialize;

static STAGING_SEQ: AtomicU64 = AtomicU64::new(1);

/// Serializable engine hold entry for probe results.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct EngineHoldDto {
    pub gate: String,
    pub reason: String,
}

/// Serializable capability gate summary (`auto_allowed` | `notice_required` | `opt_in_off_by_default` | `not_requested`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct CapabilitySummaryDto {
    pub runtime_tuning: String,
    pub typed_patches: String,
    pub raw_code_cuts: String,
    pub content_recipes: String,
    pub native_screen_fill: String,
    pub custom_readers: String,
    pub anchors: String,
    pub allow_raw_code_cuts: bool,
    pub raw_code_cuts_require_opt_in: bool,
    pub allow_wasm_readers: bool,
}

/// Serializable module digest entry.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ModuleDigestDto {
    pub sha256: String,
    pub code_sha256: Option<String>,
    pub impact: String,
}

/// JSON-serializable result of `probe_kit_bytes` / `probe_kit_file`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ProbeKitResult {
    pub id: String,
    pub title_id: String,
    pub name: String,
    pub version: String,
    pub summary: Option<String>,
    pub authors: Vec<String>,
    pub license: Option<String>,
    pub engine_baseline: u32,
    pub engine_holds: Vec<EngineHoldDto>,
    pub baseline_status: Option<String>,
    pub signature_state: String,
    pub tier: String,
    pub tier_level: u8,
    pub verified_key_ids: Vec<String>,
    pub delegated_by_root: Option<String>,
    pub delegation_role: Option<String>,
    pub capabilities: CapabilitySummaryDto,
    pub modules: BTreeMap<String, ModuleDigestDto>,
    pub compat_status: Option<String>,
    pub compat_confidence: Option<String>,
    pub has_runtime_profile: bool,
    pub has_patches: bool,
    pub has_anchors: bool,
}

/// JSON-serializable result of `install_kit_file`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct InstallKitResult {
    pub id: String,
    pub title_id: String,
    pub version: String,
    pub tier: String,
    pub tier_level: u8,
    pub extracted_files: usize,
    pub profile_bin_path: Option<String>,
    pub profile_bin_bytes: usize,
    pub engine_baseline: u32,
}

/// JSON-serializable result of `compile_profile_file`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct CompileProfileResult {
    pub title_id: String,
    pub engine_preset: String,
    pub engine_baseline: u32,
    pub bytes_written: usize,
    pub rule_count: u16,
    pub option_count: u16,
}

/// Serializable changed-module record for `diff_kit_impact_files`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct ModuleChangeDto {
    pub module: String,
    pub kind: String,
    pub impact: String,
}

/// JSON-serializable result of `diff_kit_impact_files`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct DiffKitImpactResult {
    pub id: String,
    pub title_id: String,
    pub installed_version: Option<String>,
    pub candidate_version: String,
    pub action: String,
    pub impact: String,
    pub metadata_changed: bool,
    pub changes: Vec<ModuleChangeDto>,
}

/// Encodes any serializable result into canonical JSON.
pub fn to_json_string<T: Serialize>(value: &T) -> Result<String, PnkError> {
    serde_json::to_string(value).map_err(|e| PnkError::new("json", format!("JSON serialization failed: {e}")))
}

/// Encodes a [`PnkError`] as `{"ok":false,"code":...,"error":...}` JSON for FFI/CLI callers.
pub fn error_json(err: &PnkError) -> String {
    #[derive(Serialize)]
    struct ErrPayload<'a> {
        ok: bool,
        code: &'a str,
        error: &'a str,
    }
    serde_json::to_string(&ErrPayload {
        ok: false,
        code: &err.code,
        error: &err.message,
    })
    .unwrap_or_else(|_| "{\"ok\":false,\"code\":\"internal\",\"error\":\"serialization error\"}".to_string())
}

fn read_bounded_file(path: &Path, max_bytes: usize, context: &str) -> Result<Vec<u8>, PnkError> {
    let meta = fs::metadata(path).map_err(|e| PnkError::new("io", format!("{context} ({}): {e}", path.display())))?;
    if !meta.is_file() {
        return Err(PnkError::new(
            "io",
            format!("{context} ({}): not a regular file", path.display()),
        ));
    }
    if meta.len() > max_bytes as u64 {
        return Err(PnkError::new(
            "size",
            format!(
                "{context} ({}) exceeds {max_bytes} byte limit ({} bytes)",
                path.display(),
                meta.len()
            ),
        ));
    }
    fs::read(path).map_err(|e| PnkError::new("io", format!("{context} ({}): {e}", path.display())))
}

fn sig_state_str(s: SignatureState) -> &'static str {
    match s {
        SignatureState::Verified => "verified",
        SignatureState::Unsigned => "unsigned",
        SignatureState::UnknownKey => "unknown_key",
        SignatureState::Revoked => "revoked",
        SignatureState::Invalid => "invalid",
    }
}

fn tier_str_and_level(tier: TrustTier) -> (&'static str, u8) {
    match tier {
        TrustTier::Official => ("official", 0),
        TrustTier::TrustedCreator => ("trusted_creator", 1),
        TrustTier::LocalUnsigned => ("local_unsigned", 2),
    }
}

fn compat_status_str(s: CompatStatus) -> &'static str {
    match s {
        CompatStatus::Perfect => "perfect",
        CompatStatus::Playable => "playable",
        CompatStatus::Ingame => "ingame",
        CompatStatus::Menus => "menus",
        CompatStatus::Boots => "boots",
        CompatStatus::Broken => "broken",
    }
}

fn compat_conf_str(c: CompatConfidence) -> &'static str {
    match c {
        CompatConfidence::DeviceVerified => "device-verified",
        CompatConfidence::CommunityTested => "community-tested",
        CompatConfidence::Experimental => "experimental",
    }
}

fn baseline_status_str(compat: BaselineCompatibility) -> String {
    match compat {
        BaselineCompatibility::InWindow => "in_window".to_string(),
        BaselineCompatibility::InWindowWithHolds(n) => format!("in_window_with_holds:{n}"),
        BaselineCompatibility::BelowFloor { .. } => "below_floor".to_string(),
        BaselineCompatibility::AboveCurrent { .. } => "above_current".to_string(),
    }
}

fn action_for_impact(impact: UpdateImpact) -> &'static str {
    match impact {
        UpdateImpact::None => "none",
        UpdateImpact::Meta => "meta_only",
        UpdateImpact::Play => "play_only",
        UpdateImpact::Content => "rebuild_content",
        UpdateImpact::Shaders => "rebuild_shaders",
        UpdateImpact::Code => "rebuild_code",
    }
}

fn change_kind_str(kind: ChangeKind) -> &'static str {
    match kind {
        ChangeKind::Added => "added",
        ChangeKind::Removed => "removed",
        ChangeKind::Modified => "modified",
    }
}

/// Validates and probes an in-memory `.pnk` v1 archive for UI capability sheets and CLI checks.
pub fn probe_kit_bytes(
    data: &[u8],
    policy: &TrustPolicy,
    window: Option<BaselineWindow>,
) -> Result<ProbeKitResult, PnkError> {
    let kit = crate::load(data, policy)?;
    let (tier, tier_level) = tier_str_and_level(kit.verification.tier);
    let m: &KitManifest = &kit.manifest;

    let modules = m
        .modules
        .iter()
        .map(|(k, v): (&String, &ModuleDigest)| {
            (
                k.clone(),
                ModuleDigestDto {
                    sha256: v.sha256.clone(),
                    code_sha256: v.code_sha256.clone(),
                    impact: v.impact.as_str().to_string(),
                },
            )
        })
        .collect();

    let cap = &kit.capability_policy;
    let capabilities = CapabilitySummaryDto {
        runtime_tuning: cap.runtime_tuning.as_str().to_string(),
        typed_patches: cap.typed_patches.as_str().to_string(),
        raw_code_cuts: cap.raw_code_cuts.as_str().to_string(),
        content_recipes: cap.content_recipes.as_str().to_string(),
        native_screen_fill: cap.native_screen_fill.as_str().to_string(),
        custom_readers: cap.custom_readers.as_str().to_string(),
        anchors: cap.anchors.as_str().to_string(),
        allow_raw_code_cuts: cap.allow_raw_code_cuts,
        raw_code_cuts_require_opt_in: cap.raw_code_cuts_require_opt_in,
        allow_wasm_readers: cap.allow_wasm_readers,
    };

    Ok(ProbeKitResult {
        id: m.id.clone(),
        title_id: m.title_id.clone(),
        name: m.name.clone(),
        version: m.version.clone(),
        summary: m.summary.clone(),
        authors: m.authors.clone(),
        license: m.license.clone(),
        engine_baseline: m.abi.engine_baseline,
        engine_holds: m
            .abi
            .engine_holds
            .iter()
            .map(|h| EngineHoldDto {
                gate: h.gate.clone(),
                reason: h.reason.clone(),
            })
            .collect(),
        baseline_status: window.map(|w| baseline_status_str(m.abi.check_baseline(w))),
        signature_state: sig_state_str(kit.verification.state).to_string(),
        tier: tier.to_string(),
        tier_level,
        verified_key_ids: kit.verification.verified_key_ids,
        delegated_by_root: kit.verification.delegated_by_root,
        delegation_role: kit.verification.delegation_role,
        capabilities,
        modules,
        compat_status: kit
            .compat
            .as_ref()
            .map(|c| compat_status_str(c.overall.status).to_string()),
        compat_confidence: kit
            .compat
            .as_ref()
            .map(|c| compat_conf_str(c.overall.confidence).to_string()),
        has_runtime_profile: kit.runtime.is_some(),
        has_patches: kit.patches.is_some(),
        has_anchors: kit.anchors.is_some(),
    })
}

/// Validates and probes a `.pnk` v1 file on disk.
pub fn probe_kit_file(
    pnk_path: &Path,
    policy: &TrustPolicy,
    window: Option<BaselineWindow>,
) -> Result<ProbeKitResult, PnkError> {
    let bytes = read_bounded_file(pnk_path, MAX_ARCHIVE_BYTES, "probe_kit")?;
    probe_kit_bytes(&bytes, policy, window)
}

struct StagingDirGuard(Option<PathBuf>);

impl Drop for StagingDirGuard {
    fn drop(&mut self) {
        if let Some(dir) = &self.0 {
            let _ = fs::remove_dir_all(dir);
        }
    }
}

fn write_atomic_bytes(out_path: &Path, bytes: &[u8]) -> Result<(), PnkError> {
    let parent = out_path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(parent)
        .map_err(|e| PnkError::new("io", format!("create parent dir {}: {e}", parent.display())))?;
    let seq = STAGING_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = parent.join(format!(".pnk-tmp-{}-{seq}", std::process::id()));
    if let Err(e) = fs::write(&tmp_path, bytes) {
        let _ = fs::remove_file(&tmp_path);
        return Err(PnkError::new("io", format!("write {}: {e}", tmp_path.display())));
    }
    if out_path.exists() {
        let _ = fs::remove_file(out_path);
    }
    if let Err(e) = fs::rename(&tmp_path, out_path) {
        let _ = fs::remove_file(&tmp_path);
        return Err(PnkError::new("io", format!("rename to {}: {e}", out_path.display())));
    }
    Ok(())
}

/// Verifies, checks tier policy, safely unpacks a `.pnk` v1 archive into `dest_dir`,
/// and compiles `profile/profile.bin` from `profile/runtime.toml` (or legacy `profile/game.tsv`).
pub fn install_kit_file(
    pnk_path: &Path,
    dest_dir: &Path,
    policy: &TrustPolicy,
    allow_tier2: bool,
) -> Result<InstallKitResult, PnkError> {
    let bytes = read_bounded_file(pnk_path, MAX_ARCHIVE_BYTES, "install_kit")?;
    let kit = crate::load(&bytes, policy)?;
    let (tier, tier_level) = tier_str_and_level(kit.verification.tier);
    if kit.verification.tier == TrustTier::LocalUnsigned && !allow_tier2 {
        return Err(PnkError::new(
            "tier_gate",
            "local/unsigned (.pnk Tier 2) kit requires explicit opt-in (`allow_tier2 = true`)",
        ));
    }

    // Prepare compiled profile.bin in memory before touching the filesystem.
    let profile_bin = if let Some(runtime) = &kit.runtime {
        let compiled = compile_profile_bin(runtime, kit.manifest.abi.engine_baseline);
        verify_profile_bin(&compiled).map_err(|e| PnkError::new("profile", e.to_string()))?;
        Some(compiled)
    } else if let Some(tsv_bytes) = kit.container.get("profile/game.tsv") {
        let conv = convert_game_tsv(&kit.manifest.title_id, tsv_bytes)
            .map_err(|e| PnkError::new("profile", format!("convert legacy game.tsv: {e}")))?;
        let compiled = compile_profile_bin(&conv.runtime, kit.manifest.abi.engine_baseline);
        verify_profile_bin(&compiled).map_err(|e| PnkError::new("profile", e.to_string()))?;
        Some(compiled)
    } else {
        None
    };

    let dest_parent = dest_dir
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(dest_parent)
        .map_err(|e| PnkError::new("io", format!("create parent {}: {e}", dest_parent.display())))?;
    let seq = STAGING_SEQ.fetch_add(1, Ordering::Relaxed);
    let staging = dest_parent.join(format!(".pnk-install-{}-{seq}", std::process::id()));
    fs::create_dir_all(&staging)
        .map_err(|e| PnkError::new("io", format!("create staging {}: {e}", staging.display())))?;
    let mut guard = StagingDirGuard(Some(staging.clone()));

    let mut extracted_files = 0usize;
    for (rel, data) in &kit.container.entries {
        if !is_valid_entry_path(rel, false) {
            return Err(PnkError::new("path", format!("unsafe archive entry path {rel:?}")));
        }
        validate_zero_game_data(rel)?;
        let out = staging.join(rel);
        if let Some(p) = out.parent() {
            fs::create_dir_all(p).map_err(|e| PnkError::new("io", format!("create {}: {e}", p.display())))?;
        }
        fs::write(&out, data).map_err(|e| PnkError::new("io", format!("write {}: {e}", out.display())))?;
        extracted_files += 1;
    }

    let (profile_bin_path, profile_bin_bytes) = if let Some(ref bin) = profile_bin {
        let rel = "profile/profile.bin";
        let staged_bin = staging.join(rel);
        if let Some(p) = staged_bin.parent() {
            fs::create_dir_all(p).map_err(|e| PnkError::new("io", format!("create {}: {e}", p.display())))?;
        }
        fs::write(&staged_bin, bin).map_err(|e| PnkError::new("io", format!("write {}: {e}", staged_bin.display())))?;
        (Some(dest_dir.join(rel).display().to_string()), bin.len())
    } else {
        (None, 0)
    };

    if !dest_dir.exists() {
        fs::rename(&staging, dest_dir)
            .map_err(|e| PnkError::new("io", format!("commit install dir {}: {e}", dest_dir.display())))?;
        guard.0 = None;
    } else {
        fs::create_dir_all(dest_dir)
            .map_err(|e| PnkError::new("io", format!("create dest dir {}: {e}", dest_dir.display())))?;
        for (rel, data) in &kit.container.entries {
            let target = dest_dir.join(rel);
            write_atomic_bytes(&target, data)?;
        }
        if let Some(ref bin) = profile_bin {
            write_atomic_bytes(&dest_dir.join("profile/profile.bin"), bin)?;
        }
    }

    Ok(InstallKitResult {
        id: kit.manifest.id,
        title_id: kit.manifest.title_id,
        version: kit.manifest.version,
        tier: tier.to_string(),
        tier_level,
        extracted_files,
        profile_bin_path,
        profile_bin_bytes,
        engine_baseline: kit.manifest.abi.engine_baseline,
    })
}

/// Compiles `profile/runtime.toml` (`pnk-runtime/1`) into a verified `profile.bin` at `out_profile_bin_path`.
pub fn compile_profile_file(
    runtime_toml_path: &Path,
    out_profile_bin_path: &Path,
    baseline_override: Option<u32>,
) -> Result<CompileProfileResult, PnkError> {
    let bytes = read_bounded_file(runtime_toml_path, MAX_MANIFEST_BYTES, "compile_profile")?;
    let runtime = parse_runtime_toml(&bytes)?;
    let baseline = baseline_override.unwrap_or(runtime.metadata.baseline);
    let bin = compile_profile_bin(&runtime, baseline);
    let hdr = verify_profile_bin(&bin).map_err(|e| PnkError::new("profile", e.to_string()))?;
    write_atomic_bytes(out_profile_bin_path, &bin)?;
    Ok(CompileProfileResult {
        title_id: hdr.title_id,
        engine_preset: hdr.engine_preset,
        engine_baseline: hdr.engine_baseline,
        bytes_written: bin.len(),
        rule_count: hdr.rule_count,
        option_count: hdr.option_count,
    })
}

/// Computes minimal update impact (`none` / `meta_only` / `play_only` / `rebuild_content` / `rebuild_shaders` /
/// `rebuild_code` / `fresh_install`) between an installed pack's `kit.toml` and a candidate `.pnk` archive.
pub fn diff_kit_impact_files(
    pnk_path: &Path,
    current_pack_dir: &Path,
    policy: &TrustPolicy,
) -> Result<DiffKitImpactResult, PnkError> {
    let bytes = read_bounded_file(pnk_path, MAX_ARCHIVE_BYTES, "diff_kit_impact")?;
    let candidate = crate::load(&bytes, policy)?;
    let installed_kit_toml = current_pack_dir.join("kit.toml");
    if !installed_kit_toml.exists() {
        return Ok(DiffKitImpactResult {
            id: candidate.manifest.id,
            title_id: candidate.manifest.title_id,
            installed_version: None,
            candidate_version: candidate.manifest.version,
            action: "fresh_install".to_string(),
            impact: UpdateImpact::Code.as_str().to_string(),
            metadata_changed: true,
            changes: Vec::new(),
        });
    }

    let old_bytes = read_bounded_file(&installed_kit_toml, MAX_MANIFEST_BYTES, "installed kit.toml")?;
    let old_manifest = parse_kit_manifest(&old_bytes)?;
    let diff = diff_kits(&old_manifest, &candidate.manifest);
    Ok(DiffKitImpactResult {
        id: candidate.manifest.id,
        title_id: candidate.manifest.title_id,
        installed_version: Some(old_manifest.version),
        candidate_version: candidate.manifest.version,
        action: action_for_impact(diff.impact).to_string(),
        impact: diff.impact.as_str().to_string(),
        metadata_changed: diff.metadata_changed,
        changes: diff
            .changes
            .into_iter()
            .map(|c| ModuleChangeDto {
                module: c.module,
                kind: change_kind_str(c.kind).to_string(),
                impact: c.impact.as_str().to_string(),
            })
            .collect(),
    })
}
