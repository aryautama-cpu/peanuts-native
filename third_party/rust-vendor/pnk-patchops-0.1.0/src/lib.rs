// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! Typed patch operations (`patch-ops/1`), gated raw code cuts, and named anchors (`pnk-anchors/1`).

#![deny(unsafe_code)]

pub mod anchors;
pub mod patches;

pub use anchors::{AnchorEntry, AnchorKind, AnchorsManifest, parse_anchors, parse_anchors_with_capabilities};
pub use patches::{
    AspectFormula, PatchManifest, PatchSite, RawCut, TypedPatch, TypedPatchOp, parse_byte_pattern, parse_hex_bytes,
    parse_patches, parse_patches_with_capabilities, parse_site,
};

#[cfg(test)]
mod tests {
    use pnk_format::Capabilities;

    use super::*;

    #[test]
    fn parses_typed_ops_and_enforces_bounds() {
        let toml = br#"format = "patch-ops/1"

[[op]]
id = "fps"
op = "fps_interval"
site = 0x1040
expect = "1F 20 03 D5"
mode = "from_target_fps"

[[op]]
id = "aspect"
op = "aspect_float"
site = { find = "00 10 2E 1E ?? ?? ?? 94", offset = 0, section = "code" }
expect = "00 10 2E 1E"
formula = "ratio"

[[raw_cut]]
id = "custom"
site = 0x2000
expect = "1F 20 03 D5"
bytes = "00 00 80 52"
reason = "Test raw cut."
"#;
        let parsed = parse_patches(toml).unwrap();
        assert_eq!(parsed.ops.len(), 2);
        assert_eq!(parsed.raw_cuts.len(), 1);
        assert!(matches!(parsed.ops[0].op, TypedPatchOp::FpsInterval { .. }));
        assert!(matches!(
            parsed.ops[1].op,
            TypedPatchOp::AspectFloat {
                formula: AspectFormula::Ratio
            }
        ));

        let caps_no_raw = Capabilities {
            typed_patches: true,
            raw_code_cuts: false,
            ..Capabilities::default()
        };
        assert_eq!(
            parse_patches_with_capabilities(toml, &caps_no_raw).unwrap_err().code,
            "capability"
        );

        let bad_nop =
            b"format = \"patch-ops/1\"\n[[op]]\nop = \"nop\"\nsite = 0x10\nexpect = \"1F 20 03 D5\"\ncount = 9\n";
        assert_eq!(parse_patches(bad_nop).unwrap_err().code, "schema:op.count");

        let bad_reg =
            b"format = \"patch-ops/1\"\n[[op]]\nop = \"mov_imm\"\nsite = 0x10\nexpect = \"1F 20 03 D5\"\nreg = \"w29\"\nvalue = 1\n";
        assert_eq!(parse_patches(bad_reg).unwrap_err().code, "schema:op.reg");

        assert!(parse_byte_pattern("?? 20 03 D5").is_none());
        assert!(parse_byte_pattern("1F 20 03").is_none());
        assert!(parse_byte_pattern("1F ?? ?? D5").is_some());
    }

    #[test]
    fn parses_anchors_and_enforces_capability() {
        let toml = br#"format = "pnk-anchors/1"

[[anchor]]
name = "game.display.set_res"
kind = "code_hook"
site = "0x1B4D0"
expect = "E0 03 1F AA"
pattern = "E0 03 1F AA ?? ?? ?? 94"
"#;
        let caps_off = Capabilities::default();
        assert_eq!(
            parse_anchors_with_capabilities(toml, &caps_off).unwrap_err().code,
            "capability"
        );
        let caps_on = Capabilities {
            anchors: true,
            ..Capabilities::default()
        };
        let parsed = parse_anchors_with_capabilities(toml, &caps_on).unwrap();
        assert_eq!(parsed.anchors.len(), 1);
        assert_eq!(parsed.anchors[0].kind, AnchorKind::CodeHook);
        assert_eq!(parsed.anchors[0].pattern.as_ref().unwrap().len(), 8);
    }
}
