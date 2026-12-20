package dev.peanuts.build;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * On-device storage and profile-index overlay for installed `.pnk` kits (`files/peanuts/pnk/<TITLE_ID>/`).
 * Pure Java (`File` + `InputStream`) in the core methods so JVM unit tests run without Android framework stubs.
 */
public final class PnkStore {
    private PnkStore() {}

    public static final long MAX_PNK_BYTES = 64L << 20;
    private static final String INSTALLED_META = ".installed.json";
    private static final String BASE_SUFFIX = ".pnk-base";   // games/<TITLE_ID>.pnk-base: the game's folder before a kit was placed over it (placeForPack)
    private static final int MIN_INDEX_COLUMNS = 57;
    private static final int CODE_COLUMN = 48;   // Kits.CODE_COLUMN (tests/test_pnk_importer.py holds them equal): this class compiles without Kits in its JVM test

    public static final class InstalledKit {
        public final String titleId;
        public final String id;
        public final String name;
        public final String version;
        public final String tier;
        public final int tierLevel;
        public final String signatureState;
        public final int engineBaseline;
        public final String compatStatus;
        public final String profileBinPath;
        public final long installedAtMs;

        public InstalledKit(
                String titleId,
                String id,
                String name,
                String version,
                String tier,
                int tierLevel,
                String signatureState,
                int engineBaseline,
                String compatStatus,
                String profileBinPath,
                long installedAtMs) {
            this.titleId = titleId;
            this.id = id;
            this.name = name;
            this.version = version;
            this.tier = tier;
            this.tierLevel = tierLevel;
            this.signatureState = signatureState;
            this.engineBaseline = engineBaseline;
            this.compatStatus = compatStatus;
            this.profileBinPath = profileBinPath;
            this.installedAtMs = installedAtMs;
        }
    }

    /** Returns `true` when `titleId` is 16 hexadecimal characters. */
    public static boolean isValidTitleId(String titleId) {
        if (titleId == null || titleId.length() != 16) return false;
        for (int i = 0; i < 16; i++) {
            char c = titleId.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) return false;
        }
        return true;
    }

    /** Validates `titleId` and returns its uppercase 16-hex-digit canonical form. */
    public static String requireTitleId(String titleId) {
        if (!isValidTitleId(titleId)) {
            throw new IllegalArgumentException("Invalid title ID: " + titleId);
        }
        return titleId.toUpperCase(Locale.ROOT);
    }

    /** Rejects raw `.bin` / `.profile.bin` files so kit imports strictly accept `.pnk` archives. */
    public static boolean isRejectedRawProfileName(String displayName) {
        if (displayName == null) return false;
        return displayName.trim().toLowerCase(Locale.ROOT).endsWith(".bin");
    }

    /** Returns `true` when the display name ends with `.pnk`. */
    public static boolean isPnkFileName(String displayName) {
        if (displayName == null) return false;
        return displayName.trim().toLowerCase(Locale.ROOT).endsWith(".pnk");
    }

    /**
     * Copies `in` to `destFile` bounded by `maxBytes`, staging through a temporary sibling file
     * and cleaning up any partial or oversized artifact on failure.
     */
    public static File stageStream(InputStream in, File destFile, long maxBytes) throws IOException {
        Objects.requireNonNull(in, "in");
        Objects.requireNonNull(destFile, "destFile");
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive: " + maxBytes);
        }
        File parent = destFile.getParentFile();
        if (parent != null) {
            Files.createDirectories(parent.toPath());
        }
        File tmp = File.createTempFile("pnk-stage-", ".tmp", parent);
        boolean moved = false;
        try {
            long total = 0;
            byte[] buf = new byte[1 << 16];
            try (OutputStream out = new FileOutputStream(tmp)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) {
                        throw new IOException("Kit file exceeds " + (maxBytes >> 20) + " MB limit.");
                    }
                    out.write(buf, 0, n);
                }
            }
            if (total == 0) {
                throw new IOException("Kit file is empty.");
            }
            moveReplacing(tmp, destFile);
            moved = true;
            return destFile;
        } catch (IOException | RuntimeException e) {
            deleteQuietly(destFile);
            throw e;
        } finally {
            if (!moved) {
                deleteQuietly(tmp);
            }
        }
    }

    /** Returns `<pnkRoot>/<TITLE_ID>` after validating `titleId` and confining the canonical path to `pnkRoot`. */
    public static File kitDir(File pnkRoot, String titleId) {
        Objects.requireNonNull(pnkRoot, "pnkRoot");
        String id = requireTitleId(titleId);
        File dir = new File(pnkRoot, id);
        try {
            String rootCanon = pnkRoot.getCanonicalPath();
            String dirCanon = dir.getCanonicalPath();
            String prefix = rootCanon.endsWith(File.separator) ? rootCanon : rootCanon + File.separator;
            if (!dirCanon.startsWith(prefix)) {
                throw new IllegalArgumentException("Kit directory escapes pnkRoot: " + dirCanon);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot resolve kit directory for " + id, e);
        }
        return dir;
    }

    /**
     * Installs a probed kit as the game's kit: the library unpacks it into a new folder beside the installed one, its `.installed.json` is written there, and
     * only then it takes the installed one's place. Any failure leaves the kit before as it was (or none), so an install either worked or says why it did not,
     * and an update never keeps a file the new kit dropped
     */
    public static InstalledKit install(PnkImporter importer, PnkImporter.ProbeResult probe, File pnk, File pnkRoot, boolean allowTier2)
            throws PnkImporter.PnkException, IOException {
        String id = requireTitleId(probe.titleId);
        Files.createDirectories(pnkRoot.toPath());
        File dest = kitDir(pnkRoot, id);
        File fresh = confinedChild(pnkRoot, id + ".new"), old = confinedChild(pnkRoot, id + ".old");
        deleteQuietly(fresh);
        deleteQuietly(old);
        boolean done = false;
        try {
            PnkImporter.InstallResult result = importer.installKit(probe, pnk, fresh, allowTier2);
            if (!id.equalsIgnoreCase(result.titleId)) throw new IOException("the kit installed is of another game (" + result.titleId + ")");
            InstalledKit kit = writeMeta(fresh, id, probe, result);
            if (dest.exists()) moveReplacing(dest, old);
            moveReplacing(fresh, dest);
            done = true;
            return kit;
        } finally {
            if (!done && old.isDirectory() && !dest.exists()) moveReplacing(old, dest);
            deleteQuietly(fresh);
            deleteQuietly(old);
        }
    }

    /** Atomically records `.installed.json` metadata inside `<pnkRoot>/<TITLE_ID>/`. */
    public static InstalledKit recordInstall(
            File pnkRoot,
            PnkImporter.ProbeResult probe,
            PnkImporter.InstallResult result) throws IOException {
        Objects.requireNonNull(pnkRoot, "pnkRoot");
        Objects.requireNonNull(probe, "probe");
        Objects.requireNonNull(result, "result");
        String id = requireTitleId(result.titleId != null ? result.titleId : probe.titleId);
        File dir = kitDir(pnkRoot, id);
        Files.createDirectories(dir.toPath());
        return writeMeta(dir, id, probe, result);
    }

    private static InstalledKit writeMeta(File dir, String id, PnkImporter.ProbeResult probe, PnkImporter.InstallResult result) throws IOException {
        String profileBin = result.profileBinPath == null ? null : "profile/profile.bin";   // relative: the library named the folder it unpacked into
        long now = System.currentTimeMillis();

        JSONObject obj = new JSONObject();
        try {
            obj.put("title_id", id);
            obj.put("id", result.id != null ? result.id : probe.id);
            obj.put("name", probe.name != null ? probe.name : id);
            obj.put("version", result.version != null ? result.version : probe.version);
            obj.put("tier", result.tier.wireName);
            obj.put("tier_level", result.tier.level);
            obj.put("signature_state", probe.signatureState);
            obj.put("engine_baseline", result.engineBaseline);
            obj.put("compat_status", probe.compatStatus != null ? probe.compatStatus : JSONObject.NULL);
            obj.put("profile_bin_path", profileBin != null ? profileBin : JSONObject.NULL);
            obj.put("installed_at_ms", now);
        } catch (JSONException e) {
            throw new IOException("Failed to serialize kit metadata", e);
        }

        File metaFile = new File(dir, INSTALLED_META);
        File tmp = File.createTempFile(".installed-", ".tmp", dir);
        boolean moved = false;
        try {
            Files.write(tmp.toPath(), obj.toString().getBytes(StandardCharsets.UTF_8));
            moveReplacing(tmp, metaFile);
            moved = true;
        } finally {
            if (!moved) {
                deleteQuietly(tmp);
            }
        }

        return new InstalledKit(
                id,
                result.id != null ? result.id : probe.id,
                probe.name != null ? probe.name : id,
                result.version != null ? result.version : probe.version,
                result.tier.wireName,
                result.tier.level,
                probe.signatureState,
                result.engineBaseline,
                probe.compatStatus,
                profileBin,
                now);
    }

    /** Reads `.installed.json` for `titleId`, returning `null` if absent, invalid, or corrupt. */
    public static InstalledKit installedMeta(File pnkRoot, String titleId) {
        if (pnkRoot == null || !isValidTitleId(titleId)) return null;
        String id = requireTitleId(titleId);
        File dir;
        try {
            dir = kitDir(pnkRoot, id);
        } catch (IllegalArgumentException e) {
            return null;
        }
        File metaFile = new File(dir, INSTALLED_META);
        if (!metaFile.isFile()) return null;
        try {
            String raw = new String(Files.readAllBytes(metaFile.toPath()), StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);
            String recordedId = optNullable(obj, "title_id");
            if (recordedId == null || !id.equalsIgnoreCase(recordedId)) return null;
            String kitId = optNullable(obj, "id");
            String name = optNullable(obj, "name");
            String version = optNullable(obj, "version");
            String tier = optNullable(obj, "tier");
            if (kitId == null || version == null || tier == null) return null;
            return new InstalledKit(
                    id,
                    kitId,
                    name != null ? name : id,
                    version,
                    tier,
                    obj.optInt("tier_level", 2),
                    obj.optString("signature_state", "unsigned"),
                    obj.optInt("engine_baseline", 0),
                    optNullable(obj, "compat_status"),
                    optNullable(obj, "profile_bin_path"),
                    obj.optLong("installed_at_ms", 0L));
        } catch (Exception e) {
            return null;
        }
    }

    /** Lists all valid installed `.pnk` kits under `pnkRoot`, sorted by uppercase title ID. */
    public static List<InstalledKit> listInstalled(File pnkRoot) {
        if (pnkRoot == null || !pnkRoot.isDirectory()) return Collections.emptyList();
        File[] children = pnkRoot.listFiles(File::isDirectory);
        if (children == null || children.length == 0) return Collections.emptyList();
        List<InstalledKit> out = new ArrayList<>();
        for (File child : children) {
            if (!isValidTitleId(child.getName())) continue;
            InstalledKit kit = installedMeta(pnkRoot, child.getName());
            if (kit != null) out.add(kit);
        }
        out.sort(Comparator.comparing(k -> k.titleId));
        return Collections.unmodifiableList(out);
    }

    /**
     * Resolves the installed compiled `profile.bin` inside `<pnkRoot>/<TITLE_ID>/` when `installedMeta` is valid
     * and the file exists and is readable inside that directory.
     */
    public static File profileBinOf(File pnkRoot, String titleId) {
        if (pnkRoot == null || !isValidTitleId(titleId)) return null;
        InstalledKit meta = installedMeta(pnkRoot, titleId);
        if (meta == null) return null;
        File dir = kitDir(pnkRoot, meta.titleId);
        if (meta.profileBinPath != null && !meta.profileBinPath.isEmpty()) {
            File f = new File(meta.profileBinPath);
            if (!f.isAbsolute()) {
                f = new File(dir, meta.profileBinPath);
            }
            if (isReadableInside(dir, f)) return f;
        }
        File nested = new File(dir, "profile/profile.bin");
        if (isReadableInside(dir, nested)) return nested;
        File flat = new File(dir, "profile.bin");
        if (isReadableInside(dir, flat)) return flat;
        return null;
    }

    /** Removes `<pnkRoot>/<TITLE_ID>` and all contents. */
    public static boolean remove(File pnkRoot, String titleId) {
        if (pnkRoot == null || !isValidTitleId(titleId)) return false;
        File dir = kitDir(pnkRoot, titleId);
        if (!dir.exists()) return false;
        deleteQuietly(dir);
        return !dir.exists();
    }

    /**
     * Whether `file` is a compiled profile rather than a kit: the host's profile.bin (DM_PROFILE_MAGIC 0x504e5052 "PNPR", stored little-endian: "RPNP",
     * engine/peanuts/profile/profile_rt.h) or a kit's compiled one (pnk-profile's "PNKPROF\x01"). Such a file is refused at import: only a .pnk is taken
     */
    public static boolean isRawProfileMagic(File file) {
        if (file == null || !file.isFile() || file.length() < 4) return false;
        byte[] head = new byte[8];
        int off = 0;
        try (InputStream in = new FileInputStream(file)) {
            for (int r; off < head.length && (r = in.read(head, off, head.length - off)) > 0; ) off += r;
        } catch (IOException | RuntimeException e) {
            return false;
        }
        String s = new String(head, 0, off, StandardCharsets.ISO_8859_1);
        return s.startsWith("RPNP") || s.equals("PNKPROF\u0001");
    }

    /**
     * Returns `true` when `file` starts with ZIP local-header magic (`PK\\x03\\x04`) and contains
     * a `kit.toml` entry in its archive directory stream. Inspects entry headers only.
     */
    public static boolean isPnkArchive(File file) {
        if (file == null || !file.isFile() || file.length() < 4) return false;
        byte[] head = new byte[4];
        try (InputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < 4) {
                int r = in.read(head, off, 4 - off);
                if (r < 0) return false;
                off += r;
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
        if (head[0] != 0x50 || head[1] != 0x4B || head[2] != 0x03 || head[3] != 0x04) {
            return false;
        }
        try (ZipFile zip = new ZipFile(file)) {
            return zip.getEntry("kit.toml") != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * Extracts `Profile.parse()` column 4 (`builds`) from `<kitDir>/profile/game.tsv` or `<kitDir>/game.tsv`,
     * matching `app/build.gradle`'s `<ver> [@<disp>] <mod>=<id>...` semicolon-separated format.
     */
    public static String buildsColumnOf(File kitDir) {
        if (kitDir == null || !kitDir.isDirectory()) return "";
        File gameTsv = firstReadableInside(kitDir, new File(kitDir, "profile/game.tsv"), new File(kitDir, "game.tsv"));
        if (gameTsv == null) return "";
        try {
            String text = new String(Files.readAllBytes(gameTsv.toPath()), StandardCharsets.UTF_8);
            List<String> rows = new ArrayList<>();
            Pattern digits = Pattern.compile("\\d+");
            for (String rawLine : text.split("\n", -1)) {
                String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                String[] cols = line.split("\t", -1);
                if (cols.length < 4 || !"build".equals(cols[0].trim())) continue;
                Matcher vm = digits.matcher(cols[1].trim());
                if (!vm.find()) continue;
                String verDigits = vm.group();
                StringBuilder entry = new StringBuilder(verDigits);
                String disp = cols[2].trim();
                if (disp.matches("\\d+(\\.\\d+)+")) {
                    entry.append(" @").append(sanitizeBuildToken(disp));
                }
                int mods = 0;
                for (int i = 3; i < cols.length; i++) {
                    String tok = sanitizeBuildToken(cols[i]);
                    if (!tok.isEmpty()) {
                        entry.append(' ').append(tok);
                        mods++;
                    }
                }
                if (mods > 0) {
                    rows.add(entry.toString());
                }
            }
            return String.join(";", rows);
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    /** What a kit that is not signed is refused for when it brings patch tables other than the app's own (Kits.tablesProblem, the #2063 rule) */
    public static final String UNSIGNED_PATCHES = "it is not signed and changes the game's code patches (patches.tsv): only a signed kit may change them";

    /**
     * Why a kit of this tier cannot bring these patch tables, or null: a signed kit (tier 0 or 1) may; a kit that is not signed (tier 2, every kit while the
     * app trusts no key) only the app's own patches.tsv byte for byte, or none. kitPatches: the kit's profile/patches.tsv, null when it has none; ownSha256:
     * the SHA-256 (hex) of the app's own patches.tsv of the game, "" when the app has none. Rows of patches.tsv are written into the game's code
     */
    public static String patchesProblem(int tierLevel, byte[] kitPatches, String ownSha256) {
        if (kitPatches == null || tierLevel < 2) return null;
        return sha256Hex(kitPatches).equals(ownSha256) ? null : UNSIGNED_PATCHES;
    }

    /** A .pnk file's profile/patches.tsv before it is installed, null when it has none; a patches.tsv outside profile/ is refused (IOException) */
    public static byte[] kitPatchesOf(File pnk) throws IOException {
        byte[] kitPatches = null;
        try (ZipFile zip = new ZipFile(pnk)) {
            for (java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
                java.util.zip.ZipEntry e = en.nextElement();
                String n = e.getName();
                if (n.equals("profile/patches.tsv")) {
                    try (InputStream in = zip.getInputStream(e)) { kitPatches = readAllBytes(in); }
                } else if (n.equals("patches.tsv") || n.endsWith("/patches.tsv")) {
                    throw new IOException("it holds patch tables outside its profile (" + n + ")");
                }
            }
        }
        return kitPatches;
    }

    /**
     * Places an installed `.pnk` kit over `<repo>/games/<TITLE_ID>/` for the packer: its profile's game.tsv and other tables, the tables of its one shader set
     * (`shaders/<set>/`) and its seeds, at their paths in the game's folder. The game's folder as the APK (or its build kit) had it is kept beside, as
     * `<TITLE_ID>.pnk-base`, and every placing starts from it, so a kit update that drops a file drops it here too, and unplace puts it back when the kit goes.
     * destFresh: the game's folder was just written from the APK's build kit (Kits.place), so it is the new base. No code: a kit with a `.py` file is refused,
     * the APK's own `.py` files stay, and a kit that is not signed may not change patches.tsv (patchesProblem). The kit's compiled profile.bin and its
     * `.toml` files are not placed: nothing in the packer or the host reads them
     */
    public static void placeForPack(File pnkRoot, File repo, String titleId, boolean destFresh) throws IOException {
        Objects.requireNonNull(pnkRoot, "pnkRoot");
        Objects.requireNonNull(repo, "repo");
        String id = requireTitleId(titleId);
        InstalledKit meta = installedMeta(pnkRoot, id);
        if (meta == null) {
            throw new IOException("No installed .pnk kit metadata found for " + id);
        }
        File kit = kitDir(pnkRoot, id);
        if (!kit.isDirectory()) {
            throw new IOException("Installed .pnk kit directory is missing for " + id);
        }
        rejectPythonFiles(kit, kit);

        File gamesRoot = new File(repo, "games");
        Files.createDirectories(gamesRoot.toPath());
        File dest = confinedChild(gamesRoot, id);
        File base = confinedChild(gamesRoot, id + BASE_SUFFIX);
        File tmp = confinedChild(gamesRoot, id + ".pnk.tmp");
        File backup = confinedChild(gamesRoot, id + ".pnk.bak");
        deleteQuietly(tmp);
        if (backup.isDirectory() && !dest.exists()) moveReplacing(backup, dest);   // a run that stopped between its two moves: the backup is the folder
        deleteQuietly(backup);
        boolean newBase = destFresh || !base.isDirectory();   // the folder as it is now is the one before any kit placed over it
        // the checks, before anything is written: the app's own patch tables are the base's
        File kitPatches = new File(kit, "profile/patches.tsv");
        if (kitPatches.isFile()) {
            File own = new File(newBase ? dest : base, "patches.tsv");
            String why = patchesProblem(meta.tierLevel, Files.readAllBytes(kitPatches.toPath()), own.isFile() ? sha256Hex(Files.readAllBytes(own.toPath())) : "");
            if (why != null) throw new IOException("The .pnk kit of " + id + " was not used: " + why + ".");
        }
        File[] sets = new File(kit, "shaders").listFiles(File::isDirectory);
        if (sets != null && sets.length > 1) {
            throw new IOException("The .pnk kit of " + id + " has " + sets.length + " shader sets; this app takes a kit with one");
        }
        if (newBase) {
            File baseTmp = confinedChild(gamesRoot, id + BASE_SUFFIX + ".tmp");
            deleteQuietly(baseTmp);
            Files.createDirectories(baseTmp.toPath());
            if (dest.isDirectory()) copyExistingBaseDir(dest, baseTmp);
            deleteQuietly(base);
            moveReplacing(baseTmp, base);
        }
        Files.createDirectories(tmp.toPath());

        boolean moved = false;
        try {
            copyExistingBaseDir(base, tmp);

            File srcGameTsv = firstReadableInside(kit, new File(kit, "profile/game.tsv"), new File(kit, "game.tsv"));
            File outGameTsv = confinedChild(tmp, "game.tsv");
            if (srcGameTsv != null) {
                copyGameTsvEnsuringModules(srcGameTsv, outGameTsv);
            } else if (!outGameTsv.isFile()) {
                writeSynthesizedGameTsv(outGameTsv, meta);
            }

            copyModule(kit, new File(kit, "profile"), tmp, true);
            if (sets != null && sets.length == 1) copyModule(kit, sets[0], tmp, false);
            copyModule(kit, new File(kit, "seeds"), tmp, false);

            if (dest.exists()) {
                moveReplacing(dest, backup);
            }
            try {
                moveReplacing(tmp, dest);
                moved = true;
            } catch (IOException e) {
                if (backup.exists() && !dest.exists()) {
                    try {
                        moveReplacing(backup, dest);
                    } catch (IOException ignored) {
                    }
                }
                throw e;
            }
            deleteQuietly(backup);
        } finally {
            if (!moved) {
                deleteQuietly(tmp);
            }
        }
    }

    /**
     * A build of a game no `.pnk` kit is installed for (any more): the folder a kit was placed over goes back to its base (placeForPack), and the base goes.
     * destFresh: the folder was just written from the APK's build kit, so only the base goes. Nothing happens when no kit was ever placed
     */
    public static void unplace(File repo, String titleId, boolean destFresh) throws IOException {
        String id = requireTitleId(titleId);
        File gamesRoot = new File(repo, "games");
        File base = new File(gamesRoot, id + BASE_SUFFIX);
        if (!base.isDirectory()) return;
        if (!destFresh) {
            File dest = confinedChild(gamesRoot, id);
            File old = confinedChild(gamesRoot, id + ".pnk.bak");
            deleteQuietly(old);
            if (dest.exists()) moveReplacing(dest, old);
            moveReplacing(base, dest);
            deleteQuietly(old);
        }
        deleteQuietly(base);
    }

    /** Deletes a file or directory tree quietly without throwing. */
    public static void deleteQuietly(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteQuietly(child);
            }
        }
        file.delete();
    }

    /**
     * Appends synthetic `Profile.parse()` rows for installed `.pnk` kits not already present in `apkTable`,
     * matching the exact column width of `apkTable` (or at least 57 columns) with empty `CODE_COLUMN` (48); a row `parses` refuses is left out.
     */
    public static String overlayIndex(File pnkRoot, String apkTable, java.util.function.Predicate<String> parses) {
        if (pnkRoot == null) return apkTable;
        List<InstalledKit> installed = listInstalled(pnkRoot);
        if (installed.isEmpty()) return apkTable;

        String base = apkTable == null ? "" : apkTable;
        Set<String> existing = new HashSet<>();
        int width = MIN_INDEX_COLUMNS;
        if (!base.isEmpty()) {
            for (String line : base.split("\n", -1)) {
                if (line.isEmpty()) continue;
                String[] cols = line.split("\t", -1);
                if (cols.length >= 5 && isValidTitleId(cols[0])) {
                    existing.add(cols[0].toUpperCase(Locale.ROOT));
                    width = Math.max(width, cols.length);
                }
            }
        }

        StringBuilder out = new StringBuilder(base);
        for (InstalledKit kit : installed) {
            if (!existing.add(kit.titleId)) continue;
            String[] row = new String[width];
            Arrays.fill(row, "");
            row[0] = kit.titleId;
            row[1] = sanitizeField(kit.name, kit.titleId);
            row[2] = "0";
            row[4] = buildsColumnOf(kitDir(pnkRoot, kit.titleId));
            row[6] = "playable".equalsIgnoreCase(kit.compatStatus) ? "playable" : "bring-up";
            row[CODE_COLUMN] = "";   // a kit carries no code (no patches.py): Kits.overlay's rule for the games a build kit adds
            String line = String.join("\t", row);
            if (!parses.test(line)) continue;   // a row the launcher's reader refuses (Kits.rowParses) would cost the whole table
            if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
                out.append('\n');
            }
            out.append(line);
        }
        return out.toString();
    }

    // ---- Context helper overloads ----

    public static File dir(Context c) {
        return new File(c.getFilesDir(), "peanuts/pnk");
    }

    public static File stagingDir(Context c) {
        return new File(c.getCacheDir(), "pnk-stage");
    }

    public static File kitDir(Context c, String titleId) {
        return kitDir(dir(c), titleId);
    }

    public static InstalledKit recordInstall(
            Context c,
            PnkImporter.ProbeResult probe,
            PnkImporter.InstallResult result) throws IOException {
        return recordInstall(dir(c), probe, result);
    }

    public static InstalledKit install(Context c, PnkImporter importer, PnkImporter.ProbeResult probe, File pnk, boolean allowTier2)
            throws PnkImporter.PnkException, IOException {
        return install(importer, probe, pnk, dir(c), allowTier2);
    }

    public static InstalledKit installedMeta(Context c, String titleId) {
        return installedMeta(dir(c), titleId);
    }

    public static List<InstalledKit> listInstalled(Context c) {
        return listInstalled(dir(c));
    }

    public static File profileBinOf(Context c, String titleId) {
        return profileBinOf(dir(c), titleId);
    }

    public static boolean remove(Context c, String titleId) {
        return remove(dir(c), titleId);
    }

    public static void placeForPack(Context c, File repo, String titleId, boolean destFresh) throws IOException {
        placeForPack(dir(c), repo, titleId, destFresh);
    }

    // ---- Internal helpers ----

    private static final String DEFAULT_PACK_MODULES =
            "main rtld sdk subsdk0 subsdk1 subsdk2 subsdk3 subsdk4 subsdk5 subsdk6 subsdk7 subsdk8 subsdk9";

    private static File confinedChild(File root, String name) throws IOException {
        File child = new File(root, name);
        String rootCanon = root.getCanonicalPath();
        String childCanon = child.getCanonicalPath();
        String prefix = rootCanon.endsWith(File.separator) ? rootCanon : rootCanon + File.separator;
        if (!childCanon.startsWith(prefix)) {
            throw new IOException("Path escapes target directory: " + name);
        }
        return child;
    }

    private static File firstReadableInside(File dir, File... candidates) {
        for (File candidate : candidates) {
            if (isReadableInside(dir, candidate)) return candidate;
        }
        return null;
    }

    private static void rejectPythonFiles(File root, File node) throws IOException {
        File[] children = node.listFiles();
        if (children == null) return;
        String rootCanon = root.getCanonicalPath();
        String prefix = rootCanon.endsWith(File.separator) ? rootCanon : rootCanon + File.separator;
        for (File child : children) {
            String childCanon = child.getCanonicalPath();
            if (!childCanon.startsWith(prefix)) {
                throw new IOException("Kit path escapes kit directory: " + child.getName());
            }
            if (child.isDirectory()) {
                rejectPythonFiles(root, child);
            } else if (child.getName().toLowerCase(Locale.ROOT).endsWith(".py")) {
                throw new IOException("Installed kit holds unsupported script file: " + child.getName());
            }
        }
    }

    private static void copyExistingBaseDir(File destDir, File tmpDir) throws IOException {
        File[] children = destDir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (!child.isDirectory() && !(child.isFile() && isInside(destDir, child))) continue;   // an empty file of the APK's tools is kept too
            File target = confinedChild(tmpDir, child.getName());
            if (child.isDirectory()) {
                Files.createDirectories(target.toPath());
                copyExistingBaseDir(child, target);
            } else if (child.isFile()) {
                Files.copy(child.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /**
     * Copies a kit module's data files into the game's folder at their paths under srcDir: `.tsv` tables, and `.bin` seeds outside the profile. game.tsv is
     * placed by placeForPack itself; patches.tsv only from the profile, after its check there
     */
    private static void copyModule(File kitRoot, File srcDir, File tmpDest, boolean profile) throws IOException {
        if (!srcDir.isDirectory()) return;
        if (!isInside(kitRoot, srcDir)) {
            throw new IOException("Kit subdirectory escapes kit directory: " + srcDir.getName());
        }
        copyModule(kitRoot, srcDir, srcDir, tmpDest, profile);
    }

    private static void copyModule(File kitRoot, File top, File dir, File tmpDest, boolean profile) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children);
        for (File child : children) {
            String rel = top.toPath().relativize(child.toPath()).toString().replace(File.separatorChar, '/');
            if (child.isDirectory()) {
                copyModule(kitRoot, top, child, tmpDest, profile);
                continue;
            }
            String lower = child.getName().toLowerCase(Locale.ROOT);
            if (rel.equals("game.tsv") && profile || INSTALLED_META.equals(child.getName())) continue;
            if (lower.equals("patches.tsv") && !(profile && rel.equals("patches.tsv"))) {
                throw new IOException("The .pnk kit holds patch tables outside its profile (" + rel + ")");
            }
            if (!(lower.endsWith(".tsv") || !profile && lower.endsWith(".bin"))) continue;
            if (!isReadableInside(kitRoot, child)) continue;
            File target = confinedChild(tmpDest, rel);
            Files.createDirectories(target.getParentFile().toPath());
            Files.copy(child.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String sha256Hex(byte[] b) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(b);
            StringBuilder out = new StringBuilder(64);
            for (byte x : d) out.append(String.format(Locale.ROOT, "%02x", x));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void copyGameTsvEnsuringModules(File srcGameTsv, File destGameTsv) throws IOException {
        String text = new String(Files.readAllBytes(srcGameTsv.toPath()), StandardCharsets.UTF_8);
        boolean hasModules = false;
        StringBuilder out = new StringBuilder();
        for (String rawLine : text.split("\n", -1)) {
            String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                String[] cols = line.split("\t", -1);
                if (cols.length >= 2 && "modules".equals(cols[0].trim()) && !cols[1].trim().isEmpty()) {
                    hasModules = true;
                }
            }
            if (out.length() > 0) out.append('\n');
            out.append(line);
        }
        if (!hasModules) {
            if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append('\n');
            out.append("modules\t").append(DEFAULT_PACK_MODULES).append('\n');
        } else if (out.length() == 0 || out.charAt(out.length() - 1) != '\n') {
            out.append('\n');
        }
        Files.write(destGameTsv.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void writeSynthesizedGameTsv(File destGameTsv, InstalledKit meta) throws IOException {
        String status = "playable".equalsIgnoreCase(meta.compatStatus) ? "playable" : "bring-up";
        String name = sanitizeField(meta.name, meta.titleId);
        String content = "title_id\t0x" + meta.titleId + "\n"
                + "name\t" + name + "\n"
                + "status\t" + status + "\n"
                + "modules\t" + DEFAULT_PACK_MODULES + "\n";
        Files.write(destGameTsv.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static String sanitizeBuildToken(String raw) {
        if (raw == null) return "";
        return raw.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').replace(';', ' ').trim();
    }

    private static void moveReplacing(File src, File dest) throws IOException {
        try {
            Files.move(src.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(src.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean isInside(File dir, File target) {
        try {
            String dirCanon = dir.getCanonicalPath();
            return target.getCanonicalPath().startsWith(dirCanon.endsWith(File.separator) ? dirCanon : dirCanon + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean isReadableInside(File dir, File target) {
        try {
            String dirCanon = dir.getCanonicalPath();
            String fileCanon = target.getCanonicalPath();
            String prefix = dirCanon.endsWith(File.separator) ? dirCanon : dirCanon + File.separator;
            return fileCanon.startsWith(prefix) && target.isFile() && target.canRead() && target.length() > 0;
        } catch (IOException e) {
            return false;
        }
    }

    private static String sanitizeField(String raw, String fallback) {
        if (raw == null) return fallback;
        String cleaned = raw.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').trim();
        return cleaned.isEmpty() ? fallback : cleaned;
    }

    private static String optNullable(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        String v = obj.optString(key, null);
        return v == null || v.isEmpty() ? null : v;
    }
}
