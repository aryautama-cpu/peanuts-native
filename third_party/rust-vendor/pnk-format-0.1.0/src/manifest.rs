//! Parsers for `kit.toml` (`pnk/1`, including `[abi]` baselines & holds) and `compat.toml` (`pnk-compat/1`).

use std::collections::BTreeMap;

use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use toml::Value;

use crate::container::{KNOWN_MODULES, is_valid_entry_path};
use crate::error::PnkError;

/// Decodes UTF-8 without BOM and refuses CR (`0x0D`) bytes per `pnk-1.md` section 2.
pub fn decode_strict_utf8_lf<'a>(bytes: &'a [u8], context: &str) -> Result<&'a str, PnkError> {
    if bytes.starts_with(&[0xEF, 0xBB, 0xBF]) {
        return Err(PnkError::new("encoding", format!("{context}: UTF-8 BOM is forbidden")));
    }
    if bytes.contains(&b'\r') {
        return Err(PnkError::new(
            "encoding",
            format!("{context}: CR (0x0D) line endings are forbidden"),
        ));
    }
    std::str::from_utf8(bytes).map_err(|e| PnkError::new("encoding", format!("{context}: invalid UTF-8: {e}")))
}

fn check_no_datetime_and_depth(val: &Value, depth: usize, context: &str) -> Result<(), PnkError> {
    if depth > 128 {
        return Err(PnkError::new("toml", format!("{context}: nesting exceeds 128 levels")));
    }
    match val {
        Value::Datetime(_) => Err(PnkError::new(
            "toml",
            format!("{context}: TOML datetime literals are forbidden"),
        )),
        Value::Array(arr) => {
            for item in arr {
                check_no_datetime_and_depth(item, depth + 1, context)?;
            }
            Ok(())
        }
        Value::Table(tbl) => {
            for (_, v) in tbl {
                check_no_datetime_and_depth(v, depth + 1, context)?;
            }
            Ok(())
        }
        _ => Ok(()),
    }
}

fn first_top_level_key(text: &str) -> Option<&str> {
    for line in text.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if trimmed.starts_with('[') {
            return None;
        }
        let (key, _) = trimmed.split_once('=')?;
        return Some(key.trim().trim_matches('"').trim_matches('\''));
    }
    None
}

/// Parses UTF-8 LF-only TOML 1.0 text and verifies `format = expected_format` is its first key.
pub fn parse_strict_toml(
    bytes: &[u8],
    expected_format: &str,
    context: &str,
) -> Result<toml::map::Map<String, Value>, PnkError> {
    let text = decode_strict_utf8_lf(bytes, context)?;
    if first_top_level_key(text) != Some("format") {
        return Err(PnkError::new(
            "format",
            format!("{context}: `format = {expected_format:?}` must be the first key"),
        ));
    }
    let root: Value = toml::from_str(text).map_err(|e| PnkError::new("toml", format!("{context}: {e}")))?;
    check_no_datetime_and_depth(&root, 0, context)?;
    let doc = root
        .as_table()
        .cloned()
        .ok_or_else(|| PnkError::new("toml", format!("{context}: root must be a table")))?;
    if doc.get("format").and_then(Value::as_str) != Some(expected_format) {
        return Err(PnkError::new(
            "format",
            format!("{context}: expected format = {expected_format:?}"),
        ));
    }
    Ok(doc)
}

pub fn is_hex(s: &str, min_len: usize, max_len: usize, lower_only: bool) -> bool {
    (min_len..=max_len).contains(&s.len())
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b) || (!lower_only && (b'A'..=b'F').contains(&b)))
}

pub type TomlTable = toml::map::Map<String, Value>;
type Table = TomlTable;

pub fn req_str<'a>(t: &'a Table, key: &str, scope: &str) -> Result<&'a str, PnkError> {
    match t.get(key).and_then(Value::as_str) {
        Some(s) if !s.is_empty() => Ok(s),
        _ => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a non-empty string"),
        )),
    }
}

pub fn opt_str<'a>(t: &'a Table, key: &str, scope: &str) -> Result<Option<&'a str>, PnkError> {
    match t.get(key) {
        None => Ok(None),
        Some(Value::String(s)) => Ok(Some(s.as_str())),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a string"),
        )),
    }
}

pub fn req_table<'a>(t: &'a Table, key: &str, scope: &str) -> Result<&'a Table, PnkError> {
    match t.get(key).and_then(Value::as_table) {
        Some(sub) => Ok(sub),
        None => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a table"),
        )),
    }
}

pub fn opt_table<'a>(t: &'a Table, key: &str, scope: &str) -> Result<Option<&'a Table>, PnkError> {
    match t.get(key) {
        None => Ok(None),
        Some(Value::Table(sub)) => Ok(Some(sub)),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a table"),
        )),
    }
}

pub fn opt_bool(t: &Table, key: &str, default: bool, scope: &str) -> Result<bool, PnkError> {
    match t.get(key) {
        None => Ok(default),
        Some(Value::Boolean(b)) => Ok(*b),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a boolean"),
        )),
    }
}

pub fn opt_pos_u32(t: &Table, key: &str, scope: &str) -> Result<Option<u32>, PnkError> {
    match t.get(key) {
        None => Ok(None),
        Some(Value::Integer(v)) if (1..=u32::MAX as i64).contains(v) => Ok(Some(*v as u32)),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a positive 32-bit integer"),
        )),
    }
}

pub fn req_pos_u32(t: &Table, key: &str, scope: &str) -> Result<u32, PnkError> {
    opt_pos_u32(t, key, scope)?.ok_or_else(|| {
        PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a positive 32-bit integer"),
        )
    })
}

pub fn opt_u32(t: &Table, key: &str, default: u32, scope: &str) -> Result<u32, PnkError> {
    match t.get(key) {
        None => Ok(default),
        Some(Value::Integer(v)) if (0..=u32::MAX as i64).contains(v) => Ok(*v as u32),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a non-negative 32-bit integer"),
        )),
    }
}

pub fn opt_str_list(t: &Table, key: &str, scope: &str) -> Result<Vec<String>, PnkError> {
    match t.get(key) {
        None => Ok(Vec::new()),
        Some(Value::Array(arr)) => arr
            .iter()
            .map(|v| {
                v.as_str().map(str::to_string).ok_or_else(|| {
                    PnkError::new(
                        format!("schema:{scope}.{key}"),
                        format!("{scope}.{key} must be an array of strings"),
                    )
                })
            })
            .collect(),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be an array of strings"),
        )),
    }
}

pub fn opt_f64(t: &Table, key: &str, scope: &str) -> Result<Option<f64>, PnkError> {
    match t.get(key) {
        None => Ok(None),
        Some(Value::Float(f)) if f.is_finite() => Ok(Some(*f)),
        Some(Value::Integer(i)) => Ok(Some(*i as f64)),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a finite number"),
        )),
    }
}

pub fn opt_nonneg_f64(t: &Table, key: &str, scope: &str) -> Result<Option<f64>, PnkError> {
    match opt_f64(t, key, scope)? {
        Some(v) if v < 0.0 => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a non-negative finite number"),
        )),
        other => Ok(other),
    }
}

/// Explicit hold on a specific epoch gate in `[abi].engine_holds`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EngineHold {
    pub gate: String,
    pub reason: String,
}

/// Loader, shader chain, and epoch baseline constraints from `[abi]`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AbiSpec {
    pub core_api: u32,
    pub min_app: String,
    pub profile_schema: u32,
    pub shader_chain: u32,
    pub engine_baseline: u32,
    pub engine_holds: Vec<EngineHold>,
}

/// Core release epoch window `[floor .. current]` supported by an app build.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BaselineWindow {
    pub floor: u32,
    pub current: u32,
}

/// Result of checking a kit's `engine_baseline` against the app's `[floor .. current]` window.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BaselineCompatibility {
    /// `floor <= engine_baseline <= current` and no holds.
    InWindow,
    /// `floor <= engine_baseline <= current` with explicit `engine_holds`.
    InWindowWithHolds(usize),
    /// `engine_baseline < floor`: retired gate path deleted, silent kit update needed.
    BelowFloor { baseline: u32, floor: u32 },
    /// `engine_baseline > current`: kit targets a newer app version.
    AboveCurrent { baseline: u32, current: u32 },
}

impl AbiSpec {
    pub fn check_baseline(&self, window: BaselineWindow) -> BaselineCompatibility {
        if self.engine_baseline < window.floor {
            BaselineCompatibility::BelowFloor {
                baseline: self.engine_baseline,
                floor: window.floor,
            }
        } else if self.engine_baseline > window.current {
            BaselineCompatibility::AboveCurrent {
                baseline: self.engine_baseline,
                current: window.current,
            }
        } else if !self.engine_holds.is_empty() {
            BaselineCompatibility::InWindowWithHolds(self.engine_holds.len())
        } else {
            BaselineCompatibility::InWindow
        }
    }
}

/// Game engine classification in `[game]`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GameEngine {
    Nintendo,
    Ue4,
    Ue5,
    Unity,
    Custom,
    Unknown,
}

impl GameEngine {
    fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "nintendo" => Self::Nintendo,
            "ue4" => Self::Ue4,
            "ue5" => Self::Ue5,
            "unity" => Self::Unity,
            "custom" => Self::Custom,
            "unknown" => Self::Unknown,
            _ => return None,
        })
    }
}

/// Target game identity from `[game]`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GameSpec {
    pub program_id: String,
    pub engine: GameEngine,
    pub category: Option<String>,
    pub romfs_marker: Option<String>,
}

/// Support confidence for a specific game build in `[builds."<ver>"]`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BuildStatus {
    Verified,
    Supported,
    Experimental,
    Untested,
}

impl BuildStatus {
    fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "verified" => Self::Verified,
            "supported" => Self::Supported,
            "experimental" => Self::Experimental,
            "untested" => Self::Untested,
            _ => return None,
        })
    }
}

/// How shader tables are resolved for a specific game build.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ShaderResolutionMode {
    Base,
    BasePlus(String),
    Standalone(String),
}

impl ShaderResolutionMode {
    pub fn parse(s: &str) -> Result<Self, PnkError> {
        if s == "base" {
            return Ok(Self::Base);
        }
        if let Some(dir) = s.strip_prefix("base+") {
            if !is_valid_entry_path(dir, false) || dir == "base" {
                return Err(PnkError::new(
                    "schema:builds.shaders",
                    format!("invalid shader delta path {dir:?}"),
                ));
            }
            return Ok(Self::BasePlus(dir.to_string()));
        }
        if let Some(dir) = s.strip_prefix("standalone:") {
            if !is_valid_entry_path(dir, false) {
                return Err(PnkError::new(
                    "schema:builds.shaders",
                    format!("invalid standalone shader path {dir:?}"),
                ));
            }
            return Ok(Self::Standalone(dir.to_string()));
        }
        Err(PnkError::new(
            "schema:builds.shaders",
            format!("shaders must be \"base\", \"base+<dir>\", or \"standalone:<dir>\", got {s:?}"),
        ))
    }
}

/// Per-version build entry under `[builds."<ver>"]`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BuildEntry {
    pub version: String,
    pub main: String,
    pub sdk: Option<String>,
    pub status: BuildStatus,
    pub shaders: ShaderResolutionMode,
    pub seeds: Option<String>,
}

/// Upfront capability declarations in `[capabilities]`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Capabilities {
    pub runtime_tuning: bool,
    pub typed_patches: bool,
    pub raw_code_cuts: bool,
    pub content_recipes: bool,
    pub native_screen_fill: bool,
    pub custom_readers: bool,
    pub anchors: bool,
}

/// Granular update impact class, ordered from lowest to highest rebuild cost.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum UpdateImpact {
    None,
    Meta,
    Play,
    Content,
    Shaders,
    Code,
}

impl UpdateImpact {
    pub fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "meta" => Self::Meta,
            "play" => Self::Play,
            "content" => Self::Content,
            "shaders" => Self::Shaders,
            "code" => Self::Code,
            _ => return None,
        })
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::None => "none",
            Self::Meta => "meta",
            Self::Play => "play",
            Self::Content => "content",
            Self::Shaders => "shaders",
            Self::Code => "code",
        }
    }
}

/// Declared SHA-256 digest and update impact for one module in `[modules]`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ModuleDigest {
    pub sha256: String,
    pub code_sha256: Option<String>,
    pub impact: UpdateImpact,
}

/// Parsed `kit.toml` manifest (`pnk/1`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KitManifest {
    pub id: String,
    pub title_id: String,
    pub name: String,
    pub version: String,
    pub released: Option<String>,
    pub authors: Vec<String>,
    pub license: Option<String>,
    pub source: Option<String>,
    pub summary: Option<String>,
    pub signers: Vec<[u8; 32]>,
    pub abi: AbiSpec,
    pub game: GameSpec,
    pub builds: BTreeMap<String, BuildEntry>,
    pub capabilities: Capabilities,
    pub modules: BTreeMap<String, ModuleDigest>,
}

fn parse_signers(doc: &Table) -> Result<Vec<[u8; 32]>, PnkError> {
    let list = opt_str_list(doc, "signers", "kit")?;
    let mut keys = Vec::with_capacity(list.len());
    for raw in list {
        let decoded = STANDARD
            .decode(&raw)
            .ok()
            .and_then(|v| <[u8; 32]>::try_from(v).ok())
            .ok_or_else(|| PnkError::new("schema:kit.signers", "each signer must be a 32-byte base64 Ed25519 key"))?;
        keys.push(decoded);
    }
    Ok(keys)
}

fn parse_engine_holds(abi_tbl: &Table) -> Result<Vec<EngineHold>, PnkError> {
    let Some(val) = abi_tbl.get("engine_holds") else {
        return Ok(Vec::new());
    };
    let arr = val
        .as_array()
        .ok_or_else(|| PnkError::new("schema:abi.engine_holds", "abi.engine_holds must be an array of tables"))?;
    let mut holds = Vec::with_capacity(arr.len());
    for (idx, item) in arr.iter().enumerate() {
        let t = item.as_table().ok_or_else(|| {
            PnkError::new(
                "schema:abi.engine_holds",
                format!("abi.engine_holds[{idx}] must be a table"),
            )
        })?;
        let scope = format!("abi.engine_holds[{idx}]");
        let gate = req_str(t, "gate", &scope)?.to_string();
        let reason = req_str(t, "reason", &scope)?.to_string();
        holds.push(EngineHold { gate, reason });
    }
    Ok(holds)
}

fn parse_builds(doc: &Table) -> Result<BTreeMap<String, BuildEntry>, PnkError> {
    let mut builds = BTreeMap::new();
    let Some(tbl) = opt_table(doc, "builds", "kit")? else {
        return Ok(builds);
    };
    for (ver, val) in tbl.iter() {
        if ver.is_empty() {
            return Err(PnkError::new("schema:builds", "build version key cannot be empty"));
        }
        let b = val
            .as_table()
            .ok_or_else(|| PnkError::new("schema:builds", format!("builds.{ver:?} must be a table")))?;
        let scope = format!("builds.{ver}");
        let main = req_str(b, "main", &scope)?;
        if !is_hex(main, 1, 64, false) {
            return Err(PnkError::new(
                "schema:builds.main",
                format!("{ver}: main must be 1..64 hex digits"),
            ));
        }
        let sdk = match opt_str(b, "sdk", &scope)? {
            Some(s) => {
                if !is_hex(s, 1, 64, false) {
                    return Err(PnkError::new(
                        "schema:builds.sdk",
                        format!("{ver}: sdk must be 1..64 hex digits"),
                    ));
                }
                Some(s.to_string())
            }
            None => None,
        };
        let status_str = req_str(b, "status", &scope)?;
        let status = BuildStatus::parse(status_str).ok_or_else(|| {
            PnkError::new(
                "schema:builds.status",
                format!("{ver}: unknown build status {status_str:?}"),
            )
        })?;
        let shaders = match opt_str(b, "shaders", &scope)? {
            Some(s) => ShaderResolutionMode::parse(s)?,
            None => ShaderResolutionMode::Base,
        };
        let seeds = match opt_str(b, "seeds", &scope)? {
            Some(s) => {
                if !is_valid_entry_path(s, false) {
                    return Err(PnkError::new(
                        "schema:builds.seeds",
                        format!("{ver}: invalid seeds path {s:?}"),
                    ));
                }
                Some(s.to_string())
            }
            None => None,
        };
        builds.insert(
            ver.to_string(),
            BuildEntry {
                version: ver.to_string(),
                main: main.to_string(),
                sdk,
                status,
                shaders,
                seeds,
            },
        );
    }
    Ok(builds)
}

fn parse_modules(doc: &Table) -> Result<BTreeMap<String, ModuleDigest>, PnkError> {
    let tbl = req_table(doc, "modules", "kit")?;
    let mut modules = BTreeMap::new();
    for (name, val) in tbl.iter() {
        if !KNOWN_MODULES.contains(&name.as_str()) {
            return Err(PnkError::new(
                "schema:modules",
                format!("unknown module {name:?} in [modules]"),
            ));
        }
        let m = val
            .as_table()
            .ok_or_else(|| PnkError::new("schema:modules", format!("modules.{name} must be a table")))?;
        let scope = format!("modules.{name}");
        let sha256 = req_str(m, "sha256", &scope)?;
        if !is_hex(sha256, 64, 64, true) {
            return Err(PnkError::new(
                "schema:modules.sha256",
                format!("{name}: sha256 must be 64 lower-case hex digits"),
            ));
        }
        let code_sha256 = match opt_str(m, "code_sha256", &scope)? {
            Some(s) => {
                if !is_hex(s, 64, 64, true) {
                    return Err(PnkError::new(
                        "schema:modules.code_sha256",
                        format!("{name}: code_sha256 must be 64 lower-case hex digits"),
                    ));
                }
                Some(s.to_string())
            }
            None => None,
        };
        let impact_str = req_str(m, "impact", &scope)?;
        let impact = UpdateImpact::parse(impact_str).ok_or_else(|| {
            PnkError::new(
                "schema:modules.impact",
                format!("{name}: unknown impact {impact_str:?}"),
            )
        })?;
        modules.insert(
            name.to_string(),
            ModuleDigest {
                sha256: sha256.to_string(),
                code_sha256,
                impact,
            },
        );
    }
    if !modules.contains_key("profile") {
        return Err(PnkError::new("schema:modules", "[modules] must include `profile`"));
    }
    Ok(modules)
}

/// Parses and validates `kit.toml` (`pnk/1`).
pub fn parse_kit_manifest(bytes: &[u8]) -> Result<KitManifest, PnkError> {
    let doc = parse_strict_toml(bytes, "pnk/1", "kit.toml")?;
    let id = req_str(&doc, "id", "kit")?.to_string();
    let title_id = req_str(&doc, "title_id", "kit")?;
    if !is_hex(title_id, 16, 16, false) {
        return Err(PnkError::new(
            "schema:kit.title_id",
            "title_id must be 16 hexadecimal digits",
        ));
    }
    let name = req_str(&doc, "name", "kit")?.to_string();
    let version = req_str(&doc, "version", "kit")?.to_string();
    let released = opt_str(&doc, "released", "kit")?.map(str::to_string);
    let authors = opt_str_list(&doc, "authors", "kit")?;
    let license = opt_str(&doc, "license", "kit")?.map(str::to_string);
    let source = opt_str(&doc, "source", "kit")?.map(str::to_string);
    let summary = opt_str(&doc, "summary", "kit")?.map(str::to_string);
    let signers = parse_signers(&doc)?;

    let abi_tbl = req_table(&doc, "abi", "kit")?;
    let abi = AbiSpec {
        core_api: req_pos_u32(abi_tbl, "core_api", "abi")?,
        min_app: req_str(abi_tbl, "min_app", "abi")?.to_string(),
        profile_schema: req_pos_u32(abi_tbl, "profile_schema", "abi")?,
        shader_chain: req_pos_u32(abi_tbl, "shader_chain", "abi")?,
        engine_baseline: opt_pos_u32(abi_tbl, "engine_baseline", "abi")?.unwrap_or(0),
        engine_holds: parse_engine_holds(abi_tbl)?,
    };

    let game_tbl = req_table(&doc, "game", "kit")?;
    let program_id = req_str(game_tbl, "program_id", "game")?;
    if !is_hex(program_id, 16, 16, false) || !program_id.eq_ignore_ascii_case(title_id) {
        return Err(PnkError::new(
            "schema:game.program_id",
            "game.program_id must be 16 hex digits matching title_id",
        ));
    }
    let engine_str = req_str(game_tbl, "engine", "game")?;
    let engine = GameEngine::parse(engine_str)
        .ok_or_else(|| PnkError::new("schema:game.engine", format!("unknown game engine {engine_str:?}")))?;
    let game = GameSpec {
        program_id: program_id.to_string(),
        engine,
        category: opt_str(game_tbl, "category", "game")?.map(str::to_string),
        romfs_marker: opt_str(game_tbl, "romfs_marker", "game")?.map(str::to_string),
    };

    let cap_tbl = req_table(&doc, "capabilities", "kit")?;
    let capabilities = Capabilities {
        runtime_tuning: opt_bool(cap_tbl, "runtime_tuning", false, "capabilities")?,
        typed_patches: opt_bool(cap_tbl, "typed_patches", false, "capabilities")?,
        raw_code_cuts: opt_bool(cap_tbl, "raw_code_cuts", false, "capabilities")?,
        content_recipes: opt_bool(cap_tbl, "content_recipes", false, "capabilities")?,
        native_screen_fill: opt_bool(cap_tbl, "native_screen_fill", false, "capabilities")?,
        custom_readers: opt_bool(cap_tbl, "custom_readers", false, "capabilities")?,
        anchors: opt_bool(cap_tbl, "anchors", false, "capabilities")?,
    };

    let builds = parse_builds(&doc)?;
    let modules = parse_modules(&doc)?;

    Ok(KitManifest {
        id,
        title_id: title_id.to_string(),
        name,
        version,
        released,
        authors,
        license,
        source,
        summary,
        signers,
        abi,
        game,
        builds,
        capabilities,
        modules,
    })
}

/// Overall playability grade in `compat.toml`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CompatStatus {
    Perfect,
    Playable,
    Ingame,
    Menus,
    Boots,
    Broken,
}

impl CompatStatus {
    fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "perfect" => Self::Perfect,
            "playable" => Self::Playable,
            "ingame" => Self::Ingame,
            "menus" => Self::Menus,
            "boots" => Self::Boots,
            "broken" => Self::Broken,
            _ => return None,
        })
    }
}

/// Verification confidence in `compat.toml`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CompatConfidence {
    DeviceVerified,
    CommunityTested,
    Experimental,
}

impl CompatConfidence {
    fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "device-verified" => Self::DeviceVerified,
            "community-tested" => Self::CommunityTested,
            "experimental" => Self::Experimental,
            _ => return None,
        })
    }
}

/// Overall compatibility summary (`[overall]`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OverallCompat {
    pub status: CompatStatus,
    pub confidence: CompatConfidence,
    pub tested_versions: Vec<String>,
    pub recommended_version: Option<String>,
    pub summary: Option<String>,
}

/// Feature readiness matrix (`[features]`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct CompatFeatures {
    pub native_screen_fill: Option<String>,
    pub fps_60: Option<String>,
    pub audio: Option<String>,
    pub saves: Option<String>,
    pub dual_screen_companion: Option<String>,
    pub online_local: Option<String>,
}

/// Device test evidence entry (`[[device_reports]]`).
#[derive(Debug, Clone, PartialEq)]
pub struct DeviceReport {
    pub device: String,
    pub soc: Option<String>,
    pub gpu: Option<String>,
    pub driver: Option<String>,
    pub game_version: String,
    pub kit_version: Option<String>,
    pub app_version: Option<String>,
    pub status: CompatStatus,
    pub fps_avg: Option<f64>,
    pub fps_p1: Option<f64>,
    pub temp_c_avg: Option<f64>,
    pub temp_c_peak: Option<f64>,
    pub power_w_avg: Option<f64>,
    pub cpu_frame_ms: Option<f64>,
    pub gpu_frame_ms: Option<f64>,
    pub ram_peak_mb: Option<f64>,
    pub ram_drift_mb_per_min: Option<f64>,
    pub render_passes_avg: Option<f64>,
    pub screen_shape: Option<String>,
    pub tested_on: Option<String>,
    pub notes: Option<String>,
}

/// Known issue severity (`[[known_issues]].severity`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum IssueSeverity {
    Blocker,
    Major,
    Minor,
    Cosmetic,
}

impl IssueSeverity {
    fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "blocker" => Self::Blocker,
            "major" => Self::Major,
            "minor" => Self::Minor,
            "cosmetic" => Self::Cosmetic,
            _ => return None,
        })
    }
}

/// Known issue entry (`[[known_issues]]`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KnownIssue {
    pub id: String,
    pub severity: IssueSeverity,
    pub drivers: Vec<String>,
    pub summary: String,
    pub workaround: Option<String>,
}

/// Parsed `compat.toml` (`pnk-compat/1`).
#[derive(Debug, Clone, PartialEq)]
pub struct CompatReport {
    pub overall: OverallCompat,
    pub features: CompatFeatures,
    pub device_reports: Vec<DeviceReport>,
    pub known_issues: Vec<KnownIssue>,
}

fn check_vocab(val: Option<&str>, allowed: &[&str], field: &str) -> Result<Option<String>, PnkError> {
    match val {
        None => Ok(None),
        Some(s) if allowed.contains(&s) => Ok(Some(s.to_string())),
        Some(s) => Err(PnkError::new(
            format!("schema:features.{field}"),
            format!("invalid value {s:?} for {field}"),
        )),
    }
}

/// Parses and validates `compat.toml` (`pnk-compat/1`).
pub fn parse_compat_report(bytes: &[u8]) -> Result<CompatReport, PnkError> {
    let doc = parse_strict_toml(bytes, "pnk-compat/1", "compat.toml")?;
    let ov = req_table(&doc, "overall", "compat")?;
    let status_s = req_str(ov, "status", "overall")?;
    let status = CompatStatus::parse(status_s)
        .ok_or_else(|| PnkError::new("schema:overall.status", format!("unknown compat status {status_s:?}")))?;
    let conf_s = req_str(ov, "confidence", "overall")?;
    let confidence = CompatConfidence::parse(conf_s)
        .ok_or_else(|| PnkError::new("schema:overall.confidence", format!("unknown confidence {conf_s:?}")))?;
    let overall = OverallCompat {
        status,
        confidence,
        tested_versions: opt_str_list(ov, "tested_versions", "overall")?,
        recommended_version: opt_str(ov, "recommended_version", "overall")?.map(str::to_string),
        summary: opt_str(ov, "summary", "overall")?.map(str::to_string),
    };

    let features = match opt_table(&doc, "features", "compat")? {
        None => CompatFeatures::default(),
        Some(ft) => CompatFeatures {
            native_screen_fill: check_vocab(
                opt_str(ft, "native_screen_fill", "features")?,
                &["full", "3d-only", "pillarbox-ui", "none"],
                "native_screen_fill",
            )?,
            fps_60: check_vocab(
                opt_str(ft, "fps_60", "features")?,
                &["native", "stable", "partial", "unsupported"],
                "fps_60",
            )?,
            audio: check_vocab(
                opt_str(ft, "audio", "features")?,
                &["clean", "minor-glitches", "broken"],
                "audio",
            )?,
            saves: check_vocab(
                opt_str(ft, "saves", "features")?,
                &["working", "partial", "broken"],
                "saves",
            )?,
            dual_screen_companion: check_vocab(
                opt_str(ft, "dual_screen_companion", "features")?,
                &["supported", "community", "none"],
                "dual_screen_companion",
            )?,
            online_local: check_vocab(
                opt_str(ft, "online_local", "features")?,
                &["supported", "local-only", "none"],
                "online_local",
            )?,
        },
    };

    let mut device_reports = Vec::new();
    if let Some(arr) = doc.get("device_reports") {
        let items = arr
            .as_array()
            .ok_or_else(|| PnkError::new("schema:device_reports", "must be an array of tables"))?;
        for item in items {
            let t = item
                .as_table()
                .ok_or_else(|| PnkError::new("schema:device_reports", "entry must be a table"))?;
            let st_s = req_str(t, "status", "device_reports")?;
            let st = CompatStatus::parse(st_s)
                .ok_or_else(|| PnkError::new("schema:device_reports.status", format!("unknown status {st_s:?}")))?;
            device_reports.push(DeviceReport {
                device: req_str(t, "device", "device_reports")?.to_string(),
                soc: opt_str(t, "soc", "device_reports")?.map(str::to_string),
                gpu: opt_str(t, "gpu", "device_reports")?.map(str::to_string),
                driver: opt_str(t, "driver", "device_reports")?.map(str::to_string),
                game_version: req_str(t, "game_version", "device_reports")?.to_string(),
                kit_version: opt_str(t, "kit_version", "device_reports")?.map(str::to_string),
                app_version: opt_str(t, "app_version", "device_reports")?.map(str::to_string),
                status: st,
                fps_avg: opt_nonneg_f64(t, "fps_avg", "device_reports")?,
                fps_p1: opt_nonneg_f64(t, "fps_p1", "device_reports")?,
                temp_c_avg: opt_f64(t, "temp_c_avg", "device_reports")?,
                temp_c_peak: opt_f64(t, "temp_c_peak", "device_reports")?,
                power_w_avg: opt_nonneg_f64(t, "power_w_avg", "device_reports")?,
                cpu_frame_ms: opt_nonneg_f64(t, "cpu_frame_ms", "device_reports")?,
                gpu_frame_ms: opt_nonneg_f64(t, "gpu_frame_ms", "device_reports")?,
                ram_peak_mb: opt_nonneg_f64(t, "ram_peak_mb", "device_reports")?,
                ram_drift_mb_per_min: opt_f64(t, "ram_drift_mb_per_min", "device_reports")?,
                render_passes_avg: opt_nonneg_f64(t, "render_passes_avg", "device_reports")?,
                screen_shape: opt_str(t, "screen_shape", "device_reports")?.map(str::to_string),
                tested_on: opt_str(t, "tested_on", "device_reports")?.map(str::to_string),
                notes: opt_str(t, "notes", "device_reports")?.map(str::to_string),
            });
        }
    }

    let mut known_issues = Vec::new();
    if let Some(arr) = doc.get("known_issues") {
        let items = arr
            .as_array()
            .ok_or_else(|| PnkError::new("schema:known_issues", "must be an array of tables"))?;
        for item in items {
            let t = item
                .as_table()
                .ok_or_else(|| PnkError::new("schema:known_issues", "entry must be a table"))?;
            let sev_s = req_str(t, "severity", "known_issues")?;
            let sev = IssueSeverity::parse(sev_s)
                .ok_or_else(|| PnkError::new("schema:known_issues.severity", format!("unknown severity {sev_s:?}")))?;
            known_issues.push(KnownIssue {
                id: req_str(t, "id", "known_issues")?.to_string(),
                severity: sev,
                drivers: opt_str_list(t, "drivers", "known_issues")?,
                summary: req_str(t, "summary", "known_issues")?.to_string(),
                workaround: opt_str(t, "workaround", "known_issues")?.map(str::to_string),
            });
        }
    }

    Ok(CompatReport {
        overall,
        features,
        device_reports,
        known_issues,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compat_report_enforces_nonneg_telemetry_and_allows_signed_drift() {
        let neg_power = b"format = \"pnk-compat/1\"\n[overall]\nstatus = \"playable\"\nconfidence = \"device-verified\"\n[[device_reports]]\ndevice = \"AYN Thor\"\ngame_version = \"1.0.0\"\nstatus = \"playable\"\npower_w_avg = -1.0\n";
        assert_eq!(
            parse_compat_report(neg_power).unwrap_err().code,
            "schema:device_reports.power_w_avg"
        );

        let neg_fps = b"format = \"pnk-compat/1\"\n[overall]\nstatus = \"playable\"\nconfidence = \"device-verified\"\n[[device_reports]]\ndevice = \"AYN Thor\"\ngame_version = \"1.0.0\"\nstatus = \"playable\"\nfps_avg = -5.0\n";
        assert_eq!(
            parse_compat_report(neg_fps).unwrap_err().code,
            "schema:device_reports.fps_avg"
        );

        let nan_fps = b"format = \"pnk-compat/1\"\n[overall]\nstatus = \"playable\"\nconfidence = \"device-verified\"\n[[device_reports]]\ndevice = \"AYN Thor\"\ngame_version = \"1.0.0\"\nstatus = \"playable\"\nfps_avg = nan\n";
        assert_eq!(
            parse_compat_report(nan_fps).unwrap_err().code,
            "schema:device_reports.fps_avg"
        );

        let signed_drift = b"format = \"pnk-compat/1\"\n[overall]\nstatus = \"playable\"\nconfidence = \"device-verified\"\n[[device_reports]]\ndevice = \"AYN Thor\"\ngame_version = \"1.0.0\"\nstatus = \"playable\"\nram_drift_mb_per_min = -1.5\ntemp_c_avg = -5.0\n";
        let report = parse_compat_report(signed_drift).expect("signed drift and temp should parse");
        assert_eq!(report.device_reports[0].ram_drift_mb_per_min, Some(-1.5));
        assert_eq!(report.device_reports[0].temp_c_avg, Some(-5.0));
    }

    #[test]
    fn kit_manifest_rejects_explicit_zero_engine_baseline_and_defaults_omitted() {
        let base_prefix = "format = \"pnk/1\"\nid = \"peanuts/0100000000010000\"\ntitle_id = \"0100000000010000\"\nname = \"Test\"\nversion = \"1.0.0\"\n[abi]\ncore_api = 2\nmin_app = \"0.3.0\"\nprofile_schema = 8\nshader_chain = 2\n";
        let base_suffix = "[game]\nprogram_id = \"0100000000010000\"\nengine = \"custom\"\n[capabilities]\n[modules]\nprofile = { sha256 = \"0000000000000000000000000000000000000000000000000000000000000000\", impact = \"play\" }\n";

        let omitted = format!("{base_prefix}{base_suffix}");
        let parsed_omitted = parse_kit_manifest(omitted.as_bytes()).expect("omitted engine_baseline should default");
        assert_eq!(parsed_omitted.abi.engine_baseline, 0);

        let zero_explicit = format!("{base_prefix}engine_baseline = 0\n{base_suffix}");
        let err = parse_kit_manifest(zero_explicit.as_bytes()).expect_err("explicit engine_baseline = 0 must fail");
        assert_eq!(err.code, "schema:abi.engine_baseline");
    }
}
