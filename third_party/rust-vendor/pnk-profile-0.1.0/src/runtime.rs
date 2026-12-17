// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! `profile/runtime.toml` (`pnk-runtime/1`) data model, strict parser, and serializer.

use std::collections::BTreeMap;

use pnk_format::manifest::{opt_str, opt_table, req_str, req_table};
use pnk_format::{PnkError, parse_strict_toml};
use serde::{Deserialize, Deserializer, Serialize};
use toml::Value;

/// Supported engine families in `[engine].family`.
pub const ENGINE_FAMILIES: &[&str] = &[
    "sead",
    "unity_2018",
    "unity_2020",
    "ue4",
    "ue5",
    "monolith",
    "re_engine",
    "ktgl",
    "custom",
];

/// Supported memory sizing modes in `[memory].mem_mode`.
pub const MEM_MODES: &[&str] = &["standard", "large_pool", "sparse_heavy"];

/// Supported GPU driver override backend names in `[driver_overrides.<backend>]`.
pub const DRIVER_BACKENDS: &[&str] = &["turnip", "qualcomm_stock", "mali_stock", "mali_panvk", "xclipse"];

/// Returns `true` when `family` is a recognized `[engine].family` value.
pub fn is_valid_engine_family(family: &str) -> bool {
    ENGINE_FAMILIES.contains(&family)
}

/// Returns `true` when `mode` is a recognized `[memory].mem_mode` value.
pub fn is_valid_mem_mode(mode: &str) -> bool {
    MEM_MODES.contains(&mode)
}

/// Returns `true` when `backend` is a recognized `[driver_overrides.<backend>]` name.
pub fn is_valid_driver_backend(backend: &str) -> bool {
    DRIVER_BACKENDS.contains(&backend)
}

/// Engine family / curated preset classification (`02-CORE-KIT-CONTRACT-AND-BASELINES.md`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct EngineSpec {
    #[serde(default = "default_family")]
    pub family: String,
    #[serde(default = "default_preset")]
    pub preset: String,
}

fn default_family() -> String {
    "custom".into()
}
fn default_preset() -> String {
    "custom_v1".into()
}

impl Default for EngineSpec {
    fn default() -> Self {
        Self {
            family: default_family(),
            preset: default_preset(),
        }
    }
}

/// Horizon / game memory layout (`[memory]`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MemorySpec {
    #[serde(default = "default_mem_reserve")]
    pub mem_reserve: u64,
    #[serde(default = "default_mem_alias")]
    pub mem_alias: u64,
    #[serde(default = "default_sys_resource")]
    pub sys_resource: u64,
    #[serde(default = "default_app_pool")]
    pub app_pool: u64,
    #[serde(default = "default_mem_stack")]
    pub mem_stack: u64,
    #[serde(default = "default_mem_used")]
    pub mem_used: u64,
    #[serde(default = "default_address_space_bits")]
    pub address_space_bits: u8,
    #[serde(default)]
    pub stdalloc_cap: u64,
    #[serde(default = "default_true")]
    pub mem_map_limit: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub alloc_big_align: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub app_pool_bytes: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub heap_size_bytes: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub stack_size_kb: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub mem_mode: Option<String>,
}

fn default_mem_reserve() -> u64 {
    0x2000_0000
}
fn default_mem_alias() -> u64 {
    0x1_0000_0000
}
fn default_sys_resource() -> u64 {
    0x1000_0000
}
fn default_app_pool() -> u64 {
    0xCD50_0000
}
fn default_mem_stack() -> u64 {
    0x1000_0000
}
fn default_mem_used() -> u64 {
    0x0400_0000
}
fn default_address_space_bits() -> u8 {
    36
}
fn default_true() -> bool {
    true
}

impl Default for MemorySpec {
    fn default() -> Self {
        Self {
            mem_reserve: default_mem_reserve(),
            mem_alias: default_mem_alias(),
            sys_resource: default_sys_resource(),
            app_pool: default_app_pool(),
            mem_stack: default_mem_stack(),
            mem_used: default_mem_used(),
            address_space_bits: default_address_space_bits(),
            stdalloc_cap: 0,
            mem_map_limit: true,
            alloc_big_align: None,
            app_pool_bytes: None,
            heap_size_bytes: None,
            stack_size_kb: None,
            mem_mode: None,
        }
    }
}

/// Frame pacing defaults (`[pacing]`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PacingSpec {
    #[serde(default)]
    pub fps_limit: u16,
    #[serde(default)]
    pub fps_limit_max: u16,
    #[serde(default)]
    pub fps_limit_min: u16,
    #[serde(default)]
    pub fps_target: u16,
    #[serde(default)]
    pub fps_modes: Vec<u16>,
    #[serde(default = "default_present_interval")]
    pub present_interval: String,
    #[serde(default)]
    pub fps_limit_present: bool,
    #[serde(default = "default_true")]
    pub fps_hold: bool,
    #[serde(default)]
    pub fps_decouple: Option<String>,
    #[serde(default)]
    pub fps_owned_default: bool,
    #[serde(default)]
    pub fps_step_elapsed: bool,
}

fn default_present_interval() -> String {
    "game".into()
}

impl Default for PacingSpec {
    fn default() -> Self {
        Self {
            fps_limit: 0,
            fps_limit_max: 0,
            fps_limit_min: 0,
            fps_target: 0,
            fps_modes: Vec::new(),
            present_interval: default_present_interval(),
            fps_limit_present: false,
            fps_hold: true,
            fps_decouple: None,
            fps_owned_default: false,
            fps_step_elapsed: false,
        }
    }
}

/// Display & boot presentation defaults (`[display_defaults]`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DisplayDefaults {
    #[serde(default = "default_op_mode")]
    pub op_mode: String,
    #[serde(default = "default_perf_mode")]
    pub perf_mode: String,
    #[serde(default = "default_screen_mode")]
    pub screen_mode: String,
    #[serde(default)]
    pub screen_mode_free: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub screen_mode_handheld: Option<String>,
    #[serde(default)]
    pub screen_mode_note: Option<String>,
    #[serde(default)]
    pub android_window: Option<String>,
    #[serde(default)]
    pub render_base: Option<String>,
    #[serde(default)]
    pub needs_firmware_fonts: bool,
    #[serde(default)]
    pub movie_nv12_colorspace: u8,
    #[serde(default = "default_true")]
    pub avc_low_latency: bool,
}

fn default_op_mode() -> String {
    "auto".into()
}
fn default_perf_mode() -> String {
    "follow".into()
}
fn default_screen_mode() -> String {
    "default".into()
}

impl Default for DisplayDefaults {
    fn default() -> Self {
        Self {
            op_mode: default_op_mode(),
            perf_mode: default_perf_mode(),
            screen_mode: default_screen_mode(),
            screen_mode_free: false,
            screen_mode_handheld: None,
            screen_mode_note: None,
            android_window: None,
            render_base: None,
            needs_firmware_fonts: false,
            movie_nv12_colorspace: 0,
            avc_low_latency: true,
        }
    }
}

/// GPU replay subsystem policies (`[policies.gpu]`).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct GpuPolicies {
    #[serde(default = "default_std")]
    pub tex_residency: String,
    #[serde(default = "default_follow")]
    pub tex_upload_track: String,
    #[serde(default = "default_off")]
    pub tex_linger: String,
    #[serde(default)]
    pub tex_soft_mips: u8,
    #[serde(default = "default_dynamic")]
    pub render_pass: String,
    #[serde(default = "default_coalesced")]
    pub barrier_mode: String,
    #[serde(default = "default_seeded")]
    pub pso_prep: String,
    #[serde(default = "default_async_skip_warm")]
    pub pso_async: String,
    #[serde(default = "default_auto")]
    pub sparse_textures: String,
    #[serde(default = "default_true")]
    pub render_cond: bool,
    #[serde(default = "default_segment")]
    pub gpu_timestamps: String,
    #[serde(default)]
    pub image_raw32: bool,
    #[serde(default = "default_true")]
    pub tbuf_copy: bool,
    #[serde(default = "default_true")]
    pub mem_fileback: bool,
    #[serde(default = "default_sync")]
    pub pool_giveback: String,
    #[serde(default = "default_true")]
    pub push_desc_qcom_old: bool,
    #[serde(default)]
    pub sb_gw: bool,
    #[serde(default)]
    pub fg_grid: bool,
    #[serde(default)]
    pub fg_compositor_rotate: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub chunk_draws: Option<u32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tex_residency_mb: Option<u32>,
    #[serde(flatten, default, skip_serializing_if = "BTreeMap::is_empty")]
    pub extra: BTreeMap<String, Value>,
}

fn default_std() -> String {
    "standard".into()
}
fn default_follow() -> String {
    "follow".into()
}
fn default_off() -> String {
    "off".into()
}
fn default_dynamic() -> String {
    "dynamic".into()
}
fn default_coalesced() -> String {
    "coalesced".into()
}
fn default_seeded() -> String {
    "seeded_and_learned".into()
}
fn default_async_skip_warm() -> String {
    "async_skip_warm".into()
}
fn default_auto() -> String {
    "auto".into()
}
fn default_segment() -> String {
    "segment".into()
}
fn default_sync() -> String {
    "sync".into()
}

impl Default for GpuPolicies {
    fn default() -> Self {
        Self {
            tex_residency: default_std(),
            tex_upload_track: default_follow(),
            tex_linger: default_off(),
            tex_soft_mips: 0,
            render_pass: default_dynamic(),
            barrier_mode: default_coalesced(),
            pso_prep: default_seeded(),
            pso_async: default_async_skip_warm(),
            sparse_textures: default_auto(),
            render_cond: true,
            gpu_timestamps: default_segment(),
            image_raw32: false,
            tbuf_copy: true,
            mem_fileback: true,
            pool_giveback: default_sync(),
            push_desc_qcom_old: true,
            sb_gw: false,
            fg_grid: false,
            fg_compositor_rotate: false,
            chunk_draws: None,
            tex_residency_mb: None,
            extra: BTreeMap::new(),
        }
    }
}

/// NVN frontend subsystem policies (`[policies.nvn]`).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct NvnPolicies {
    #[serde(default = "default_worker")]
    pub replay_threading: String,
    #[serde(default = "default_dirty_kb")]
    pub dirty_block_kb: u16,
    #[serde(default = "default_true")]
    pub vconv_range: bool,
    #[serde(flatten, default, skip_serializing_if = "BTreeMap::is_empty")]
    pub extra: BTreeMap<String, Value>,
}

fn default_worker() -> String {
    "worker".into()
}
fn default_dirty_kb() -> u16 {
    64
}

impl Default for NvnPolicies {
    fn default() -> Self {
        Self {
            replay_threading: default_worker(),
            dirty_block_kb: default_dirty_kb(),
            vconv_range: true,
            extra: BTreeMap::new(),
        }
    }
}

/// Host kernel/SDK policies (`[policies.host]`).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct HostPolicies {
    #[serde(default = "default_power_save")]
    pub thread_pacing: String,
    #[serde(default = "default_spin_us")]
    pub spin_budget_us: u16,
    #[serde(default = "default_off")]
    pub core_preempt: String,
    #[serde(default = "default_true")]
    pub alloc_big_align: bool,
    #[serde(default = "default_frames")]
    pub audio_clock: String,
    #[serde(default = "default_true")]
    pub audio_feeder_ring: bool,
    #[serde(default)]
    pub ikb_appear_delay: u16,
    #[serde(default)]
    pub ikb_word_guard: bool,
    #[serde(flatten, default, skip_serializing_if = "BTreeMap::is_empty")]
    pub extra: BTreeMap<String, Value>,
}

fn default_power_save() -> String {
    "power_save".into()
}
fn default_spin_us() -> u16 {
    25
}
fn default_frames() -> String {
    "frames".into()
}

impl Default for HostPolicies {
    fn default() -> Self {
        Self {
            thread_pacing: default_power_save(),
            spin_budget_us: default_spin_us(),
            core_preempt: default_off(),
            alloc_big_align: true,
            audio_clock: default_frames(),
            audio_feeder_ring: true,
            ikb_appear_delay: 0,
            ikb_word_guard: false,
            extra: BTreeMap::new(),
        }
    }
}

/// Power / thermal policies (`[policies.power]`).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PowerPolicies {
    #[serde(default = "default_off")]
    pub gpu_floor: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub gpu_floor_pct: Option<u8>,
    #[serde(default = "default_hint_only")]
    pub adpf: String,
    #[serde(default)]
    pub thermal_cap_30fps: bool,
    #[serde(flatten, default, skip_serializing_if = "BTreeMap::is_empty")]
    pub extra: BTreeMap<String, Value>,
}

fn default_hint_only() -> String {
    "hint_only".into()
}

impl Default for PowerPolicies {
    fn default() -> Self {
        Self {
            gpu_floor: default_off(),
            gpu_floor_pct: None,
            adpf: default_hint_only(),
            thermal_cap_30fps: false,
            extra: BTreeMap::new(),
        }
    }
}

/// Grouped subsystem policies (`[policies]`).
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct PoliciesSpec {
    #[serde(default)]
    pub gpu: GpuPolicies,
    #[serde(default)]
    pub nvn: NvnPolicies,
    #[serde(default)]
    pub host: HostPolicies,
    #[serde(default)]
    pub power: PowerPolicies,
}

/// Driver / GPU predicate (`[[driver_rules]]`).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct DriverPredicate {
    #[serde(default)]
    pub any: bool,
    #[serde(default)]
    pub driver_id: Option<u32>,
    #[serde(default)]
    pub driver_version: Option<String>,
    #[serde(default)]
    pub driver_version_expr: Vec<String>,
    #[serde(default)]
    pub gpu_vendor: Option<u32>,
    #[serde(default)]
    pub gpu_device: Option<u32>,
    #[serde(default)]
    pub gpu_device_mask: Option<String>,
    #[serde(default)]
    pub raw_terms: Vec<String>,
}

/// Declarative driver recommendation or option toggle rule (`[[driver_rules]]`).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct DriverRule {
    #[serde(default)]
    pub when: DriverPredicate,
    #[serde(default)]
    pub recommend: Option<String>,
    #[serde(default)]
    pub set_option: Option<String>,
    #[serde(default)]
    pub set_policy: Option<String>,
    #[serde(default)]
    pub note: Option<String>,
}

/// Player-facing per-game toggle (`[[options]]`).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct GameOption {
    pub id: String,
    pub label: String,
    pub description: String,
    #[serde(default)]
    pub default: bool,
    #[serde(default = "default_restart")]
    pub scope: String,
    #[serde(default)]
    pub implies: Option<String>,
    #[serde(default)]
    pub needs: Option<String>,
    #[serde(default)]
    pub group: Option<String>,
    #[serde(default)]
    pub bind_patch_set: Option<String>,
}

fn default_restart() -> String {
    "restart".into()
}

/// Launch / identity metadata kept in `play` scope (`[metadata]`).
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProfileMetadata {
    #[serde(default)]
    pub title_id: String,
    #[serde(default)]
    pub program_id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub package: String,
    #[serde(default)]
    pub romfs_marker: String,
    #[serde(default)]
    pub shader_note: String,
    #[serde(default)]
    pub baseline: u32,
    #[serde(default)]
    pub builds: Vec<String>,
    #[serde(default)]
    pub android_builds: Vec<String>,
    #[serde(default)]
    pub game_args: Option<String>,
    #[serde(default)]
    pub game_env: Option<String>,
    #[serde(default)]
    pub fastboot_env: Option<String>,
    #[serde(default)]
    pub cheats: Vec<String>,
    #[serde(default)]
    pub devtools: Vec<String>,
    #[serde(default)]
    pub local_play: Option<String>,
    #[serde(default)]
    pub online_play: Option<String>,
    #[serde(default)]
    pub capture_keys: Option<String>,
    #[serde(default)]
    pub graphics_scale: Vec<String>,
    #[serde(default)]
    pub scene_arg: Vec<String>,
}

fn value_to_scalar_string(v: &Value, scope: &str, key: &str) -> Result<String, PnkError> {
    match v {
        Value::String(s) => Ok(s.clone()),
        Value::Integer(i) => Ok(i.to_string()),
        Value::Boolean(b) => Ok(b.to_string()),
        Value::Float(f) if f.is_finite() => Ok(f.to_string()),
        _ => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a scalar value"),
        )),
    }
}

fn deserialize_driver_overrides<'de, D>(deserializer: D) -> Result<BTreeMap<String, BTreeMap<String, String>>, D::Error>
where
    D: Deserializer<'de>,
{
    let raw = BTreeMap::<String, BTreeMap<String, Value>>::deserialize(deserializer)?;
    let mut out = BTreeMap::new();
    for (backend, inner) in raw {
        let mut rendered = BTreeMap::new();
        let scope = format!("driver_overrides.{backend}");
        for (k, v) in inner {
            let s = value_to_scalar_string(&v, &scope, &k).map_err(serde::de::Error::custom)?;
            rendered.insert(k, s);
        }
        out.insert(backend, rendered);
    }
    Ok(out)
}

/// An environment table: each value a scalar written as text (`FOO = 42` is `"42"`), as [`parse_runtime_config`] reads it.
fn deserialize_scalar_map<'de, D>(deserializer: D) -> Result<BTreeMap<String, String>, D::Error>
where
    D: Deserializer<'de>,
{
    let raw = BTreeMap::<String, Value>::deserialize(deserializer)?;
    let mut out = BTreeMap::new();
    for (k, v) in raw {
        let s = value_to_scalar_string(&v, "legacy_env", &k).map_err(serde::de::Error::custom)?;
        out.insert(k, s);
    }
    Ok(out)
}

/// Complete `profile/runtime.toml` (`pnk-runtime/1`) specification.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct RuntimeProfile {
    pub format: String,
    #[serde(default)]
    pub engine: EngineSpec,
    #[serde(default)]
    pub memory: MemorySpec,
    #[serde(default)]
    pub pacing: PacingSpec,
    #[serde(default)]
    pub display_defaults: DisplayDefaults,
    #[serde(default)]
    pub policies: PoliciesSpec,
    #[serde(default)]
    pub driver_rules: Vec<DriverRule>,
    #[serde(default)]
    pub options: Vec<GameOption>,
    #[serde(default)]
    pub metadata: ProfileMetadata,
    #[serde(
        default,
        skip_serializing_if = "BTreeMap::is_empty",
        deserialize_with = "deserialize_driver_overrides"
    )]
    pub driver_overrides: BTreeMap<String, BTreeMap<String, String>>,
    #[serde(default, deserialize_with = "deserialize_scalar_map")]
    pub legacy_env: BTreeMap<String, String>,
}

impl Default for RuntimeProfile {
    fn default() -> Self {
        Self {
            format: "pnk-runtime/1".into(),
            engine: EngineSpec::default(),
            memory: MemorySpec::default(),
            pacing: PacingSpec::default(),
            display_defaults: DisplayDefaults::default(),
            policies: PoliciesSpec::default(),
            driver_rules: Vec::new(),
            options: Vec::new(),
            metadata: ProfileMetadata::default(),
            driver_overrides: BTreeMap::new(),
            legacy_env: BTreeMap::new(),
        }
    }
}

fn validate_extra_scalars(extra: &BTreeMap<String, Value>, group: &str) -> Result<(), PnkError> {
    let scope = format!("policies.{group}");
    for (k, v) in extra {
        match v {
            Value::String(_) | Value::Boolean(_) | Value::Integer(_) => {}
            Value::Float(f) if f.is_finite() => {}
            _ => {
                return Err(PnkError::new(
                    format!("schema:{scope}"),
                    format!("{scope}.{k} must be a scalar value"),
                ));
            }
        }
    }
    Ok(())
}

fn validate_driver_overrides_table(
    doc: &toml::map::Map<String, Value>,
) -> Result<BTreeMap<String, BTreeMap<String, String>>, PnkError> {
    let mut out = BTreeMap::new();
    let Some(drv) = opt_table(doc, "driver_overrides", "runtime")? else {
        return Ok(out);
    };
    for (backend, val) in drv {
        if !is_valid_driver_backend(backend) {
            return Err(PnkError::new(
                "schema:driver_overrides",
                format!("unknown GPU driver backend {backend:?}"),
            ));
        }
        let sub = val.as_table().ok_or_else(|| {
            PnkError::new(
                "schema:driver_overrides",
                format!("driver_overrides.{backend} must be a table"),
            )
        })?;
        out.insert(
            backend.clone(),
            parse_scalar_map(sub, &format!("driver_overrides.{backend}"))?,
        );
    }
    Ok(out)
}

/// Parses and validates `profile/runtime.toml` (`pnk-runtime/1`).
pub fn parse_runtime_toml(bytes: &[u8]) -> Result<RuntimeProfile, PnkError> {
    let doc = parse_strict_toml(bytes, "pnk-runtime/1", "profile/runtime.toml")?;
    let _ = validate_driver_overrides_table(&doc)?;
    let text = std::str::from_utf8(bytes).map_err(|e| PnkError::new("encoding", format!("{e}")))?;
    let parsed: RuntimeProfile =
        toml::from_str(text).map_err(|e| PnkError::new("toml", format!("profile/runtime.toml: {e}")))?;
    if parsed.format != "pnk-runtime/1" {
        return Err(PnkError::new(
            "format",
            "profile/runtime.toml format must be \"pnk-runtime/1\"",
        ));
    }
    if let Some(mode) = parsed.memory.mem_mode.as_deref()
        && !is_valid_mem_mode(mode)
    {
        return Err(PnkError::new(
            "schema:memory.mem_mode",
            format!("unknown mem_mode {mode:?}"),
        ));
    }
    validate_extra_scalars(&parsed.policies.gpu.extra, "gpu")?;
    validate_extra_scalars(&parsed.policies.nvn.extra, "nvn")?;
    validate_extra_scalars(&parsed.policies.host.extra, "host")?;
    validate_extra_scalars(&parsed.policies.power.extra, "power")?;
    for backend in parsed.driver_overrides.keys() {
        if !is_valid_driver_backend(backend) {
            return Err(PnkError::new(
                "schema:driver_overrides",
                format!("unknown GPU driver backend {backend:?}"),
            ));
        }
    }
    Ok(parsed)
}

/// Memory sizing facts declared under `[memory]` in `profile/runtime.toml`.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RuntimeMemory {
    pub app_pool_bytes: Option<u64>,
    pub heap_size_bytes: Option<u64>,
    pub stack_size_kb: Option<u32>,
    pub mem_mode: Option<String>,
}

/// Typed runtime policy configuration parsed from `profile/runtime.toml` (`pnk-runtime/1`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RuntimeConfig {
    pub engine_family: String,
    pub engine_preset: Option<String>,
    pub memory: RuntimeMemory,
    pub policies_gpu: BTreeMap<String, String>,
    pub policies_nvn: BTreeMap<String, String>,
    pub policies_host: BTreeMap<String, String>,
    pub spin_budget_us: Option<u32>,
    pub policies_power: BTreeMap<String, String>,
    pub driver_overrides: BTreeMap<String, BTreeMap<String, String>>,
    pub legacy_env: BTreeMap<String, String>,
}

impl RuntimeConfig {
    /// Returns the per-backend driver override map when `backend` is configured.
    pub fn driver_override(&self, backend: &str) -> Option<&BTreeMap<String, String>> {
        self.driver_overrides.get(backend)
    }
}

fn opt_u64_toml(t: &toml::map::Map<String, Value>, key: &str, scope: &str) -> Result<Option<u64>, PnkError> {
    match t.get(key) {
        None => Ok(None),
        Some(Value::Integer(n)) if *n >= 0 => Ok(Some(*n as u64)),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a non-negative 64-bit integer"),
        )),
    }
}

fn opt_u32_toml(t: &toml::map::Map<String, Value>, key: &str, scope: &str) -> Result<Option<u32>, PnkError> {
    match t.get(key) {
        None => Ok(None),
        Some(Value::Integer(n)) if (0..=u32::MAX as i64).contains(n) => Ok(Some(*n as u32)),
        Some(_) => Err(PnkError::new(
            format!("schema:{scope}.{key}"),
            format!("{scope}.{key} must be a non-negative 32-bit integer"),
        )),
    }
}

fn parse_scalar_map(tbl: &toml::map::Map<String, Value>, scope: &str) -> Result<BTreeMap<String, String>, PnkError> {
    let mut out = BTreeMap::new();
    for (k, v) in tbl {
        out.insert(k.clone(), value_to_scalar_string(v, scope, k)?);
    }
    Ok(out)
}

/// Parses and validates `profile/runtime.toml` (`pnk-runtime/1`) with strict Mistel / `pnk-java` rules.
///
/// The file must also pass [`parse_runtime_toml`], the typed reader the app installs a kit with, so a kit an editor accepts is never refused on import.
pub fn parse_runtime_config(bytes: &[u8]) -> Result<RuntimeConfig, PnkError> {
    let config = parse_runtime_config_map(bytes)?;
    parse_runtime_toml(bytes)?;
    Ok(config)
}

fn parse_runtime_config_map(bytes: &[u8]) -> Result<RuntimeConfig, PnkError> {
    let doc = parse_strict_toml(bytes, "pnk-runtime/1", "profile/runtime.toml")?;

    let eng = req_table(&doc, "engine", "runtime")?;
    let engine_family = req_str(eng, "family", "engine")?.to_string();
    if !is_valid_engine_family(&engine_family) {
        return Err(PnkError::new(
            "schema:engine.family",
            format!("unknown engine family {engine_family:?}"),
        ));
    }
    let engine_preset = opt_str(eng, "preset", "engine")?.map(str::to_string);

    let memory = match opt_table(&doc, "memory", "runtime")? {
        None => RuntimeMemory::default(),
        Some(m) => {
            let mem_mode = match opt_str(m, "mem_mode", "memory")? {
                Some(s) => {
                    if !is_valid_mem_mode(s) {
                        return Err(PnkError::new(
                            "schema:memory.mem_mode",
                            format!("unknown mem_mode {s:?}"),
                        ));
                    }
                    Some(s.to_string())
                }
                None => None,
            };
            RuntimeMemory {
                app_pool_bytes: opt_u64_toml(m, "app_pool_bytes", "memory")?,
                heap_size_bytes: opt_u64_toml(m, "heap_size_bytes", "memory")?,
                stack_size_kb: opt_u32_toml(m, "stack_size_kb", "memory")?,
                mem_mode,
            }
        }
    };

    let mut policies_gpu = BTreeMap::new();
    let mut policies_nvn = BTreeMap::new();
    let mut policies_host = BTreeMap::new();
    let mut spin_budget_us = None;
    let mut policies_power = BTreeMap::new();

    if let Some(pol) = opt_table(&doc, "policies", "runtime")? {
        if let Some(gpu) = opt_table(pol, "gpu", "policies")? {
            policies_gpu = parse_scalar_map(gpu, "policies.gpu")?;
        }
        if let Some(nvn) = opt_table(pol, "nvn", "policies")? {
            policies_nvn = parse_scalar_map(nvn, "policies.nvn")?;
        }
        if let Some(host) = opt_table(pol, "host", "policies")? {
            spin_budget_us = opt_u32_toml(host, "spin_budget_us", "policies.host")?;
            policies_host = parse_scalar_map(host, "policies.host")?;
        }
        if let Some(power) = opt_table(pol, "power", "policies")? {
            policies_power = parse_scalar_map(power, "policies.power")?;
        }
    }

    let driver_overrides = validate_driver_overrides_table(&doc)?;

    let legacy_env = match opt_table(&doc, "legacy_env", "runtime")? {
        Some(tbl) => parse_scalar_map(tbl, "legacy_env")?,
        None => BTreeMap::new(),
    };

    Ok(RuntimeConfig {
        engine_family,
        engine_preset,
        memory,
        policies_gpu,
        policies_nvn,
        policies_host,
        spin_budget_us,
        policies_power,
        driver_overrides,
        legacy_env,
    })
}

/// Serializes a `RuntimeProfile` into strict LF-only `pnk-runtime/1` TOML with `format` first.
pub fn serialize_runtime_toml(profile: &RuntimeProfile) -> Result<String, PnkError> {
    let mut normalized = profile.clone();
    normalized.format = "pnk-runtime/1".into();
    let s = toml::to_string_pretty(&normalized)
        .map_err(|e| PnkError::new("toml", format!("serialize runtime.toml: {e}")))?;
    let lf = s.replace("\r\n", "\n");
    // Ensure `format = "pnk-runtime/1"` is literally the first line.
    if lf.starts_with("format = \"pnk-runtime/1\"") {
        Ok(lf)
    } else {
        let filtered: Vec<&str> = lf.lines().filter(|l| !l.starts_with("format = ")).collect();
        Ok(format!("format = \"pnk-runtime/1\"\n{}\n", filtered.join("\n")))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::compiler::{compile_profile_bin, verify_profile_bin};

    #[test]
    fn runtime_toml_roundtrips_extended_memory_extras_and_driver_overrides() {
        let raw = br#"format = "pnk-runtime/1"

[engine]
family = "sead"
preset = "sead_v1"

[memory]
app_pool_bytes = 3221225472
heap_size_bytes = 1073741824
stack_size_kb = 256
mem_mode = "large_pool"

[policies.gpu]
tex_residency = "high"
tex_coherency = "strict"
max_aniso = 8
force_fp16 = true

[policies.nvn]
target_profile = "handheld"

[policies.host]
spin_budget_us = 40
yield_hint = "balanced"

[policies.power]
thermal_budget = "sustained"

[driver_overrides.turnip]
pso_prewarm = true
spin = 10
scale = 1.25
mode = "fast"

[driver_overrides.mali_panvk]
workaround = "flush_on_clear"

[legacy_env]
PNK_LEGACY = "1"
"#;

        let parsed = parse_runtime_toml(raw).expect("extended runtime.toml should parse");
        assert_eq!(parsed.memory.app_pool_bytes, Some(3_221_225_472));
        assert_eq!(parsed.memory.heap_size_bytes, Some(1_073_741_824));
        assert_eq!(parsed.memory.stack_size_kb, Some(256));
        assert_eq!(parsed.memory.mem_mode.as_deref(), Some("large_pool"));
        assert_eq!(
            parsed.policies.gpu.extra.get("tex_coherency").and_then(Value::as_str),
            Some("strict")
        );
        assert_eq!(
            parsed.policies.gpu.extra.get("max_aniso").and_then(Value::as_integer),
            Some(8)
        );
        assert_eq!(
            parsed.policies.nvn.extra.get("target_profile").and_then(Value::as_str),
            Some("handheld")
        );
        assert_eq!(
            parsed.policies.host.extra.get("yield_hint").and_then(Value::as_str),
            Some("balanced")
        );
        assert_eq!(
            parsed
                .policies
                .power
                .extra
                .get("thermal_budget")
                .and_then(Value::as_str),
            Some("sustained")
        );
        assert_eq!(parsed.driver_overrides["turnip"]["pso_prewarm"], "true");
        assert_eq!(parsed.driver_overrides["turnip"]["spin"], "10");
        assert_eq!(parsed.driver_overrides["turnip"]["scale"], "1.25");
        assert_eq!(parsed.driver_overrides["turnip"]["mode"], "fast");
        assert_eq!(parsed.driver_overrides["mali_panvk"]["workaround"], "flush_on_clear");

        // Roundtrip serialize -> parse must preserve all extended fields
        let serialized = serialize_runtime_toml(&parsed).expect("serialize runtime.toml");
        let reparsed = parse_runtime_toml(serialized.as_bytes()).expect("reparse serialized runtime.toml");
        assert_eq!(parsed, reparsed);

        // Compiler honors app_pool_bytes and stack_size_kb
        let bin = compile_profile_bin(&reparsed, 14);
        let hdr = verify_profile_bin(&bin).expect("verify profile.bin");
        assert_eq!(hdr.app_pool, 3_221_225_472);
        assert_eq!(hdr.mem_stack, 256 * 1024);
    }

    #[test]
    fn runtime_toml_and_config_reject_invalid_schemas() {
        let bad_mem_mode = b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"sead\"\n[memory]\nmem_mode = \"huge\"\n";
        assert_eq!(
            parse_runtime_toml(bad_mem_mode).unwrap_err().code,
            "schema:memory.mem_mode"
        );
        assert_eq!(
            parse_runtime_config(bad_mem_mode).unwrap_err().code,
            "schema:memory.mem_mode"
        );

        let bad_backend =
            b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"sead\"\n[driver_overrides.unknown_gpu]\nx = 1\n";
        assert_eq!(
            parse_runtime_toml(bad_backend).unwrap_err().code,
            "schema:driver_overrides"
        );
        assert_eq!(
            parse_runtime_config(bad_backend).unwrap_err().code,
            "schema:driver_overrides"
        );

        let non_scalar_policy =
            b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"sead\"\n[policies.gpu]\nbad_list = [1, 2]\n";
        assert_eq!(
            parse_runtime_toml(non_scalar_policy).unwrap_err().code,
            "schema:policies.gpu"
        );

        let bad_family = b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"unknown_engine\"\n";
        assert_eq!(
            parse_runtime_config(bad_family).unwrap_err().code,
            "schema:engine.family"
        );

        let bad_spin =
            b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"ue4\"\n[policies.host]\nspin_budget_us = -1\n";
        assert_eq!(
            parse_runtime_config(bad_spin).unwrap_err().code,
            "schema:policies.host.spin_budget_us"
        );

        let valid_cfg = br#"format = "pnk-runtime/1"
[engine]
family = "ue5"
preset = "ue5_v1"
[memory]
app_pool_bytes = 2147483648
mem_mode = "sparse_heavy"
[policies.host]
spin_budget_us = 30
[driver_overrides.xclipse]
msaa_resolve = false
[legacy_env]
FOO = 42
"#;
        let cfg = parse_runtime_config(valid_cfg).expect("valid RuntimeConfig");
        parse_runtime_toml(valid_cfg).expect("the same file is a valid RuntimeProfile");
        assert_eq!(cfg.engine_family, "ue5");
        assert_eq!(cfg.spin_budget_us, Some(30));
        assert_eq!(cfg.driver_override("xclipse").unwrap()["msaa_resolve"], "false");
        assert_eq!(cfg.legacy_env["FOO"], "42");
    }

    #[test]
    fn runtime_config_refuses_what_the_typed_reader_refuses() {
        // Values an editor's loose map took and the app's installer refused: one reader decides for both.
        for (bad, what) in [
            ("[policies.gpu]\nrender_cond = \"off\"\n", "render_cond as a string"),
            ("[policies.gpu]\ntex_soft_mips = 300\n", "tex_soft_mips above u8"),
            ("[policies.host]\nspin_budget_us = 70000\n", "spin_budget_us above u16"),
            ("[policies.gpu]\ntex_residency = 1\n", "tex_residency as a number"),
        ] {
            let text = format!("format = \"pnk-runtime/1\"\n[engine]\nfamily = \"sead\"\n{bad}");
            assert!(
                parse_runtime_toml(text.as_bytes()).is_err(),
                "typed reader takes {what}"
            );
            assert!(
                parse_runtime_config(text.as_bytes()).is_err(),
                "config reader takes {what}"
            );
        }
    }

    #[test]
    fn legacy_env_scalars_read_alike_in_both_readers_and_round_trip() {
        let text = b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"sead\"\n[legacy_env]\nA = 42\nB = true\nC = 1.25\nD = 1.0\nE = \"x\"\n";
        let typed = parse_runtime_toml(text).expect("typed reader");
        let config = parse_runtime_config(text).expect("config reader");
        assert_eq!(
            typed.legacy_env, config.legacy_env,
            "both readers render each scalar the same"
        );
        assert_eq!(typed.legacy_env["A"], "42");
        assert_eq!(typed.legacy_env["B"], "true");
        assert_eq!(typed.legacy_env["C"], "1.25");
        assert_eq!(typed.legacy_env["D"], "1");
        let again =
            parse_runtime_toml(serialize_runtime_toml(&typed).expect("serialize").as_bytes()).expect("read back");
        assert_eq!(again.legacy_env, typed.legacy_env, "a round trip keeps the values");

        for bad in ["A = [1, 2]", "A = { b = 1 }", "A = 1979-05-27", "A = nan"] {
            let t = format!("format = \"pnk-runtime/1\"\n[engine]\nfamily = \"sead\"\n[legacy_env]\n{bad}\n");
            assert!(parse_runtime_toml(t.as_bytes()).is_err(), "typed reader takes {bad}");
            assert!(parse_runtime_config(t.as_bytes()).is_err(), "config reader takes {bad}");
        }
    }

    #[test]
    fn a_value_only_the_typed_reader_refuses_is_named_in_the_error() {
        let text =
            b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"sead\"\n[policies.host]\nspin_budget_us = 70000\n";
        let err = parse_runtime_config(text).unwrap_err();
        assert_eq!(err.code, "toml");
        assert!(
            err.message.contains("spin_budget_us"),
            "the field is named: {}",
            err.message
        );
    }
}
