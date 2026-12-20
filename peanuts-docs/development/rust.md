# Rust

Rust is part of Peanuts Native beside its C engine. New parts of the core are written in Rust, in `crates/`, and extend or replace the
C code they meet one step at a time. Every APK carries the Rust library, so building the app needs a Rust toolchain.

## What is in crates/

| Path | What it is |
|---|---|
| `crates/rust-toolchain.toml` | The Rust version every build uses, with the `aarch64-linux-android` target |
| `crates/Cargo.toml` | The workspace: its members, and what every crate shares (edition 2024, Rust 1.85 or newer, GPL-3.0-or-later, the version) |
| `crates/Cargo.lock` | The exact version of every dependency. Builds use `--locked`, so a change to it is part of the pull request that needs it |
| `crates/android-pack-jni/` | `libpeanuts_pack.so`, the app's Rust library. `dev.peanuts.build.PnkNative` loads it; it exports its version and the calls that read, check and install `.pnk` build kits (`PnkImporter`, [pnk-kits.md](pnk-kits.md)) |

A new crate is a folder under `crates/` and a line in the workspace's `members`. A crate the APK takes comes with its Gradle step in the
same pull request ([In the APK](#in-the-apk)).

## The toolchain

[rustup](https://rustup.rs) installs Rust on Windows, macOS and Linux. The APK also needs Rust's target for the phones:

```sh
rustup target add aarch64-linux-android
```

Nothing else: the APK's step links with the NDK's own clang, the NDK that `app/build.gradle` already names, so no cargo-ndk is needed.
Every build uses the Rust `crates/rust-toolchain.toml` names, with the target: rustup installs both on the first cargo call in `crates/`, so the
library comes out the same on every machine. The crates also build with Rust 1.85 or newer (`rust-version` in `crates/Cargo.toml`).

## In the APK

`app/build.gradle`'s step `nxRustAndroid` runs in every build. It runs cargo for `aarch64-linux-android` with the NDK's clang for the
app's minimum SDK as the linker and 16 KB pages, into `app/build/nxrust/target`, and puts the library in the APK as
`lib/arm64-v8a/libpeanuts_pack.so`. Without cargo or the `aarch64-linux-android` target the build stops and says how to install them; a
failed cargo build stops it with cargo's output.

A missing library is an error at run time too: `PnkNative.load()` throws an `UnsatisfiedLinkError` that names it, and each game's log
has the line `rust: libpeanuts_pack.so <version>` beside the `nxnative` line, or a `[RED] rust:` line when the library cannot be loaded.
`packer/tests/test_android_pnknative.py` checks both on the JVM.

## Checking a change

From `crates/`:

```sh
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked
```

CI runs the same three on every pull request that changes `crates/` (`.github/workflows/rust.yml`), then builds the Android library as
the APK's step does. A change to the library also needs an APK built with it: say in the pull request that the game's log has its
`rust:` line.

## Dependencies

A crate's dependencies are in the repository, in `third_party/rust-vendor/`, as the rest of the third-party code is: building downloads
nothing. `crates/.cargo/config.toml` points cargo there for crates.io and keeps it offline, and every build uses `--locked`. Each
dependency is its crates.io release, unmodified, in a folder of its own name and version with its licence files;
`third_party/rust-vendor/README.md` lists them with their licences. One dependency comes from git instead: the `pnk` crates of
[pnk-crates](https://github.com/davdxpx/pnk-crates) (the `.pnk` kit format, [pnk-kits.md](pnk-kits.md)), at the commit `crates/Cargo.toml` names. It is vendored the same
way, and `crates/.cargo/config.toml` points its git source at the folder too; its crates take the repository's licence files, which cargo
vendor leaves at the repository's root.

To add, update or remove a dependency, change `crates/Cargo.toml` or the crate's own, then, with a network:

```sh
cargo update --manifest-path crates/Cargo.toml --config net.offline=false -p <crate>   # or cargo generate-lockfile for all of them
python3 scripts/rust_vendor.py                                                         # cargo vendor, then the list
```

The pull request then holds the manifest, `Cargo.lock`, the vendor folder and its list together, and says what the dependency is for and its
licence, which has to fit GPL-3.0 (the `pnk` crates are GPL-3.0-only, so the library is GPL-3.0 as a whole), and adds the crate to the table in
[app/NOTICE.md](../../app/NOTICE.md). `tests/test_rust_vendor.py` checks that every crate `Cargo.lock` names is in the folder and that the list is
the folder's, and `tests/test_third_party_notices.py` that the notice's table has each crate with its licence.
