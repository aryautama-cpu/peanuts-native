// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! On-device binary `profile.bin` compiler (< 10 ms target; typically microseconds).

use crc32fast::Hasher as Crc32;
use thiserror::Error;

use crate::runtime::RuntimeProfile;

pub const PROFILE_BIN_MAGIC: [u8; 8] = *b"PNKPROF\x01";
pub const PROFILE_BIN_VERSION: u32 = 1;

#[derive(Debug, Error)]
pub enum ProfileBinError {
    #[error("profile.bin truncated or bad magic")]
    BadHeader,
    #[error("profile.bin CRC-32 mismatch (expected {expected:#010x}, got {actual:#010x})")]
    CrcMismatch { expected: u32, actual: u32 },
}

/// Decoded header summary from `profile.bin`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CompiledProfileHeader {
    pub version: u32,
    pub engine_baseline: u32,
    pub mem_reserve: u64,
    pub mem_alias: u64,
    pub sys_resource: u64,
    pub app_pool: u64,
    pub mem_stack: u64,
    pub mem_used: u64,
    pub stdalloc_cap: u64,
    pub address_space_bits: u8,
    pub mem_map_limit: bool,
    pub fps_limit: u16,
    pub fps_limit_max: u16,
    pub fps_limit_min: u16,
    pub fps_target: u16,
    pub policy_flags: u32,
    pub rule_count: u16,
    pub option_count: u16,
    pub title_id: String,
    pub engine_preset: String,
}

fn push_str(buf: &mut Vec<u8>, s: &str) {
    let bytes = s.as_bytes();
    let len = u16::try_from(bytes.len()).unwrap_or(u16::MAX);
    buf.extend_from_slice(&len.to_le_bytes());
    buf.extend_from_slice(&bytes[..len as usize]);
}

fn read_str(buf: &[u8], pos: &mut usize) -> Result<String, ProfileBinError> {
    let len_b = buf.get(*pos..*pos + 2).ok_or(ProfileBinError::BadHeader)?;
    let len = u16::from_le_bytes([len_b[0], len_b[1]]) as usize;
    *pos += 2;
    let s_b = buf.get(*pos..*pos + len).ok_or(ProfileBinError::BadHeader)?;
    *pos += len;
    String::from_utf8(s_b.to_vec()).map_err(|_| ProfileBinError::BadHeader)
}

/// Compiles a `RuntimeProfile` + resolved `engine_baseline` into a compact, CRC-checked `profile.bin`.
pub fn compile_profile_bin(profile: &RuntimeProfile, engine_baseline: u32) -> Vec<u8> {
    let mut out = Vec::with_capacity(512);
    out.extend_from_slice(&PROFILE_BIN_MAGIC);
    out.extend_from_slice(&PROFILE_BIN_VERSION.to_le_bytes());
    out.extend_from_slice(&engine_baseline.to_le_bytes());

    let app_pool = profile.memory.app_pool_bytes.unwrap_or(profile.memory.app_pool);
    let mem_stack = profile
        .memory
        .stack_size_kb
        .map(|kb| u64::from(kb).saturating_mul(1024))
        .unwrap_or(profile.memory.mem_stack);

    out.extend_from_slice(&profile.memory.mem_reserve.to_le_bytes());
    out.extend_from_slice(&profile.memory.mem_alias.to_le_bytes());
    out.extend_from_slice(&profile.memory.sys_resource.to_le_bytes());
    out.extend_from_slice(&app_pool.to_le_bytes());
    out.extend_from_slice(&mem_stack.to_le_bytes());
    out.extend_from_slice(&profile.memory.mem_used.to_le_bytes());
    out.extend_from_slice(&profile.memory.stdalloc_cap.to_le_bytes());
    out.push(profile.memory.address_space_bits);
    out.push(u8::from(profile.memory.mem_map_limit));

    out.extend_from_slice(&profile.pacing.fps_limit.to_le_bytes());
    out.extend_from_slice(&profile.pacing.fps_limit_max.to_le_bytes());
    out.extend_from_slice(&profile.pacing.fps_limit_min.to_le_bytes());
    out.extend_from_slice(&profile.pacing.fps_target.to_le_bytes());

    let mut policy_flags = 0u32;
    if profile.pacing.present_interval == "display" {
        policy_flags |= 1 << 0;
    }
    if profile.pacing.fps_limit_present {
        policy_flags |= 1 << 1;
    }
    if profile.pacing.fps_hold {
        policy_flags |= 1 << 2;
    }
    if profile.policies.gpu.render_cond {
        policy_flags |= 1 << 3;
    }
    if profile.policies.gpu.pso_async == "sync_on_frame" {
        policy_flags |= 1 << 4;
    }
    if profile.policies.gpu.mem_fileback {
        policy_flags |= 1 << 5;
    }
    if profile.policies.gpu.pool_giveback == "async" {
        policy_flags |= 1 << 6;
    }
    if profile.policies.gpu.tex_upload_track.contains("flush") {
        policy_flags |= 1 << 7;
    }
    if profile.policies.gpu.tex_upload_track.contains("dirty") {
        policy_flags |= 1 << 8;
    }
    if profile.policies.host.core_preempt == "timed_lock_20s" {
        policy_flags |= 1 << 9;
    } else if profile.policies.host.core_preempt == "yield_on_svc" {
        policy_flags |= 1 << 10;
    }
    if profile.policies.host.alloc_big_align {
        policy_flags |= 1 << 11;
    }
    if profile.policies.power.thermal_cap_30fps {
        policy_flags |= 1 << 12;
    }
    out.extend_from_slice(&policy_flags.to_le_bytes());

    let rule_count = u16::try_from(profile.driver_rules.len()).unwrap_or(u16::MAX);
    let option_count = u16::try_from(profile.options.len()).unwrap_or(u16::MAX);
    out.extend_from_slice(&rule_count.to_le_bytes());
    out.extend_from_slice(&option_count.to_le_bytes());

    push_str(&mut out, &profile.metadata.title_id);
    push_str(&mut out, &profile.engine.preset);
    push_str(&mut out, &profile.metadata.name);

    for rule in profile.driver_rules.iter().take(rule_count as usize) {
        push_str(&mut out, &rule.when.raw_terms.join(","));
        push_str(&mut out, rule.recommend.as_deref().unwrap_or(""));
        push_str(&mut out, rule.set_option.as_deref().unwrap_or(""));
    }

    for opt in profile.options.iter().take(option_count as usize) {
        push_str(&mut out, &opt.id);
        push_str(&mut out, &opt.label);
        out.push(u8::from(opt.default));
    }

    let mut crc = Crc32::new();
    crc.update(&out);
    out.extend_from_slice(&crc.finalize().to_le_bytes());
    out
}

/// Verifies and decodes a compiled `profile.bin` blob.
pub fn verify_profile_bin(bytes: &[u8]) -> Result<CompiledProfileHeader, ProfileBinError> {
    if bytes.len() < 90 || bytes[..8] != PROFILE_BIN_MAGIC {
        return Err(ProfileBinError::BadHeader);
    }
    let (payload, trailer) = bytes.split_at(bytes.len() - 4);
    let expected = u32::from_le_bytes([trailer[0], trailer[1], trailer[2], trailer[3]]);
    let mut crc = Crc32::new();
    crc.update(payload);
    let actual = crc.finalize();
    if expected != actual {
        return Err(ProfileBinError::CrcMismatch { expected, actual });
    }

    let u32_at = |o: usize| u32::from_le_bytes([payload[o], payload[o + 1], payload[o + 2], payload[o + 3]]);
    let u64_at = |o: usize| {
        u64::from_le_bytes([
            payload[o],
            payload[o + 1],
            payload[o + 2],
            payload[o + 3],
            payload[o + 4],
            payload[o + 5],
            payload[o + 6],
            payload[o + 7],
        ])
    };
    let u16_at = |o: usize| u16::from_le_bytes([payload[o], payload[o + 1]]);

    let version = u32_at(8);
    let engine_baseline = u32_at(12);
    let mem_reserve = u64_at(16);
    let mem_alias = u64_at(24);
    let sys_resource = u64_at(32);
    let app_pool = u64_at(40);
    let mem_stack = u64_at(48);
    let mem_used = u64_at(56);
    let stdalloc_cap = u64_at(64);
    let address_space_bits = payload[72];
    let mem_map_limit = payload[73] != 0;
    let fps_limit = u16_at(74);
    let fps_limit_max = u16_at(76);
    let fps_limit_min = u16_at(78);
    let fps_target = u16_at(80);
    let policy_flags = u32_at(82);
    let rule_count = u16_at(86);
    let option_count = u16_at(88);

    let mut pos = 90;
    let title_id = read_str(payload, &mut pos)?;
    let engine_preset = read_str(payload, &mut pos)?;

    Ok(CompiledProfileHeader {
        version,
        engine_baseline,
        mem_reserve,
        mem_alias,
        sys_resource,
        app_pool,
        mem_stack,
        mem_used,
        stdalloc_cap,
        address_space_bits,
        mem_map_limit,
        fps_limit,
        fps_limit_max,
        fps_limit_min,
        fps_target,
        policy_flags,
        rule_count,
        option_count,
        title_id,
        engine_preset,
    })
}
