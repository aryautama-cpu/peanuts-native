# third_party/rust-vendor: the Rust crates' dependencies

`cargo vendor` writes this folder from `crates/Cargo.lock`, and `scripts/rust_vendor.py` writes this list. Each crate is its crates.io release,
unmodified, with its licence files in its own folder. Never edited by hand: [rust.md](../../peanuts-docs/development/rust.md#dependencies) says how
to change it.

| Crate | Version | Licence |
|---|---|---|
| jni-sys | 0.4.1 | MIT OR Apache-2.0 |
| jni-sys-macros | 0.4.1 | MIT OR Apache-2.0 (it ships no licence file: those of jni-sys-0.4.1, the same repository) |
| proc-macro2 | 1.0.107 | MIT OR Apache-2.0 |
| quote | 1.0.47 | MIT OR Apache-2.0 |
| syn | 2.0.119 | MIT OR Apache-2.0 |
| unicode-ident | 1.0.27 | (MIT OR Apache-2.0) AND Unicode-3.0 |

Left out, as binary test data no build reads (scripts/rust_vendor.py): `unicode-ident-1.0.27/tests/fst/xid_continue.fst`, `unicode-ident-1.0.27/tests/fst/xid_start.fst`.
