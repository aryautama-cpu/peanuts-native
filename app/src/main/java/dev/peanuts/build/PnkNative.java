package dev.peanuts.build;

/**
 * The app's Rust library, libpeanuts_pack.so (crates/android-pack-jni, peanuts-docs/development/rust.md). Every APK carries it: app/build.gradle stops
 * without Rust. A missing library is an error, never a quiet fallback: load() throws, and the game's log gets a [RED] line (logLine).
 */
public final class PnkNative {
    private static volatile boolean loaded;

    private PnkNative() {}

    /** Loads libpeanuts_pack.so once; throws UnsatisfiedLinkError, saying what is wrong, when the APK has none */
    public static synchronized void load() {
        if (loaded) return;
        try {
            System.loadLibrary("peanuts_pack");
        } catch (UnsatisfiedLinkError e) {
            UnsatisfiedLinkError missing = new UnsatisfiedLinkError("libpeanuts_pack.so is missing from this APK, which every build carries (peanuts-docs/development/rust.md): " + e.getMessage());
            missing.initCause(e);
            throw missing;
        }
        loaded = true;
    }

    public static boolean isLoaded() {
        return loaded;
    }

    /** The library's version (the workspace's, crates/Cargo.toml) */
    public static native String nativeVersion();

    /** The library's version; throws as load() does */
    public static String version() {
        load();
        return nativeVersion();
    }

    /** The game's log line (GameActivity): the library's version, or a [RED] line when it cannot be loaded */
    public static String logLine() {
        try {
            return "rust: libpeanuts_pack.so " + version();
        } catch (UnsatisfiedLinkError e) {
            return "[RED] rust: " + e.getMessage();
        }
    }
}
