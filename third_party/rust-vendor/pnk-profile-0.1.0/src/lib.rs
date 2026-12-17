// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! `pnk-runtime/1` profile parser, lossless `game.tsv` converter, `profile.bin` compiler, and build shader resolver.

#![deny(unsafe_code)]

pub mod compiler;
pub mod convert;
pub mod resolve;
pub mod runtime;

pub use compiler::{CompiledProfileHeader, ProfileBinError, compile_profile_bin, verify_profile_bin};
pub use convert::{
    CodeDisplayMigrationData, ContentMigrationData, ConvertError, ConvertedProfile, KeyBucket, MetaMigrationData,
    ShaderMigrationData, convert_game_tsv,
};
pub use resolve::{BuildMatchKind, BuildResolution, BuildResolver, ResolvedBuild, ShaderPlan, resolve_build_in};
pub use runtime::{
    DRIVER_BACKENDS, DisplayDefaults, DriverPredicate, DriverRule, ENGINE_FAMILIES, EngineSpec, GameOption,
    GpuPolicies, HostPolicies, MEM_MODES, MemorySpec, NvnPolicies, PacingSpec, PoliciesSpec, PowerPolicies,
    ProfileMetadata, RuntimeConfig, RuntimeMemory, RuntimeProfile, is_valid_driver_backend, is_valid_engine_family,
    is_valid_mem_mode, parse_runtime_config, parse_runtime_toml, serialize_runtime_toml,
};

#[cfg(test)]
mod tests {
    use std::collections::BTreeMap;

    use pnk_format::{BaselineCompatibility, BaselineWindow, BuildStatus, parse_kit_manifest};

    use super::*;

    #[test]
    fn build_resolver_handles_exact_prefix_and_unlisted_fallback() {
        let kit = format!(
            "format = \"pnk/1\"\nid = \"peanuts/0100000000abc000\"\ntitle_id = \"0100000000ABC000\"\n\
             name = \"Profile Test\"\nversion = \"1.0.0\"\n[abi]\ncore_api = 2\nmin_app = \"0.3.0\"\n\
             profile_schema = 8\nshader_chain = 2\nengine_baseline = 14\n\
             engine_holds = [{{ gate = \"audio_pacing\", reason = \"Hold for tick check\" }}]\n\
             [game]\nprogram_id = \"0100000000ABC000\"\nengine = \"ue4\"\n\
             [builds.\"1.0.2\"]\nmain = \"A1B2C3D4E5F6071899AABBCCDDEEFF00\"\nstatus = \"verified\"\n\
             shaders = \"base+builds/A1B2C3D4E5F6071899AABBCCDDEEFF00\"\n\
             [capabilities]\n[modules]\nprofile = {{ sha256 = \"{}\", impact = \"code\" }}\n",
            "0".repeat(64)
        );
        let manifest = parse_kit_manifest(kit.as_bytes()).unwrap();
        assert_eq!(
            manifest.abi.check_baseline(BaselineWindow { floor: 12, current: 16 }),
            BaselineCompatibility::InWindowWithHolds(1)
        );
        assert_eq!(manifest.abi.engine_holds.len(), 1);

        let mut entries = BTreeMap::new();
        entries.insert("shaders/base/shader_map.tsv".to_string(), b"hash\n".to_vec());
        entries.insert(
            "shaders/builds/A1B2C3D4E5F6071899AABBCCDDEEFF00/vk_delta.tsv".to_string(),
            b"delta\n".to_vec(),
        );
        let exact = BuildResolver::resolve(&manifest, &entries, "A1B2C3D4E5F6071899AABBCCDDEEFF00");
        assert_eq!(exact.match_kind, BuildMatchKind::Exact);
        assert_eq!(exact.shader_plan.all_files().len(), 2);

        let prefix = BuildResolver::resolve(&manifest, &entries, "a1b2c3d4e5f60718");
        assert_eq!(prefix.match_kind, BuildMatchKind::Prefix);
        assert_eq!(prefix.shader_plan.all_files().len(), 2);

        let fallback = BuildResolver::resolve(&manifest, &entries, "0000000000000000");
        assert_eq!(fallback.match_kind, BuildMatchKind::UnlistedFallback);
        assert_eq!(fallback.status, BuildStatus::Untested);
        assert_eq!(fallback.shader_plan.all_files(), ["shaders/base/shader_map.tsv"]);
    }
}
