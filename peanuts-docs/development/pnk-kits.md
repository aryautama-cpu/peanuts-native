# .pnk build kits

A `.pnk` file is a build kit for one game in one file, which a player imports on the phone: the game's `game.tsv` and other profile
tables, its shader tables, its prewarm seeds and, when it has them, its on-screen controller layouts. Like the kits of
[BUILD-KITS.md](BUILD-KITS.md) it is data only: no code, no game data, no keys. Unlike them it carries its own manifest, digests and
signature, and the app checks them when it is imported.

The format (the archive's rules, `kit.toml`, the modules, the trust tiers) is defined by
[pnk-crates](https://github.com/davdxpx/pnk-crates), licensed GPL-3.0-only. The app links those crates in its Rust library
`libpeanuts_pack.so` ([rust.md](rust.md)), vendored in `third_party/rust-vendor/pnk-*` at the commit `crates/Cargo.toml` names. This page
says only what this app does with a kit.

## Importing

Two places import a kit:

- A game the app has no profile for: its page offers **Import .pnk kit**. A kit for another game is refused (**Wrong game kit**).
- **Use a kit file…** ([BUILD-KITS.md, In the app](BUILD-KITS.md#in-the-app-devpeanutsbuildkits)) takes a `.pnk` as well as a kit `.zip`. A raw
  `profile.bin` is refused.

The library reads and checks the kit (`PnkNative`, `PnkImporter`), and a sheet (`PnkCapabilitySheet`) shows its tier, what it asks to do
and its baseline before anything is installed. **Install kit** stays off until **Allow this local or unsigned kit** is on for a tier 2 kit.
The kit is unpacked into a new folder, recorded there (`.installed.json`) and only then takes the place of the one before
(`PnkStore.install`), in `files/peanuts/pnk/<title ID>/`. The game's page has **Remove kit**.

## What a build does with it

The packer places an installed kit over its `games/<title ID>/` (`PnkStore.placeForPack`), starting each time from that folder as the APK had
it, kept beside as `<title ID>.pnk-base`:

- `profile/game.tsv` becomes the game's `game.tsv`, and the pack step writes the host's `profile.bin` from it (`--own-profile`,
  `scripts/pack_android.py`). A kit for a game the APK lacks therefore needs a `game.tsv` with the game's memory keys.
- The other `.tsv` tables of `profile/`, the tables of the kit's one shader set (`shaders/<set>/`) and the seeds (`seeds/`), at their paths.
- Code: `game.tsv` is more than settings. Some of its rows change the game's code or write into its memory: the rows the rewriter reads
  (`fps_decouple`, `variant`), the code plans and memory rows (`fpslocker_plan`, `aspect_plan`, `fps_steps`, `drs_ctl`, `window_fn` and the
  others in `PnkStore.CODE_KEYS`), `cheats`, and the game's arguments and environment. A kit that is not signed must have the game's own rows of those keys, and only the app's own
  `patches.tsv`, byte for byte, as an unsigned build kit (`Kits.tablesProblem`). Its `game.tsv` must also be UTF-8 text of this game, with no
  control character but tab and line ends, and only `profile/` may hold a `game.tsv` or `patches.tsv`; a shader set and the seeds place only
  their known file names. Any other
  is refused at import (`Kits.pnkCodeProblem`) and again at the build. A `.py` file anywhere is refused.
- Not placed: the kit's compiled `profile.bin`, `runtime.toml`, `patches.toml` and `anchors.toml`. Nothing in the packer or the host reads them,
  so of the capabilities a kit asks for only its game settings (`runtime_tuning`) do anything, and the sheet says so.

The pack records the kit it was built with (`pnk.tsv`: its id, version and content digest). A kit installed, updated or removed since makes the
game need a build (`Kits.fix`), and a build of a game with no kit any more puts the APK's folder back (`PnkStore.unplace`) and drops a
`profile.bin` the kit's build wrote.

## Trust

The app bundles no key: its calls use an empty trust policy (`TrustPolicy::default()` in `crates/android-pack-jni/src/lib.rs`). So every
kit, signed or not, is tier 2 on the phone and needs the player's yes on its sheet. The project's root key is made by the owner; bundling it
is a separate change.

## Controller layouts

A kit can bring layouts for its game in `ux/*.pnc`. They are kept as the game's kit layouts (`KitLayouts`), apart from the player's own, and
the game's page chooses between **Standard**, **Yours** and each kit layout ([Settings: Game](../players/Settings-Game.md)). A kit layout is
never changed: an edit goes into the player's own layout. **Remove kit** removes them too.

## Making and checking a kit

`kitctl pack` in [peanuts-kits](https://github.com/davdxpx/peanuts-kits) writes a `.pnk` from a kit folder. Never put a signing key into a kit
or a commit. The checks here:

- `tests/test_pnk_importer.py`: `PnkImporter` and `PnkStore` on the JVM against the library's answers for made-up kits
  (`crates/android-pack-jni/examples/pnk_ops_json.rs`), placing and removing, the patch tables rule, and the baseline window
  (`EPOCH_FLOOR`, `EPOCH_CURRENT` in `lib.rs` are `packer/env_switches.py`'s `window()`).
- `cargo test --workspace --locked` in `crates/` ([rust.md, Checking a change](rust.md#checking-a-change)).
- `KitLayoutsJvmTest` and `PncJvmTest` (`tests/test_touch_controls.py`) for the controller layouts.
