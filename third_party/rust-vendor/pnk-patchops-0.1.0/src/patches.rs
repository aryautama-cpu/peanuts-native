//! Parser for `profile/patches.toml` (`patch-ops/1` typed operations and gated `[[raw_cut]]`).

use toml::Value;

use pnk_format::PnkError;
use pnk_format::manifest::{Capabilities, opt_str, opt_str_list, parse_strict_toml, req_str};

type Table = toml::map::Map<String, Value>;

/// Target location for a patch operation or raw code cut.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PatchSite {
    Offset(u64),
    Pattern {
        find: Vec<Option<u8>>,
        offset: i64,
        section: Option<String>,
    },
}

/// Aspect formula kind for `aspect_float`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AspectFormula {
    Ratio,
    InvRatio,
    WidthPx,
    HeightPx,
}

impl AspectFormula {
    fn parse(s: &str) -> Option<Self> {
        Some(match s {
            "ratio" => Self::Ratio,
            "inv_ratio" => Self::InvRatio,
            "width_px" => Self::WidthPx,
            "height_px" => Self::HeightPx,
            _ => return None,
        })
    }
}

/// Closed 11-operation typed patch vocabulary (`patch-ops/1`).
#[derive(Debug, Clone, PartialEq)]
pub enum TypedPatchOp {
    Nop {
        count: u8,
    },
    RetConst {
        value: i32,
    },
    MovImm {
        reg: String,
        value: i32,
    },
    FmovConst {
        reg: String,
        value: f32,
    },
    BranchSkip {
        delta_insns: i32,
    },
    FpsInterval {
        mode: String,
    },
    FpsStep {
        step_kind: Option<String>,
        target_fps: Option<u32>,
        steps: Vec<Table>,
    },
    AspectFloat {
        formula: AspectFormula,
    },
    DrsBound {
        min_scale: f32,
        max_scale: f32,
    },
    ObsAnchor {
        name: String,
    },
    EngineRule {
        rule_name: String,
        expected_count: u32,
    },
}

/// One typed patch entry in `profile/patches.toml`.
#[derive(Debug, Clone, PartialEq)]
pub struct TypedPatch {
    pub id: Option<String>,
    pub module: String,
    pub builds: Vec<String>,
    pub site: Option<PatchSite>,
    pub expect: Option<Vec<u8>>,
    pub when: Option<String>,
    pub op: TypedPatchOp,
}

/// One gated arbitrary machine-code cut (`[[raw_cut]]`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RawCut {
    pub id: Option<String>,
    pub module: String,
    pub builds: Vec<String>,
    pub site: PatchSite,
    pub expect: Vec<u8>,
    pub bytes: Vec<u8>,
    pub reason: String,
    pub when: Option<String>,
}

/// Parsed `profile/patches.toml` (`patch-ops/1`).
#[derive(Debug, Clone, PartialEq, Default)]
pub struct PatchManifest {
    pub ops: Vec<TypedPatch>,
    pub raw_cuts: Vec<RawCut>,
}

/// Parses hex bytes written either as space-separated pairs (`"1F 20 03 D5"`) or compact pairs (`"1F2003D5"`).
pub fn parse_hex_bytes(s: &str) -> Option<Vec<u8>> {
    let trimmed = s.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.contains(' ') {
        let mut out = Vec::new();
        for tok in trimmed.split(' ') {
            if tok.len() != 2 || !tok.bytes().all(|b| b.is_ascii_hexdigit()) {
                return None;
            }
            out.push(u8::from_str_radix(tok, 16).ok()?);
        }
        return Some(out);
    }
    if trimmed.len() % 2 != 0 || !trimmed.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let mut out = Vec::with_capacity(trimmed.len() / 2);
    for chunk in trimmed.as_bytes().chunks_exact(2) {
        let hi = (chunk[0] as char).to_digit(16)? as u8;
        let lo = (chunk[1] as char).to_digit(16)? as u8;
        out.push((hi << 4) | lo);
    }
    Some(out)
}

/// Parses a `mncf/1`-style wildcard byte pattern (`"E0 03 1F AA ?? ?? ?? 94"`, >= 4 bytes, no leading/trailing `??`).
pub fn parse_byte_pattern(s: &str) -> Option<Vec<Option<u8>>> {
    let tokens: Vec<&str> = s.split(' ').collect();
    if tokens.len() < 4 {
        return None;
    }
    let mut out = Vec::with_capacity(tokens.len());
    for tok in &tokens {
        if *tok == "??" {
            out.push(None);
        } else if tok.len() == 2 && tok.bytes().all(|b| b.is_ascii_hexdigit()) {
            out.push(Some(u8::from_str_radix(tok, 16).ok()?));
        } else {
            return None;
        }
    }
    if out.first()?.is_none() || out.last()?.is_none() {
        return None;
    }
    Some(out)
}

fn parse_int_or_hex_i64(val: &Value) -> Option<i64> {
    match val {
        Value::Integer(n) => Some(*n),
        Value::String(s) => {
            let s = s.trim();
            if let Some(hex) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
                i64::from_str_radix(hex, 16).ok()
            } else {
                s.parse::<i64>().ok()
            }
        }
        _ => None,
    }
}

fn parse_u64_or_hex(val: &Value) -> Option<u64> {
    match val {
        Value::Integer(n) => u64::try_from(*n).ok(),
        Value::String(s) => {
            let s = s.trim();
            if let Some(hex) = s.strip_prefix("0x").or_else(|| s.strip_prefix("0X")) {
                u64::from_str_radix(hex, 16).ok()
            } else {
                s.parse::<u64>().ok()
            }
        }
        _ => None,
    }
}

pub fn parse_site(val: &Value, scope: &str) -> Result<PatchSite, PnkError> {
    if let Some(off) = parse_u64_or_hex(val) {
        return Ok(PatchSite::Offset(off));
    }
    if val.is_integer() || val.is_str() {
        return Err(PnkError::new(
            format!("schema:{scope}.site"),
            "site offset must be an unsigned 64-bit integer",
        ));
    }
    let tbl = val.as_table().ok_or_else(|| {
        PnkError::new(
            format!("schema:{scope}.site"),
            "site must be an integer/hex offset or a pattern table",
        )
    })?;
    let find_str = req_str(tbl, "find", &format!("{scope}.site"))?;
    let find = parse_byte_pattern(find_str)
        .ok_or_else(|| PnkError::new(format!("schema:{scope}.site.find"), "invalid byte pattern in site.find"))?;
    let offset = match tbl.get("offset") {
        None => 0i64,
        Some(v) => parse_int_or_hex_i64(v)
            .ok_or_else(|| PnkError::new(format!("schema:{scope}.site.offset"), "site.offset must fit in i64"))?,
    };
    let section = match opt_str(tbl, "section", &format!("{scope}.site"))? {
        None => None,
        Some(sec @ ("code" | "rodata" | "data")) => Some(sec.to_string()),
        Some(other) => {
            return Err(PnkError::new(
                format!("schema:{scope}.site.section"),
                format!("unknown site section {other:?}"),
            ));
        }
    };
    Ok(PatchSite::Pattern { find, offset, section })
}

fn parse_builds_filter(t: &Table, scope: &str) -> Result<Vec<String>, PnkError> {
    let mut builds = opt_str_list(t, "builds", scope)?;
    if let Some(single) = opt_str(t, "build", scope)?
        && !single.is_empty()
        && !builds.iter().any(|b| b == single)
    {
        builds.push(single.to_string());
    }
    Ok(builds)
}

fn req_i32(t: &Table, key: &str, scope: &str) -> Result<i32, PnkError> {
    match t.get(key).and_then(parse_int_or_hex_i64) {
        Some(v) if (i32::MIN as i64..=i32::MAX as i64).contains(&v) => Ok(v as i32),
        _ => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be an i32"),
        )),
    }
}

fn req_f32(t: &Table, key: &str, scope: &str) -> Result<f32, PnkError> {
    let val = match t.get(key) {
        Some(Value::Float(f)) => *f as f32,
        Some(Value::Integer(i)) => *i as f32,
        _ => {
            return Err(PnkError::new(
                format!("schema:{scope}.{key}"),
                format!("{scope}.{key} must be a float"),
            ));
        }
    };
    if !val.is_finite() {
        return Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a finite f32"),
        ));
    }
    Ok(val)
}

fn is_w_reg(r: &str) -> bool {
    r.strip_prefix('w')
        .and_then(|n| n.parse::<u8>().ok())
        .is_some_and(|idx| idx <= 28)
}

fn is_s_reg(r: &str) -> bool {
    r.strip_prefix('s')
        .and_then(|n| n.parse::<u8>().ok())
        .is_some_and(|idx| idx <= 31)
}

fn req_site_and_expect(t: &Table, scope: &str) -> Result<(PatchSite, Vec<u8>), PnkError> {
    let site_val = t
        .get("site")
        .ok_or_else(|| PnkError::new(format!("schema:{scope}.site"), "missing `site`"))?;
    let site = parse_site(site_val, scope)?;
    let expect_str = req_str(t, "expect", scope)?;
    let expect = parse_hex_bytes(expect_str)
        .ok_or_else(|| PnkError::new(format!("schema:{scope}.expect"), "invalid hex byte string in `expect`"))?;
    Ok((site, expect))
}

fn opt_site_and_expect(t: &Table, scope: &str) -> Result<(Option<PatchSite>, Option<Vec<u8>>), PnkError> {
    let site = match t.get("site") {
        None => None,
        Some(v) => Some(parse_site(v, scope)?),
    };
    let expect =
        match opt_str(t, "expect", scope)? {
            None => None,
            Some(s) => Some(parse_hex_bytes(s).ok_or_else(|| {
                PnkError::new(format!("schema:{scope}.expect"), "invalid hex byte string in `expect`")
            })?),
        };
    Ok((site, expect))
}

fn parse_typed_op(t: &Table, scope: &str) -> Result<TypedPatch, PnkError> {
    let op_name = req_str(t, "op", scope)?;
    let id = opt_str(t, "id", scope)?.map(str::to_string);
    let module = opt_str(t, "module", scope)?.unwrap_or("main").to_string();
    let builds = parse_builds_filter(t, scope)?;
    let when = opt_str(t, "when", scope)?.map(str::to_string);

    let (site, expect, op) = match op_name {
        "nop" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let count = match t.get("count").and_then(Value::as_integer) {
                Some(n) if (1..=8).contains(&n) => n as u8,
                _ => return Err(PnkError::new("schema:op.count", "nop count must be 1..=8")),
            };
            if expect.len() != (count as usize) * 4 {
                return Err(PnkError::new(
                    "schema:op.expect",
                    format!(
                        "nop count={count} requires expect length {} bytes, got {}",
                        (count as usize) * 4,
                        expect.len()
                    ),
                ));
            }
            (Some(site), Some(expect), TypedPatchOp::Nop { count })
        }
        "ret_const" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let value = req_i32(t, "value", scope)?;
            (Some(site), Some(expect), TypedPatchOp::RetConst { value })
        }
        "mov_imm" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let reg = req_str(t, "reg", scope)?;
            if !is_w_reg(reg) {
                return Err(PnkError::new(
                    "schema:op.reg",
                    format!("mov_imm reg must be w0..w28, got {reg:?}"),
                ));
            }
            let value = req_i32(t, "value", scope)?;
            (
                Some(site),
                Some(expect),
                TypedPatchOp::MovImm {
                    reg: reg.to_string(),
                    value,
                },
            )
        }
        "fmov_const" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let reg = req_str(t, "reg", scope)?;
            if !is_s_reg(reg) {
                return Err(PnkError::new(
                    "schema:op.reg",
                    format!("fmov_const reg must be s0..s31, got {reg:?}"),
                ));
            }
            let value = req_f32(t, "value", scope)?;
            (
                Some(site),
                Some(expect),
                TypedPatchOp::FmovConst {
                    reg: reg.to_string(),
                    value,
                },
            )
        }
        "branch_skip" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let delta_insns = match t.get("delta_insns").and_then(Value::as_integer) {
                Some(d) if (-64..=64).contains(&d) && d != 0 => d as i32,
                _ => {
                    return Err(PnkError::new(
                        "schema:op.delta_insns",
                        "branch_skip delta_insns must be in -64..=64 and non-zero",
                    ));
                }
            };
            (Some(site), Some(expect), TypedPatchOp::BranchSkip { delta_insns })
        }
        "fps_interval" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let mode = req_str(t, "mode", scope)?;
            if mode != "from_target_fps" {
                return Err(PnkError::new(
                    "schema:op.mode",
                    format!("unsupported fps_interval mode {mode:?}"),
                ));
            }
            (
                Some(site),
                Some(expect),
                TypedPatchOp::FpsInterval { mode: mode.to_string() },
            )
        }
        "fps_step" => {
            let (site, expect) = opt_site_and_expect(t, scope)?;
            let step_kind = opt_str(t, "step_kind", scope)?.map(str::to_string);
            let target_fps = match t.get("target_fps") {
                None => None,
                Some(v) => match v.as_integer() {
                    Some(n) if (1..=1000).contains(&n) => Some(n as u32),
                    _ => return Err(PnkError::new("schema:op.target_fps", "target_fps must be 1..=1000")),
                },
            };
            let steps = match t.get("steps") {
                None => Vec::new(),
                Some(Value::Array(arr)) => arr
                    .iter()
                    .map(|item| {
                        item.as_table()
                            .cloned()
                            .ok_or_else(|| PnkError::new("schema:op.steps", "each fps_step entry must be a table"))
                    })
                    .collect::<Result<Vec<_>, _>>()?,
                Some(_) => {
                    return Err(PnkError::new(
                        "schema:op.steps",
                        "fps_step.steps must be an array of tables",
                    ));
                }
            };
            if steps.is_empty() && step_kind.is_none() {
                return Err(PnkError::new(
                    "schema:op.fps_step",
                    "fps_step requires `steps` or `step_kind`",
                ));
            }
            (
                site,
                expect,
                TypedPatchOp::FpsStep {
                    step_kind,
                    target_fps,
                    steps,
                },
            )
        }
        "aspect_float" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let formula_s = req_str(t, "formula", scope)?;
            let formula = AspectFormula::parse(formula_s).ok_or_else(|| {
                PnkError::new(
                    "schema:op.formula",
                    format!("unknown aspect_float formula {formula_s:?}"),
                )
            })?;
            (Some(site), Some(expect), TypedPatchOp::AspectFloat { formula })
        }
        "drs_bound" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let min_scale = req_f32(t, "min_scale", scope)?;
            let max_scale = req_f32(t, "max_scale", scope)?;
            if min_scale <= 0.0 || min_scale > max_scale || max_scale > 4.0 {
                return Err(PnkError::new(
                    "schema:op.drs_bound",
                    "drs_bound requires 0.0 < min_scale <= max_scale <= 4.0",
                ));
            }
            (
                Some(site),
                Some(expect),
                TypedPatchOp::DrsBound { min_scale, max_scale },
            )
        }
        "obs_anchor" => {
            let (site, expect) = req_site_and_expect(t, scope)?;
            let name = req_str(t, "name", scope)?.to_string();
            (Some(site), Some(expect), TypedPatchOp::ObsAnchor { name })
        }
        "engine_rule" => {
            let (site, expect) = opt_site_and_expect(t, scope)?;
            let rule_name = req_str(t, "rule_name", scope)?.to_string();
            let expected_count = match t.get("expected_count").and_then(Value::as_integer) {
                Some(n) if (0..=u32::MAX as i64).contains(&n) => n as u32,
                _ => {
                    return Err(PnkError::new(
                        "schema:op.expected_count",
                        "engine_rule requires non-negative expected_count",
                    ));
                }
            };
            (
                site,
                expect,
                TypedPatchOp::EngineRule {
                    rule_name,
                    expected_count,
                },
            )
        }
        other => {
            return Err(PnkError::new(
                "schema:op",
                format!("unknown patch-ops/1 operation {other:?}"),
            ));
        }
    };

    Ok(TypedPatch {
        id,
        module,
        builds,
        site,
        expect,
        when,
        op,
    })
}

fn parse_raw_cut(t: &Table, scope: &str) -> Result<RawCut, PnkError> {
    let id = opt_str(t, "id", scope)?.map(str::to_string);
    let module = opt_str(t, "module", scope)?.unwrap_or("main").to_string();
    let builds = parse_builds_filter(t, scope)?;
    let (site, expect) = req_site_and_expect(t, scope)?;
    let bytes_s = req_str(t, "bytes", scope)?;
    let bytes = parse_hex_bytes(bytes_s)
        .ok_or_else(|| PnkError::new(format!("schema:{scope}.bytes"), "invalid hex byte string in `bytes`"))?;
    if bytes.len() % 4 != 0 {
        return Err(PnkError::new(
            format!("schema:{scope}.bytes"),
            "raw_cut bytes length must be a multiple of 4 bytes",
        ));
    }
    if bytes.len() != expect.len() {
        return Err(PnkError::new(
            format!("schema:{scope}.bytes"),
            format!(
                "raw_cut bytes length ({}) must match expect length ({})",
                bytes.len(),
                expect.len()
            ),
        ));
    }
    let reason = req_str(t, "reason", scope)?.to_string();
    let when = opt_str(t, "when", scope)?.map(str::to_string);
    Ok(RawCut {
        id,
        module,
        builds,
        site,
        expect,
        bytes,
        reason,
        when,
    })
}

fn collect_tables<'a>(doc: &'a Table, key: &str) -> Result<Vec<&'a Table>, PnkError> {
    match doc.get(key) {
        None => Ok(Vec::new()),
        Some(Value::Array(arr)) => arr
            .iter()
            .map(|v| {
                v.as_table()
                    .ok_or_else(|| PnkError::new(format!("schema:{key}"), "entry must be a table"))
            })
            .collect(),
        Some(_) => Err(PnkError::new(
            format!("schema:{key}"),
            format!("`{key}` must be an array of tables"),
        )),
    }
}

/// Parses `profile/patches.toml` (`patch-ops/1`) without checking kit capabilities.
pub fn parse_patches(bytes: &[u8]) -> Result<PatchManifest, PnkError> {
    let doc = parse_strict_toml(bytes, "patch-ops/1", "profile/patches.toml")?;
    let mut ops = Vec::new();
    for key in ["op", "patch"] {
        for (idx, tbl) in collect_tables(&doc, key)?.into_iter().enumerate() {
            ops.push(parse_typed_op(tbl, &format!("{key}[{idx}]"))?);
        }
    }
    let mut raw_cuts = Vec::new();
    for (idx, tbl) in collect_tables(&doc, "raw_cut")?.into_iter().enumerate() {
        raw_cuts.push(parse_raw_cut(tbl, &format!("raw_cut[{idx}]"))?);
    }
    Ok(PatchManifest { ops, raw_cuts })
}

/// Parses `profile/patches.toml` and enforces `capabilities.typed_patches` and `capabilities.raw_code_cuts`.
pub fn parse_patches_with_capabilities(bytes: &[u8], caps: &Capabilities) -> Result<PatchManifest, PnkError> {
    let manifest = parse_patches(bytes)?;
    if !caps.typed_patches && !manifest.ops.is_empty() {
        return Err(PnkError::new(
            "capability",
            "profile/patches.toml contains typed patch ops but capabilities.typed_patches is false",
        ));
    }
    if !caps.raw_code_cuts && !manifest.raw_cuts.is_empty() {
        return Err(PnkError::new(
            "capability",
            "profile/patches.toml contains [[raw_cut]] but capabilities.raw_code_cuts is false",
        ));
    }
    Ok(manifest)
}
