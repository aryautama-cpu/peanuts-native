// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 davdxpx

//! Unified top-level facade for `.pnk` v1 containers, verification, patch operations, anchors, and runtime profiles.

#![deny(unsafe_code)]

pub mod feed;
pub mod kit;
pub mod ops;

pub use feed::{
    FeedAction, FeedActionKind, FeedEvaluationReport, FeedVerificationResult, InstalledKitState, PnkFeedEntry,
    PnkFeedManifest, filter_and_diff_feed, verify_and_filter_feed, verify_and_filter_feed_json, verify_feed_signature,
};
pub use kit::{PnkKit, load};
pub use ops::{
    CapabilitySummaryDto, CompileProfileResult, DiffKitImpactResult, EngineHoldDto, InstallKitResult, ModuleChangeDto,
    ModuleDigestDto, ProbeKitResult, compile_profile_file, diff_kit_impact_files, error_json, install_kit_file,
    probe_kit_bytes, probe_kit_file, to_json_string,
};
pub use pnk_format;
pub use pnk_patchops;
pub use pnk_profile;
