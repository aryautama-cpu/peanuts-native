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

    // A .pnk build kit (PnkImporter, peanuts-docs/development/pnk-kits.md): each call answers JSON, {"ok":false,"code":…,"error":…} when it fails
    /** What the kit is and may do (its trust tier, capabilities and modules), read and checked without installing it */
    public static native String nativeProbeKit(String pnkPath);
    /** Checks and unpacks the kit into destDir and compiles its profile.bin; a local or unsigned kit (tier 2) only with allowTier2 */
    public static native String nativeInstallKit(String pnkPath, String destDir, boolean allowTier2);
    /** Compiles a kit's profile/runtime.toml into profile.bin */
    public static native String nativeCompileProfile(String runtimeTomlPath, String outProfileBinPath);
    /** What installing the kit over the one in currentPackDir changes: play only, the shaders or the code to rebuild */
    public static native String nativeDiffKitImpact(String pnkPath, String currentPackDir);

    public static String probeKit(String pnkPath) {
        try { load(); return nativeProbeKit(pnkPath); } catch (UnsatisfiedLinkError e) { return unavailable(e); }
    }

    public static String installKit(String pnkPath, String destDir, boolean allowTier2) {
        try { load(); return nativeInstallKit(pnkPath, destDir, allowTier2); } catch (UnsatisfiedLinkError e) { return unavailable(e); }
    }

    public static String compileProfile(String runtimeTomlPath, String outProfileBinPath) {
        try { load(); return nativeCompileProfile(runtimeTomlPath, outProfileBinPath); } catch (UnsatisfiedLinkError e) { return unavailable(e); }
    }

    public static String diffKitImpact(String pnkPath, String currentPackDir) {
        try { load(); return nativeDiffKitImpact(pnkPath, currentPackDir); } catch (UnsatisfiedLinkError e) { return unavailable(e); }
    }

    /** A kit call's answer when the library cannot be loaded: the importer shows its error as any other */
    static String unavailable(UnsatisfiedLinkError e) {
        String why = String.valueOf(e.getMessage()).replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("[\\x00-\\x1f]", " ");
        return "{\"ok\":false,\"code\":\"native_unavailable\",\"error\":\"" + why + "\"}";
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
