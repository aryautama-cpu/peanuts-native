//! Multi-version game build and layered shader table resolution.

use std::collections::BTreeMap;

use pnk_format::{BuildEntry, BuildStatus, KitManifest, ShaderResolutionMode};

/// How a runtime `build_id` matched `[builds."<ver>"]`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BuildMatchKind {
    Exact,
    Prefix,
    UnlistedFallback,
}

/// Resolved shader table paths for a game build.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ShaderPlan {
    BaseOnly {
        base_dir: String,
        files: Vec<String>,
    },
    Layered {
        base_dir: String,
        delta_dir: String,
        base_files: Vec<String>,
        delta_files: Vec<String>,
    },
    Standalone {
        dir: String,
        files: Vec<String>,
    },
}

impl ShaderPlan {
    /// Returns all resolved shader file paths in load order (`base` before `delta`).
    pub fn all_files(&self) -> Vec<&str> {
        match self {
            ShaderPlan::BaseOnly { files, .. } => files.iter().map(String::as_str).collect(),
            ShaderPlan::Layered {
                base_files,
                delta_files,
                ..
            } => base_files
                .iter()
                .chain(delta_files.iter())
                .map(String::as_str)
                .collect(),
            ShaderPlan::Standalone { files, .. } => files.iter().map(String::as_str).collect(),
        }
    }
}

/// Resolved build metadata, shader layers, and prewarm seed index.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResolvedBuild {
    pub version: Option<String>,
    pub build_id: String,
    pub status: BuildStatus,
    pub match_kind: BuildMatchKind,
    pub shader_mode: ShaderResolutionMode,
    pub shader_plan: ShaderPlan,
    pub seeds_index: Option<String>,
}

/// Alias for [`ResolvedBuild`].
pub type BuildResolution = ResolvedBuild;

/// Resolves a player's dumped `build_id` against [`KitManifest`] builds and archive shader files.
#[derive(Debug, Clone, Copy, Default)]
pub struct BuildResolver;

impl BuildResolver {
    /// Resolves `build_id` against `manifest.builds` and `entries`.
    pub fn resolve(manifest: &KitManifest, entries: &BTreeMap<String, Vec<u8>>, build_id: &str) -> BuildResolution {
        resolve_build_in(manifest, entries, build_id)
    }
}

fn build_id_matches(declared: &str, runtime: &str) -> Option<BuildMatchKind> {
    let a = declared.to_ascii_lowercase();
    let b = runtime.to_ascii_lowercase();
    if a == b {
        return Some(BuildMatchKind::Exact);
    }
    let min_len = a.len().min(b.len());
    if min_len >= 16 && (a.starts_with(&b) || b.starts_with(&a)) {
        return Some(BuildMatchKind::Prefix);
    }
    None
}

fn collect_dir_files(entries: &BTreeMap<String, Vec<u8>>, prefix: &str) -> Vec<String> {
    let normalized = if prefix.ends_with('/') {
        prefix.to_string()
    } else {
        format!("{}/", prefix)
    };
    entries.keys().filter(|k| k.starts_with(&normalized)).cloned().collect()
}

fn build_shader_plan(entries: &BTreeMap<String, Vec<u8>>, mode: &ShaderResolutionMode) -> ShaderPlan {
    let base_dir = "shaders/base".to_string();
    match mode {
        ShaderResolutionMode::Base => ShaderPlan::BaseOnly {
            files: collect_dir_files(entries, &base_dir),
            base_dir,
        },
        ShaderResolutionMode::BasePlus(rel) => {
            let delta_dir = format!("shaders/{}", rel);
            ShaderPlan::Layered {
                base_files: collect_dir_files(entries, &base_dir),
                delta_files: collect_dir_files(entries, &delta_dir),
                base_dir,
                delta_dir,
            }
        }
        ShaderResolutionMode::Standalone(rel) => {
            let dir = format!("shaders/{}", rel);
            ShaderPlan::Standalone {
                files: collect_dir_files(entries, &dir),
                dir,
            }
        }
    }
}

/// Resolves a player's dumped `build_id` against `manifest.builds` and the archive's `shaders/` files.
pub fn resolve_build_in(manifest: &KitManifest, entries: &BTreeMap<String, Vec<u8>>, build_id: &str) -> ResolvedBuild {
    let mut matched: Option<(&BuildEntry, BuildMatchKind)> = None;
    for entry in manifest.builds.values() {
        if let Some(kind) = build_id_matches(&entry.main, build_id) {
            match kind {
                BuildMatchKind::Exact => {
                    matched = Some((entry, BuildMatchKind::Exact));
                    break;
                }
                BuildMatchKind::Prefix if matched.is_none() => {
                    matched = Some((entry, BuildMatchKind::Prefix));
                }
                _ => {}
            }
        }
    }

    if let Some((entry, match_kind)) = matched {
        return ResolvedBuild {
            version: Some(entry.version.clone()),
            build_id: build_id.to_string(),
            status: entry.status,
            match_kind,
            shader_mode: entry.shaders.clone(),
            shader_plan: build_shader_plan(entries, &entry.shaders),
            seeds_index: entry.seeds.clone(),
        };
    }

    let fallback_mode = ShaderResolutionMode::Base;
    ResolvedBuild {
        version: None,
        build_id: build_id.to_string(),
        status: BuildStatus::Untested,
        match_kind: BuildMatchKind::UnlistedFallback,
        shader_plan: build_shader_plan(entries, &fallback_mode),
        shader_mode: fallback_mode,
        seeds_index: None,
    }
}
