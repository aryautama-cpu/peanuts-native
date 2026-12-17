use std::collections::{BTreeMap, HashMap, HashSet};

use ed25519_dalek::SigningKey;
use pnk::load;
use pnk_format::{
    BaselineCompatibility, BaselineWindow, BuildStatus, Capabilities, CapabilityGateState, DelegationRole, KitManifest,
    SignatureState, TrustPolicy, TrustTier, UpdateImpact, build_pnk_zip, build_pnk_zip_with_cert,
    canonical_module_digest, canonical_tree_digest, evaluate_capabilities, is_forbidden_entry, key_id_hex,
    parse_compat_report, sign_kit_cert, sign_kit_toml, validate_zero_game_data, verify_kit_signature, write_container,
    write_container_with_cert,
};
use pnk_patchops::{AnchorKind, PatchSite, parse_patches, parse_patches_with_capabilities};
use pnk_profile::{BuildMatchKind, compile_profile_bin, verify_profile_bin};

fn build_sample_kit(
    engine_baseline: u32,
    holds_toml: &str,
    caps_toml: &str,
    extra_entries: &[(&str, &[u8], bool)],
    signing_seed: Option<&[u8; 32]>,
) -> Vec<u8> {
    build_sample_kit_with_cert(
        engine_baseline,
        holds_toml,
        caps_toml,
        extra_entries,
        signing_seed,
        None,
    )
}

fn build_sample_kit_with_cert(
    engine_baseline: u32,
    holds_toml: &str,
    caps_toml: &str,
    extra_entries: &[(&str, &[u8], bool)],
    signing_seed: Option<&[u8; 32]>,
    kit_cert: Option<&[u8]>,
) -> Vec<u8> {
    let profile_bytes =
        b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"nintendo_sead\"\npreset = \"nintendo_sead_v1\"\n";
    let patches_bytes =
        b"format = \"patch-ops/1\"\n[[op]]\nop = \"nop\"\nsite = \"0x100\"\nexpect = \"1F 20 03 D5\"\ncount = 1\n";

    let mut by_mod: BTreeMap<&str, Vec<(&str, &[u8])>> = BTreeMap::new();
    by_mod.insert(
        "profile",
        vec![
            ("profile/patches.toml", patches_bytes),
            ("profile/runtime.toml", profile_bytes),
        ],
    );
    for &(path, bytes, _) in extra_entries {
        let m = if path == "compat.toml" {
            "compat"
        } else {
            path.split_once('/').unwrap().0
        };
        by_mod.entry(m).or_default().push((path, bytes));
    }
    let mut module_lines = String::new();
    for (m, mut files) in by_mod {
        files.sort_by(|a, b| a.0.as_bytes().cmp(b.0.as_bytes()));
        let digest = canonical_module_digest(&files);
        let impact = match m {
            "compat" => "meta",
            "content" | "display" => "content",
            "shaders" => "shaders",
            _ => "play",
        };
        module_lines.push_str(&format!("{m} = {{ sha256 = \"{digest}\", impact = \"{impact}\" }}\n"));
    }

    let kit_toml = format!(
        "format = \"pnk/1\"\n\
         id = \"peanuts/0100000000010000\"\n\
         title_id = \"0100000000010000\"\n\
         name = \"Sample Odyssey\"\n\
         version = \"1.0.0\"\n\
         \n\
         [abi]\n\
         core_api = 2\n\
         min_app = \"0.3.0\"\n\
         profile_schema = 8\n\
         shader_chain = 2\n\
         engine_baseline = {engine_baseline}\n\
         {holds_toml}\n\
         \n\
         [game]\n\
         program_id = \"0100000000010000\"\n\
         engine = \"nintendo\"\n\
         \n\
         [builds.\"1.3.0\"]\n\
         main = \"b424be150a8e7d78701cbe7a439d9ebf\"\n\
         status = \"verified\"\n\
         shaders = \"base+builds/b424be150a8e7d78701cbe7a439d9ebf\"\n\
         \n\
         [capabilities]\n\
         {caps_toml}\n\
         \n\
         [modules]\n\
         {module_lines}"
    );

    let sig_storage = signing_seed.map(|seed| sign_kit_toml(seed, kit_toml.as_bytes()));
    let mut payload: Vec<(&str, &[u8], bool)> = vec![
        ("profile/runtime.toml", profile_bytes, true),
        ("profile/patches.toml", patches_bytes, false),
    ];
    payload.extend_from_slice(extra_entries);

    build_pnk_zip_with_cert(kit_toml.as_bytes(), sig_storage.as_deref(), kit_cert, &payload).unwrap()
}

#[test]
fn parses_offset0_kit_with_abi_baseline_holds_and_verifies_modules() {
    let seed = [7u8; 32];
    let sk = SigningKey::from_bytes(&seed);
    let vk_bytes = sk.verifying_key().to_bytes();
    let kid = key_id_hex(&vk_bytes);

    let holds = "engine_holds = [\n  { gate = \"gpu.tex_dead_sweep\", reason = \"Flicker in v1.3.0\" }\n]\n";
    let caps = "runtime_tuning = true\ntyped_patches = true\nraw_code_cuts = false\ncontent_recipes = false\nnative_screen_fill = false\ncustom_readers = false\nanchors = false\n";
    let compat = b"format = \"pnk-compat/1\"\n[overall]\nstatus = \"playable\"\nconfidence = \"device-verified\"\ntested_versions = [\"1.3.0\"]\n";

    let zip_bytes = build_sample_kit(14, holds, caps, &[("compat.toml", compat, true)], Some(&seed));

    let mut policy = TrustPolicy::default();
    policy.official_keys.insert(kid, vk_bytes);

    let kit = load(&zip_bytes, &policy).expect("valid signed kit should load");
    assert_eq!(kit.manifest.title_id, "0100000000010000");
    assert_eq!(kit.manifest.abi.engine_baseline, 14);
    assert_eq!(kit.manifest.abi.engine_holds.len(), 1);
    assert_eq!(kit.manifest.abi.engine_holds[0].gate, "gpu.tex_dead_sweep");
    assert_eq!(kit.verification.state, SignatureState::Verified);
    assert_eq!(kit.verification.tier, TrustTier::Official);
    assert!(kit.capability_policy.allow_typed_patches);
    assert!(!kit.capability_policy.allow_raw_code_cuts);
    assert_eq!(kit.manifest.modules["profile"].impact, UpdateImpact::Play);
    assert_eq!(kit.manifest.modules["compat"].impact, UpdateImpact::Meta);

    assert_eq!(
        kit.manifest
            .abi
            .check_baseline(BaselineWindow { floor: 12, current: 16 }),
        BaselineCompatibility::InWindowWithHolds(1)
    );
    assert_eq!(
        kit.manifest
            .abi
            .check_baseline(BaselineWindow { floor: 15, current: 16 }),
        BaselineCompatibility::BelowFloor {
            baseline: 14,
            floor: 15
        }
    );
    assert_eq!(
        kit.manifest
            .abi
            .check_baseline(BaselineWindow { floor: 10, current: 13 }),
        BaselineCompatibility::AboveCurrent {
            baseline: 14,
            current: 13
        }
    );

    let prefix = kit.resolve_build("B424BE150A8E7D78");
    assert_eq!(prefix.match_kind, BuildMatchKind::Prefix);
    assert_eq!(prefix.status, BuildStatus::Verified);

    let exact = kit.resolve_build("b424be150a8e7d78701cbe7a439d9ebf");
    assert_eq!(exact.match_kind, BuildMatchKind::Exact);

    let fallback = kit.resolve_build("deadbeef00000000");
    assert_eq!(fallback.match_kind, BuildMatchKind::UnlistedFallback);
}

#[test]
fn rejects_tampered_module_and_capability_violations_and_crlf() {
    let caps = "runtime_tuning = true\ntyped_patches = false\nraw_code_cuts = false\ncontent_recipes = false\nnative_screen_fill = false\ncustom_readers = false\nanchors = false\n";
    let zip_bytes = build_sample_kit(10, "", caps, &[], None);
    let err = load(&zip_bytes, &TrustPolicy::default()).expect_err("typed_patches=false must reject [[op]]");
    assert_eq!(err.code, "capability");

    let caps_struct = Capabilities {
        typed_patches: true,
        raw_code_cuts: false,
        ..Default::default()
    };
    let raw_cut_toml =
        b"format = \"patch-ops/1\"\n[[raw_cut]]\nsite = \"0x100\"\nexpect = \"1F2003D5\"\nbytes = \"1F2003D5\"\nreason = \"test\"\n";
    let err2 =
        parse_patches_with_capabilities(raw_cut_toml, &caps_struct).expect_err("raw_code_cuts=false must reject");
    assert_eq!(err2.code, "capability");

    let crlf_toml = b"format = \"patch-ops/1\"\r\n";
    let err3 = parse_patches_with_capabilities(crlf_toml, &caps_struct).expect_err("CR must be rejected");
    assert_eq!(err3.code, "encoding");
}

#[test]
fn rejects_revoked_signer_and_unlisted_archive_payload() {
    let seed = [9u8; 32];
    let sk = SigningKey::from_bytes(&seed);
    let vk_bytes = sk.verifying_key().to_bytes();
    let kid = key_id_hex(&vk_bytes);

    let caps = "runtime_tuning = true\ntyped_patches = true\n";
    let zip_bytes = build_sample_kit(10, "", caps, &[], Some(&seed));

    let policy = TrustPolicy {
        official_keys: HashMap::from([(kid.clone(), vk_bytes)]),
        revoked_key_ids: HashSet::from([kid]),
        ..TrustPolicy::default()
    };
    let err = load(&zip_bytes, &policy).expect_err("revoked key must fail");
    assert_eq!(err.code, "revoked");

    let kit_toml = b"format = \"pnk/1\"\nid = \"peanuts/0100000000010000\"\ntitle_id = \"0100000000010000\"\nname = \"X\"\nversion = \"1\"\n[abi]\ncore_api = 2\nmin_app = \"0.3.0\"\nprofile_schema = 8\nshader_chain = 2\n[game]\nprogram_id = \"0100000000010000\"\nengine = \"custom\"\n[capabilities]\n[modules]\nprofile = { sha256 = \"0000000000000000000000000000000000000000000000000000000000000000\", impact = \"play\" }\n";
    let bad_zip = build_pnk_zip(
        kit_toml,
        None,
        &[("profile/runtime.toml", b"x", false), ("seeds/evil.seed", b"y", false)],
    )
    .unwrap();
    let err2 = load(&bad_zip, &TrustPolicy::default()).expect_err("unlisted module must fail");
    assert_eq!(err2.code, "digest");
}

#[test]
fn p0_6_security_and_trust_matrix_checks() {
    let caps_no_anchors = "runtime_tuning = true\ntyped_patches = true\nanchors = false\n";
    let zip_anchors = build_sample_kit(
        14,
        "",
        caps_no_anchors,
        &[("profile/anchors.toml", b"a = 1\n", false)],
        None,
    );
    let err = load(&zip_anchors, &TrustPolicy::default()).expect_err("anchors=false must reject profile/anchors.toml");
    assert_eq!(err.code, "capability");

    let seed_creator = [11u8; 32];
    let sk_creator = SigningKey::from_bytes(&seed_creator);
    let vk_creator = sk_creator.verifying_key().to_bytes();
    let kid_creator = key_id_hex(&vk_creator);
    let creator_policy = TrustPolicy {
        trusted_creator_keys: HashMap::from([(kid_creator, vk_creator)]),
        ..TrustPolicy::default()
    };
    let caps_readers = "runtime_tuning = true\ntyped_patches = true\ncustom_readers = true\n";
    let zip_wasm = build_sample_kit(
        14,
        "",
        caps_readers,
        &[("readers/custom.wasm", b"\0asm\x01\x00\x00\x00", false)],
        Some(&seed_creator),
    );
    let err_wasm = load(&zip_wasm, &creator_policy).expect_err("wasm reader must require Official");
    assert_eq!(err_wasm.code, "capability");

    let kit_toml = b"format = \"pnk/1\"\n";
    let bom_sig = b"\xEF\xBB\xBF# mncf-signature: ed25519 0123456789abcdef AAAA\n";
    assert_eq!(
        verify_kit_signature(kit_toml, Some(bom_sig), &[], &TrustPolicy::default())
            .expect_err("BOM must fail")
            .code,
        "encoding"
    );
    let upper_kid = b"# mncf-signature: ed25519 0123456789ABCDEF AAAA\n";
    assert_eq!(
        verify_kit_signature(kit_toml, Some(upper_kid), &[], &TrustPolicy::default())
            .expect_err("uppercase key_id must fail")
            .code,
        "signature"
    );
    let unknown_algo = b"# mncf-signature: ml-dsa-65 0123456789abcdef AAAA\n";
    let ver = verify_kit_signature(kit_toml, Some(unknown_algo), &[], &TrustPolicy::default())
        .expect("unknown algorithm should return UnknownKey");
    assert_eq!(ver.state, SignatureState::UnknownKey);
    assert_eq!(ver.tier, TrustTier::LocalUnsigned);

    let all_caps = Capabilities {
        runtime_tuning: true,
        typed_patches: true,
        raw_code_cuts: true,
        content_recipes: true,
        native_screen_fill: true,
        custom_readers: true,
        anchors: true,
    };
    let d1 = evaluate_capabilities(TrustTier::Official, &all_caps);
    assert_eq!(d1.raw_code_cuts, CapabilityGateState::AutoAllowed);
    assert_eq!(d1.custom_readers, CapabilityGateState::AutoAllowed);
    assert!(d1.allow_wasm_readers);

    let d2 = evaluate_capabilities(TrustTier::TrustedCreator, &all_caps);
    assert_eq!(d2.runtime_tuning, CapabilityGateState::AutoAllowed);
    assert_eq!(d2.raw_code_cuts, CapabilityGateState::NoticeRequired);
    assert_eq!(d2.custom_readers, CapabilityGateState::NoticeRequired);
    assert!(!d2.allow_wasm_readers);

    let d3 = evaluate_capabilities(TrustTier::LocalUnsigned, &all_caps);
    assert_eq!(d3.content_recipes, CapabilityGateState::AutoAllowed);
    assert_eq!(d3.native_screen_fill, CapabilityGateState::AutoAllowed);
    assert_eq!(d3.runtime_tuning, CapabilityGateState::NoticeRequired);
    assert_eq!(d3.raw_code_cuts, CapabilityGateState::OptInOffByDefault);
    assert_eq!(d3.custom_readers, CapabilityGateState::OptInOffByDefault);
    assert!(!d3.allow_raw_code_cuts);
    assert!(d3.raw_code_cuts_require_opt_in);

    let bad_nop =
        b"format = \"patch-ops/1\"\n[[op]]\nop = \"nop\"\nsite = \"0x100\"\nexpect = \"1F 20 03 D5\"\ncount = 2\n";
    assert_eq!(
        parse_patches(bad_nop).expect_err("nop count*4 mismatch").code,
        "schema:op.expect"
    );
    let bad_raw = b"format = \"patch-ops/1\"\n[[raw_cut]]\nsite = \"0x100\"\nexpect = \"1F2003D5\"\nbytes = \"1F20\"\nreason = \"x\"\n";
    assert!(parse_patches(bad_raw).is_err());
    let u64_site = b"format = \"patch-ops/1\"\n[[op]]\nop = \"nop\"\nsite = \"0x8000000000000004\"\nexpect = \"1F 20 03 D5\"\ncount = 1\n";
    let parsed_u64 = parse_patches(u64_site).expect("u64 > i64::MAX hex site must parse");
    assert_eq!(parsed_u64.ops[0].site, Some(PatchSite::Offset(0x8000_0000_0000_0004)));

    let compat_tel = b"format = \"pnk-compat/1\"\n[overall]\nstatus = \"playable\"\nconfidence = \"device-verified\"\n[[device_reports]]\ndevice = \"AYN Thor\"\ngame_version = \"1.0.2\"\nstatus = \"playable\"\ntemp_c_avg = 45.2\ntemp_c_peak = 47.6\npower_w_avg = 3.8\ncpu_frame_ms = 5.4\ngpu_frame_ms = 11.2\nram_peak_mb = 2840\nram_drift_mb_per_min = 0.0\nrender_passes_avg = 18.0\n";
    let cr = parse_compat_report(compat_tel).expect("telemetry compat.toml");
    assert_eq!(cr.device_reports[0].temp_c_avg, Some(45.2));
    assert_eq!(cr.device_reports[0].ram_peak_mb, Some(2840.0));

    let kit_loaded = load(
        &build_sample_kit(14, "", "runtime_tuning = true\ntyped_patches = true\n", &[], None),
        &TrustPolicy::default(),
    )
    .unwrap();
    assert_eq!(
        kit_loaded.resolve_build("uuuuuuuu").match_kind,
        BuildMatchKind::UnlistedFallback
    );
}

#[test]
fn zero_game_data_rejects_write_and_full_kit_loads_runtime_patches_anchors_and_diffs() {
    for bad in ["profile/prod.keys", "mods/game.nsp", "readers/main.nso", "ux/cert.pem"] {
        assert!(is_forbidden_entry(bad));
        assert_eq!(validate_zero_game_data(bad).unwrap_err().code, "forbidden");
        assert_eq!(
            write_container(b"format = \"pnk/1\"\n", None, None, &[(bad, b"secret")])
                .unwrap_err()
                .code,
            "forbidden"
        );
    }

    let seed = [21u8; 32];
    let vk = SigningKey::from_bytes(&seed).verifying_key().to_bytes();
    let policy = TrustPolicy {
        trusted_creator_keys: HashMap::from([(key_id_hex(&vk), vk)]),
        ..TrustPolicy::default()
    };

    let anchors = b"format = \"pnk-anchors/1\"\n[[anchor]]\nname = \"hud.draw\"\nkind = \"code_hook\"\nsite = \"0x1200\"\nexpect = \"E0 03 1F AA\"\npattern = \"E0 03 1F AA ?? ?? ?? 94\"\n";
    let zip_v1 = build_sample_kit(
        14,
        "",
        "runtime_tuning = true\ntyped_patches = true\nanchors = true\n",
        &[("profile/anchors.toml", anchors, true)],
        Some(&seed),
    );
    let kit_v1 = load(&zip_v1, &policy).expect("trusted creator kit with anchors should load");
    assert_eq!(kit_v1.verification.tier, TrustTier::TrustedCreator);
    assert_eq!(kit_v1.anchors.as_ref().unwrap().anchors[0].kind, AnchorKind::CodeHook);
    let runtime = kit_v1.runtime.as_ref().expect("runtime.toml parsed");
    let prof_bin = compile_profile_bin(runtime, kit_v1.manifest.abi.engine_baseline);
    let hdr = verify_profile_bin(&prof_bin).expect("profile.bin CRC must pass");
    assert_eq!(hdr.engine_baseline, 14);
    assert_eq!(hdr.engine_preset, "nintendo_sead_v1");

    // Diff test: adding shader file upgrades impact to Shaders; changing code_sha256 upgrades impact to Code.
    let tree_next = canonical_tree_digest(&[
        (
            "profile/runtime.toml",
            b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"nintendo_sead\"\npreset = \"nintendo_sead_v1\"\n",
        ),
        ("shaders/base/map.tsv", b"a\tb\n"),
    ])
    .unwrap();
    let kit_next_toml = format!(
        "format = \"pnk/1\"\nid = \"peanuts/0100000000010000\"\ntitle_id = \"0100000000010000\"\n\
         name = \"Sample Odyssey\"\nversion = \"1.1.0\"\n[abi]\ncore_api = 2\nmin_app = \"0.3.0\"\n\
         profile_schema = 8\nshader_chain = 2\nengine_baseline = 15\n[game]\nprogram_id = \"0100000000010000\"\nengine = \"nintendo\"\n\
         [capabilities]\nruntime_tuning = true\n[modules]\n\
         profile = {{ sha256 = \"{}\", impact = \"play\" }}\n\
         shaders = {{ sha256 = \"{}\", impact = \"shaders\" }}\n",
        tree_next["profile"], tree_next["shaders"]
    );
    let kit_next_zip = write_container(
        kit_next_toml.as_bytes(),
        Some(&sign_kit_toml(&seed, kit_next_toml.as_bytes())),
        None,
        &[
            (
                "profile/runtime.toml",
                b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"nintendo_sead\"\npreset = \"nintendo_sead_v1\"\n",
            ),
            ("shaders/base/map.tsv", b"a\tb\n"),
        ],
    )
    .unwrap();
    let kit_next = load(&kit_next_zip, &policy).unwrap();
    let diff = kit_v1.diff_against(&kit_next);
    assert_eq!(diff.impact, UpdateImpact::Shaders);

    // Non-code module SHA change stays Play if code_sha256 did not change, and rises to Code when code_sha256 changes.
    let mut m_play_only: KitManifest = kit_next.manifest.clone();
    m_play_only.modules.get_mut("profile").unwrap().sha256 = "f".repeat(64);
    m_play_only.modules.get_mut("profile").unwrap().code_sha256 = Some("1".repeat(64));
    let mut m_play_only_next = m_play_only.clone();
    m_play_only_next.modules.get_mut("profile").unwrap().sha256 = "e".repeat(64);
    let diff_play = pnk_format::diff_kits(&m_play_only, &m_play_only_next);
    assert_eq!(diff_play.impact, UpdateImpact::Play);

    let mut m_code = m_play_only_next.clone();
    m_code.modules.get_mut("profile").unwrap().sha256 = "d".repeat(64);
    m_code.modules.get_mut("profile").unwrap().code_sha256 = Some("2".repeat(64));
    assert_eq!(pnk_format::diff_impact(&m_play_only_next, &m_code), UpdateImpact::Code);
}

#[test]
fn two_level_pki_root_to_delegated_key_kit_cert_verification() {
    let root_seed = [31u8; 32];
    let root_vk = SigningKey::from_bytes(&root_seed).verifying_key().to_bytes();
    let root_kid = key_id_hex(&root_vk);

    let del_seed = [32u8; 32];
    let del_vk = SigningKey::from_bytes(&del_seed).verifying_key().to_bytes();
    let del_kid = key_id_hex(&del_vk);

    let cert_bytes = sign_kit_cert(
        &root_seed,
        &del_vk,
        DelegationRole::OfficialCatalog,
        &["0100000000010000"],
        Some("2026-01-01"),
        Some("2026-12-31"),
    )
    .unwrap();

    let caps = "runtime_tuning = true\ntyped_patches = true\nraw_code_cuts = true\n";
    let zip_bytes = build_sample_kit_with_cert(14, "", caps, &[], Some(&del_seed), Some(&cert_bytes));

    let valid_policy = TrustPolicy {
        root_keys: HashMap::from([(root_kid.clone(), root_vk)]),
        now_utc_date: Some("2026-12-13".to_string()),
        ..TrustPolicy::default()
    };

    // 1. Offline Root -> kit.cert -> Delegated key kit.sig -> TrustTier::Official
    let kit = load(&zip_bytes, &valid_policy).expect("valid delegated kit should load as Official");
    assert_eq!(kit.verification.state, SignatureState::Verified);
    assert_eq!(kit.verification.tier, TrustTier::Official);
    assert_eq!(kit.verification.verified_key_ids, vec![del_kid.clone()]);
    assert_eq!(kit.verification.delegated_by_root.as_deref(), Some(root_kid.as_str()));
    assert_eq!(kit.verification.delegation_role.as_deref(), Some("official_catalog"));
    assert!(kit.capability_policy.allow_raw_code_cuts);

    // 1b. Omitting now_utc_date on a dated kit.cert must fail with "expired" (no silent bypass)
    let missing_date_policy = TrustPolicy {
        now_utc_date: None,
        ..valid_policy.clone()
    };
    assert_eq!(load(&zip_bytes, &missing_date_policy).unwrap_err().code, "expired");

    // 2. Unknown root leaves kit unpromoted (LocalUnsigned / UnknownKey)
    let unknown_root_kit = load(&zip_bytes, &TrustPolicy::default()).expect("unknown root should not error");
    assert_eq!(unknown_root_kit.verification.state, SignatureState::UnknownKey);
    assert_eq!(unknown_root_kit.verification.tier, TrustTier::LocalUnsigned);
    assert!(unknown_root_kit.verification.delegated_by_root.is_none());

    // 3. Tampered kit.cert is rejected
    let mut tampered_cert = cert_bytes.clone();
    let idx = tampered_cert.iter().position(|&b| b == b'o').unwrap();
    tampered_cert[idx] = b'O';
    let tampered_zip = build_sample_kit_with_cert(14, "", caps, &[], Some(&del_seed), Some(&tampered_cert));
    let err_tampered = load(&tampered_zip, &valid_policy).unwrap_err();
    assert!(err_tampered.code == "signature" || err_tampered.code == "format");

    // 4. Not-yet-valid and expired kit.cert are rejected
    let early_policy = TrustPolicy {
        now_utc_date: Some("2025-12-31".to_string()),
        ..valid_policy.clone()
    };
    assert_eq!(load(&zip_bytes, &early_policy).unwrap_err().code, "expired");

    let expired_policy = TrustPolicy {
        now_utc_date: Some("2027-01-01".to_string()),
        ..valid_policy.clone()
    };
    assert_eq!(load(&zip_bytes, &expired_policy).unwrap_err().code, "expired");

    // 5. Out-of-scope title_id is rejected
    let wrong_scope_cert = sign_kit_cert(
        &root_seed,
        &del_vk,
        DelegationRole::TrustedCi,
        &["0100000000099999"],
        None,
        None,
    )
    .unwrap();
    let wrong_scope_zip = build_sample_kit_with_cert(14, "", caps, &[], Some(&del_seed), Some(&wrong_scope_cert));
    assert_eq!(load(&wrong_scope_zip, &valid_policy).unwrap_err().code, "scope");

    // 6. Revoked delegated key is rejected
    let rev_del_policy = TrustPolicy {
        revoked_key_ids: HashSet::from([del_kid]),
        ..valid_policy.clone()
    };
    assert_eq!(load(&zip_bytes, &rev_del_policy).unwrap_err().code, "revoked");

    // 7. Revoked root key is rejected
    let rev_root_policy = TrustPolicy {
        revoked_key_ids: HashSet::from([root_kid]),
        ..valid_policy
    };
    assert_eq!(load(&zip_bytes, &rev_root_policy).unwrap_err().code, "revoked");

    // 8. write_container_with_cert produces valid kit.cert container
    let tree = canonical_tree_digest(&[("profile/runtime.toml", b"format = \"pnk-runtime/1\"\n")]).unwrap();
    let minimal_toml = format!(
        "format = \"pnk/1\"\nid = \"peanuts/0100000000010000\"\ntitle_id = \"0100000000010000\"\n\
         name = \"Minimal\"\nversion = \"1.0.0\"\n[abi]\ncore_api = 2\nmin_app = \"0.3.0\"\n\
         profile_schema = 8\nshader_chain = 2\n[game]\nprogram_id = \"0100000000010000\"\nengine = \"custom\"\n\
         [capabilities]\n[modules]\nprofile = {{ sha256 = \"{}\", impact = \"play\" }}\n",
        tree["profile"]
    );
    let min_sig = sign_kit_toml(&del_seed, minimal_toml.as_bytes());
    let min_zip = write_container_with_cert(
        minimal_toml.as_bytes(),
        Some(&min_sig),
        Some(&cert_bytes),
        None,
        &[("profile/runtime.toml", b"format = \"pnk-runtime/1\"\n")],
    )
    .unwrap();
    let min_policy = TrustPolicy {
        root_keys: HashMap::from([(key_id_hex(&root_vk), root_vk)]),
        now_utc_date: Some("2026-12-13".to_string()),
        ..TrustPolicy::default()
    };
    let min_kit = load(&min_zip, &min_policy).unwrap();
    assert_eq!(min_kit.verification.tier, TrustTier::Official);
}
