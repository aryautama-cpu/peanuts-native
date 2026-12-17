# .pnk build kits

A `.pnk` file is a build kit for one game in one file, which a player imports on the phone: the game's profile tables, its runtime
profile, its prewarm seeds and, when it has them, its on-screen controller layouts. Like the kits of [BUILD-KITS.md](BUILD-KITS.md) it is
data only: it holds no code, no game data and no keys. Unlike them it does not come from a kits release with a manifest: the file carries
its own manifest, digests and signature, and the app checks them when it is imported.

## The pnk crates

The app does not parse a `.pnk` in Java. Reading, checking, installing and comparing kits is done by the `pnk` crates of
[pnk-crates](https://github.com/davdxpx/pnk-crates), licensed GPL-3.0-only, which the app's Rust library `libpeanuts_pack.so` links. They are
vendored in `third_party/rust-vendor/pnk-*` at the commit `crates/Cargo.toml` names ([rust.md, Dependencies](rust.md#dependencies)).

| Crate | What it does |
|---|---|
| `pnk-format` | The container reader and writer, the no-game-data check, `kit.toml` and `compat.toml`, signatures and trust tiers, the update impact of a new kit |
| `pnk-patchops` | `profile/patches.toml` (`patch-ops/1`) and `profile/anchors.toml` (`pnk-anchors/1`) |
| `pnk-profile` | `profile/runtime.toml` (`pnk-runtime/1`), the conversion of a `game.tsv`, and the compiler of `profile.bin` |
| `pnk` | The loader, the four operations the app calls (`pnk::ops`), and the `pnk-check` command |

`pnk-check probe <kit.pnk>` shows what the app's probe shows: the kit's game, tier, capabilities, modules and baseline. Its other
commands are `install`, `compile-profile`, `diff-impact` and the checks of delegation certificates and revocation lists.

## The file

A `.pnk` is a ZIP archive with fixed rules, checked on read and on write:

- `kit.toml` is the first entry, at offset 0, stored uncompressed and unencrypted. `kit.sig`, when there is one, is the second entry, and
  `kit.cert`, when there is one, the third; both stored the same way.
- At most 64 MiB of archive, 256 MiB unpacked, 16 MiB for each manifest or table and 4096 entries; overlapping entries are refused and each
  entry's CRC-32 is checked.
- No game data: `prod.keys`, `title.keys`, `dev.keys`, `main.npdm` and files ending in `.nsp`, `.nsz`, `.xci`, `.xcz`, `.nca`, `.ncz`,
  `.nso`, `.nro`, `.nup`, `.keys`, `.key`, `.pem`, `.p12` or `.minisign` are refused.
- The files sit in modules: `profile`, `shaders`, `seeds`, `display`, `presets`, `ux`, `content`, `compat`, `mods` and `readers`. Each module's
  SHA-256 is in `kit.toml`'s `[modules]`, so a changed byte fails the check and the signature.

`kit.toml` is UTF-8 with LF line ends and starts with `format = "pnk/1"`. Its sections:

| Section | What it says |
|---|---|
| `[abi]` | `core_api`, `min_app`, `profile_schema`, `shader_chain`, and optional `engine_baseline` (the default-gate epoch the kit was checked at, 0 when missing, [Baselines](BUILD-KITS.md#baselines)) and `engine_holds` |
| `[game]` | `program_id` (the title ID, 16 hex digits), `engine`, and optional `category` and `romfs_marker` |
| `[builds."<version>"]` | Each game version's `main` (and optional `sdk`) build ID, its status, its shader layout and optional `seeds` path |
| `[capabilities]` | `runtime_tuning`, `typed_patches`, `raw_code_cuts`, `content_recipes`, `native_screen_fill`, `custom_readers`, `anchors`. A file that needs a capability the kit does not declare fails the check |

The runtime profile is `profile/runtime.toml`. At install, `pnk-profile` compiles it into `profile/profile.bin`; a kit without one has its
`profile/game.tsv` converted and compiled instead. `profile/patches.toml` holds typed patch operations that each name the bytes they expect
before they patch, and `compat.toml` (`pnk-compat/1`) the kit's grade, known issues and device reports. The format checks both; the
packer reads neither, so a game's code patches still come from its profile in the APK.

## In the app

`dev.peanuts.build.PnkNative` loads `libpeanuts_pack.so` ([rust.md](rust.md)) and has four kit calls, each answering JSON:

| Call | What it does |
|---|---|
| `nativeProbeKit` | Reads and checks the kit without installing it: its game, tier, signature, capabilities, modules and baseline |
| `nativeInstallKit` | Checks the kit again, unpacks it into its folder and compiles its `profile.bin`; a tier 2 kit only with the player's yes |
| `nativeCompileProfile` | Compiles a `runtime.toml` into `profile.bin` |
| `nativeDiffKitImpact` | Compares the kit with the one installed: nothing, its details, play only, content, shaders or code to rebuild |

The probe judges the kit's `engine_baseline` against the app's baseline window, `EPOCH_FLOOR` and `EPOCH_CURRENT` in
`crates/android-pack-jni/src/lib.rs`. They are `packer/env_switches.py`'s `window()`, and `tests/test_pnk_importer.py` fails when a default
gate moves one and the constants are not moved with it.

The Java side:

- `PnkImporter` turns the calls' JSON into types and refuses to install a tier 2 kit without the player's yes, before the library is asked.
- `PnkStore` keeps each installed kit in `files/peanuts/pnk/<title ID>/` with `.installed.json`. `overlayIndex` adds a row for a kit's game to
  the game table when the APK has none (`Kits.index`), so the game can be built. `placeForPack` copies the `.tsv`, `.bin` and `.toml` files
  of the kit's `profile/` and `seeds/` folders into the packer's `games/<title ID>/`, over what the folder already has (the APK's
  `patches.py` stays). It writes `game.tsv` from the kit's `profile/game.tsv`, or makes one when the kit has none, and refuses a kit that
  holds any `.py` file.
- `BuildService.stepKit` builds with the installed kit when no build kit can be downloaded, and the packer (`PackService`) places it over the
  game's folder last.
- The game plays with the host's own `profile.bin` (`DM_PROFILE_MAGIC`, `engine/peanuts/profile/profile_rt.h`), which the kit's compiled one
  is not. For a game with an installed kit `PackService` passes `--own-profile` to the pack step: `scripts/pack_android.py` writes that
  `profile.bin` beside the pack from the `game.tsv` the kit placed (`gen_runtime_profile.py profile-modules`, as for a modded build), and
  `GenericProfile` reads it before the APK's. A kit for a game the APK lacks therefore needs a `profile/game.tsv` with the game's memory keys
  (`program_id`, `romfs_marker`, `mem_reserve`, `mem_alias`); without one the pack step stops with `gen_runtime_profile.py`'s error. The
  kit's `runtime.toml` is checked and compiled at install but not played: the host reads only `game.tsv`'s profile.

Two places import a kit:

- A game the app has no profile for: its page offers **Import .pnk kit**. A kit for another game is refused (**Wrong game kit**).
- **Use a kit file…** ([BUILD-KITS.md, In the app](BUILD-KITS.md#in-the-app-devpeanutsbuildkits)) takes a `.pnk` as well as a kit `.zip`. A raw
  `profile.bin` is refused.

Before anything is installed, a sheet (`PnkCapabilitySheet`) shows the kit's tier and signature keys, what it asks to do and how each is
allowed, its baseline and holds, and what an update changes. **Install kit** (**Update kit** over an installed kit) stays off until
**Allow this local or unsigned kit** is on for a tier 2 kit.

## Trust

`kit.sig` holds Ed25519 signatures over the SHA-256 of `kit.toml`. The format has three tiers:

| Tier | The kit is | What it may do |
|---|---|---|
| 0, Official | Signed by a key the app trusts, or by a key that a `kit.cert` from a trusted root key delegates | Every capability it declares |
| 1, Trusted creator | Signed by a creator key the player trusts | Everything except `raw_code_cuts` and `custom_readers`, which need a notice; WebAssembly readers need tier 0 |
| 2, Local or unsigned | Unsigned, or signed by a key the app does not know | Data, content recipes and screen fill; tuning, typed patches and anchors with a notice; `raw_code_cuts` and `custom_readers` off by default. Installed only with the player's yes |

The app bundles no key yet: its calls use an empty trust policy (`TrustPolicy::default()` in `lib.rs`). So every kit, signed or not, is
tier 2 on the phone, and the player turns on **Allow this local or unsigned kit** for each one. Tiers 0 and 1 work in the format
(`TrustPolicy`), not in the app. `pnk-check probe --root-key <key>` shows tier 0 for a kit whose `kit.cert` that root key signed; nothing here
sets a creator key. Every kit stays tier 2 in the app until a change bundles a key.

## Controller layouts

A kit can bring on-screen controller layouts for its game: each `ux/*.pnc` file, a `.pnc` as the app exports it, read at install in file
name order. From each file only the game's part is taken (`Pnc.forGame`): the game's own layout and its other named layouts, or the file's
layout for all games when it has none for the game. They are kept as the game's kit layouts (`KitLayouts`, the pref
`kit_layouts@<title ID>`), apart from the player's own layout (`layout@<title ID>`). A name used twice gets a number. The game's page lets
the player choose between **Standard**, **Yours** and each kit layout (`layout_choice@<title ID>`, [Settings: Game](../players/Settings-Game.md)).
A player with no layout of their own for the game, who never chose, starts on the kit's first layout. A kit layout is never changed: an edit
goes into the player's own layout. The game's controller settings and the skin they name are kept only where the player has none of their
own (`Pnc.kitEdits`). Converted layouts (RetroArch, ARMSX2) are not taken from a kit.

## Making a kit

This repository has no command that writes a `.pnk`. `pnk-format` has the writer (`build_pnk_zip`, and `sign_kit_toml` for `kit.sig`), which
`crates/android-pack-jni/examples/pnk_ops_json.rs` uses for its test kits. Check a kit with `pnk-check probe` before it is shared, and never put a signing key into a kit or a commit.

## Checks

- `tests/test_pnk_importer.py`: `PnkImporter` and `PnkStore` on the JVM against the JSON the Rust library answers for made-up kits
  (`crates/android-pack-jni/examples/pnk_ops_json.rs`), source checks of `PnkCapabilitySheet`, and the baseline window. Its JVM test skips
  without a JDK and cargo.
- `cargo test --workspace --locked` in `crates/` ([rust.md, Checking a change](rust.md#checking-a-change)).
- `app/src/jvmtest/java/dev/peanuts/touch/KitLayoutsJvmTest.java` and `PncJvmTest.java` for the controller layouts
  (`tests/test_touch_controls.py` runs them).
