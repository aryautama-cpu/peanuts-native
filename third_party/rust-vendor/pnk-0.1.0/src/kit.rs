// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! Top-level `.pnk` v1 loader enforcing container structure, signatures, module digests, capabilities,
//! patch-ops, anchors, and runtime profiles.

use pnk_format::{
    CapabilityDecision, CompatReport, KitDiff, KitManifest, KitVerification, PnkContainer, PnkError, TrustPolicy,
    TrustTier, diff_kits, evaluate_capabilities, open_container, parse_compat_report, parse_kit_manifest,
    verify_kit_signature_with_cert,
};
use pnk_patchops::{AnchorsManifest, PatchManifest, parse_anchors_with_capabilities, parse_patches_with_capabilities};
use pnk_profile::{ResolvedBuild, RuntimeProfile, parse_runtime_toml, resolve_build_in};

/// A fully verified and loaded `.pnk` v1 kit.
#[derive(Debug, Clone)]
pub struct PnkKit {
    pub container: PnkContainer,
    pub manifest: KitManifest,
    pub verification: KitVerification,
    pub capability_policy: CapabilityDecision,
    pub compat: Option<CompatReport>,
    pub patches: Option<PatchManifest>,
    pub anchors: Option<AnchorsManifest>,
    pub runtime: Option<RuntimeProfile>,
}

impl PnkKit {
    /// Resolves shader layers, build status, and prewarm seed index for a dumped `main` build ID.
    pub fn resolve_build(&self, build_id: &str) -> ResolvedBuild {
        resolve_build_in(&self.manifest, &self.container.entries, build_id)
    }

    /// Computes granular update impact (`meta` / `play` / `content` / `shaders` / `code`) against a newer kit.
    pub fn diff_against(&self, newer: &PnkKit) -> KitDiff {
        diff_kits(&self.manifest, &newer.manifest)
    }
}

fn verify_modules(container: &PnkContainer, manifest: &KitManifest) -> Result<(), PnkError> {
    let actual = container.module_digests()?;
    for (module, expected) in &manifest.modules {
        let Some(got) = actual.get(module) else {
            return Err(PnkError::new(
                "digest",
                format!("module {module:?} is declared in [modules] but has no files in the archive"),
            ));
        };
        if got != &expected.sha256 {
            return Err(PnkError::new(
                "digest",
                format!(
                    "module {module:?} SHA-256 mismatch (expected {}, got {got})",
                    expected.sha256
                ),
            ));
        }
    }
    for module in actual.keys() {
        if !manifest.modules.contains_key(module) {
            return Err(PnkError::new(
                "digest",
                format!("archive contains files for module {module:?} which is missing from [modules]"),
            ));
        }
    }
    Ok(())
}

fn enforce_module_capabilities(
    container: &PnkContainer,
    manifest: &KitManifest,
    tier: TrustTier,
) -> Result<(), PnkError> {
    let caps = &manifest.capabilities;
    if !caps.content_recipes && container.entries.keys().any(|k| k.starts_with("content/")) {
        return Err(PnkError::new(
            "capability",
            "archive contains content/ but capabilities.content_recipes is false",
        ));
    }
    if !caps.native_screen_fill && container.entries.keys().any(|k| k.starts_with("display/")) {
        return Err(PnkError::new(
            "capability",
            "archive contains display/ but capabilities.native_screen_fill is false",
        ));
    }
    if !caps.custom_readers && container.entries.keys().any(|k| k.starts_with("readers/")) {
        return Err(PnkError::new(
            "capability",
            "archive contains readers/ but capabilities.custom_readers is false",
        ));
    }
    if !caps.anchors && container.get("profile/anchors.toml").is_some() {
        return Err(PnkError::new(
            "capability",
            "archive contains profile/anchors.toml but capabilities.anchors is false",
        ));
    }
    if tier != TrustTier::Official
        && container
            .entries
            .keys()
            .any(|k| k.starts_with("readers/") && k.to_ascii_lowercase().ends_with(".wasm"))
    {
        return Err(PnkError::new(
            "capability",
            "readers/*.wasm requires TrustTier::Official signature",
        ));
    }
    Ok(())
}

/// Reads and verifies an untrusted `.pnk` v1 archive byte slice against `policy`.
pub fn load(data: &[u8], policy: &TrustPolicy) -> Result<PnkKit, PnkError> {
    let container = open_container(data)?;
    let manifest = parse_kit_manifest(container.kit_toml())?;
    let verification = verify_kit_signature_with_cert(
        container.kit_toml(),
        container.kit_sig(),
        container.kit_cert(),
        &manifest.title_id,
        &manifest.signers,
        policy,
    )?;
    verify_modules(&container, &manifest)?;
    enforce_module_capabilities(&container, &manifest, verification.tier)?;

    let compat = match container.compat_toml() {
        Some(bytes) => Some(parse_compat_report(bytes)?),
        None => None,
    };
    let patches = match container.get("profile/patches.toml") {
        Some(bytes) => Some(parse_patches_with_capabilities(bytes, &manifest.capabilities)?),
        None => None,
    };
    let anchors = match container.get("profile/anchors.toml") {
        Some(bytes) => Some(parse_anchors_with_capabilities(bytes, &manifest.capabilities)?),
        None => None,
    };
    let runtime = match container.get("profile/runtime.toml") {
        Some(bytes) => Some(parse_runtime_toml(bytes)?),
        None => None,
    };

    let capability_policy = evaluate_capabilities(verification.tier, &manifest.capabilities);

    Ok(PnkKit {
        container,
        manifest,
        verification,
        capability_policy,
        compat,
        patches,
        anchors,
        runtime,
    })
}
