use std::collections::BTreeMap;
use std::path::PathBuf;
use std::time::Instant;

use pnk_profile::{
    KeyBucket, compile_profile_bin, convert_game_tsv, parse_runtime_toml, serialize_runtime_toml, verify_profile_bin,
};

#[test]
fn converts_synthetic_game_tsv_and_compiles_profile_bin() {
    let tsv = b"title_id\t010000000000BEEF\n\
        program_id\t010000000000BEEF\n\
        name\tSynthetic Game\n\
        fps_limit\t60\n\
        mem_reserve\t0x20000000\n";

    let conv = convert_game_tsv("010000000000BEEF", tsv).expect("convert synthetic game.tsv");
    let toml_str = serialize_runtime_toml(&conv.runtime).expect("serialize runtime.toml");
    let reparsed = parse_runtime_toml(toml_str.as_bytes()).expect("reparse runtime.toml");
    assert_eq!(reparsed.metadata.title_id, "010000000000BEEF");
    assert_eq!(reparsed.pacing.fps_limit, 60);

    let bin = compile_profile_bin(&reparsed, reparsed.metadata.baseline);
    let hdr = verify_profile_bin(&bin).expect("verify profile.bin");
    assert_eq!(hdr.title_id, reparsed.metadata.title_id);
    assert_eq!(hdr.fps_limit, 60);
}

#[test]
fn depth_split_after_is_a_shader_key() {
    let tsv = b"title_id\t010000000000BEEF\n\
        program_id\t010000000000BEEF\n\
        name\tSynthetic Game\n\
        depth_split_after\teb824d256484ca7f\n";
    let conv = convert_game_tsv("010000000000BEEF", tsv).expect("convert game.tsv with depth_split_after");
    assert_eq!(conv.shaders.depth_split_after.as_deref(), Some("eb824d256484ca7f"));
    assert_eq!(conv.bucket_counts[&KeyBucket::Shaders], 1);
}

#[test]
fn fps_plan_is_the_older_name_of_fpslocker_plan() {
    let tsv = b"title_id\t010000000000BEEF\n\
        program_id\t010000000000BEEF\n\
        name\tSynthetic Game\n\
        fps_plan\ta1b349c65f6ec42d252e16a25e36e507\tm0x6bdc54\t009545bd\tb0x0\n\
        fpslocker_plan\ta1b349c65f6ec42d252e16a25e36e507\tc0x0\t-\t000140bd\n";
    let conv = convert_game_tsv("010000000000BEEF", tsv).expect("convert game.tsv with fps_plan");
    assert_eq!(conv.patches_or_display.fpslocker_plan.len(), 2);
}

#[test]
fn android_thread_tuning_is_launcher_metadata() {
    let tsv = b"title_id\t010000000000BEEF\n\
        program_id\t010000000000BEEF\n\
        name\tSynthetic Game\n\
        android_thread_tuning\tTB323FU\ta1b349c65f6ec42d252e16a25e36e507\n";
    let conv = convert_game_tsv("010000000000BEEF", tsv).expect("convert game.tsv with android_thread_tuning");
    assert_eq!(
        conv.meta.android_thread_tuning,
        [("TB323FU".to_string(), "a1b349c65f6ec42d252e16a25e36e507".to_string())]
    );
    assert_eq!(conv.bucket_counts[&KeyBucket::Meta], 1);
    let bad = b"title_id\t010000000000BEEF\nandroid_thread_tuning\tTB323FU\n";
    assert!(convert_game_tsv("010000000000BEEF", bad).is_err());
}

#[test]
fn converts_real_game_tsv_profiles_when_env_set() {
    let Ok(raw_dir) = std::env::var("PEANUTS_GAMES_DIR") else {
        return;
    };
    let games_dir = PathBuf::from(raw_dir);
    assert!(games_dir.is_dir(), "games dir not found: {}", games_dir.display());

    let mut dirs: Vec<PathBuf> = std::fs::read_dir(&games_dir)
        .unwrap()
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| p.is_dir() && p.join("game.tsv").is_file())
        .collect();
    dirs.sort();
    if let Ok(expected_s) = std::env::var("PEANUTS_EXPECT_PROFILE_COUNT") {
        let expected: usize = expected_s
            .parse()
            .expect("PEANUTS_EXPECT_PROFILE_COUNT must be an integer");
        assert_eq!(
            dirs.len(),
            expected,
            "expected {expected} game profiles, found {}",
            dirs.len()
        );
    } else {
        assert!(
            !dirs.is_empty(),
            "no game.tsv profiles found in {}",
            games_dir.display()
        );
    }

    let mut preset_counts: BTreeMap<String, usize> = BTreeMap::new();
    let mut bucket_totals: BTreeMap<KeyBucket, usize> = BTreeMap::new();
    let mut baseline_counts: BTreeMap<u32, usize> = BTreeMap::new();
    let mut failures = Vec::new();
    let mut compile_total_ns = 0u128;

    for dir in &dirs {
        let game_id = dir.file_name().unwrap().to_string_lossy().to_string();
        let bytes = std::fs::read(dir.join("game.tsv")).unwrap();
        match convert_game_tsv(&game_id, &bytes) {
            Ok(conv) => {
                *preset_counts.entry(conv.runtime.engine.preset.clone()).or_insert(0) += 1;
                *baseline_counts.entry(conv.runtime.metadata.baseline).or_insert(0) += 1;
                for (b, cnt) in &conv.bucket_counts {
                    *bucket_totals.entry(*b).or_insert(0) += cnt;
                }

                let toml_str = serialize_runtime_toml(&conv.runtime).expect("serialize runtime.toml");
                let reparsed = parse_runtime_toml(toml_str.as_bytes()).expect("reparse runtime.toml");
                assert_eq!(reparsed.metadata.title_id, conv.runtime.metadata.title_id);
                assert_eq!(reparsed.engine.preset, conv.runtime.engine.preset);

                let t0 = Instant::now();
                let bin = compile_profile_bin(&reparsed, reparsed.metadata.baseline);
                compile_total_ns += t0.elapsed().as_nanos();
                let hdr = verify_profile_bin(&bin).expect("verify profile.bin");
                assert_eq!(hdr.title_id, reparsed.metadata.title_id);
                assert_eq!(hdr.engine_preset, reparsed.engine.preset);
            }
            Err(e) => failures.push(e.to_string()),
        }
    }

    assert!(failures.is_empty(), "profile conversion failures: {failures:?}");
    println!(
        "Converted {} profiles; total profile.bin compile {:.3} ms",
        dirs.len(),
        compile_total_ns as f64 / 1_000_000.0
    );
}
