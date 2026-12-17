use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::path::PathBuf;
use std::process::Command;
use std::sync::atomic::{AtomicU64, Ordering};

use ed25519_dalek::SigningKey;
use pnk::{compile_profile_file, diff_kit_impact_files, error_json, install_kit_file, probe_kit_file, to_json_string};
use pnk_format::{
    BaselineWindow, DelegationRole, PnkError, TrustPolicy, canonical_tree_digest, key_id_hex, sign_kit_cert,
    sign_kit_toml, sign_signed_toml, write_container, write_container_with_cert,
};
use pnk_profile::verify_profile_bin;

static TEST_SEQ: AtomicU64 = AtomicU64::new(1);

fn temp_dir(label: &str) -> PathBuf {
    let n = TEST_SEQ.fetch_add(1, Ordering::Relaxed);
    let dir = std::env::temp_dir().join(format!("pnk-ops-{label}-{}-{n}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    dir
}

fn make_kit_archive(
    version: &str,
    engine_baseline: u32,
    with_shaders: bool,
    seed: Option<&[u8; 32]>,
) -> (Vec<u8>, String) {
    let runtime = format!(
        "format = \"pnk-runtime/1\"\n\
         [engine]\nfamily = \"nintendo_sead\"\npreset = \"nintendo_sead_v1\"\n\
         [metadata]\ntitle_id = \"010000000000BEEF\"\nbaseline = {engine_baseline}\n"
    );
    let mut entries: Vec<(&str, &[u8])> = vec![("profile/runtime.toml", runtime.as_bytes())];
    if with_shaders {
        entries.push(("shaders/base/map.tsv", b"a\tb\n"));
    }
    let digests = canonical_tree_digest(&entries).unwrap();
    let mut mod_lines = format!(
        "profile = {{ sha256 = \"{}\", impact = \"play\" }}\n",
        digests["profile"]
    );
    if let Some(sh) = digests.get("shaders") {
        mod_lines.push_str(&format!("shaders = {{ sha256 = \"{sh}\", impact = \"shaders\" }}\n"));
    }
    let kit_toml = format!(
        "format = \"pnk/1\"\n\
         id = \"peanuts/010000000000beef\"\n\
         title_id = \"010000000000BEEF\"\n\
         name = \"Ops Test Game\"\n\
         version = \"{version}\"\n\
         [abi]\n\
         core_api = 2\n\
         min_app = \"0.3.0\"\n\
         profile_schema = 8\n\
         shader_chain = 2\n\
         engine_baseline = {engine_baseline}\n\
         [game]\n\
         program_id = \"010000000000BEEF\"\n\
         engine = \"nintendo\"\n\
         [capabilities]\n\
         runtime_tuning = true\n\
         [modules]\n\
         {mod_lines}"
    );
    let sig = seed.map(|s| sign_kit_toml(s, kit_toml.as_bytes()));
    let zip = write_container(kit_toml.as_bytes(), sig.as_deref(), None, &entries).unwrap();
    (zip, kit_toml)
}

#[test]
fn probe_install_compile_and_diff_impact_end_to_end() {
    let dir = temp_dir("e2e");
    let seed = [5u8; 32];
    let vk = SigningKey::from_bytes(&seed).verifying_key().to_bytes();
    let kid = key_id_hex(&vk);
    let policy_official = TrustPolicy {
        official_keys: HashMap::from([(kid, vk)]),
        ..TrustPolicy::default()
    };

    let (pnk_v1, _) = make_kit_archive("1.0.0", 14, false, Some(&seed));
    let pnk_v1_path = dir.join("game-v1.pnk");
    fs::write(&pnk_v1_path, &pnk_v1).unwrap();

    // 1. probe_kit_file (Official) + JSON check
    let probed = probe_kit_file(
        &pnk_v1_path,
        &policy_official,
        Some(BaselineWindow { floor: 12, current: 16 }),
    )
    .unwrap();
    assert_eq!(probed.tier, "official");
    assert_eq!(probed.tier_level, 0);
    assert_eq!(probed.baseline_status.as_deref(), Some("in_window"));
    assert!(probed.has_runtime_profile);
    let json = to_json_string(&probed).unwrap();
    assert!(json.contains("\"tier_level\":0"));

    // 2. diff_kit_impact_files before install -> fresh_install
    let install_dir = dir.join("installed-pack");
    let fresh = diff_kit_impact_files(&pnk_v1_path, &install_dir, &policy_official).unwrap();
    assert_eq!(fresh.action, "fresh_install");
    assert!(fresh.installed_version.is_none());

    // 3. Tier-2 gate refuses LocalUnsigned unless allow_tier2 = true
    let err_gate = install_kit_file(&pnk_v1_path, &install_dir, &TrustPolicy::default(), false).unwrap_err();
    assert_eq!(err_gate.code, "tier_gate");
    assert!(error_json(&err_gate).contains("\"code\":\"tier_gate\""));
    assert!(!install_dir.exists());

    // 4. install_kit_file succeeds with Official trust and compiles profile/profile.bin
    let installed = install_kit_file(&pnk_v1_path, &install_dir, &policy_official, false).unwrap();
    assert_eq!(installed.version, "1.0.0");
    assert_eq!(installed.engine_baseline, 14);
    assert!(installed.profile_bin_bytes > 0);
    let bin_bytes = fs::read(install_dir.join("profile/profile.bin")).unwrap();
    let hdr = verify_profile_bin(&bin_bytes).unwrap();
    assert_eq!(hdr.title_id, "010000000000BEEF");
    assert_eq!(hdr.engine_baseline, 14);

    // 5. diff_kit_impact_files against candidate v1.1.0 with play-only profile change vs shader addition
    let (pnk_v1_play, _) = make_kit_archive("1.1.0", 15, false, Some(&seed));
    let pnk_v1_play_path = dir.join("game-v1.1-play.pnk");
    fs::write(&pnk_v1_play_path, &pnk_v1_play).unwrap();
    let diff_play = diff_kit_impact_files(&pnk_v1_play_path, &install_dir, &policy_official).unwrap();
    assert_eq!(diff_play.installed_version.as_deref(), Some("1.0.0"));
    assert_eq!(diff_play.action, "play_only");

    let (pnk_v1_shaders, _) = make_kit_archive("1.2.0", 15, true, Some(&seed));
    let pnk_v1_shaders_path = dir.join("game-v1.2-shaders.pnk");
    fs::write(&pnk_v1_shaders_path, &pnk_v1_shaders).unwrap();
    let diff_shaders = diff_kit_impact_files(&pnk_v1_shaders_path, &install_dir, &policy_official).unwrap();
    assert_eq!(diff_shaders.action, "rebuild_shaders");

    // 6. compile_profile_file standalone
    let compiled_out = dir.join("standalone-profile.bin");
    let compiled = compile_profile_file(&install_dir.join("profile/runtime.toml"), &compiled_out, Some(22)).unwrap();
    assert_eq!(compiled.engine_baseline, 22);
    let hdr2 = verify_profile_bin(&fs::read(&compiled_out).unwrap()).unwrap();
    assert_eq!(hdr2.engine_baseline, 22);

    // 7. Reinstall Tier 2 with allow_tier2 = true into existing dir using legacy game.tsv fallback
    let legacy_tsv = b"title_id\t010000000000BEEF\nprogram_id\t010000000000BEEF\nname\tLegacy Game\nfps_limit\t60\n";
    let tsv_map: Vec<(&str, &[u8])> = vec![("profile/game.tsv", legacy_tsv.as_slice())];
    let tsv_digests: BTreeMap<String, String> = canonical_tree_digest(&tsv_map).unwrap();
    let legacy_toml = format!(
        "format = \"pnk/1\"\nid = \"peanuts/010000000000beef\"\ntitle_id = \"010000000000BEEF\"\n\
         name = \"Legacy\"\nversion = \"0.9.0\"\n[abi]\ncore_api = 2\nmin_app = \"0.3.0\"\n\
         profile_schema = 8\nshader_chain = 2\nengine_baseline = 9\n[game]\nprogram_id = \"010000000000BEEF\"\n\
         engine = \"nintendo\"\n[capabilities]\n[modules]\nprofile = {{ sha256 = \"{}\", impact = \"play\" }}\n",
        tsv_digests["profile"]
    );
    let legacy_zip = write_container(legacy_toml.as_bytes(), None, None, &tsv_map).unwrap();
    let legacy_path = dir.join("legacy.pnk");
    fs::write(&legacy_path, &legacy_zip).unwrap();
    let legacy_dir = dir.join("legacy-pack");
    let res_legacy = install_kit_file(&legacy_path, &legacy_dir, &TrustPolicy::default(), true).unwrap();
    assert_eq!(res_legacy.tier, "local_unsigned");
    assert_eq!(res_legacy.tier_level, 2);
    let hdr_legacy = verify_profile_bin(&fs::read(legacy_dir.join("profile/profile.bin")).unwrap()).unwrap();
    assert_eq!(hdr_legacy.fps_limit, 60);

    let _ = fs::remove_dir_all(&dir);
}

#[test]
fn error_json_formats_code_cleanly() {
    let err = PnkError::new("forbidden", "no keys");
    let j = error_json(&err);
    assert_eq!(j, "{\"ok\":false,\"code\":\"forbidden\",\"error\":\"no keys\"}");
}

#[test]
fn probe_kit_reports_delegated_root_and_role() {
    let dir = temp_dir("delegated-probe");
    let root_seed = [41u8; 32];
    let root_vk = SigningKey::from_bytes(&root_seed).verifying_key().to_bytes();
    let root_kid = key_id_hex(&root_vk);

    let del_seed = [42u8; 32];
    let del_vk = SigningKey::from_bytes(&del_seed).verifying_key().to_bytes();
    let cert = sign_kit_cert(
        &root_seed,
        &del_vk,
        DelegationRole::TrustedCi,
        &["010000000000BEEF"],
        Some("2026-01-01"),
        Some("2026-12-31"),
    )
    .unwrap();

    let runtime = b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"nintendo_sead\"\npreset = \"nintendo_sead_v1\"\n";
    let digests = canonical_tree_digest(&[("profile/runtime.toml", runtime)]).unwrap();
    let kit_toml = format!(
        "format = \"pnk/1\"\n\
         id = \"peanuts/010000000000beef\"\n\
         title_id = \"010000000000BEEF\"\n\
         name = \"Delegated Probe Game\"\n\
         version = \"1.0.0\"\n\
         [abi]\n\
         core_api = 2\n\
         min_app = \"0.3.0\"\n\
         profile_schema = 8\n\
         shader_chain = 2\n\
         engine_baseline = 14\n\
         [game]\n\
         program_id = \"010000000000BEEF\"\n\
         engine = \"nintendo\"\n\
         [capabilities]\n\
         runtime_tuning = true\n\
         [modules]\n\
         profile = {{ sha256 = \"{}\", impact = \"play\" }}\n",
        digests["profile"]
    );
    let sig = sign_kit_toml(&del_seed, kit_toml.as_bytes());
    let zip = write_container_with_cert(
        kit_toml.as_bytes(),
        Some(&sig),
        Some(&cert),
        None,
        &[("profile/runtime.toml", runtime)],
    )
    .unwrap();
    let path = dir.join("delegated.pnk");
    fs::write(&path, &zip).unwrap();

    let policy = TrustPolicy {
        root_keys: HashMap::from([(root_kid.clone(), root_vk)]),
        now_utc_date: Some("2026-12-13".to_string()),
        ..TrustPolicy::default()
    };
    let probed = probe_kit_file(&path, &policy, None).unwrap();
    assert_eq!(probed.tier, "official");
    assert_eq!(probed.tier_level, 0);
    assert_eq!(probed.delegated_by_root.as_deref(), Some(root_kid.as_str()));
    assert_eq!(probed.delegation_role.as_deref(), Some("trusted_ci"));
    let json = to_json_string(&probed).unwrap();
    assert!(json.contains("\"delegation_role\":\"trusted_ci\""));

    // Omitting now_utc_date on dated kit.cert must fail with "expired"
    let no_date_policy = TrustPolicy {
        root_keys: HashMap::from([(root_kid, root_vk)]),
        ..TrustPolicy::default()
    };
    assert_eq!(
        probe_kit_file(&path, &no_date_policy, None).unwrap_err().code,
        "expired"
    );

    // Also exercise pnk-check CLI subcommands: probe --root-key --date, verify-cert --date, verify-delegations, verify-revocations
    let bin = env!("CARGO_BIN_EXE_pnk-check");
    let root_hex = root_vk.iter().map(|b| format!("{b:02x}")).collect::<String>();
    let del_hex = del_vk.iter().map(|b| format!("{b:02x}")).collect::<String>();
    let del_kid = key_id_hex(&del_vk);

    let out_probe = Command::new(bin)
        .args([
            "probe",
            path.to_str().unwrap(),
            "--root-key",
            &root_hex,
            "--date",
            "2026-12-13",
        ])
        .output()
        .unwrap();
    assert!(out_probe.status.success(), "{:?}", out_probe);
    let probe_stdout = String::from_utf8(out_probe.stdout).unwrap();
    assert!(probe_stdout.contains("\"tier\":\"official\""));
    assert!(probe_stdout.contains("\"delegation_role\":\"trusted_ci\""));

    // Invalid --date on pnk-check must fail with "usage"
    let out_bad_date = Command::new(bin)
        .args([
            "probe",
            path.to_str().unwrap(),
            "--root-key",
            &root_hex,
            "--date",
            "2026-02-29",
        ])
        .output()
        .unwrap();
    assert!(!out_bad_date.status.success());
    assert!(
        String::from_utf8(out_bad_date.stderr)
            .unwrap()
            .contains("\"code\":\"usage\"")
    );

    let cert_path = dir.join("kit.cert");
    fs::write(&cert_path, &cert).unwrap();
    let out_cert = Command::new(bin)
        .args([
            "verify-cert",
            cert_path.to_str().unwrap(),
            &root_hex,
            "--date",
            "2026-12-13",
        ])
        .output()
        .unwrap();
    assert!(out_cert.status.success(), "{:?}", out_cert);
    assert!(String::from_utf8(out_cert.stdout).unwrap().contains(&del_kid));

    // verify-cert without --date on dated cert must fail with "expired"
    let out_cert_nodate = Command::new(bin)
        .args(["verify-cert", cert_path.to_str().unwrap(), &root_hex])
        .output()
        .unwrap();
    assert!(!out_cert_nodate.status.success());
    assert!(
        String::from_utf8(out_cert_nodate.stderr)
            .unwrap()
            .contains("\"code\":\"expired\"")
    );

    let del_body = format!(
        "format = \"pnk-delegations/1\"\n\n[[delegations]]\nkey_id = \"{del_kid}\"\npubkey = \"{del_hex}\"\nrole = \"trusted_ci\"\nscope_title_ids = [\"010000000000BEEF\"]\n"
    );
    let del_signed = sign_signed_toml(&root_seed, del_body.as_bytes()).unwrap();
    let del_path = dir.join("delegations.toml");
    fs::write(&del_path, &del_signed).unwrap();
    let root_toml_path = dir.join("root-keys.toml");
    fs::write(&root_toml_path, format!("root_keys = [\"{root_hex}\"]\n")).unwrap();
    let out_del = Command::new(bin)
        .args([
            "verify-delegations",
            del_path.to_str().unwrap(),
            root_toml_path.to_str().unwrap(),
        ])
        .output()
        .unwrap();
    assert!(out_del.status.success(), "{:?}", out_del);
    assert!(String::from_utf8(out_del.stdout).unwrap().contains("\"count\":1"));

    let rev_body = format!(
        "format = \"pnk-revocations/1\"\n\n[[revocations]]\nkey_id = \"{del_kid}\"\nrevoked_on = \"2026-07-01\"\nreason = \"test\"\n"
    );
    let rev_signed = sign_signed_toml(&root_seed, rev_body.as_bytes()).unwrap();
    let rev_path = dir.join("revocations.toml");
    fs::write(&rev_path, &rev_signed).unwrap();
    let out_rev = Command::new(bin)
        .args(["verify-revocations", rev_path.to_str().unwrap(), &root_hex])
        .output()
        .unwrap();
    assert!(out_rev.status.success(), "{:?}", out_rev);
    assert!(String::from_utf8(out_rev.stdout).unwrap().contains(&del_kid));

    let _ = fs::remove_dir_all(&dir);
}

/// A kit whose `compat` module is the fix table and a SPIR-V module beside it: installed into `compat/` as it is.
/// A file there that is neither is refused, whatever the kit's tier.
#[test]
fn compat_fix_table_installs_beside_its_modules() {
    let table: &[u8] = b"id\tmatch\teffect\tvalue\tevidence\tadded\treview\twhy\n";
    let runtime: &[u8] =
        b"format = \"pnk-runtime/1\"\n[engine]\nfamily = \"nintendo_sead\"\npreset = \"nintendo_sead_v1\"\n\
        [metadata]\ntitle_id = \"010000000000BEEF\"\nbaseline = 0\n";
    let make = |extra: (&'static str, &'static [u8])| {
        let entries: Vec<(&str, &[u8])> = vec![("profile/runtime.toml", runtime), ("compat/compat.tsv", table), extra];
        // a file outside the compat module's names has no module digest: the digest of the others, the archive is refused anyway
        let digests = canonical_tree_digest(&entries)
            .or_else(|_| canonical_tree_digest(&entries[..2]))
            .unwrap();
        let kit_toml = format!(
            "format = \"pnk/1\"\nid = \"peanuts/010000000000beef\"\ntitle_id = \"010000000000BEEF\"\nname = \"Compat Test\"\n\
             version = \"1.0.0\"\n[abi]\ncore_api = 2\nmin_app = \"0.3.0\"\nprofile_schema = 8\nshader_chain = 2\n\
             [game]\nprogram_id = \"010000000000BEEF\"\nengine = \"nintendo\"\n[capabilities]\nruntime_tuning = true\n[modules]\n\
             profile = {{ sha256 = \"{}\", impact = \"play\" }}\ncompat = {{ sha256 = \"{}\", impact = \"play\" }}\n",
            digests["profile"], digests["compat"]
        );
        write_container(kit_toml.as_bytes(), None, None, &entries)
    };
    let dir = temp_dir("compat");
    let pnk = dir.join("compat.pnk");
    fs::write(&pnk, make(("compat/noise.spv", &[0x03, 0x02, 0x23, 0x07])).unwrap()).unwrap();
    let dest = dir.join("installed");
    install_kit_file(&pnk, &dest, &TrustPolicy::default(), true).unwrap();
    assert_eq!(fs::read(dest.join("compat/compat.tsv")).unwrap(), table);
    assert!(dest.join("compat/noise.spv").is_file());

    let refused = match make(("compat/notes.txt", b"not a fix")) {
        Err(e) => e,
        Ok(bytes) => {
            let bad = dir.join("bad.pnk");
            fs::write(&bad, bytes).unwrap();
            install_kit_file(&bad, &dir.join("bad"), &TrustPolicy::default(), true).unwrap_err()
        }
    };
    assert_eq!(refused.code, "path", "{refused:?}");
    assert!(!dir.join("bad").exists());
    let _ = fs::remove_dir_all(&dir);
}
