//! The app's Rust library, `libpeanuts_pack.so`, which `dev.peanuts.build.PnkNative` loads. Every APK carries it. Its
//! first export is its version, which each game's log records.

use std::ffi::CStr;
use std::panic::catch_unwind;
use std::ptr;

use jni_sys::{JNIEnv, jclass, jstring};

/// The library's version: the workspace's (`crates/Cargo.toml`).
pub fn pack_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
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
        unsafe { ((**env).v1_1.NewStringUTF)(env, version.as_ptr()) }
    })
    .unwrap_or(ptr::null_mut())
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
}
