//! The app's Rust library, `libpeanuts_pack.so`, which `dev.peanuts.build.PnkNative` loads. Every APK carries it. Its
//! first export is its version, which each game's log records. The others read, check and install `.pnk` build kits
//! (peanuts-docs/development/pnk-kits.md) through the `pnk` crates: each answers JSON, `{"ok":false,"code":…,"error":…}`
//! when it fails.

use std::ffi::CStr;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::Path;
use std::ptr;

use jni_sys::{JNIEnv, jboolean, jclass, jsize, jstring};
use pnk::ops::{self as kit_ops, error_json, to_json_string};
use pnk_format::{BaselineWindow, PnkError, TrustPolicy};

/// The library's version: the workspace's (`crates/Cargo.toml`).
pub fn pack_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

/// The app's baseline window `[F .. E]` (`packer/env_switches.py` `window()`): F the newest epoch of a retired default
/// gate, E the newest of any. A kit's `engine_baseline` above E needs a newer app, below F it counts on old defaults that
/// are gone. tests/test_pnk_importer.py fails when a default gate moves either and these are not moved with it.
pub const EPOCH_FLOOR: u32 = 0;
pub const EPOCH_CURRENT: u32 = 3;

fn app_baseline_window() -> BaselineWindow {
    BaselineWindow {
        floor: EPOCH_FLOOR,
        current: EPOCH_CURRENT,
    }
}

/// `{"ok":true,…}`: the `pnk` result's fields after the flag the app reads first.
fn with_ok(json: String) -> String {
    match json.strip_prefix('{') {
        Some("}") => "{\"ok\":true}".to_string(),
        Some(rest) => format!("{{\"ok\":true,{rest}"),
        None => json,
    }
}

/// What a `.pnk` kit is and may do (trust tier, capabilities, modules, baseline), read and checked without installing it.
pub fn probe_kit_file(pnk_path: &Path, policy: &TrustPolicy) -> Result<String, PnkError> {
    to_json_string(&kit_ops::probe_kit_file(
        pnk_path,
        policy,
        Some(app_baseline_window()),
    )?)
    .map(with_ok)
}

/// Checks and unpacks the kit into `dest_dir` and compiles its `profile.bin`; a tier 2 (local or unsigned) kit only with `allow_tier2`.
pub fn install_kit_file(
    pnk_path: &Path,
    dest_dir: &Path,
    policy: &TrustPolicy,
    allow_tier2: bool,
) -> Result<String, PnkError> {
    to_json_string(&kit_ops::install_kit_file(
        pnk_path,
        dest_dir,
        policy,
        allow_tier2,
    )?)
    .map(with_ok)
}

/// Compiles a kit's `profile/runtime.toml` into `profile.bin`.
pub fn compile_profile_file(
    runtime_toml: &Path,
    out_profile_bin: &Path,
) -> Result<String, PnkError> {
    to_json_string(&kit_ops::compile_profile_file(
        runtime_toml,
        out_profile_bin,
        None,
    )?)
    .map(with_ok)
}

/// What installing the kit over the one unpacked in `current_pack_dir` changes: play only, or the shaders or the code to rebuild.
pub fn diff_kit_impact_files(
    pnk_path: &Path,
    current_pack_dir: &Path,
    policy: &TrustPolicy,
) -> Result<String, PnkError> {
    to_json_string(&kit_ops::diff_kit_impact_files(
        pnk_path,
        current_pack_dir,
        policy,
    )?)
    .map(with_ok)
}

/// A Java string of any text (UTF-16, so a kit's name in any script arrives whole), or null when the JVM cannot make one.
///
/// # Safety
/// `env` is the JNIEnv of the calling thread, as the JVM passes it to a native method.
unsafe fn new_string_utf16(env: *mut JNIEnv, s: &str) -> jstring {
    let units: Vec<u16> = s.encode_utf16().collect();
    match unsafe { (**env).NewString } {
        Some(new_string) => unsafe { new_string(env, units.as_ptr(), units.len() as jsize) },
        None => ptr::null_mut(),
    }
}

/// The text of a Java string argument.
///
/// # Safety
/// As [`new_string_utf16`]; `s` is a local reference the JVM passed to the native method, or null.
unsafe fn rust_string(env: *mut JNIEnv, s: jstring) -> Result<String, PnkError> {
    if s.is_null() {
        return Err(PnkError::new("jni", "a null string argument"));
    }
    let missing = || PnkError::new("jni", "the JVM's string calls are missing");
    unsafe {
        let len = (**env).GetStringLength.ok_or_else(missing)?(env, s);
        let chars = (**env).GetStringChars.ok_or_else(missing)?(env, s, ptr::null_mut());
        if chars.is_null() {
            return Err(PnkError::new(
                "jni",
                "the JVM could not give the string's characters",
            ));
        }
        let text = String::from_utf16(std::slice::from_raw_parts(chars, len.max(0) as usize));
        if let Some(release) = (**env).ReleaseStringChars {
            release(env, s, chars);
        }
        text.map_err(|e| {
            PnkError::new("jni", format!("a string argument is not valid UTF-16: {e}"))
        })
    }
}

/// A kit call's JSON answer; a panic never unwinds into the JVM, it answers `{"ok":false,"code":"panic",…}`.
fn json_call(env: *mut JNIEnv, call: impl FnOnce() -> Result<String, PnkError>) -> jstring {
    let json = catch_unwind(AssertUnwindSafe(|| {
        call().unwrap_or_else(|e| error_json(&e))
    }))
    .unwrap_or_else(|_| {
        "{\"ok\":false,\"code\":\"panic\",\"error\":\"internal panic\"}".to_string()
    });
    unsafe { new_string_utf16(env, &json) }
}

/// `PnkNative.nativeVersion()`: the version as a Java string, or null when the JVM cannot make one (it has then thrown).
/// A panic never unwinds into the JVM: the call then returns null.
///
/// # Safety
/// Only the JVM calls it, with the calling thread's `JNIEnv`.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_peanuts_build_PnkNative_nativeVersion(
    env: *mut JNIEnv,
    _cls: jclass,
) -> jstring {
    const VERSION: &str = concat!(env!("CARGO_PKG_VERSION"), "\0");
    catch_unwind(|| {
        let version = CStr::from_bytes_with_nul(VERSION.as_bytes()).expect("one NUL, at the end");
        // NewStringUTF takes modified UTF-8: the version is ASCII
        match unsafe { (**env).NewStringUTF } {
            Some(new_string_utf) => unsafe { new_string_utf(env, version.as_ptr()) },
            None => ptr::null_mut(),
        }
    })
    .unwrap_or(ptr::null_mut())
}

/// `PnkNative.nativeProbeKit(pnkPath)`
///
/// # Safety
/// The JVM calls it, with the calling thread's JNIEnv and the arguments' local references.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_peanuts_build_PnkNative_nativeProbeKit(
    env: *mut JNIEnv,
    _cls: jclass,
    pnk_path: jstring,
) -> jstring {
    json_call(env, || {
        let pnk = unsafe { rust_string(env, pnk_path)? };
        probe_kit_file(Path::new(&pnk), &TrustPolicy::default())
    })
}

/// `PnkNative.nativeInstallKit(pnkPath, destDir, allowTier2)`
///
/// # Safety
/// The JVM calls it, with the calling thread's JNIEnv and the arguments' local references.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_peanuts_build_PnkNative_nativeInstallKit(
    env: *mut JNIEnv,
    _cls: jclass,
    pnk_path: jstring,
    dest_dir: jstring,
    allow_tier2: jboolean,
) -> jstring {
    json_call(env, || {
        let (pnk, dest) = unsafe { (rust_string(env, pnk_path)?, rust_string(env, dest_dir)?) };
        install_kit_file(
            Path::new(&pnk),
            Path::new(&dest),
            &TrustPolicy::default(),
            allow_tier2 != 0,
        )
    })
}

/// `PnkNative.nativeCompileProfile(runtimeTomlPath, outProfileBinPath)`
///
/// # Safety
/// The JVM calls it, with the calling thread's JNIEnv and the arguments' local references.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_peanuts_build_PnkNative_nativeCompileProfile(
    env: *mut JNIEnv,
    _cls: jclass,
    runtime_toml_path: jstring,
    out_profile_bin_path: jstring,
) -> jstring {
    json_call(env, || {
        let (rt, out) = unsafe {
            (
                rust_string(env, runtime_toml_path)?,
                rust_string(env, out_profile_bin_path)?,
            )
        };
        compile_profile_file(Path::new(&rt), Path::new(&out))
    })
}

/// `PnkNative.nativeDiffKitImpact(pnkPath, currentPackDir)`
///
/// # Safety
/// The JVM calls it, with the calling thread's JNIEnv and the arguments' local references.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_peanuts_build_PnkNative_nativeDiffKitImpact(
    env: *mut JNIEnv,
    _cls: jclass,
    pnk_path: jstring,
    current_pack_dir: jstring,
) -> jstring {
    json_call(env, || {
        let (pnk, cur) = unsafe {
            (
                rust_string(env, pnk_path)?,
                rust_string(env, current_pack_dir)?,
            )
        };
        diff_kit_impact_files(Path::new(&pnk), Path::new(&cur), &TrustPolicy::default())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn version_is_three_numbers() {
        let parts: Vec<&str> = pack_version().split('.').collect();
        assert_eq!(parts.len(), 3, "{}", pack_version());
        assert!(
            parts
                .iter()
                .all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit())),
            "{}",
            pack_version()
        );
    }

    #[test]
    fn answers_put_ok_first() {
        assert_eq!(with_ok("{}".into()), "{\"ok\":true}");
        assert_eq!(with_ok("{\"a\":1}".into()), "{\"ok\":true,\"a\":1}");
    }

    #[test]
    fn a_missing_kit_is_an_error_answer() {
        let err = probe_kit_file(Path::new("no/such.pnk"), &TrustPolicy::default()).unwrap_err();
        assert!(
            error_json(&err).starts_with("{\"ok\":false,"),
            "{}",
            error_json(&err)
        );
    }
}
