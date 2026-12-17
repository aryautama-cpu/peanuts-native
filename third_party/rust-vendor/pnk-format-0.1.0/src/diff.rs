//! Granular update impact calculation between two `KitManifest` versions.

use std::collections::BTreeSet;

use crate::manifest::{KitManifest, ModuleDigest, UpdateImpact};

/// Kind of change for one module between an old and a new kit.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChangeKind {
    Added,
    Removed,
    Modified,
}

/// One changed module reported by [`diff_kits`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ModuleChange {
    pub module: String,
    pub kind: ChangeKind,
    pub impact: UpdateImpact,
}

/// Detailed diff between an installed kit and a candidate update.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KitDiff {
    pub impact: UpdateImpact,
    pub changes: Vec<ModuleChange>,
    pub metadata_changed: bool,
}

/// Alias for [`KitDiff`].
pub type UpdateDiff = KitDiff;

/// Default impact class for a module name when not overridden or when removed.
pub fn default_module_impact(module: &str) -> UpdateImpact {
    match module {
        "compat" => UpdateImpact::Meta,
        "seeds" | "presets" | "ux" => UpdateImpact::Play,
        "content" | "display" => UpdateImpact::Content,
        "shaders" => UpdateImpact::Shaders,
        "profile" | "mods" | "readers" => UpdateImpact::Code,
        _ => UpdateImpact::Code,
    }
}

/// Impact of a module whose digest changed. A module that declares `code_sha256` rises to `code` only when that
/// part changed (or when only one side declares it, so the change cannot be ruled out); otherwise the declared
/// impacts hold.
fn modified_impact(o: &ModuleDigest, n: &ModuleDigest) -> UpdateImpact {
    let declared = n.impact.max(o.impact);
    match (&o.code_sha256, &n.code_sha256) {
        (None, None) => declared,
        (Some(a), Some(b)) if a == b => declared,
        _ => declared.max(UpdateImpact::Code),
    }
}

/// Computes the minimal [`UpdateImpact`] needed to update from `old` to `new`.
pub fn diff_impact(old: &KitManifest, new: &KitManifest) -> UpdateImpact {
    diff_kits(old, new).impact
}

/// Computes a detailed [`KitDiff`] between `old` and `new`.
pub fn diff_kits(old: &KitManifest, new: &KitManifest) -> KitDiff {
    let mut names = BTreeSet::new();
    for k in old.modules.keys() {
        names.insert(k.clone());
    }
    for k in new.modules.keys() {
        names.insert(k.clone());
    }

    let mut changes = Vec::new();
    let mut max_impact = UpdateImpact::None;

    for name in names {
        match (old.modules.get(&name), new.modules.get(&name)) {
            (None, Some(n)) => {
                let impact = if n.code_sha256.is_some() {
                    n.impact.max(UpdateImpact::Code)
                } else {
                    n.impact
                };
                max_impact = max_impact.max(impact);
                changes.push(ModuleChange {
                    module: name,
                    kind: ChangeKind::Added,
                    impact,
                });
            }
            (Some(o), None) => {
                let impact = o.impact.max(default_module_impact(&name));
                max_impact = max_impact.max(impact);
                changes.push(ModuleChange {
                    module: name,
                    kind: ChangeKind::Removed,
                    impact,
                });
            }
            (Some(o), Some(n)) if o.sha256 != n.sha256 => {
                let impact = modified_impact(o, n);
                max_impact = max_impact.max(impact);
                changes.push(ModuleChange {
                    module: name,
                    kind: ChangeKind::Modified,
                    impact,
                });
            }
            (Some(_), Some(_)) => {}
            (None, None) => {}
        }
    }

    let metadata_changed = old.version != new.version
        || old.name != new.name
        || old.released != new.released
        || old.summary != new.summary
        || old.authors != new.authors
        || old.builds != new.builds;

    if max_impact == UpdateImpact::None && metadata_changed {
        max_impact = UpdateImpact::Meta;
    }

    KitDiff {
        impact: max_impact,
        changes,
        metadata_changed,
    }
}
