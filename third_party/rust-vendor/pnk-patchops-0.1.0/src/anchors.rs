//! Parser for `profile/anchors.toml` (`pnk-anchors/1`).

use pnk_format::manifest::{opt_str, parse_strict_toml, req_str};
use pnk_format::{Capabilities, PnkError};

use crate::patches::{PatchSite, parse_byte_pattern, parse_hex_bytes, parse_site};

/// Anchor category in `profile/anchors.toml`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AnchorKind {
    CodeHook,
    DataPtr,
    ObsGate,
}

impl AnchorKind {
    fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "code_hook" => Self::CodeHook,
            "data_ptr" => Self::DataPtr,
            "obs_gate" => Self::ObsGate,
            _ => return None,
        })
    }
}

/// One named game anchor in `profile/anchors.toml`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AnchorEntry {
    pub name: String,
    pub kind: AnchorKind,
    pub module: String,
    pub build: Option<String>,
    pub site: PatchSite,
    pub expect: Vec<u8>,
    pub pattern: Option<Vec<Option<u8>>>,
    pub abi: Option<String>,
    pub summary: Option<String>,
}

/// Parsed `profile/anchors.toml` (`pnk-anchors/1`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct AnchorsManifest {
    pub anchors: Vec<AnchorEntry>,
}

/// Parses `profile/anchors.toml` without checking kit capabilities.
pub fn parse_anchors(bytes: &[u8]) -> Result<AnchorsManifest, PnkError> {
    let doc = parse_strict_toml(bytes, "pnk-anchors/1", "profile/anchors.toml")?;
    let mut anchors = Vec::new();
    if let Some(arr) = doc.get("anchor") {
        let items = arr
            .as_array()
            .ok_or_else(|| PnkError::new("schema:anchor", "`anchor` must be an array of tables"))?;
        for (idx, item) in items.iter().enumerate() {
            let scope = format!("anchor[{}]", idx);
            let t = item
                .as_table()
                .ok_or_else(|| PnkError::new("schema:anchor", "entry must be a table"))?;
            let name = req_str(t, "name", &scope)?.to_string();
            let kind_s = req_str(t, "kind", &scope)?;
            let kind = AnchorKind::parse(kind_s)
                .ok_or_else(|| PnkError::new("schema:anchor.kind", format!("unknown anchor kind {:?}", kind_s)))?;
            let module = opt_str(t, "module", &scope)?.unwrap_or("main").to_string();
            let build = opt_str(t, "build", &scope)?.map(str::to_string);
            let site_val = t
                .get("site")
                .ok_or_else(|| PnkError::new("schema:anchor.site", "missing `site`"))?;
            let site = parse_site(site_val, &scope)?;
            let expect_s = req_str(t, "expect", &scope)?;
            let expect = parse_hex_bytes(expect_s)
                .ok_or_else(|| PnkError::new("schema:anchor.expect", "invalid hex bytes in `expect`"))?;
            let pattern = match opt_str(t, "pattern", &scope)? {
                None => None,
                Some(s) => Some(
                    parse_byte_pattern(s)
                        .ok_or_else(|| PnkError::new("schema:anchor.pattern", "invalid byte pattern"))?,
                ),
            };
            let abi = opt_str(t, "abi", &scope)?.map(str::to_string);
            let summary = opt_str(t, "summary", &scope)?.map(str::to_string);
            anchors.push(AnchorEntry {
                name,
                kind,
                module,
                build,
                site,
                expect,
                pattern,
                abi,
                summary,
            });
        }
    }
    Ok(AnchorsManifest { anchors })
}

/// Parses `profile/anchors.toml` and enforces `capabilities.anchors`.
pub fn parse_anchors_with_capabilities(bytes: &[u8], caps: &Capabilities) -> Result<AnchorsManifest, PnkError> {
    let manifest = parse_anchors(bytes)?;
    if !caps.anchors && !manifest.anchors.is_empty() {
        return Err(PnkError::new(
            "capability",
            "profile/anchors.toml defines anchors but capabilities.anchors is false",
        ));
    }
    Ok(manifest)
}
