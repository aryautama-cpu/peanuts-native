package dev.peanuts.build;

import android.content.Context;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.net.ssl.HttpsURLConnection;

import dev.peanuts.app.BuildConfig;

/**
 * Build kits (peanuts-docs/development/BUILD-KITS.md). A remote APK (-PnxKits=remote) carries no game's shader tables: each game's build kit, a zip with what a bundled APK
 * carries for it (games/&lt;title ID&gt;/ and its profiles/ files, at the same paths), is downloaded from the app's own releases when the game is built, checked
 * against the manifest's SHA-256 and kept in files/peanuts/kits/&lt;sha256&gt;.zip. The manifest of this app version comes with the APK (assets/kits/manifest.tsv);
 * a newer one from the releases (a fix) replaces it when it is for this app version. In a bundled APK every method here reads the APK's tools.zip, as before.
 */
public final class Kits {
    private Kits() {}

    /** Entry prefix inside published build/mod kits (kept as games/ for 0.2.0/0.2.1 kit compatibility). */
    public static final String KIT_GAMES = "dm/games/";   // kit format
    /** Folder prefix inside tools.zip and the unpacked tools directory. */
    public static final String TOOLS_GAMES = "games/";

    /** The kits' release: fixed links on github.com, no API call (the releases API allows 60 calls an hour per address without a token) */
    static final String BASE = "https://github.com/igawa6/peanuts-native/releases/download/" + tag(BuildConfig.VERSION_NAME) + "/";
    /** Its page, for a player who brings a kit file from another device */
    public static final String PAGE = "https://github.com/igawa6/peanuts-native/releases/tag/" + tag(BuildConfig.VERSION_NAME);

    /**
     * The kits release of an app version's line (kits.py tag says the same): "kits" for 0.1.x, which stays as it is, and "kits-&lt;major&gt;.&lt;minor&gt;" from 0.2.0 on,
     * so a line's lists change nothing for an earlier line. A version that is not X.Y... (a bring-up build) is 0.1's
     */
    static String tag(String version) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{1,6})\\.(\\d{1,6})(?!\\d)").matcher(version == null ? "" : version);
        if (!m.find()) return "kits";
        int major = Integer.parseInt(m.group(1)), minor = Integer.parseInt(m.group(2));
        return major == 0 && minor <= 1 ? "kits" : "kits-" + major + "." + minor;
    }
    /** Where a download may come from: github.com redirects release assets to its object storage */
    static final List<String> HOSTS = Arrays.asList("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com");
    static final String BAKED = "kits/manifest.tsv", FETCHED = "manifest.tsv";
    // the largest kit is 3 MB and unpacks to 26 MB, its largest play file 0.8 MB (MAX_UNPACKED and MAX_HELD: a kit file no manifest names, uncheckedProblem)
    static final long MAX_KIT = 64L << 20, MAX_UNPACKED = 256L << 20, MAX_HELD = 16L << 20;
    private static final int CONNECT_MS = 8000, READ_MS = 20000, MANIFEST_MS = 4000;

    public static boolean remote() { return "remote".equals(BuildConfig.NX_KITS); }

    static final String ALLOWED = "allowed";

    /**
     * Whether the player allowed downloads of kits (the build card's Allow downloads, Settings › App › Build kits or Mod kits). Until then the app fetches
     * nothing: no manifest, no list, no kit, no check in the background. A kit already on the phone, or a kit file the player picks, needs neither. One answer
     * for build kits and mod kits (ModKits); an APK without the releases' key fetches neither.
     */
    public static boolean allowed(Context c) { return (remote() || ModKits.fetches()) && new File(dir(c), ALLOWED).isFile(); }

    /** Allows or stops downloads of build kits; whether they are allowed now */
    public static boolean allow(Context c, boolean on) {
        File f = new File(dir(c), ALLOWED);
        try { if (on) replace(f, new byte[0]); else Files.deleteIfExists(f.toPath()); }
        catch (IOException e) { /* the answer below says what holds */ }
        return allowed(c);
    }

    /** A manifest row */
    static final class Kit {
        final String titleId, file, sha256, build, play;   // build, play: digests of what a build reads and of what play reads ("" when the manifest has none)
        final String version;
        final long size;
        Kit(String titleId, String version, String file, long size, String sha256, String build, String play) {
            this.titleId = titleId; this.version = version; this.file = file; this.size = size; this.sha256 = sha256; this.build = build; this.play = play;
        }
    }

    /** Progress of a download: bytes so far of total; stopped: the download ends now and its part file goes (a build's never stops) */
    public interface Progress { void at(long done, long total); default boolean stopped() { return false; } }

    /**
     * Where a run of ahead() is, for Settings' Build kits dialog (KitsUi): the wanted kits on the phone of all wanted and their bytes, the kit downloading
     * now and its bytes so far, and at the end why it ended. The run writes it, the dialog reads it; changed() and network() are KitsAhead's
     */
    public static class Tally implements Progress {
        public enum End { ALL, FAILED, OFFLINE, METERED, STOPPED, OFF }
        public volatile int have, of, failed;
        public volatile long haveBytes, ofBytes, part;
        public volatile String now;      // the title ID whose kit downloads now, null between kits
        public volatile End end;         // null while it runs
        public volatile boolean stop;    // Cancel: the kit downloading now is dropped, its part file deleted (download)

        public long bytes() { return haveBytes + part; }
        /** The bar, 0 to 1000: by bytes (the manifest names each kit's size) */
        public int permille() { return ofBytes <= 0 ? 0 : (int) Math.min(1000, bytes() * 1000 / ofBytes); }

        void plan(long[] s) { have = (int) s[0]; of = (int) s[1]; haveBytes = s[2]; ofBytes = s[3]; changed(); }
        void got(long size) { have++; haveBytes += size; part = 0; now = null; changed(); }
        void missed() { failed++; part = 0; now = null; changed(); }
        void end(End e) { part = 0; now = null; end = e; changed(); }
        @Override public void at(long done, long total) { part = done; changed(); }
        @Override public boolean stopped() { return stop; }
        protected void changed() {}
        /** Whether the next kit may come over this network (KitsAhead: on Wi-Fi, or with Use mobile data) */
        protected boolean network() { return true; }
    }

    /** Lines for the build log */
    public interface Log { void line(String s); }

    /**
     * A manifest's kits by title ID, or null when text is not a format 1 manifest of app (the first line: "# build kits", "format 1", "app &lt;version&gt;"; then one
     * row a kit: title ID, version, file, size, SHA-256, and the digests of its build files and of its play files; from 0.2.0 on its baseline and its minimum app
     * version too, see the parse below). A row that is not well formed makes the whole
     * manifest null: a damaged file is never half used.
     */
    static Map<String, Kit> parse(String text, String app) { return parse(text, app, null); }

    /**
     * parse; later, when not null, gets each game whose row is left out because its kit needs a newer app of the line than app (min_app, the ninth column from
     * 0.2.0 on: kits.py min-app), with that version. A row without the column has no limit
     */
    static Map<String, Kit> parse(String text, String app, java.util.function.BiConsumer<String, String> later) {
        if (text == null) return null;
        String[] lines = text.split("\n");
        List<String> head = Arrays.asList(lines[0].split("\t"));
        if (!head.contains("# build kits") || !head.contains("format 1") || !head.contains("app " + app)) return null;
        Map<String, Kit> out = new HashMap<>();
        for (String l : lines) {
            if (l.isEmpty() || l.startsWith("#")) continue;
            String[] c = l.split("\t");
            if (c.length < 5 || !c[0].matches("[0-9A-F]{16}") || !KitNotes.VERSION.matcher(c[1]).matches() || !c[2].matches("kit-[0-9A-F]{16}-[0-9a-f]{12}\\.zip")
                    || !c[3].matches("[1-9][0-9]{0,9}") || !c[4].matches("[0-9a-f]{64}")) return null;
            String build = c.length > 6 ? c[5] : "", play = c.length > 6 ? c[6] : "";
            if (c.length > 6 && !(build.matches("[0-9a-f]{64}") && play.matches("[0-9a-f]{64}"))) return null;
            if (!c[2].equals("kit-" + c[0] + "-" + c[4].substring(0, 12) + ".zip") || Long.parseLong(c[3]) > MAX_KIT) return null;   // another game's kit, or a download without end
            if (c.length > 8 && !c[8].matches("\\d{1,6}\\.\\d{1,6}\\.\\d{1,6}(\\.\\d{1,6})?")) return null;
            if (c.length > 8 && above(c[8], app)) { if (later != null) later.accept(c[0], c[8]); continue; }   // a kit this app may not read: the one it has stays
            out.put(c[0], new Kit(c[0], c[1], c[2], Long.parseLong(c[3]), c[4], build, play));
        }
        return out;
    }

    /** Whether app version need is above own, by their numbers (X.Y.Z, a hotfix's W); false when own is no X.Y version (a bring-up build) */
    static boolean above(String need, String own) {
        int[] a = appKey(need), b = appKey(own);
        if (a == null || b == null) return false;
        for (int i = 0; i < 4; i++) if (a[i] != b[i]) return a[i] > b[i];
        return false;
    }

    private static int[] appKey(String v) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d{1,6})\\.(\\d{1,6})(?:\\.(\\d{1,6}))?(?:\\.(\\d{1,6}))?(?!\\d)").matcher(v == null ? "" : v);
        if (!m.find()) return null;
        int[] k = new int[4];
        for (int i = 0; i < 4; i++) k[i] = m.group(i + 1) == null ? 0 : Integer.parseInt(m.group(i + 1));
        return k;
    }

    static File dir(Context c) { return new File(c.getFilesDir(), "peanuts/kits"); }

    static final String HISTORY = "history.tsv", BAKED_HISTORY = "kits/history.tsv", INDEX = "index.tsv";

    /**
     * The game index the launcher reads (Profile.all, BuildConfig.NX_PROFILES's rows), with the rows of the releases' kits-index-&lt;version&gt;.tsv of this app
     * version in place of the APK's: a fix release can add a game version (a new build row in game.tsv) or change what Home and the sheet show of a game,
     * with no app update. A row of a game the APK lacks adds that game after the APK's own (C4: a build kit adds a game), but only a data-only one (addProblem):
     * a game whose profile has code (patches.py) comes only with an APK. Read once a process (Profile caches it), so a newer index counts from the next start.
     * A bundled APK, or no fetched index: the APK's table as it is, with the games installed .pnk kits add (PnkStore.overlayIndex). The index file is kept only when the releases' key signed it (refresh)
     */
    public static String index(String apkTable) { return index(apkTable, true); }

    /**
     * index; unsignedToo: and the games unsigned kits the player accepted add (unsignedRows, only while Allow unsigned build kits is on). Profile.all asks
     * again without them when the merged table cannot be parsed, so an unsigned kit's row never costs the signed ones
     */
    public static String index(String apkTable, boolean unsignedToo) {
        if (app == null) return apkTable;
        String t = apkTable;
        if (remote()) {
            File f = new File(dir(app), INDEX);
            if (f.isFile()) {
                try { t = overlay(apkTable, new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), BuildConfig.VERSION_NAME, NOT_ADDED::put); }
                catch (IOException e) { t = apkTable; }
            }
            if (unsignedToo) t = unsignedRows(app, t, apkTable, NOT_ADDED::put);
        }
        return PnkStore.overlayIndex(PnkStore.dir(app), t, Kits::rowParses);   // the games installed .pnk kits add, in every APK
    }

    /** Games the index in hand names and does not add (addProblem), with why: Profile.missing says it to the player */
    private static final Map<String, String> NOT_ADDED = new java.util.concurrent.ConcurrentHashMap<>();

    /** Why the index does not add this game (its profile has code, or its row is not of this app build), null when it names none such */
    public static String notAdded(String titleId) { return titleId == null ? null : NOT_ADDED.get(titleId); }

    /** The index column (Profile.parse, build.gradle codeOf) that says the game's profile has code: "1" with a patches.py. A patches.tsv is data, which the kit carries */
    static final int CODE_COLUMN = 48;
    /**
     * The index row's columns (Profile.parse, build.gradle nxProfiles) the host writes into the game's code: fpslocker_plan and fps_plan (DM_FPSLOCKER_PLAN),
     * fps_plan_120, aspect_plan (DM_ASPECT_PLAN), ue_malloc (DM_UE_MALLOC) and drs_floor (DM_DRS_FLOOR_ROWS), by the game.tsv key; and the options column, whose
     * seventh field of an option is its code words (option_patch, DM_OPTION_PATCHES). Only a signed index row may fill them (unsignedRowProblem)
     */
    static final int[] WRITES_COLUMNS = {33, 36, 39, 49, 55};
    static final String[] WRITES_KEYS = {"fpslocker_plan", "fps_plan_120", "aspect_plan", "ue_malloc", "drs_floor"};
    static final int OPTIONS_COLUMN = 20;

    /** index(): the APK's table with the fetched rows of its games in place, then the data-only games it adds; the APK's table when fetched is not an index of this app version */
    static String overlay(String apkTable, String fetched, String appVersion) { return overlay(apkTable, fetched, appVersion, null); }

    /** overlay; notAdded, when not null, gets each game the index would add and does not, with why (addProblem) */
    static String overlay(String apkTable, String fetched, String appVersion, java.util.function.BiConsumer<String, String> notAdded) {
        String[] lines = fetched.split("\n");
        List<String> head = Arrays.asList(lines[0].split("\t"));
        if (!head.contains("# build kit index") || !head.contains("format 1") || !head.contains("app " + appVersion)) return apkTable;
        Map<String, String> rows = new java.util.LinkedHashMap<>();   // the index's order: the games it adds come in it
        for (String l : lines) {
            if (l.startsWith("#")) continue;
            String[] c = l.split("\t", -1);
            if (c.length >= 5 && c[0].matches("[0-9A-F]{16}")) rows.put(c[0], l);
        }
        StringBuilder out = new StringBuilder();
        java.util.Set<String> own = new java.util.HashSet<>();
        int width = 0;   // the APK's rows' columns: a row the index adds must have as many
        for (String l : apkTable.split("\n")) {
            int t = l.indexOf('\t');
            String id = t > 0 ? l.substring(0, t) : "";
            String r = rows.get(id);
            boolean same = r != null && r.split("\t", -1).length == l.split("\t", -1).length;
            out.append(out.length() > 0 ? "\n" : "").append(same ? r : l);
            own.add(id);
            width = Math.max(width, l.split("\t", -1).length);
        }
        for (Map.Entry<String, String> e : rows.entrySet()) {
            if (own.contains(e.getKey())) continue;
            String why = addProblem(e.getValue(), width);
            if (why != null) { if (notAdded != null) notAdded.accept(e.getKey(), why); continue; }
            out.append(out.length() > 0 ? "\n" : "").append(e.getValue());
        }
        return out.toString();
    }

    /**
     * Why an index row of a game the APK lacks does not add that game, or null when it does: it must have the shape of the APK's rows (as many columns, so it
     * says everything the APK's rows say, its code column too), and its profile must have no code. A kit is data only: patches.py ships with an APK (D1);
     * a profile whose patch tables are data rows (patches.tsv, in the kit) is data only
     */
    static String addProblem(String row, int width) {
        String[] c = row.split("\t", -1);
        if (c.length <= CODE_COLUMN || c.length != width)
            return "its build kit index row is of another app build (" + c.length + " columns, this app's rows have " + width + ")";
        if (!c[CODE_COLUMN].isEmpty())
            return "its profile has code (patches.py), which comes only with an app update, never with a build kit";
        return null;
    }

    /**
     * Why an unsigned kit's own index row cannot add its game, beyond addProblem, or null: only signed data writes into a game's code, so the row fills none of
     * WRITES_COLUMNS and has no option with code words. The same rule as a patches.tsv (tablesProblem); a signed index row may have them
     */
    static String unsignedRowProblem(String row) {
        String[] c = row.split("\t", -1);
        for (int i = 0; i < WRITES_COLUMNS.length; i++)
            if (c.length > WRITES_COLUMNS[i] && !c[WRITES_COLUMNS[i]].isEmpty())   // not trimmed: the launcher passes even a space on (GameActivity)
                return "its index row has " + WRITES_KEYS[i] + " rows, which write into the game's code: only a signed kit may bring them";
        if (c.length > OPTIONS_COLUMN)
            for (String o : c[OPTIONS_COLUMN].split(";")) {
                String[] f = o.split("\\|", -1);
                if (f.length > 6 && !f[6].trim().isEmpty())   // trimmed, as Profile.parseOptions reads it
                    return "its index row has an option with code words (option_patch " + f[0].trim() + "): only a signed kit may bring them";
            }
        return null;
    }

    private static volatile Context app;   // the application, for index(): Profile has no Context

    /** The application context index() reads the fetched index with (NxApp, first in every process of the app) */
    public static void attach(Context c) { if (app == null && c != null) app = c.getApplicationContext(); }

    /**
     * A history's versions by title ID, newest first, or null when text is not one ("# build kit history", "format 1" on its first line). Its rows: version (title ID,
     * "-", version, date, app version) and that version's notes ({@link KitNotes#note}) below it. A row that is not well formed, or of a kind this app does not know,
     * is left out, the others stay
     */
    static Map<String, List<KitNotes.Version>> parseHistory(String text) {
        if (text == null) return null;
        String[] lines = text.split("\n");
        List<String> head = Arrays.asList(lines[0].split("\t"));
        if (!head.contains("# build kit history") || !head.contains("format 1")) return null;
        Map<String, List<KitNotes.Version>> out = new HashMap<>();
        for (String l : lines) {
            String[] c = l.split("\t", -1);
            if (c.length < 6 || !c[1].matches("[0-9A-F]{16}") || !KitNotes.VERSION.matcher(c[3]).matches()) continue;
            List<KitNotes.Version> game = out.computeIfAbsent(c[1], x -> new java.util.ArrayList<>());
            if (c[0].equals("version") && c[4].matches("\\d{4}-\\d{2}-\\d{2}")) game.add(new KitNotes.Version(c[3], c[4], c[5]));
            KitNotes.Note n = c[0].equals("note") ? KitNotes.note(c) : null;
            if (n != null) for (KitNotes.Version v : game) if (v.version.equals(n.version)) { v.notes.add(n); break; }
        }
        for (List<KitNotes.Version> game : out.values()) {
            game.removeIf(v -> v.notes.isEmpty());
            game.sort((x, y) -> KitNotes.compare(y.version, x.version));
        }
        return out;
    }

    /** The game's versions, newest first: those the releases' history has (fetched), else the APK's; empty when neither has the game */
    public static List<KitNotes.Version> history(Context c, String titleId) {
        Map<String, List<KitNotes.Version>> all = parseHistory(historyText(c));
        List<KitNotes.Version> out = all == null ? null : all.get(titleId);
        return out == null ? new java.util.ArrayList<>() : out;
    }

    /** The game's known issues, from the same history; empty when it has none */
    public static List<KitNotes.Note> known(Context c, String titleId) {
        String text = historyText(c);
        List<KitNotes.Note> out = new java.util.ArrayList<>();
        if (text != null) for (String l : text.split("\n")) {
            KitNotes.Note n = l.startsWith(KitNotes.KNOWN + "\t") ? KitNotes.known(l.split("\t", -1)) : null;
            if (n != null && n.titleId.equals(titleId)) out.add(n);
        }
        return out;
    }

    /** The history's text: the releases' (fetched) when it is one, else the APK's; null when neither is */
    private static String historyText(Context c) {
        File f = new File(dir(c), HISTORY);
        if (f.isFile()) {
            try {
                String t = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                if (parseHistory(t) != null) return t;
            } catch (IOException e) { /* the APK's */ }
        }
        try (InputStream in = c.getAssets().open(BAKED_HISTORY)) { String t = text(in); return parseHistory(t) != null ? t : null; } catch (IOException e) { return null; }
    }

    /** The version of the kit a pack was built with (its kit record), "" when it keeps none or the kit was a kit file that is not checked */
    public static String keptVersion(File pack) {
        File f = kept(pack, RECORD);
        if (f == null) return "";
        try {
            for (String l : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) if (l.startsWith("version\t")) return l.substring(8);
        } catch (IOException e) { return ""; }
        return "";
    }

    /**
     * This app version's manifest: the one fetched from the releases when it is for this version, else the APK's own. A game whose fetched kit needs a newer app
     * (later) keeps the APK's own row: this app never takes a kit its tools may not read
     */
    static Map<String, Kit> manifest(Context c) {
        Map<String, String> later = new HashMap<>();
        Map<String, Kit> m = fetched(c, later);
        if (m == null) return baked(c);
        if (!later.isEmpty()) {
            Map<String, Kit> own = baked(c);
            for (String g : later.keySet()) if (own.containsKey(g)) m.put(g, own.get(g));
        }
        return m;
    }

    /** The fetched manifest of this app version, null when there is none or it is not one; later gets the games it leaves out for a newer app (parse) */
    private static Map<String, Kit> fetched(Context c, Map<String, String> later) {
        File f = new File(dir(c), FETCHED);
        if (!f.isFile()) return null;
        try { return parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), BuildConfig.VERSION_NAME, later::put); } catch (IOException e) { return null; }
    }

    /** The app version the releases' newer kit of the game needs when this app is older, else null (the build log's line: manifest kept the one it has) */
    static String needsNewer(Context c, String titleId) {
        Map<String, String> later = new HashMap<>();
        return fetched(c, later) == null ? null : later.get(titleId);
    }

    static Map<String, Kit> baked(Context c) {
        try (InputStream in = c.getAssets().open(BAKED)) {
            Map<String, Kit> m = parse(text(in), BuildConfig.VERSION_NAME);
            return m != null ? m : new HashMap<>();
        } catch (IOException e) {
            return new HashMap<>();
        }
    }

    /**
     * the other programs of a multi-program application (the application's title ID + n, n 1-15: peanuts-docs/development/android/NUP.md, Programs)
     * that this app version has a build kit for. Their builds follow the game's own (PackService.nextProgram) in the packer's process, after the build that asked
     * for downloads, so BuildService.stepKit gets their kits with the game's (SONIC X SHADOW GENERATIONS: Sonic Generations, program 1, has a kit of its own)
     */
    static List<String> programs(Context c, String titleId) { return remote() ? programs(manifest(c), titleId) : new java.util.ArrayList<>(); }

    /** The title IDs of a manifest's kits of the application's other programs, n 1 to 15 in order (the pure part of programs(Context, String)) */
    static List<String> programs(Map<String, Kit> m, String titleId) {
        List<String> out = new java.util.ArrayList<>();
        if (m == null || titleId == null || !titleId.matches("[0-9A-Fa-f]{16}")) return out;
        long app = Long.parseUnsignedLong(titleId, 16) & ~0xFL;
        for (int n = 1; n < 16; n++) {
            String id = String.format(Locale.ROOT, "%016X", app | n);
            if (!id.equalsIgnoreCase(titleId) && m.containsKey(id)) out.add(id);
        }
        return out;
    }

    /**
     * The game's kit in the cache: an unsigned kit the player accepted (while Allow unsigned build kits is on), else a kit file that is not checked, else the
     * one its last build took (pinned), else the one the manifest names; null when it is not there (or in a bundled APK)
     */
    public static File kit(Context c, String titleId) {
        if (!remote()) return null;
        if (isUnsigned(c, titleId)) return unsigned(c, titleId);   // an unsigned kit the player accepted, only while Allow unsigned build kits is on
        File own = unchecked(c, titleId);
        if (own.isFile()) return own;
        Kit p = pinned(c, titleId);
        if (p != null && cached(c, p).isFile()) return cached(c, p);
        Kit k = manifest(c).get(titleId);
        File f = k == null ? null : cached(c, k);
        return f != null && f.isFile() ? f : null;
    }

    static File cached(Context c, Kit k) { return new File(dir(c), k.sha256 + ".zip"); }

    /**
     * The kit a game's build took (fetch), pinned in pin-&lt;title ID&gt;.tsv (a manifest of one row): the packer, the table readers and the pack's record use
     * that kit, whatever manifest a background check brings meanwhile. A pin of another app version counts for nothing (parse).
     */
    static void pin(Context c, Kit k) throws IOException {
        replace(new File(dir(c), "pin-" + k.titleId + ".tsv"), ("# build kits\tformat 1\tapp " + BuildConfig.VERSION_NAME + "\n" + k.titleId + "\t" + k.version + "\t" + k.file
                + "\t" + k.size + "\t" + k.sha256 + (k.build.isEmpty() ? "" : "\t" + k.build + "\t" + k.play) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    static Kit pinned(Context c, String titleId) {
        File f = new File(dir(c), "pin-" + titleId + ".tsv");
        if (!f.isFile()) return null;
        try {
            Map<String, Kit> m = parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), BuildConfig.VERSION_NAME);
            return m == null ? null : m.get(titleId);
        } catch (IOException e) { return null; }
    }

    /** The game's tables as a zip with games/&lt;title ID&gt;/ paths: its cached kit, or the APK's tools.zip in a bundled APK */
    public static InputStream tables(Context c, String titleId) throws IOException {
        if (!remote()) return c.getAssets().open("pack/tools.zip");
        File f = kit(c, titleId);
        if (f == null) throw new FileNotFoundException("no build kit for " + titleId + " on this phone");
        return new FileInputStream(f);
    }

    /**
     * Makes sure the game's kit is in the cache before a build (BuildService's first step): a newer manifest from the releases first (a fix; a short try, the
     * one in hand otherwise), then the kit when the cache lacks it. A failure stops the build before anything is written, as a {@link BuildListener.Failure}
     * with {@link BuildListener#NO_KIT} and words for the card.
     */
    public static File fetch(Context c, String titleId, String name, Progress p, Log log) throws IOException {
        if (!remote()) return null;
        if (isUnsigned(c, titleId)) {
            // checked again before every build: a kit accepted under older rules (an app before its patches.tsv rule) is not used, and nothing is deleted
            try { unsignedInfo(c, unsigned(c, titleId), "", BuildConfig.NX_PROFILES); }
            catch (IOException | RuntimeException e) {
                log.line("build kit: the unsigned kit of this game is not used: " + e.getMessage());
                throw new BuildListener.Failure("The unsigned build kit of " + name + " cannot be used any more: " + e.getMessage() + ". Remove unsigned kits or turn "
                        + "Allow unsigned build kits off in Settings › App › Build kits, then build it again.", BuildListener.OTHER);
            }
            log.line(UNSIGNED_LOG + unsignedWhat(c, titleId));
            return unsigned(c, titleId);
        }
        if (unsigned(c, titleId).isFile()) log.line("build kit: an unsigned kit file of this game is on this phone, but Allow unsigned build kits is off: not used");
        if (unchecked(c, titleId).isFile()) { log.line("build kit: a kit file that is not checked (no code, the app's own game.tsv), picked on this phone"); return unchecked(c, titleId); }
        boolean reached = refresh(c, log);
        Kit k = manifest(c).get(titleId);
        String newer = needsNewer(c, titleId);
        if (newer != null) log.line("build kit: the releases' newer kit of this game needs app " + newer + " or newer; this app keeps the one it has" + (k == null ? "" : " (" + k.version + ")"));
        if (k == null) throw new BuildListener.Failure("This app version has no build kit for " + name + ". Update the app, then build it again.", BuildListener.OTHER);
        File f = cached(c, k);
        if (f.isFile() && matches(f, k.sha256)) { log.line("build kit: " + k.file + " (" + k.version + ") in the cache, checked"); pin(c, k); return f; }
        if (f.isFile()) { log.line("build kit: " + k.file + " in the cache does not match its SHA-256: downloading it again"); f.delete(); }
        FELL_BACK.remove(titleId);
        Kit before = pinned(c, titleId);   // the kit the game's last build took: when a newer one (a fix) cannot be downloaded now, the build takes that one
        boolean beforeHere = before != null && !before.sha256.equals(k.sha256) && cached(c, before).isFile() && matches(cached(c, before), before.sha256);
        if (!reached) {   // say so now, not after a download's own timeout
            if (beforeHere) return olderKit(c, before, log, allowed(c) ? "there is no internet" : "downloads are not allowed");
            if (!allowed(c))
                throw new BuildListener.Failure("Building " + name + " needs its build kit (" + BuildLogBundle.size(k.size) + ") from Peanuts Native's releases on GitHub. "
                        + "Nothing is downloaded until you allow it, so nothing was started. Tap Allow build kit downloads, or use a kit file.", BuildListener.NO_KIT);
            throw new BuildListener.Failure("Building " + name + " needs its build kit (" + BuildLogBundle.size(k.size) + ") once. There is no internet now, so nothing was started. "
                    + "Connect and tap Try again, or use a kit file.", BuildListener.NO_KIT);
        }
        log.line("build kit: downloading " + k.file + ", " + k.size + " bytes");
        try {
            try { download(c, k, p); }
            catch (Mismatch e) { log.line("build kit: " + e.getMessage() + ", downloading it once more"); download(c, k, p); }
        } catch (Mismatch e) {
            log.line("build kit: " + e.getMessage());
            if (beforeHere) return olderKit(c, before, log, "it did not match its checksum");
            throw new BuildListener.Failure("The build kit for " + name + " did not match its checksum, so it was not used. Nothing was changed. Try again later.", BuildListener.NO_KIT);
        } catch (Busy e) {
            log.line("build kit: " + e.getMessage());
            if (beforeHere) return olderKit(c, before, log, "GitHub is busy");
            throw new BuildListener.Failure("GitHub is busy, so the build kit was not downloaded. Nothing was changed. Try again in a few minutes.", BuildListener.NO_KIT);
        } catch (IOException e) {
            log.line("build kit: " + e);
            if (beforeHere) return olderKit(c, before, log, offline(e) ? "there is no internet" : "it could not be downloaded");
            throw new BuildListener.Failure("Building " + name + " needs its build kit (" + BuildLogBundle.size(k.size) + ") once. "
                    + (offline(e) ? "There is no internet now" : "It could not be downloaded") + ", so nothing was started. Connect and tap Try again, or use a kit file.", BuildListener.NO_KIT);
        }
        log.line("build kit: " + k.file + " checked (SHA-256 " + k.sha256 + ")");
        pin(c, k);
        return f;
    }

    /** Games whose last fetch took the previous kit because the newer one could not be downloaded (fellBack: the build card says so) */
    private static final java.util.Set<String> FELL_BACK = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static File olderKit(Context c, Kit before, Log log, String why) {
        log.line("build kit: the newer kit was not downloaded (" + why + "): building with the previous one, " + before.file + " (" + before.version + ")");
        FELL_BACK.add(before.titleId);
        return cached(c, before);   // stays pinned: the pack records the kit it was built with, so the cover still offers the newer one
    }

    /** Whether the game's last fetch took its previous kit (the newer one could not be downloaded) */
    public static boolean fellBack(String titleId) { return FELL_BACK.contains(titleId); }

    /** What the build card adds about the kit a build took: a kit file that is not checked, or the previous kit because the newer one was not downloaded */
    public static String builtWith(Context c, String titleId) {
        return (isUnsigned(c, titleId) ? " Built with an unsigned build kit." : isUnchecked(c, titleId) ? " Built with a build kit that is not checked." : "")
                + (fellBack(titleId) ? " Built with the previous build kit. The newer one could not be downloaded." : "");
    }

    /** After an app update: the kits no manifest of this version names go (packs keep what they play with, and a rebuild takes this version's kit) */
    static int prune(Context c) {
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (Map<String, Kit> m : Arrays.asList(manifest(c), baked(c))) for (Kit k : m.values()) keep.add(k.sha256 + ".zip");
        File[] pins = dir(c).listFiles((d, n) -> n.startsWith("pin-") && n.endsWith(".tsv"));
        if (pins != null) for (File f : pins) {   // a build's kit stays while its pin is of this app version (pinned: another version's counts for nothing)
            Kit p = pinned(c, f.getName().substring(4, f.getName().length() - 4));
            if (p != null) keep.add(p.sha256 + ".zip"); else f.delete();
        }
        File[] l = dir(c).listFiles((d, n) -> n.matches("[0-9a-f]{64}\\.zip") && !keep.contains(n));
        int n = 0;
        if (l != null) for (File f : l) if (f.delete()) n++;
        // and part files a download or write left when its process ended mid-way (an hour old: never one that is being written)
        long old = System.currentTimeMillis() - 3600_000L;
        File[] parts = dir(c).listFiles((d, name) -> name.startsWith("part-") && name.endsWith(".part") || name.startsWith(PENDING) && name.endsWith(".zip"));   // and unsigned kits never answered
        if (parts != null) for (File f : parts) if (f.lastModified() < old) f.delete();
        return n;
    }

    /** The game's kit in the cache, downloaded when it is not (no build words: KitsAhead's fixes); false when the manifest has none for it */
    static boolean ensure(Context c, String titleId, Log log) throws IOException {
        Kit k = manifest(c).get(titleId);
        if (k == null) return false;
        bring(c, titleId, log);
        pin(c, k);   // a fix of the play files: the pack's play files come from this kit now (keep)
        return true;
    }

    /** The manifest's kit of the game into the cache, not pinned (fix reads a newer kit's keys from it); false when it is there already or the manifest has none */
    static boolean bring(Context c, String titleId, Log log) throws IOException {
        Kit k = manifest(c).get(titleId);
        if (k == null || cached(c, k).isFile()) return false;
        download(c, k, null);
        log.line("build kits: " + k.file + " downloaded");
        return true;
    }

    /**
     * Kits ready ahead (KitsAhead): this version's newest manifest, then each listed game's kit the cache lacks; one that fails waits for the next check. t: where
     * it is, and why it ended
     */
    static void ahead(Context c, java.util.Collection<String> titleIds, Log log) { ahead(c, titleIds, log, new Tally()); }   // Build all (BuildService), as before

    static void ahead(Context c, java.util.Collection<String> titleIds, Log log, Tally t) {
        if (!allowed(c) || !remote()) { t.end(Tally.End.OFF); return; }
        if (!refresh(c, log)) { log.line("build kits ahead: no internet: the next check"); t.end(Tally.End.OFFLINE); return; }
        Map<String, Kit> m = manifest(c);
        t.plan(status(c, titleIds));
        int got = 0, failed = 0;
        Tally.End end = null;
        for (String id : titleIds) {
            Kit k = m.get(id);
            if (k == null || cached(c, k).isFile()) continue;
            end = t.stop || Thread.currentThread().isInterrupted() ? Tally.End.STOPPED : !allowed(c) ? Tally.End.OFF : !t.network() ? Tally.End.METERED : null;
            if (end != null) break;
            t.now = id;
            t.at(0, k.size);
            try { download(c, k, t); got++; t.got(k.size); }
            catch (IOException e) {
                if (t.stop) { end = Tally.End.STOPPED; break; }   // its part file went with it (download)
                failed++;
                t.missed();
                log.line("build kits ahead: " + k.file + ": " + e.getMessage());
                if (offline(e)) { end = Tally.End.OFFLINE; break; }   // the network went: the others wait for the next check, not a timeout each
            }
        }
        log.line("build kits ahead: " + got + " downloaded" + (failed > 0 ? ", " + failed + " not now" : "") + (end != null ? ", " + end : ""));
        t.end(end != null ? end : failed > 0 ? Tally.End.FAILED : Tally.End.ALL);
    }

    /** How many of these games' kits are on the phone, of how many the manifest has, and the bytes of each part: {have, of, haveBytes, ofBytes} */
    public static long[] status(Context c, java.util.Collection<String> titleIds) {
        Map<String, Kit> m = manifest(c);
        long[] s = new long[4];
        for (String id : titleIds) {
            Kit k = m.get(id);
            if (k == null) continue;
            s[1]++; s[3] += k.size;
            if (cached(c, k).isFile()) { s[0]++; s[2] += k.size; }
        }
        return s;
    }

    /** Every game of this version's manifest */
    public static java.util.Set<String> all(Context c) { return manifest(c).keySet(); }

    /**
     * Fetches this version's manifest from the releases (a fix replaces it there), the history and the index, and keeps each one the releases' key signed
     * (signed) that is well formed and for this app version; the one in hand otherwise. False when nothing could be reached: downloads are not allowed
     * (allowed), or there is no internet (no address, no connection, a timeout), so a download would fail too
     */
    static boolean refresh(Context c, Log log) {
        if (!remote()) return false;
        if (!allowed(c)) { log.line("build kits: downloads are not allowed (Settings › App › Build kits): nothing fetched"); return false; }
        try {
            byte[] b = fetchSigned("kits-" + BuildConfig.VERSION_NAME + ".tsv", 1 << 20);
            if (parse(new String(b, StandardCharsets.UTF_8), BuildConfig.VERSION_NAME) == null) log.line("build kits: the releases' manifest is not one for " + BuildConfig.VERSION_NAME + ": kept the one in hand");
            else replace(new File(dir(c), FETCHED), b);
        } catch (IOException e) {
            log.line("build kits: manifest not fetched (" + e.getMessage() + "): the one in hand");
            if (offline(e)) return false;
        }
        // and the games' build kit history beside it (What's new): one file for every game, the same for everyone
        try {
            byte[] b = fetchSigned("kits-history.tsv", 4 << 20);
            if (parseHistory(new String(b, StandardCharsets.UTF_8)) == null) log.line("build kits: the releases' history is not one: kept the one in hand");
            else replace(new File(dir(c), HISTORY), b);
        } catch (IOException e) {
            log.line("build kits: history not fetched (" + e.getMessage() + ")");
        }
        // and this version's game index (a fix that adds a game version: Profile.all from the next start)
        try {
            byte[] b = fetchSigned("kits-index-" + BuildConfig.VERSION_NAME + ".tsv", 4 << 20);
            String text = new String(b, StandardCharsets.UTF_8);
            if (!text.startsWith("# build kit index") || !Arrays.asList(text.split("\n")[0].split("\t")).contains("app " + BuildConfig.VERSION_NAME))
                log.line("build kits: the releases' index is not one for " + BuildConfig.VERSION_NAME + ": kept the one in hand");
            else {
                replace(new File(dir(c), INDEX), b);
                overlay(BuildConfig.NX_PROFILES, text, BuildConfig.VERSION_NAME, (id, why) -> log.line("build kits: the index does not add " + id + ": " + why));   // and why (it counts from the next start)
            }
        } catch (IOException e) {
            log.line("build kits: index not fetched (" + e.getMessage() + ")");
        }
        return true;
    }

    /** A file of the kits release and its signature beside it (name.sig): its bytes when the releases' key signed them, an IOException otherwise */
    static byte[] fetchSigned(String name, int max) throws IOException {
        byte[] b = get(name, max), sig = get(name + ".sig", 1 << 10);
        if (!signed(b, sig, BuildConfig.NX_KITS_KEY)) throw new IOException(name + " is not signed with the releases' key");
        return b;
    }

    /** A file of the kits release of this many bytes; its checksum is the caller's to check (ModKits.take) */
    static byte[] fetch(String name, int size) throws IOException {
        HttpsURLConnection conn = open(BASE + name, CONNECT_MS, READ_MS, false);
        try (InputStream in = conn.getInputStream()) {
            byte[] b = readAll(in, size);
            if (b == null) throw new IOException(name + " is larger than its list says");
            return b;
        } finally { conn.disconnect(); }
    }

    private static byte[] get(String name, int max) throws IOException {
        HttpsURLConnection conn = open(BASE + name + "?t=" + System.currentTimeMillis(), MANIFEST_MS, MANIFEST_MS, true);   // its own cache key each time: never an old copy from a cache on the way
        try (InputStream in = conn.getInputStream()) {
            byte[] b = readAll(in, max);
            if (b == null) throw new IOException(name + " is larger than " + max + " bytes");
            return b;
        } finally { conn.disconnect(); }
    }

    /**
     * Whether key signed text: the releases' public key (X.509, base64: BuildConfig.NX_KITS_KEY, from kits/signing-key.pub), ECDSA P-256 over
     * SHA-256, the signature in DER as openssl writes it (kits.py sign). No key, no signature: false
     */
    static boolean signed(byte[] text, byte[] sig, String key) {
        if (text == null || sig == null || key == null || key.isEmpty()) return false;
        try {
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(java.util.Base64.getDecoder().decode(key))));
            s.update(text);
            return s.verify(sig);
        } catch (GeneralSecurityException | IllegalArgumentException e) { return false; }
    }

    private static final class Mismatch extends IOException { Mismatch(String m) { super(m); } }
    private static final class Busy extends IOException { Busy(String m) { super(m); } }

    private static void download(Context c, Kit k, Progress p) throws IOException {
        if (!allowed(c)) throw new IOException("downloads of build kits are not allowed");
        File part = partOf(dir(c), k.sha256);   // its own: a build and the kits-ahead job may download the same kit at once
        HttpsURLConnection conn = open(BASE + k.file, CONNECT_MS, READ_MS, false);
        try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(part)) {
            String sha = copy(in, out, k.size, p);
            if (!sha.equals(k.sha256)) throw new Mismatch(k.file + " has SHA-256 " + sha + ", the manifest says " + k.sha256);
        } catch (IOException e) {
            part.delete();
            throw e;
        } finally {
            conn.disconnect();
        }
        Files.move(part.toPath(), cached(c, k).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** An https GET on the kits' hosts only; 403 and 429 are GitHub's rate limits */
    private static HttpsURLConnection open(String url, int connectMs, int readMs, boolean fresh) throws IOException {
        HttpsURLConnection conn = (HttpsURLConnection) new URL(url).openConnection();
        conn.setRequestProperty("User-Agent", "PeanutsNative-kits");
        if (fresh) { conn.setRequestProperty("Cache-Control", "no-cache"); conn.setUseCaches(false); }
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setInstanceFollowRedirects(true);   // https to https only
        int code = conn.getResponseCode();
        String host = conn.getURL().getHost().toLowerCase(Locale.ROOT);
        if (!HOSTS.contains(host)) { conn.disconnect(); throw new IOException("a download from " + host + ", not the releases"); }
        if (code == 403 || code == 429) { conn.disconnect(); throw new Busy("GitHub answered HTTP " + code); }
        if (code != 200) { conn.disconnect(); throw new IOException("GitHub answered HTTP " + code); }
        return conn;
    }

    private static boolean offline(IOException e) {
        for (Throwable t = e; t != null; t = t.getCause())
            if (t instanceof UnknownHostException || t instanceof ConnectException || t instanceof SocketTimeoutException) return true;
        return false;
    }

    /** Copies at most size bytes (more is an error) and returns their SHA-256 */
    static String copy(InputStream in, OutputStream out, long size, Progress p) throws IOException {
        MessageDigest md;
        try { md = MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IOException("no SHA-256", e); }
        byte[] b = new byte[1 << 16];
        long n = 0, shown = 0;
        for (int k; (k = in.read(b)) > 0; ) {
            if (p != null && p.stopped()) throw new IOException("stopped");
            if ((n += k) > size) throw new Mismatch("more bytes than the manifest's " + size);
            out.write(b, 0, k);
            md.update(b, 0, k);
            if (p != null && n - shown >= (64 << 10)) { shown = n; p.at(n, size); }
        }
        if (p != null) p.at(n, size);
        StringBuilder h = new StringBuilder();
        for (byte x : md.digest()) h.append(String.format(Locale.ROOT, "%02x", x));
        return h.toString();
    }

    /** A kit file the player picked that no manifest names, taken because it holds no code (importFile): builds of the game use it until it is removed */
    static File unchecked(Context c, String titleId) { return new File(dir(c), "unchecked-" + titleId + ".zip"); }

    public static boolean isUnchecked(Context c, String titleId) { return remote() && unchecked(c, titleId).isFile(); }

    public static int uncheckedCount(Context c) {
        File[] l = dir(c).listFiles((d, n) -> n.startsWith("unchecked-") && n.endsWith(".zip"));
        return l == null ? 0 : l.length;
    }

    /** Stops using every kit file that is not checked; the next builds take the releases' kits */
    public static int removeUnchecked(Context c) {
        File[] l = dir(c).listFiles((d, n) -> n.startsWith("unchecked-") && n.endsWith(".zip"));
        int n = 0;
        if (l != null) for (File f : l) if (f.delete()) n++;
        return n;
    }

    /** What importFile took: the game, and whether a trusted manifest named the file */
    public static final class Taken {
        public final String titleId; public final boolean checked;
        public final ModKits.Kit mod;   // the mod kit it is; null: a build kit
        public final boolean unsigned;   // an unsigned kit the player said yes to (now or before, by its SHA-256): builds of the game use it
        public final Unsigned ask;   // an unsigned kit not used yet: the player is asked first (accept, decline); null otherwise
        Taken(String titleId, boolean checked) { this(titleId, checked, null); }
        Taken(String titleId, boolean checked, ModKits.Kit mod) { this(titleId, checked, mod, false, null); }
        Taken(String titleId, boolean checked, ModKits.Kit mod, boolean unsigned, Unsigned ask) { this.titleId = titleId; this.checked = checked; this.mod = mod; this.unsigned = unsigned; this.ask = ask; }
    }

    /**
     * Use a kit file: taken as checked when its SHA-256 is one the app trusts (the APK's manifest or the last one fetched over https). A file no manifest
     * names is taken only when it holds no code and changes nothing but the game's tables (uncheckedProblem): a kit could carry a patches.py, which the packer
     * would run in the app's own process, a patches.tsv, whose rows the rewriter writes into the game's code, and game.tsv, whose rows become the game's environment.
     */
    public static Taken importFile(Context c, InputStream in) throws IOException {
        return importFile(c, in, null);
    }

    /** apkFiles: the APK's own game.tsv and profiles files of a game, by kit path (null: read them from the APK) */
    static Taken importFile(Context c, InputStream in, java.util.function.Function<String, Map<String, byte[]>> apkFiles) throws IOException {
        return importFile(c, in, apkFiles, BuildConfig.NX_PROFILES);
    }

    /** apkTable: the APK's game table (BuildConfig.NX_PROFILES), whose rows' shape an unsigned kit's index row must have to add a game */
    static Taken importFile(Context c, InputStream in, java.util.function.Function<String, Map<String, byte[]>> apkFiles, String apkTable) throws IOException {
        File part = partOf(dir(c), "import");
        String sha;
        try (OutputStream out = new FileOutputStream(part)) { sha = copy(in, out, MAX_KIT, null); }
        catch (IOException e) { part.delete(); throw new IOException("This file is not a kit this app knows, so it was not used.", e); }
        ModKits.Kit mod;
        try { mod = part.length() > ModKits.MAX_KIT ? null : ModKits.importBytes(c, Files.readAllBytes(part.toPath())); }
        catch (IOException e) { part.delete(); throw e; }
        if (mod != null) { part.delete(); return new Taken(mod.titleId, true, mod); }
        if (!remote()) { part.delete(); throw new IOException("This file is not a mod kit this app knows, so it was not used. Download it from the Peanuts Native releases page, or connect once so the app can check newer kits."); }
        Kit match = null;
        for (Map<String, Kit> m : Arrays.asList(manifest(c), baked(c)))
            for (Kit k : m.values()) if (k.sha256.equals(sha) && match == null) match = k;
        if (match != null) {
            Files.move(part.toPath(), cached(c, match).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            unchecked(c, match.titleId).delete();   // a checked kit of the game: the releases' kits again
            if (unsignedAllowed(c)) unsigned(c, match.titleId).delete();   // (an unsigned one in use too: the player picked the checked file of the game)
            return new Taken(match.titleId, true);
        }
        if (unsignedAllowed(c)) return importUnsigned(c, part, sha, apkTable);   // the byte for byte rule below holds only while the switch is off
        String[] id = new String[1];
        String problem;
        try { problem = uncheckedProblem(c, part, id, apkFiles); }
        catch (IOException | IllegalArgumentException e) { problem = "it is not a build kit"; }   // IllegalArgumentException: an entry name that is not UTF-8 (ZipInputStream)
        if (problem != null) {
            part.delete();
            throw new IOException("This file does not match a build kit this app knows, so it was not used: " + problem + ". Download the kit from the Peanuts Native "
                    + "releases page, or connect once so the app can check newer kits.");
        }
        Files.move(part.toPath(), unchecked(c, id[0]).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return new Taken(id[0], false);
    }

    /**
     * Why a kit file no manifest names cannot be used, or null: it must be a kit of a game this app version has (kit.tsv's format 1 and title ID), hold
     * only that game's folder and play files, no Python at all, and the app's own game.tsv, patches.tsv and play files byte for byte; only the other tables
     * (shaders and the like) may differ
     */
    static String uncheckedProblem(Context c, File f, String[] titleId, java.util.function.Function<String, Map<String, byte[]>> apkFiles) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(f))) {
            // a kit file no manifest names may be a zip bomb: its unpacked bytes are counted, not trusted, and only the files compared below are held
            long left = MAX_UNPACKED;
            byte[] b = new byte[1 << 16];
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (n.equals("kit.tsv") || n.endsWith("/game.tsv") || n.endsWith("/patches.tsv") || n.startsWith("profiles/")) {
                    byte[] data = readAll(z, Math.min(left, MAX_HELD));
                    if (data == null) return "its " + n.substring(n.lastIndexOf('/') + 1) + " is too large";
                    left -= data.length;
                    files.put(n, data);
                } else {   // a table: only its name counts here
                    for (int k; (k = z.read(b)) > 0; ) if ((left -= k) < 0) return "it unpacks to more than " + (MAX_UNPACKED >> 20) + " MB";
                    files.put(n, new byte[0]);
                }
            }
        }
        byte[] tsv = files.get("kit.tsv");
        if (tsv == null) return "it is not a build kit";
        Map<String, String> head = new HashMap<>();
        for (String l : new String(tsv, StandardCharsets.UTF_8).split("\n")) { int t = l.indexOf('\t'); if (t > 0 && !l.startsWith("file\t")) head.put(l.substring(0, t), l.substring(t + 1)); }
        String id = head.getOrDefault("title_id", "");
        if (!"1".equals(head.get("format")) || !id.matches("[0-9A-F]{16}")) return "it is not a build kit of a format this app knows";
        if (!manifest(c).containsKey(id) && !baked(c).containsKey(id)) return "this app version has no game " + id;
        String dirPrefix = KIT_GAMES + id + "/", playPrefix = "profiles/" + id + ".";
        for (String n : files.keySet()) {
            if (n.endsWith(".py") || n.endsWith(".pyc")) return "it holds code (" + n + ")";   // compiled code too, as an unsigned kit (unsignedInfo)
            if (!n.equals("kit.tsv") && !n.startsWith(dirPrefix) && !n.startsWith(playPrefix)) return "it holds a file of another game (" + n + ")";
            if (n.contains("..")) return "it holds a file outside its folder (" + n + ")";
        }
        Map<String, byte[]> own = apkFiles != null ? apkFiles.apply(id) : apkFiles(c, id);
        // its patch tables (patches.tsv) must be the app's own too (tablesProblem). A remote tools.zip has no patches.tsv; the APK carries its SHA-256 (apkFiles)
        byte[] wantTables = own.get(tablesKey(id));
        String tablesWhy = tablesProblem(files.get(dirPrefix + "patches.tsv"), wantTables == null ? "" : new String(wantTables, StandardCharsets.UTF_8));
        if (tablesWhy != null) return tablesWhy;
        for (Map.Entry<String, byte[]> e : own.entrySet()) {
            if (e.getKey().equals(tablesKey(id))) continue;
            boolean play = e.getKey().startsWith(playPrefix);   // a play file the kit leaves out: the APK's is played (keep)
            if (!(play && !files.containsKey(e.getKey())) && !Arrays.equals(e.getValue(), files.get(e.getKey())))
                return "its " + e.getKey().substring(e.getKey().lastIndexOf('/') + 1) + " is not the app's own";
        }
        for (String n : files.keySet()) if (n.startsWith(playPrefix) && !own.containsKey(n)) return "it adds " + n.substring(n.lastIndexOf('/') + 1);
        titleId[0] = id;
        return null;
    }

    // ---- Unsigned build kits (BUILD-KITS.md, "Unsigned kits"): off by default; with Allow unsigned build kits on, a kit file no signed manifest names is
    // used after the player's yes to that exact file (its SHA-256). Still data only: no code, the game's own files only, the app's own patches.tsv, game.tsv
    // read by the packer's strict reader at build time, so a bad row stops that game's build and nothing else. Neither the switch nor the yes has a way in from the
    // control interface (dev.peanuts.ctl): only Settings › App › Build kits and the dialog of Use a kit file… set them.

    static final String UNSIGNED_ALLOWED = "unsigned-allowed", UNSIGNED_YES = "unsigned-yes.tsv", PENDING = "pending-", UNSIGNED_ROW = "unsigned";
    /** The build log's line for a build with an unsigned kit (fetch): the mark that tells an issue from such a build apart */
    static final String UNSIGNED_LOG = "build kit: UNSIGNED kit file, accepted by the player, not checked by the project: ";
    /** The longest version or source a kit.tsv may give an unsigned kit (shown in the question): longer is cut */
    static final int MAX_FIELD = 80;

    /** Whether Allow unsigned build kits is on (Settings › App › Build kits); off by default, and always off in a bundled APK */
    public static boolean unsignedAllowed(Context c) { return remote() && new File(dir(c), UNSIGNED_ALLOWED).isFile(); }

    /**
     * Turns Allow unsigned build kits on or off; whether it is on now. Only the Settings switch calls it. Off: unsigned kits stay on the phone, unused: a known
     * game builds with its signed kit again, a game one added is not listed from the next start (notAdded says why), a pack built with one shows it needs a signed kit
     */
    public static boolean allowUnsigned(Context c, boolean on) {
        File f = new File(dir(c), UNSIGNED_ALLOWED);
        try { if (on) replace(f, new byte[0]); else Files.deleteIfExists(f.toPath()); }
        catch (IOException e) { /* the answer below says what holds */ }
        return unsignedAllowed(c);
    }

    static File unsigned(Context c, String titleId) { return new File(dir(c), "unsigned-" + titleId + ".zip"); }

    static File pending(Context c, String sha) { return new File(dir(c), PENDING + sha + ".zip"); }

    /** Whether builds of the game use an unsigned kit the player accepted: the switch is on and the kit is on the phone */
    public static boolean isUnsigned(Context c, String titleId) { return unsignedAllowed(c) && titleId != null && unsigned(c, titleId).isFile(); }

    /** The games an unsigned kit on the phone is for, used or not (the switch), sorted */
    public static List<String> unsignedGames(Context c) {
        List<String> out = new java.util.ArrayList<>();
        File[] l = remote() ? dir(c).listFiles((d, n) -> n.matches("unsigned-[0-9A-F]{16}\\.zip")) : null;
        if (l != null) for (File f : l) out.add(f.getName().substring(9, 25));
        java.util.Collections.sort(out);
        return out;
    }

    /** Removes every unsigned kit (the player's Remove unsigned kits); the yes stays with each file's SHA-256, so the same file is not asked about again */
    public static int removeUnsigned(Context c) {
        int n = 0;
        for (String id : unsignedGames(c)) if (unsigned(c, id).delete()) n++;
        return n;
    }

    /** What the player is asked about before an unsigned kit is used: the file's SHA-256, the game, kit.tsv's version and source ("" when it has none) */
    public static final class Unsigned {
        public final String sha256, titleId, name, version, source;
        public final boolean adds;   // a game this app does not list, which the kit's own index row adds
        Unsigned(String sha256, String titleId, String name, String version, String source, boolean adds) {
            this.sha256 = sha256; this.titleId = titleId; this.name = name; this.version = version; this.source = source; this.adds = adds;
        }
    }

    /** A kit file no manifest names, with the switch on: refused with its reason, used when the player said yes to this file before, else kept aside and asked */
    static Taken importUnsigned(Context c, File part, String sha, String apkTable) throws IOException {
        Unsigned u;
        try { u = unsignedInfo(c, part, sha, apkTable); }
        catch (IOException | IllegalArgumentException e) {
            part.delete();
            throw new IOException("This unsigned build kit was not used: " + (e instanceof Refused ? e.getMessage() : "it is not a build kit") + ". Nothing was changed.");
        }
        if (said(c, sha)) { take(c, part, u.titleId); return new Taken(u.titleId, false, null, true, null); }
        Files.move(part.toPath(), pending(c, sha).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return new Taken(u.titleId, false, null, false, u);
    }

    /**
     * The player's yes in the question about an unsigned kit (KitImportUi): this file (by its SHA-256) is remembered and builds of its game use it. Checked again
     * first: the switch must be on and the kept file must be the one asked about
     */
    public static Taken acceptUnsigned(Context c, String sha) throws IOException { return acceptUnsigned(c, sha, BuildConfig.NX_PROFILES); }

    static Taken acceptUnsigned(Context c, String sha, String apkTable) throws IOException {
        File f = sha == null || !sha.matches("[0-9a-f]{64}") ? null : pending(c, sha);
        if (f == null || !f.isFile()) throw new IOException("This unsigned build kit is no longer here. Pick the file again.");
        if (!unsignedAllowed(c)) { f.delete(); throw new IOException("Allow unsigned build kits is off, so the kit was not used."); }
        if (!matches(f, sha)) { f.delete(); throw new IOException("This unsigned build kit changed since you were asked, so it was not used."); }
        Unsigned u;
        try { u = unsignedInfo(c, f, sha, apkTable); }
        catch (IOException | IllegalArgumentException e) { f.delete(); throw new IOException("This unsigned build kit was not used: " + e.getMessage() + "."); }
        String list = said(c, sha) ? null : readText(new File(dir(c), UNSIGNED_YES));
        if (list != null) replace(new File(dir(c), UNSIGNED_YES), ((list.isEmpty() ? "# unsigned build kits the player said yes to: SHA-256, title ID\n" : list) + sha + "\t" + u.titleId + "\n").getBytes(StandardCharsets.UTF_8));
        take(c, f, u.titleId);
        return new Taken(u.titleId, false, null, true, null);
    }

    /** The player's no: the kit file goes, nothing else changes */
    public static void declineUnsigned(Context c, String sha) { if (sha != null && sha.matches("[0-9a-f]{64}")) pending(c, sha).delete(); }

    /** Whether the player said yes to the kit file with this SHA-256 before */
    static boolean said(Context c, String sha) {
        String list = readText(new File(dir(c), UNSIGNED_YES));
        for (String l : list.split("\n")) if (l.startsWith(sha + "\t")) return true;
        return false;
    }

    private static void take(Context c, File f, String titleId) throws IOException {
        Files.move(f.toPath(), unsigned(c, titleId).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        unchecked(c, titleId).delete();   // one kit file of the player's a game: the newest
    }

    private static String readText(File f) {
        try { return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : ""; } catch (IOException e) { return ""; }
    }

    /** A reason an unsigned kit is refused, said to the player as it is */
    static final class Refused extends IOException { Refused(String m) { super(m); } }

    /**
     * What an unsigned kit is, or Refused with why it cannot be used: a format 1 kit.tsv of one game, that game's folder and play files only, no code at all,
     * a game.tsv that is UTF-8 with well formed keys and of this game, the app's own patches.tsv byte for byte or none when the app's profile has none
     * (tablesProblem: its rows are written into the game's code), each file at most MAX_HELD and the whole at most MAX_UNPACKED (a zip bomb). A game this app does not list needs the kit's own index row
     * (kit.tsv "index", the NX_PROFILES row of the game) with the shape of the APK's rows and no code: the rule of a signed index (addProblem), and none of
     * the columns the host writes into the game's code (unsignedRowProblem)
     */
    static Unsigned unsignedInfo(Context c, File f, String sha, String apkTable) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(f))) {
            long left = MAX_UNPACKED;
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (n.endsWith(".py") || n.endsWith(".pyc")) throw new Refused("it holds code (" + n + "). An unsigned kit may hold only data: code comes only with an app update");
                if (files.containsKey(n)) throw new Refused("it holds " + n + " twice");
                byte[] data = readAll(z, Math.min(left, MAX_HELD));
                if (data == null) throw new Refused("its " + n.substring(n.lastIndexOf('/') + 1) + " is too large, or it unpacks to more than " + (MAX_UNPACKED >> 20) + " MB");
                left -= data.length;
                files.put(n, data);
            }
        }
        byte[] tsv = files.get("kit.tsv");
        if (tsv == null) throw new Refused("it is not a build kit");
        Map<String, String> head = new HashMap<>();
        for (String l : new String(tsv, StandardCharsets.UTF_8).split("\n")) { int t = l.indexOf('\t'); if (t > 0 && !l.startsWith("file\t")) head.putIfAbsent(l.substring(0, t), l.substring(t + 1)); }
        String id = head.getOrDefault("title_id", "");
        if (!"1".equals(head.get("format")) || !id.matches("[0-9A-F]{16}")) throw new Refused("it is not a build kit of a format this app knows");
        String dirPrefix = KIT_GAMES + id + "/", playPrefix = "profiles/" + id + ".";
        java.util.Set<String> play = new java.util.HashSet<>(Arrays.asList(playPrefix + "profile.bin", playPrefix + "seed", playPrefix + "programs"));
        for (String n : files.keySet()) {
            if (n.contains("..") || n.startsWith("/") || n.contains("\\")) throw new Refused("it holds a file outside its folder (" + n + ")");
            if (!n.equals("kit.tsv") && !n.startsWith(dirPrefix) && !play.contains(n)) throw new Refused("it holds a file that is not its game's (" + n + ")");
        }
        byte[] game = files.get(dirPrefix + "game.tsv");
        if (game == null) throw new Refused("it holds no game.tsv of " + id);
        String gameText = strictText(game, "game.tsv");
        String name = "";
        int n = 0;
        for (String l : gameText.split("\n", -1)) {
            n++;
            String line = l.endsWith("\r") ? l.substring(0, l.length() - 1) : l;
            if (line.trim().isEmpty() || line.trim().startsWith("#")) continue;
            String key = line.split("\t", -1)[0].trim();
            if (!key.matches("[a-z][a-z0-9_]*")) throw new Refused("its game.tsv has a row that is not a key and its values (line " + n + ")");
            String value = line.indexOf('\t') < 0 ? "" : line.substring(line.indexOf('\t') + 1).trim();
            if ((key.equals("title_id") || key.equals("program_id")) && !value.equals(id)) throw new Refused("its game.tsv is of another game (" + key + " " + value + ")");
            if (key.equals("name") && name.isEmpty()) name = value;
        }
        byte[] tables = files.get(dirPrefix + "patches.tsv");
        if (tables != null) strictText(tables, "patches.tsv");
        String tablesWhy = tablesProblem(tables, ownTables(c, id));   // the rule of a kit file not checked: the player's yes never covers code
        if (tablesWhy != null) throw new Refused(tablesWhy);
        boolean adds = !knows(c, id, apkTable);
        if (adds) {
            String row = head.get("index");
            if (row == null) throw new Refused("this app version has no game " + id + ", and the kit has no index row that adds it");
            String[] cols = row.split("\t", -1);
            if (!cols[0].equals(id)) throw new Refused("its index row is of another game (" + cols[0] + ")");
            int width = 0;
            for (String l : apkTable.split("\n")) if (l.indexOf('\t') > 0) width = Math.max(width, l.split("\t", -1).length);
            String why = addProblem(row, width);
            if (why == null) why = unsignedRowProblem(row);
            if (why != null) throw new Refused("it cannot add " + id + ": " + why);
            if (!rowParses(row)) throw new Refused("it cannot add " + id + ": this app cannot read its index row");
            if (name.isEmpty() && cols.length > 1) name = cols[1];
        }
        return new Unsigned(sha, id, name.isEmpty() ? id : field(name), field(head.getOrDefault("version", "")), field(head.getOrDefault("source", "")), adds);
    }

    /** A kit's text file decoded as strict UTF-8, no NUL; Refused otherwise */
    private static String strictText(byte[] b, String what) throws Refused {
        try {
            String t = StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(b)).toString();
            if (t.indexOf('\0') >= 0) throw new Refused("its " + what + " is not text");
            return t;
        } catch (java.nio.charset.CharacterCodingException e) { throw new Refused("its " + what + " is not UTF-8 text"); }
    }

    /** A kit.tsv field for the question: printable, at most MAX_FIELD characters */
    private static String field(String s) {
        String t = s.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        return t.length() > MAX_FIELD ? t.substring(0, MAX_FIELD) + "…" : t;
    }

    /** Whether this app lists the game without any unsigned kit: its manifests, or the game table with the signed index (apkTable's rows when Kits has no app) */
    static boolean knows(Context c, String id, String apkTable) {
        if (manifest(c).containsKey(id) || baked(c).containsKey(id)) return true;
        String table = app != null ? index(apkTable, false) : apkTable;
        for (String l : table.split("\n")) if (l.startsWith(id + "\t")) return true;
        return false;
    }

    /** Whether the launcher's own reader (Profile.parse) takes the row as one game; true where it is not there to ask (the JVM tests of this class) */
    static boolean rowParses(String row) {
        try {
            java.lang.reflect.Method m = Class.forName("dev.peanuts.app.Profile").getDeclaredMethod("parse", String.class);
            m.setAccessible(true);
            return ((List<?>) m.invoke(null, row)).size() == 1;
        } catch (ClassNotFoundException e) { return true; }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e) { return false; }
    }

    /**
     * table with the rows of the games unsigned kits add (index): only while the switch is on, each from its kit's index row, checked again as at its import
     * (a game the table has keeps its row: an unsigned kit changes only its files). Off, or a row that does not pass: notAdded gets the game and why
     */
    static String unsignedRows(Context c, String table, String apkTable, java.util.function.BiConsumer<String, String> notAdded) {
        List<String> games = unsignedGames(c);
        if (games.isEmpty()) return table;
        java.util.Set<String> has = new java.util.HashSet<>();
        for (String l : table.split("\n")) { int t = l.indexOf('\t'); if (t > 0) has.add(l.substring(0, t)); }
        StringBuilder out = new StringBuilder(table);
        boolean on = unsignedAllowed(c);
        for (String id : games) {
            if (has.contains(id)) continue;
            if (!on) { notAdded.accept(id, "it comes from an unsigned build kit, and Allow unsigned build kits is off (Settings › App › Build kits)"); continue; }
            try {
                File f = unsigned(c, id);
                Unsigned u = unsignedInfo(c, f, "", apkTable);
                String row = null;
                try (ZipInputStream z = new ZipInputStream(new FileInputStream(f))) {
                    for (ZipEntry e; (e = z.getNextEntry()) != null; ) if (e.getName().equals("kit.tsv")) {
                        for (String l : new String(readAll(z, MAX_HELD), StandardCharsets.UTF_8).split("\n")) if (l.startsWith("index\t") && row == null) row = l.substring(6);
                    }
                }
                if (!u.adds || row == null) continue;
                out.append(out.length() > 0 ? "\n" : "").append(row);
            } catch (IOException | RuntimeException e) {
                notAdded.accept(id, "its unsigned build kit cannot add it: " + e.getMessage());
            }
        }
        return out.toString();
    }

    /** What the logs say of the game's unsigned kit: its SHA-256, and kit.tsv's version and source when it has them */
    static String unsignedWhat(Context c, String titleId) {
        File f = unsigned(c, titleId);
        try {
            Unsigned u = unsignedInfo(c, f, sha256(Files.readAllBytes(f.toPath())), BuildConfig.NX_PROFILES);
            return "SHA-256 " + u.sha256 + (u.version.isEmpty() ? "" : ", version " + u.version) + (u.source.isEmpty() ? "" : ", source " + u.source);
        } catch (IOException | RuntimeException e) { return "(" + e.getMessage() + ")"; }
    }

    /** Whether the pack was built with an unsigned kit (its kit record) */
    public static boolean builtUnsigned(File pack) {
        File f = kept(pack, RECORD);
        if (f == null) return false;
        for (String l : readText(f).split("\n")) if (l.equals(UNSIGNED_ROW + "\t1")) return true;
        return false;
    }

    public static final String MARK = "Unsigned kit", MARK_OFF = "Needs a signed kit";

    /**
     * The game's mark on its card and page: {@link #MARK} while it builds with an unsigned kit or its pack was built with one and the switch is on;
     * {@link #MARK_OFF} when the switch is off and its pack was built with one, or the game is one only an unsigned kit adds; null otherwise (every game while
     * no unsigned kit was ever used)
     */
    public static String mark(Context c, String titleId, File pack) {
        if (!remote() || titleId == null) return null;
        boolean built = builtUnsigned(pack), here = unsigned(c, titleId).isFile();
        if (!built && !here) return null;
        if (unsignedAllowed(c)) return MARK;
        return built || !knows(c, titleId, BuildConfig.NX_PROFILES) ? MARK_OFF : null;   // a known game builds with its signed kit again: nothing to say until its pack was made so
    }

    /**
     * What {@link #mark} reads besides a pack's own kit record, as one short string: the switch and the games an unsigned kit on the phone is for. Home keeps
     * its covers while what they show is the same (Library.signature): this goes into that, so the switch, a yes or Remove unsigned kits draws them again.
     * "" in a bundled APK
     */
    public static String unsignedState(Context c) {
        if (!remote()) return "";
        return (unsignedAllowed(c) ? "on" : "off") + unsignedGames(c);
    }

    /** The game's run log line (GameActivity's start lines), null when the game's pack was not built with an unsigned kit */
    public static String runNote(Context c, String titleId, File pack) {
        if (!builtUnsigned(pack)) return null;
        return "[nxlaunch] build kit: UNSIGNED (accepted by the player, not checked by the project): the pack was built with an unsigned build kit"
                + (unsignedAllowed(c) ? "" : "; Allow unsigned build kits is off now");
    }

    /** The shared build log's line (BuildLogShare summary.txt): the switch, and whether this game builds or was built with an unsigned kit */
    public static String shareLine(Context c, String titleId, File pack) {
        if (!remote()) return "bundled tables (no build kits)";
        boolean uns = unsigned(c, titleId).isFile(), built = builtUnsigned(pack);
        return "Allow unsigned build kits " + (unsignedAllowed(c) ? "on" : "off")
                + (uns ? "; UNSIGNED kit on this phone for this game, " + (isUnsigned(c, titleId) ? "used: " + unsignedWhat(c, titleId) : "not used") : "")
                + (built ? "; its pack was built with an UNSIGNED kit" : "")
                + (!uns && !built ? "; this game uses signed kits" : "");
    }

    /** The key under which apkFiles gives the SHA-256 (hex) of the APK's patches.tsv of a game, when its profile has one: no kit path, it has a space */
    static String tablesKey(String id) { return KIT_GAMES + id + "/patches.tsv sha256"; }

    /** The SHA-256 of each game's patches.tsv a remote APK was built with (nxKits; a remote tools.zip carries no patches.tsv): "# patch tables", then title ID, SHA-256 */
    static final String BAKED_TABLES = "kits/patches-sha256.tsv";

    private static String sha256(byte[] b) throws IOException { return copy(new java.io.ByteArrayInputStream(b), new ByteArrayOutputStream(), Long.MAX_VALUE, null); }

    /**
     * Why a kit no signed manifest names cannot bring its patches.tsv (tables, null without one), or null. Its rows are the bytes the rewriter writes into the
     * game's code, so only a kit the releases' key signed may change them: any other kit has the app's own byte for byte, or none when the app's profile has none.
     * want: the SHA-256 (hex) of the app's own, "" without one. A kit file not checked (uncheckedProblem) and an unsigned kit (unsignedInfo) both take this rule
     */
    static String tablesProblem(byte[] tables, String want) throws IOException {
        if ((tables == null ? "" : sha256(tables)).equals(want)) return null;
        return tables == null ? "it lacks the app's patches.tsv"
                : "its patches.tsv is not the app's own (patch tables change the game's code: only a checked kit may change them)";
    }

    /**
     * Why a .pnk kit of this trust tier cannot be installed, or null: its patch tables (PnkStore.patchesProblem, the rule of tablesProblem) and its game.tsv
     * (PnkStore.gameTsvProblem: strict text of this game, and a kit that is not signed changes no row that writes into the code) against what the game's build
     * has without it: the game's build kit on the phone (a remote APK), else the APK's tools. The packer checks the same again before it places the kit
     */
    public static String pnkCodeProblem(Context c, File pnk, String titleId, int tierLevel) throws IOException {
        byte[] kitPatches, kitGame;
        try { kitPatches = PnkStore.kitPatchesOf(pnk); kitGame = PnkStore.kitGameTsvOf(pnk); }
        catch (java.util.zip.ZipException e) { return null; }   // not a zip: the library's own check says what it is
        catch (IOException e) { return e.getMessage(); }
        String id = titleId.toUpperCase(java.util.Locale.ROOT);
        Map<String, byte[]> base = baseFiles(c, id);
        String why = PnkStore.gameTsvProblem(tierLevel, kitGame, base.get("game.tsv"), id);
        if (why != null || kitPatches == null) return why;
        byte[] own = base.get("patches.tsv");
        return PnkStore.patchesProblem(tierLevel, kitPatches, own != null ? sha256(own) : ownTables(c, id));
    }

    /** The SHA-256 of the app's own patches.tsv of a game, for the packer when the game's folder has none to compare a .pnk kit's with: "" when it has none */
    public static String ownPatchesSha256(Context c, String titleId) throws IOException {
        byte[] own = baseFiles(c, titleId.toUpperCase(java.util.Locale.ROOT)).get("patches.tsv");
        return own != null ? sha256(own) : ownTables(c, titleId.toUpperCase(java.util.Locale.ROOT));
    }

    /** game.tsv and patches.tsv of a game as a build has them without a .pnk kit: its build kit on the phone (a remote APK), else the APK's tools; a file neither has is left out */
    private static Map<String, byte[]> baseFiles(Context c, String id) throws IOException {
        Map<String, byte[]> out = new HashMap<>();
        File k = remote() ? kit(c, id) : null;
        String[] names = {KIT_GAMES + id + "/", TOOLS_GAMES + id + "/"};
        try (ZipInputStream z = k != null ? new ZipInputStream(new FileInputStream(k)) : new ZipInputStream(c.getAssets().open("pack/tools.zip"))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                for (String pre : names) {
                    if (!e.getName().startsWith(pre)) continue;
                    String rest = e.getName().substring(pre.length());
                    if (rest.equals("game.tsv") || rest.equals("patches.tsv")) out.put(rest, readAll(z));
                }
            }
        } catch (FileNotFoundException e) { /* no tools in this APK */ }
        return out;
    }

    /** The SHA-256 (hex) of the APK's own patches.tsv of a game (BAKED_TABLES), "" when its profile has none, the APK does not list the game or has no such list */
    static String ownTables(Context c, String id) throws IOException {
        byte[] list;
        try (InputStream in = c.getAssets().open(BAKED_TABLES)) { list = readAll(in); }
        catch (FileNotFoundException e) { return ""; }   // no list: the APK knows no patch tables, so a kit may bring none
        String[] lines = new String(list, StandardCharsets.UTF_8).split("\n");
        if (!lines[0].startsWith("# patch tables")) throw new IOException(BAKED_TABLES + " is not a list of patch tables");
        for (String l : lines) { String[] t = l.split("\t"); if (t.length == 2 && t[0].equals(id)) return t[1]; }
        return "";
    }

    /**
     * The APK's own game.tsv (in tools.zip) and play files (assets/profiles) of a game, by the paths a kit has them, and under tablesKey the SHA-256 of its
     * patches.tsv when it has one (assets/kits/patches-sha256.tsv)
     */
    static Map<String, byte[]> apkFiles(Context c, String id) throws IOException {
        Map<String, byte[]> out = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(c.getAssets().open("pack/tools.zip"))) {
            String toolName = TOOLS_GAMES + id + "/game.tsv", kitName = KIT_GAMES + id + "/game.tsv";
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) if (e.getName().equals(toolName) || e.getName().equals(kitName)) { out.put(kitName, readAll(z)); break; }
        }
        for (String x : new String[] {"profile.bin", "seed", "programs"}) {
            try (InputStream in = c.getAssets().open("profiles/" + id + "." + x)) { out.put("profiles/" + id + "." + x, readAll(in)); }
            catch (FileNotFoundException e) { /* the game has none */ }
        }
        if (!out.containsKey(KIT_GAMES + id + "/game.tsv")) throw new IOException("no game.tsv of " + id + " in this APK");
        String tables = ownTables(c, id);
        if (!tables.isEmpty()) out.put(tablesKey(id), tables.getBytes(StandardCharsets.UTF_8));
        return out;
    }

    /** The files of a game's folder the rewrite key hashes besides code (pack_android.py rewrite_keys): what a kit carries of them (patches.py never) */
    static final String[] KEY_FILES = {"game.tsv", "patches.tsv"};

    /**
     * The game's game.tsv and patches.tsv as its kit on the phone has them (kit(): the one a build placed, Kits.place), by path; a file the kit lacks is not in
     * the map. null in a bundled APK, without the kit on the phone, or when it cannot be read: a remote tools.zip has no patches.tsv, so then the launcher cannot
     * tell the pack's key (PackCheck.code: unknown, never "stale" by a table the build did not use)
     */
    public static Map<String, byte[]> keyFiles(Context c, String titleId) {
        File f = remote() ? kit(c, titleId) : null;
        if (f == null) return null;
        String kitPrefix = KIT_GAMES + titleId + "/", toolsPrefix = TOOLS_GAMES + titleId + "/";
        java.util.Set<String> want = new java.util.HashSet<>();
        for (String n : KEY_FILES) want.add(kitPrefix + n);
        Map<String, byte[]> raw = entries(f, want);
        if (raw == null) return null;
        Map<String, byte[]> out = new HashMap<>();
        for (Map.Entry<String, byte[]> e : raw.entrySet()) out.put(toolsPrefix + e.getKey().substring(kitPrefix.length()), e.getValue());
        return out;
    }

    /** These entries of a kit file by name (one it lacks is not in the map), each of at most MAX_HELD bytes; null when it cannot be read */
    static Map<String, byte[]> entries(File f, java.util.Set<String> want) {
        Map<String, byte[]> out = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(f))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) if (want.contains(e.getName())) {
                byte[] b = readAll(z, MAX_HELD);
                if (b == null) return null;
                out.put(e.getName(), b);
            }
        } catch (IOException | IllegalArgumentException e) { return null; }
        return out;
    }

    /**
     * Places the game's kit for the packer (PackService, before the job's first tool): its games/&lt;title ID&gt;/ over the unpacked tools' folder of the game,
     * which in a remote APK holds only its game.tsv (and patches.py), so every tool finds the profile where it looks today, and no build ID is claimed twice.
     * Code comes only with the APK: a kit that holds any .py is refused, and the folder's own patches.py (the APK's tools.zip) stays.
     */
    public static void place(Context c, File repo, String titleId) throws IOException {
        if (!remote()) return;
        File kit = kit(c, titleId);
        if (kit == null) throw new IOException("The build kit for this game is not on this phone. Build the game again, so it is downloaded.");
        String prefix = KIT_GAMES + titleId + "/";
        File dest = new File(repo, TOOLS_GAMES + titleId + "/"), tmp = new File(repo, TOOLS_GAMES + titleId + ".kit");
        deleteTree(tmp);
        String top = tmp.getCanonicalPath() + File.separator;
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(kit))) {
            byte[] b = new byte[1 << 16];
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.isDirectory() || !e.getName().startsWith(prefix)) continue;
                if (e.getName().endsWith(".py")) { deleteTree(tmp); throw new IOException("build kit: " + kit.getName() + " holds code (" + e.getName() + "), which only the app brings"); }
                File f = new File(tmp, e.getName().substring(prefix.length()));
                if (!f.getCanonicalPath().startsWith(top)) throw new IOException("build kit: an entry outside its folder: " + e.getName());
                File parent = f.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot make " + parent);
                try (OutputStream out = new FileOutputStream(f)) { for (int k; (k = z.read(b)) > 0; ) out.write(b, 0, k); }
            }
        }
        if (!new File(tmp, "game.tsv").isFile()) { deleteTree(tmp); throw new IOException("build kit: " + kit.getName() + " holds no game.tsv of " + titleId); }
        File[] code = dest.listFiles((dir, n) -> n.endsWith(".py"));   // the APK's patches.py
        if (code != null) for (File f : code) Files.copy(f.toPath(), new File(tmp, f.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
        deleteTree(dest);
        if (!tmp.renameTo(dest)) throw new IOException("cannot rename " + tmp + " to " + dest);
    }

    /**
     * What a remote build keeps in its pack, &lt;pack&gt;/kit/ (GenericProfile plays with it, so play needs no kit and no network): the game's pairs
     * (ProfilePairs), its profile.bin, seed and programs as the kit has them, and kit.tsv, which kit it was (title ID, version, SHA-256, the build and play digests)
     */
    public static final String PACK_KIT = "kit";
    public static final String PAIRS = "pairs.bin", PROFILE = "profile.bin", SEED = "seed.bin", PROGRAMS = "programs.bin", RECORD = "kit.tsv";

    /** After a build, and after a fix of the play files: the game's kit's play files into the pack */
    public static void keep(Context c, String titleId, File pack) throws IOException {
        if (!remote() || pack == null) return;
        Kit pin = pinned(c, titleId), k = pin != null && cached(c, pin).isFile() ? pin : manifest(c).get(titleId);   // the kit the build took (kit()), not a newer one a check brought
        File kit = kit(c, titleId);
        boolean uns = isUnsigned(c, titleId);   // an unsigned kit: a game it added has no manifest row
        if (kit == null || k == null && !uns) return;
        boolean own = !uns && isUnchecked(c, titleId);
        File d = new File(pack, PACK_KIT);
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("cannot make " + d);
        try (FileInputStream in = new FileInputStream(kit)) { write(new File(d, PAIRS), ProfilePairs.fromZip(in.getChannel(), 0, kit.length(), titleId)); }
        Map<String, byte[]> got = playFiles(kit, titleId);
        for (String name : new String[] {PROFILE, SEED, PROGRAMS}) {
            File f = new File(d, name);
            if (got.containsKey(name)) write(f, got.get(name)); else f.delete();
        }
        if (uns) {   // which unsigned kit it was (its SHA-256): the cover, the game's log and a shared build log say so (mark, runNote, shareLine)
            write(new File(d, RECORD), ("title_id\t" + titleId + "\nversion\t\nsha256\t" + sha256(Files.readAllBytes(kit.toPath())) + "\nbuild\t\nplay\t\n" + UNSIGNED_ROW + "\t1\n")
                    .getBytes(StandardCharsets.UTF_8));
            return;
        }
        String[] keys = own ? null : stepKeys(kit, titleId);   // what the build's steps took from it (fix asks a newer kit against them)
        write(new File(d, RECORD), ("title_id\t" + titleId + "\nversion\t" + (own ? "" : k.version) + "\nsha256\t" + (own ? "unchecked" : k.sha256)
                + "\nbuild\t" + (own ? "" : k.build) + "\nplay\t" + (own ? "" : k.play) + "\n" + (own ? "unchecked\t1\n" : "")
                + (keys != null && keys[0] != null ? CODE_ROW + "\t" + keys[0] + "\n" : "") + (keys != null && keys[1] != null ? SHADER_INPUTS + "\t" + keys[1] + "\n" : ""))
                .getBytes(StandardCharsets.UTF_8));
    }

    /** The rows of a kit's kit.tsv and of a pack's record (RECORD): the code's key a kit decides (codeKey), and the shader inputs digest (build.gradle nxKits) */
    static final String CODE_ROW = "code", SHADER_INPUTS = "shader_inputs";

    /** A kit's keys of a build's two steps, {codeKey, kit.tsv's shader inputs digest (null without the row)}; null when the kit cannot be read */
    static String[] stepKeys(File kit, String titleId) {
        String gd = KIT_GAMES + titleId + "/";
        Map<String, byte[]> m = kit == null ? null : entries(kit, new java.util.HashSet<>(Arrays.asList("kit.tsv", gd + "game.tsv", gd + "patches.tsv")));
        if (m == null || !m.containsKey("kit.tsv") || !m.containsKey(gd + "game.tsv")) return null;
        return new String[] {codeKey(m, gd), rows(m.get("kit.tsv")).get(SHADER_INPUTS)};
    }

    /**
     * The game.tsv rows of the code's key a kit decides: those pack_android.py's code step reads, build and fps_decouple (rewrite_keys, build_rows) and variant and
     * variant_romfs (rewrite_variants, variant_overlays). test_kits_tools.py holds this list to the packer's
     */
    static final List<String> KEYED_ROWS = Arrays.asList("build", "fps_decouple", "variant", "variant_romfs");

    /**
     * The part of a module's rewrite key that a kit decides, SHA-256 hex (null when it cannot be made): its patches.tsv and game.tsv's KEYED_ROWS, each cell
     * stripped as build_rows strips it. The APK's parts (patches.py, sdk_patches.tsv) are not the kit's. The variant rows' modules have keys of their own
     * (PackCheck.codeNow): a change only this sees costs a code step that keeps every module
     */
    static String codeKey(Map<String, byte[]> files, String gameDir) {
        StringBuilder keyed = new StringBuilder();
        for (String l : new String(files.get(gameDir + "game.tsv"), StandardCharsets.UTF_8).split("\n")) {
            String[] c = l.split("\t", -1);
            for (int i = 0; i < c.length; i++) c[i] = c[i].replaceAll("^[ \r\u000b\u000c]+|[ \r\u000b\u000c]+$", "");   // Python's bytes.strip(b' \r\x0b\x0c')
            if (KEYED_ROWS.contains(c[0])) keyed.append(String.join("\t", c)).append('\n');
        }
        byte[] tables = files.get(gameDir + "patches.tsv");
        try { return sha256((keyed + "\0" + (tables == null ? "none" : sha256(tables))).getBytes(StandardCharsets.UTF_8)); }
        catch (IOException e) { return null; }
    }

    /** A record's or kit.tsv's rows, key then value; empty when it has none */
    static Map<String, String> rows(byte[] b) {
        Map<String, String> out = new HashMap<>();
        for (String l : new String(b, StandardCharsets.UTF_8).split("\n")) {
            int t = l.indexOf('\t');
            if (t > 0 && !l.startsWith("#")) out.putIfAbsent(l.substring(0, t), l.substring(t + 1).trim());
        }
        return out;
    }

    /** The shader inputs digest the pack's library was built from: its stamp, shaders/v-&lt;this app's chain&gt;/inputs.tsv (dmsh_chain.py write_stamp); null without one */
    static String libraryInputs(File pack) {
        File f = pack == null ? null : new File(pack, "shaders/v-" + dev.peanuts.app.BuildConfig.NX_DMSH_VK_CHAIN + "/inputs.tsv");
        try { return f != null && f.isFile() ? rows(Files.readAllBytes(f.toPath())).get("inputs") : null; }
        catch (IOException e) { return null; }
    }

    /** A kit's play files by the names a pack keeps them (PROFILE, SEED, PROGRAMS): those it holds (keep; GenericProfile for a game a kit added) */
    static Map<String, byte[]> playFiles(File kit, String titleId) throws IOException {
        String[][] play = {{"profiles/" + titleId + ".profile.bin", PROFILE}, {"profiles/" + titleId + ".seed", SEED}, {"profiles/" + titleId + ".programs", PROGRAMS}};
        Map<String, byte[]> got = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(new FileInputStream(kit))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; )
                for (String[] p : play) if (e.getName().equals(p[0])) got.put(p[1], readAll(z));
        }
        return got;
    }

    /** A file the pack keeps, or null: the kit's own when this build kept it */
    public static File kept(File pack, String name) {
        File f = pack == null ? null : new File(new File(pack, PACK_KIT), name);
        return f != null && f.isFile() ? f : null;
    }

    public static final String FIX_PLAY = "play", FIX_BUILD = "build", FIX_CODE = "code", FIX_SHADERS = "shaders", FIX_PENDING = "pending";

    /** Whether a fix asks for a step of a build (FIX_BUILD, FIX_CODE, FIX_SHADERS: the cover asks); FIX_PLAY is applied without asking (KitsAhead) */
    public static boolean asks(String fix) { return FIX_BUILD.equals(fix) || FIX_CODE.equals(fix) || FIX_SHADERS.equals(fix); }

    /** The fix question's button and its sentence (Library.askKitFix): the step the fix names, Rebuild now for both steps */
    public static String[] fixStep(String fix) {
        return FIX_SHADERS.equals(fix) ? new String[] {"Update shaders", "Update shaders makes its shaders again and keeps its code."}
                : FIX_CODE.equals(fix) ? new String[] {"Rebuild code", "Rebuild code rewrites its code and keeps its shaders."}
                : new String[] {"Rebuild now", "Rebuild now keeps what did not change."};
    }

    /**
     * Whether the manifest in hand has a newer kit for the game than the one its pack was built with, and what it needs: {@link #FIX_PLAY} when no step of a build
     * would come out different (only the play files changed, or files no step's key covers: applied without asking); {@link #FIX_CODE} when only the code's key
     * changed (the newer kit's codeKey against the one the pack's record names); {@link #FIX_SHADERS} when only the shader inputs did (its digest against the
     * stamp of the pack's library); {@link #FIX_BUILD} when both did or either cannot be told (no stamp, a record or kit from before these keys): both steps, as
     * before; {@link #FIX_PENDING} when only the newer kit is not on the phone yet and downloads are allowed (KitsAhead.judged brings it; the cover does not ask
     * meanwhile), FIX_BUILD for that while they are not, so a fix is never hidden. null when none or the pack keeps no record. FIX_BUILD first, in every APK,
     * when the pack was built with another .pnk kit than the game has now, or none (PnkStore.changedSince)
     */
    public static String fix(Context c, String titleId, File pack) {
        if (PnkStore.changedSince(c, titleId, pack)) return FIX_BUILD;   // a .pnk kit installed, updated or removed since the pack was built (PnkStore.recordBuilt), in every APK
        if (!remote()) return null;
        File f = kept(pack, RECORD);
        Kit k = f == null ? null : manifest(c).get(titleId);
        if (k == null) return null;
        Map<String, String> was;
        try { was = rows(Files.readAllBytes(f.toPath())); } catch (IOException e) { return null; }
        if (isUnsigned(c, titleId) || isUnchecked(c, titleId) || k.sha256.equals(was.get("sha256")) || KitNotes.compare(k.version, was.get("version")) <= 0 && !was.containsKey("unchecked")) return null;
        if (was.containsKey(UNSIGNED_ROW)) return FIX_BUILD;
        if (!k.build.isEmpty() && k.build.equals(was.get("build"))) return FIX_PLAY;
        String lib = libraryInputs(pack);
        if (was.get(CODE_ROW) == null || lib == null) return FIX_BUILD;
        if (!cached(c, k).isFile()) return allowed(c) ? FIX_PENDING : FIX_BUILD;
        String[] now = stepKeys(cached(c, k), titleId);
        if (now == null || now[0] == null || now[1] == null) return FIX_BUILD;
        boolean code = !now[0].equals(was.get(CODE_ROW)), shaders = !now[1].equals(lib);
        return code && shaders ? FIX_BUILD : code ? FIX_CODE : shaders ? FIX_SHADERS : FIX_PLAY;
    }

    /** The version of the game's kit in this app version's manifest, "" when it has none */
    public static String version(Context c, String titleId) { Kit k = manifest(c).get(titleId); return k == null ? "" : k.version; }

    /** The file of the game's kit on the releases page (the build card: which one to bring to a phone without internet), null when the manifest has none */
    public static String fileName(Context c, String titleId) { Kit k = remote() ? manifest(c).get(titleId) : null; return k == null ? null : k.file; }

    private static void write(File f, byte[] b) throws IOException { replace(f, b); }

    /** A part file of its own in d (made when missing): two writers of the same file never share one, so neither can cut the other's bytes */
    static File partOf(File d, String what) throws IOException {
        if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) throw new IOException("cannot make " + d);
        return File.createTempFile("part-" + what + ".", ".part", d);   // (its prefix needs three characters at least)
    }

    /** f's bytes replaced at once: written to a part file of its own beside it, then renamed over it (a reader sees the old file or the new one) */
    static void replace(File f, byte[] b) throws IOException {
        File part = partOf(f.getParentFile(), f.getName());
        try {
            Files.write(part.toPath(), b);
            Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(part.toPath());
        }
    }

    /** Whether a file's SHA-256 is sha (a kit in the cache before a build uses it: a cut or damaged file is downloaded again) */
    static boolean matches(File f, String sha) {
        try (InputStream in = new FileInputStream(f)) { return copy(in, new java.io.OutputStream() { @Override public void write(int x) {} @Override public void write(byte[] x, int o, int n) {} }, Long.MAX_VALUE, null).equals(sha); }
        catch (IOException e) { return false; }
    }

    private static byte[] readAll(InputStream in) throws IOException { return readAll(in, Long.MAX_VALUE); }

    /** The stream's bytes, or null when there are more than max */
    private static byte[] readAll(InputStream in, long max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 16];
        for (int k; (k = in.read(b)) > 0; ) {
            if (out.size() + (long) k > max) return null;
            out.write(b, 0, k);
        }
        return out.toByteArray();
    }

    private static void deleteTree(File f) {
        File[] l = f.listFiles();
        if (l != null) for (File x : l) deleteTree(x);
        f.delete();
    }

    private static String text(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        for (String l; (l = r.readLine()) != null; ) s.append(l).append('\n');
        return s.toString();
    }
}
