//! Writes the kit calls' JSON answers for made-up kits into a folder: tests/test_pnk_importer.py reads them with PnkImporter on the JVM,
//! so the Java side is checked against what this library answers. The keys are made up here, never a release's.
//!     cargo run -p android-pack-jni --example pnk_ops_json -- <out dir>

use std::fs;
use std::path::PathBuf;

use ed25519_dalek::SigningKey;
use peanuts_pack::{compile_profile_file, diff_kit_impact_files, install_kit_file, probe_kit_file};
use pnk::ops::error_json;
use pnk_format::{TrustPolicy, build_pnk_zip, canonical_module_digest, key_id_hex, sign_kit_toml};

fn make_kit(
    version: &str,
    baseline: u32,
    seeds: &[u8],
    patches: Option<&[u8]>,
    raw_cuts: bool,
    sign_seed: Option<&[u8; 32]>,
) -> Vec<u8> {
    let rt_str = format!(
        "format = \"pnk-runtime/1\"\n[engine]\nfamily = \"nintendo_sead\"\npreset = \"nintendo_sead_v1\"\n[metadata]\ntitle_id = \"0100000000010000\"\nbaseline = {baseline}\n"
    );
    let rt = rt_str.as_bytes();
    let mut profile_files: Vec<(&str, &[u8])> = vec![("profile/runtime.toml", rt)];
    let mut entries: Vec<(&str, &[u8], bool)> = vec![("profile/runtime.toml", rt, false)];
    let mut cap_lines =
        String::from("[capabilities]\nruntime_tuning = true\ncontent_recipes = true\n");
    let mut profile_impact = "play";
    if let Some(pb) = patches {
        profile_files.push(("profile/patches.toml", pb));
        entries.push(("profile/patches.toml", pb, false));
        cap_lines.push_str("typed_patches = true\n");
        profile_impact = "code";
    }
    if raw_cuts {
        cap_lines.push_str("raw_code_cuts = true\n");
    }
    profile_files.sort_by(|a, b| a.0.cmp(b.0));
    let prof_sha = canonical_module_digest(&profile_files);
    let seed_sha = canonical_module_digest(&[("seeds/vk_prewarm.bin", seeds)]);
    entries.push(("seeds/vk_prewarm.bin", seeds, false));
    let kit_toml = format!(
        "format = \"pnk/1\"\nid = \"peanuts/0100000000010000\"\ntitle_id = \"0100000000010000\"\n\
        name = \"Test Game\"\nversion = \"{version}\"\nsummary = \"Test kit\"\n\
        authors = [\"tester\"]\nlicense = \"GPL-3.0-or-later\"\n\
        [abi]\ncore_api = 2\nmin_app = \"0.3.0\"\nprofile_schema = 8\nshader_chain = 2\n\
        engine_baseline = {baseline}\n\
        engine_holds = [{{ gate = \"gpu.tex_dead_sweep_v2\", reason = \"Hold check\" }}]\n\
        [game]\nprogram_id = \"0100000000010000\"\nengine = \"nintendo\"\n\
        {cap_lines}[modules]\nprofile = {{ sha256 = \"{prof_sha}\", impact = \"{profile_impact}\" }}\n\
        seeds = {{ sha256 = \"{seed_sha}\", impact = \"play\" }}\n"
    );
    let sig = sign_seed.map(|seed| sign_kit_toml(seed, kit_toml.as_bytes()));
    build_pnk_zip(kit_toml.as_bytes(), sig.as_deref(), &entries).expect("build_pnk_zip")
}

fn main() {
    let out_dir = PathBuf::from(
        std::env::args()
            .nth(1)
            .expect("usage: pnk_ops_json <out dir>"),
    );
    fs::create_dir_all(&out_dir).unwrap();

    let (official_seed, creator_seed) = ([0x11u8; 32], [0x22u8; 32]);
    let pubkey = |seed: &[u8; 32]| SigningKey::from_bytes(seed).verifying_key().to_bytes();
    let (official_pub, creator_pub) = (pubkey(&official_seed), pubkey(&creator_seed));
    let mut policy = TrustPolicy::default();
    policy
        .official_keys
        .insert(key_id_hex(&official_pub), official_pub);
    policy
        .trusted_creator_keys
        .insert(key_id_hex(&creator_pub), creator_pub);

    let kit = |name: &str, bytes: Vec<u8>| {
        let p = out_dir.join(name);
        fs::write(&p, bytes).unwrap();
        p
    };
    let write = |name: &str, json: String| fs::write(out_dir.join(name), json).unwrap();
    let tier0 = kit(
        "tier0.pnk",
        make_kit("1.0.0", 3, b"s1", None, false, Some(&official_seed)),
    );
    let tier1 = kit(
        "tier1.pnk",
        make_kit("1.0.0", 2, b"s1", None, true, Some(&creator_seed)),
    );
    let tier2 = kit("tier2.pnk", make_kit("1.0.0", 3, b"s1", None, true, None));
    let tier2_play = kit(
        "tier2_play.pnk",
        make_kit("1.0.1", 3, b"s2", None, true, None),
    );
    let patches = b"format = \"patch-ops/1\"\n[[op]]\nid = \"nop0\"\nop = \"nop\"\nsite = 0x100\nexpect = \"1F 20 03 D5\"\ncount = 1\n";
    let tier2_code = kit(
        "tier2_code.pnk",
        make_kit("1.0.2", 3, b"s2", Some(patches), true, None),
    );

    write("probe_tier0.json", probe_kit_file(&tier0, &policy).unwrap());
    write("probe_tier1.json", probe_kit_file(&tier1, &policy).unwrap());
    write("probe_tier2.json", probe_kit_file(&tier2, &policy).unwrap());
    write(
        "install_tier2_blocked.json",
        error_json(
            &install_kit_file(&tier2, &out_dir.join("inst_blocked"), &policy, false).unwrap_err(),
        ),
    );

    let inst_dir = out_dir.join("installed_pack");
    write(
        "diff_fresh.json",
        diff_kit_impact_files(&tier2, &inst_dir, &policy).unwrap(),
    );
    write(
        "install_tier2_ok.json",
        install_kit_file(&tier2, &inst_dir, &policy, true).unwrap(),
    );
    write(
        "install_tier0_ok.json",
        install_kit_file(&tier0, &out_dir.join("inst_tier0"), &policy, false).unwrap(),
    );
    write(
        "diff_play.json",
        diff_kit_impact_files(&tier2_play, &inst_dir, &policy).unwrap(),
    );
    write(
        "diff_code.json",
        diff_kit_impact_files(&tier2_code, &inst_dir, &policy).unwrap(),
    );
    write(
        "compile.json",
        compile_profile_file(
            &inst_dir.join("profile/runtime.toml"),
            &out_dir.join("compiled.profile.bin"),
        )
        .unwrap(),
    );
}
