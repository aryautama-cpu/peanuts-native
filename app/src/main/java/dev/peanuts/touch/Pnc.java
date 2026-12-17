package dev.peanuts.touch;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import dev.peanuts.ctl.Json;

/**
 * A .pnc file: everything of the on-screen controller in one file, and every file a player brings read into the same shape (a Bundle), so only our
 * format is ever stored or exported.
 * <ul>
 * <li>Version 1 (0.2.0): the layout for all games as JSON text (ControlsDoc), its look with the opacity and size. Still read.</li>
 * <li>Version 2: a zip. controls.json is {@code {"format": "peanuts-controls", "version": 2, "layout": <the layout for all games>, "settings": {...},
 *     "games": {"<title ID>": {"layout": ..., "presets": [...], "settings": {...}}}, "source": {"from": "ARMSX2", "file": "Thumbs.touch.json"}}}: the controller's settings
 *     for all games (SETTINGS) and each game's own (ControllerSettings.PER_GAME), each game's own layout, and what it was converted from; "pictures", the
 *     game's picture's place on each screen shape (the prefs picture@&lt;shape&gt;), and "designs", the saved colour designs (the pref designs). The editor's
 *     background is the setting "backdrop" (game, own or none); with own, the player's picture is the entry editor/backdrop.jpg. Each skin in use
 *     is under skins/&lt;folder&gt;/ (its skin.json and pictures). A newer version is refused. "revision" counts what was added without a new version
 *     (REVISION; none: 2): a file of a later revision loads. What this version does not know is kept: in a layout by ControlsDoc, elsewhere in the bundle's
 *     keep (the file's shape, holding only those parts), stored in the pref pnc_keep by a whole import and written back by Export; never applied.</li>
 * <li>Also read, converted: an ARMSX2 touch profile (Armsx2Import), a RetroArch overlay (OverlayImport), a skin's zip (ours or ARMSX2's, SkinZip), a
 *     zip holding a profile or overlay with its skin's pictures, and an ARMSX2 backup (its active touch profile; its other profiles and the games' own
 *     layouts, kept by PlayStation 2 serial, are named). Several files picked together become one bundle (a profile and its skin); two layouts are
 *     refused. A converted layout replaces only the screens it has; a .pnc's replaces the layout for all games.</li>
 * </ul>
 * Pure Java: checked on the JVM (PncJvmTest); the app installs the skins (SkinZip) and writes the prefs (edits).
 */
public final class Pnc {
    private Pnc() {}

    public static final int VERSION = 2, MAX_SKINS = 16, MAX_ENTRIES = 1024;
    /** The file's revision: 1 version 1 (0.2.0), 2 version 2 (0.2.1), 3 unknown fields kept. Raise it with each set of fields added to a release */
    public static final int REVISION = 3;
    public static final String ENTRY = "controls.json", SKINS = "skins/", SOURCE = "source";
    /** The player's own editor background (EditorBackdrop's own.jpg), in a file whose setting backdrop is own */
    public static final String BACKDROP = "editor/backdrop.jpg";
    /** The pref holding what a whole .pnc had that this version does not know (keep), as JSON */
    public static final String KEEP = "pnc_keep";
    /** The most of it kept; more is named as left out */
    static final int MAX_KEEP = 64 << 10;
    private static final Set<String> ROOT_FIELDS = Set.of("format", "version", "revision", "layout", "settings", "games", "source", "pictures", "designs"),
            GAME_FIELDS = Set.of("layout", "settings", "presets");
    /** An ARMSX2 backup's own entry: a zip that has it is read for its touch profiles only (armsx2Backup) */
    public static final String ARMSX2_BACKUP = "armsx2-backup.json";
    /** The most a file may be, all a zip unpacks to, and its controls.json */
    public static final long MAX_FILE = 64L << 20, MAX_UNPACKED = 96L << 20, MAX_TEXT = 4L << 20;

    /** The controller's settings a file carries, each with its pref's type: f float, i int, b boolean, s string */
    public static final Map<String, Character> SETTINGS;
    static {
        Map<String, Character> m = new LinkedHashMap<>();
        String[] f = {"mode", "i", "button", "b", "hide_after", "i", "scale", "f", "opacity", "f", "fit", "b", "haptics", "b", "beside", "b", "stick_l", "s",
                "stick_r", "s", "swipe", "f", "skin", "s", "grid", "b", "grid_size", "i", "backdrop", "s"};
        for (int k = 0; k < f.length; k += 2) m.put(f[k], f[k + 1].charAt(0));
        for (String s : ControllerSettings.SHIFTS) { m.put(ControllerSettings.shiftKey(s, true), 'f'); m.put(ControllerSettings.shiftKey(s, false), 'f'); }
        SETTINGS = Collections.unmodifiableMap(m);
    }

    /** Everything a file holds, or a player's files hold together */
    public static final class Bundle {
        /** The layout for all games with its look (version 1: the opacity and size in it); null when the files have none */
        public ControlsDoc layout;
        /** Whether layout holds only the screens it was converted for: they replace those screens, the look and the other screens stay */
        public boolean screensOnly;
        /** How many controls a converted layout brought (the question says it) */
        public int taken;
        public final Map<String, Object> settings = new TreeMap<>();
        public final Map<String, ControlsDoc> games = new TreeMap<>();
        public final Map<String, Map<String, Object>> gameSettings = new TreeMap<>();
        public final Map<String, String> source = new LinkedHashMap<>();
        /** Skins by their key (a .pnc's folder, else the file's name): each file's name to its bytes, skin.json and pictures */
        public final Map<String, Map<String, byte[]>> skins = new TreeMap<>();
        /** What came in the files and has no place here, named for the player */
        public final Set<String> left = new LinkedHashSet<>();
        /** A whole .pnc (version 2): settings it does not have go back to their defaults, and so do those of a game it has */
        public boolean whole;
        /** The file's revision (REVISION when written here); above ours: made by a newer Peanuts */
        public int revision = REVISION;
        /** What the file had that this version does not know, outside its layouts: the file's own shape holding only those parts (fields at its top, settings,
         *  a game's fields and settings) */
        public final Map<String, Object> keep = new LinkedHashMap<>();
        /** The picture's place on each screen shape, {x, y} of the free space (0 left / top, 0.5 centred, 1 right / bottom), as the prefs picture@<shape> */
        public final Map<String, float[]> pictures = new TreeMap<>();
        /** The saved colour designs by name, as the pref designs */
        public final LinkedHashMap<String, ControlsDoc.Look> designs = new LinkedHashMap<>();
        /** The player's own editor background picture (JPEG or PNG, at most SkinZip.MAX_PICTURE), or null; the app decodes it again before it keeps it */
        public byte[] backdrop;
        /** Each game's other named layouts (Presets: the one in use is its layout in games), by title ID */
        public final Map<String, List<ControlsDoc>> presets = new TreeMap<>();
    }

    /** A picture's place as its pref writes it (TouchControls: "x y"), and back; null when it is not one */
    static String picturePref(float[] p) { return p[0] + " " + p[1]; }
    static float[] picture(Object pref) {
        if (!(pref instanceof String)) return null;
        String[] v = ((String) pref).trim().split(" ");
        try {
            float x = Float.parseFloat(v[0]), y = Float.parseFloat(v[1]);
            return v.length == 2 && x >= 0 && x <= 1 && y >= 0 && y <= 1 ? new float[] {x, y} : null;
        } catch (RuntimeException e) { return null; }
    }

    /** A file a player picked: its name and bytes */
    public static final class Input {
        public final String name;
        public final byte[] bytes;
        public Input(String name, byte[] bytes) { this.name = name == null ? "" : name; this.bytes = bytes; }
    }

    // ---- Writing ----

    /** Everything of the controller for a file: layout the layout for all games as drawn, prefs the touch_controls prefs, skins the installed skins' folder */
    public static Bundle collect(ControlsDoc layout, Map<String, ?> prefs, File skins) throws IOException { return collect(layout, prefs, skins, null); }

    /** As above, with ownBackdrop the player's own editor background picture (carried when the setting backdrop is own), or null */
    public static Bundle collect(ControlsDoc layout, Map<String, ?> prefs, File skins, File ownBackdrop) throws IOException {
        Bundle b = new Bundle();
        b.whole = true;
        b.layout = ControlsDoc.read(layout.write());
        b.layout.look.opacity = Float.NaN;   // in the settings
        b.layout.look.size = Float.NaN;
        for (Map.Entry<String, ?> e : prefs.entrySet()) {
            String k = e.getKey();
            Object v = typed(SETTINGS.get(k), e.getValue());
            if (v != null) { b.settings.put(k, v); continue; }
            String tid = GameLayouts.titleId(k);
            if (tid != null && e.getValue() instanceof String) {
                try { ControlsDoc g = ControlsDoc.read((String) e.getValue()); if (!g.screens.isEmpty()) b.games.put(tid, g); }
                catch (IllegalArgumentException x) { /* not a layout: none */ }
                continue;
            }
            int at = k.indexOf('@');
            String key = at > 0 ? k.substring(0, at) : null, game = at > 0 ? k.substring(at + 1) : null;
            if (key != null && GameLayouts.key(game) != null && Arrays.asList(ControllerSettings.PER_GAME).contains(key) && (v = typed(SETTINGS.get(key), e.getValue())) != null)
                b.gameSettings.computeIfAbsent(game, x -> new TreeMap<>()).put(key, v);
        }
        if (prefs.get(SOURCE) instanceof String) source(b, (String) prefs.get(SOURCE));
        for (Map.Entry<String, ?> e : prefs.entrySet()) {
            String k = e.getKey();
            float[] p = k.startsWith("picture@") && ControlsDoc.isShape(k.substring(8)) ? picture(e.getValue()) : null;
            if (p != null) b.pictures.put(k.substring(8), p);
        }
        if (prefs.get("designs") instanceof String) b.designs.putAll(Colors.readDesigns((String) prefs.get("designs")));
        for (Map.Entry<String, ?> e : prefs.entrySet()) {   // each game's other named layouts
            String k = e.getKey(), tid = k.startsWith("presets@") ? k.substring(8) : null;
            List<ControlsDoc> ps = tid != null && GameLayouts.key(tid) != null && e.getValue() instanceof String ? Presets.read((String) e.getValue()) : List.of();
            if (!ps.isEmpty()) b.presets.put(tid, ps);
        }
        if ("own".equals(prefs.get("backdrop")) && ownBackdrop != null && ownBackdrop.isFile() && ownBackdrop.length() <= SkinZip.MAX_PICTURE)
            b.backdrop = Files.readAllBytes(ownBackdrop.toPath());
        if (prefs.get(KEEP) instanceof String) {   // what an import kept for a newer Peanuts goes out again
            try { Object k = Json.read((String) prefs.get(KEEP)); if (k instanceof Map) for (Map.Entry<?, ?> e : ((Map<?, ?>) k).entrySet()) b.keep.put(String.valueOf(e.getKey()), e.getValue()); }
            catch (IllegalArgumentException x) { /* unreadable: nothing kept */ }
        }
        Set<String> used = new LinkedHashSet<>();
        if (b.settings.get("skin") instanceof String) used.add((String) b.settings.get("skin"));
        for (Map<String, Object> s : b.gameSettings.values()) if (s.get("skin") instanceof String) used.add((String) s.get("skin"));
        for (String folder : used) {
            SkinZip.Skin s = folder.isEmpty() ? null : SkinZip.load(skins, folder);
            if (s == null) continue;   // the default look, or a skin no longer here: the game draws without it
            Map<String, byte[]> files = new LinkedHashMap<>();
            File man = new File(new File(skins, folder), SkinZip.MANIFEST);
            if (man.isFile()) files.put(SkinZip.MANIFEST, Files.readAllBytes(man.toPath()));
            for (String n : new LinkedHashSet<>(s.images.values())) files.put(n, Files.readAllBytes(new File(new File(skins, folder), n).toPath()));
            b.skins.put(folder, files);
        }
        return b;
    }

    /** The bundle as a version 2 file */
    public static void write(Bundle b, OutputStream out) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("format", ControlsDoc.FORMAT);
        m.put("version", VERSION);
        m.put("revision", REVISION);
        if (b.layout != null) m.put("layout", Json.read(b.layout.write()));
        if (!b.settings.isEmpty()) m.put("settings", plain(b.settings));
        Set<String> ids = new java.util.TreeSet<>(b.games.keySet());
        ids.addAll(b.gameSettings.keySet());
        ids.addAll(b.presets.keySet());
        if (!ids.isEmpty()) {
            Map<String, Object> games = new LinkedHashMap<>();
            for (String id : ids) {
                Map<String, Object> g = new LinkedHashMap<>();
                if (b.games.containsKey(id)) g.put("layout", Json.read(b.games.get(id).write()));
                if (b.presets.containsKey(id)) { List<Object> ps = new ArrayList<>(); for (ControlsDoc p : b.presets.get(id)) ps.add(Json.read(p.write())); g.put("presets", ps); }
                if (b.gameSettings.containsKey(id)) g.put("settings", plain(b.gameSettings.get(id)));
                games.put(id, g);
            }
            m.put("games", games);
        }
        if (!b.source.isEmpty()) m.put("source", b.source);
        if (!b.pictures.isEmpty()) {
            Map<String, Object> ps = new LinkedHashMap<>();
            for (Map.Entry<String, float[]> e : b.pictures.entrySet()) {
                Map<String, Object> xy = new LinkedHashMap<>();
                xy.put("x", e.getValue()[0]); xy.put("y", e.getValue()[1]);
                ps.put(e.getKey(), plain(xy));
            }
            m.put("pictures", ps);
        }
        if (!b.designs.isEmpty()) m.put("designs", Json.read(Colors.writeDesigns(b.designs)));
        merge(m, b.keep);
        ZipOutputStream z = new ZipOutputStream(out);
        entry(z, ENTRY, Json.write(m).getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, Map<String, byte[]>> s : b.skins.entrySet())
            for (Map.Entry<String, byte[]> f : s.getValue().entrySet()) entry(z, SKINS + s.getKey() + "/" + f.getKey(), f.getValue());
        if (b.backdrop != null) entry(z, BACKDROP, b.backdrop);
        z.finish();
    }

    /** keep into the file being written: what it lacks is added, a map in both is merged the same way; nothing of the file's own is written over */
    @SuppressWarnings("unchecked")
    private static void merge(Map<String, Object> into, Map<?, ?> keep) {
        for (Map.Entry<?, ?> e : keep.entrySet()) {
            String k = String.valueOf(e.getKey());
            Object now = into.get(k);
            if (now == null) into.put(k, e.getValue());
            else if (now instanceof Map && e.getValue() instanceof Map) {
                Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) now);
                merge(copy, (Map<?, ?>) e.getValue());
                into.put(k, copy);
            }
        }
    }

    /** Settings as the file writes them: a float by its shortest form (0.9, not 0.8999999761581421); read back it is the same float */
    private static Map<String, Object> plain(Map<String, Object> settings) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : settings.entrySet())
            m.put(e.getKey(), e.getValue() instanceof Float ? (Object) Double.valueOf(Float.toString((Float) e.getValue())) : e.getValue());
        return m;
    }

    private static void entry(ZipOutputStream z, String name, byte[] bytes) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(bytes);
        z.closeEntry();
    }

    // ---- Reading ----

    /**
     * The files a player picked as one bundle; land the landscape screen's shape ("20x11", a converted layout's screen; its portrait one is the same
     * turned), w x h that screen in TouchControls' units (a RetroArch overlay's sizes). Throws IllegalArgumentException with what a player is told
     */
    public static Bundle read(List<Input> files, String land, float w, float h) {
        Bundle b = new Bundle();
        for (Input f : files) one(b, f, land, w, h);
        if (skinBytes(b) > MAX_UNPACKED) throw new IllegalArgumentException("Their skins are larger than " + (MAX_UNPACKED >> 20) + " MB together: not a controller's.");
        if (b.layout == null && b.skins.isEmpty() && b.settings.isEmpty() && b.games.isEmpty())
            throw new IllegalArgumentException("This file is not an on-screen controller layout.");
        return b;
    }

    private static void one(Bundle b, Input f, String land, float w, float h) {
        if (zip(f.bytes)) {
            byte[] backup;
            try { backup = armsx2Backup(new ByteArrayInputStream(f.bytes)); } catch (IOException e) { backup = null; }
            fromZip(b, backup == null ? f : new Input(f.name, backup), land, w, h);
            return;
        }
        String text = new String(f.bytes, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) text = text.substring(1);   // a byte order mark from a Windows editor
        text(b, text, f.name, land, w, h);
    }

    /** A layout in text: a .pnc of version 1, an ARMSX2 touch profile, or a RetroArch overlay */
    private static void text(Bundle b, String text, String name, String land, float w, float h) {
        if (b.layout != null || b.whole) throw twoLayouts();
        if (OverlayImport.looksLike(text)) {
            if (land == null || w <= 0) throw new IllegalArgumentException("The preview is not ready yet. Try again.");
            OverlayImport.Result r = OverlayImport.read(text, w, h);
            b.layout = new ControlsDoc();
            b.layout.screens.put(land, r.controls);
            b.screensOnly = true;
            b.taken = r.taken;
            b.left.addAll(r.skipped);
            b.source.put("from", "RetroArch");
            if (!name.isEmpty()) b.source.put("file", name);
            return;
        }
        Object root;
        try { root = Json.read(text); } catch (IllegalArgumentException e) { throw new IllegalArgumentException("This file is not an on-screen controller layout."); }
        if (Armsx2Import.looksLike(root)) {
            if (land == null) throw new IllegalArgumentException("The preview is not ready yet. Try again.");
            Armsx2Import.Result r = Armsx2Import.read(text);
            b.layout = new ControlsDoc();
            b.layout.name = r.name;
            b.layout.screens.put(land, r.landscape);
            // shortcut: the portrait screen is taken as the landscape one turned (a game's full-screen window); a device whose portrait window differs draws its default there
            if (r.portrait != null) b.layout.screens.put(turned(land), r.portrait);
            b.screensOnly = true;
            b.taken = r.taken;
            b.left.addAll(r.skipped);
            b.source.put("from", "ARMSX2");
            if (!name.isEmpty()) b.source.put("file", name);
            return;
        }
        b.layout = ControlsDoc.read(text);   // version 1 of ours, or refused with the player's words
        b.source.clear();
    }

    /** A zip: a .pnc of version 2, or a skin's pictures with a layout beside them or not */
    private static void fromZip(Bundle b, Input f, String land, float w, float h) {
        Map<String, byte[]> entries = entries(f.bytes);
        if (entries.containsKey(ENTRY)) { version2(b, entries); return; }
        if (entries.containsKey(ARMSX2_BACKUP)) { backup(b, entries, f.name, land, w, h); return; }
        String base = stem(f.name);
        Map<String, byte[]> pictures = new LinkedHashMap<>();
        List<String> layouts = new ArrayList<>();
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            String n = e.getKey().substring(e.getKey().lastIndexOf('/') + 1), lower = n.toLowerCase(Locale.ROOT);
            if (n.isEmpty() || n.startsWith(".")) continue;
            if (lower.equals(SkinZip.MANIFEST) || picture(lower)) { pictures.putIfAbsent(n, e.getValue()); continue; }
            if (lower.endsWith(".touch.json") || lower.endsWith(".pnc") || lower.endsWith(".cfg") || lower.endsWith(".json")) {
                if (layouts.isEmpty()) text(b, text(e.getValue()), n, land, w, h);
                layouts.add(n);
            }
        }
        if (layouts.size() > 1) throw new IllegalArgumentException("This zip holds more than one layout (" + String.join(", ", layouts) + "). Keep one in it.");
        if (pictures.isEmpty()) return;
        if (!layouts.isEmpty() && b.layout != null && b.layout.name != null && !"My layout".equals(b.layout.name)) base = b.layout.name;   // the profile's name
        byte[] man = pictures.get(SkinZip.MANIFEST);
        List<String> names = new ArrayList<>(pictures.keySet());
        names.remove(SkinZip.MANIFEST);
        try {
            SkinZip.read(man == null ? null : text(man), names, base);
        } catch (SkinZip.Refused r) {
            if (layouts.isEmpty()) throw new IllegalArgumentException(r.getMessage());
            b.left.add(names.size() == 1 ? "a picture that fills no control (" + names.get(0) + ")" : names.size() + " pictures that fill no control");
            return;
        }
        if (b.skins.size() >= MAX_SKINS) throw new IllegalArgumentException("These files hold more than " + MAX_SKINS + " skins.");
        b.skins.put(base, pictures);
        b.settings.put("skin", base);   // the installed folder takes its place (edits)
    }

    /**
     * An ARMSX2 backup from its stream as a small zip of what a controller can use: its touch profiles (inputprofiles/&lt;name&gt;.touch.json) and its prefs
     * (which profile is active, which games have a layout of their own), each at most MAX_TEXT; null when the zip has no armsx2-backup.json. A backup holds
     * save states and memory cards, so it is streamed and only these are kept
     */
    public static byte[] armsx2Backup(InputStream in) throws IOException {
        boolean backup = false;
        Map<String, byte[]> keep = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream z = new ZipInputStream(in)) {
            for (ZipEntry e; (e = next(z)) != null; ) {
                String n = e.getName().replace('\\', '/'), lower = n.toLowerCase(Locale.ROOT);
                if (lower.equals(ARMSX2_BACKUP)) { backup = true; keep.put(ARMSX2_BACKUP, new byte[0]); continue; }
                boolean profile = lower.contains("inputprofiles/") && lower.endsWith(".touch.json"), prefs = lower.startsWith("prefs/") && lower.endsWith(".xml");
                if (e.isDirectory() || !profile && !prefs || keep.containsKey(n) || keep.size() >= MAX_ENTRIES) continue;   // the stream passes over the rest
                byte[] b = upTo(z, MAX_TEXT);
                if (b == null || (total += b.length) > MAX_UNPACKED) continue;   // larger than a profile or the prefs are: not one
                keep.put(n, b);
            }
        }
        return backup ? skinZip(keep) : null;
    }

    /** An ARMSX2 backup's controller: its active profile (else the first) converted; its other profiles and the games' own layouts named */
    private static void backup(Bundle b, Map<String, byte[]> entries, String file, String land, float w, float h) {
        StringBuilder prefs = new StringBuilder();
        Map<String, String> profiles = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            String n = e.getKey().substring(e.getKey().lastIndexOf('/') + 1);
            if (n.toLowerCase(Locale.ROOT).endsWith(".touch.json")) profiles.put(n, text(e.getValue()));
            else if (e.getKey().startsWith("prefs/")) prefs.append(text(e.getValue()));
        }
        if (profiles.isEmpty()) throw new IllegalArgumentException("This ARMSX2 backup has no touch profile.");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<string name=\"touch\\.active\">([^<]*)</string>").matcher(prefs);
        String active = m.find() ? xml(m.group(1)) : null, pick = null;
        Map<String, String> named = new LinkedHashMap<>();
        for (Map.Entry<String, String> p : profiles.entrySet()) {
            String name = p.getKey();
            try { Object o = Json.read(p.getValue()); if (o instanceof Map && ((Map<?, ?>) o).get("name") instanceof String) name = (String) ((Map<?, ?>) o).get("name"); }
            catch (IllegalArgumentException x) { /* named by its file */ }
            named.put(p.getKey(), name);
            if (pick == null && name.equals(active)) pick = p.getKey();
        }
        if (pick == null) pick = profiles.keySet().iterator().next();
        text(b, profiles.get(pick), file, land, w, h);
        List<String> others = new ArrayList<>();
        for (Map.Entry<String, String> p : named.entrySet()) if (!p.getKey().equals(pick)) others.add(p.getValue());
        if (!others.isEmpty()) b.left.add("its other profiles (" + String.join(", ", others) + ")");
        Set<String> games = new java.util.TreeSet<>();
        java.util.regex.Matcher g = java.util.regex.Pattern.compile("name=\"touch\\.layout\\.game\\.([^\".]+)").matcher(prefs);
        while (g.find()) games.add(g.group(1));
        if (!games.isEmpty()) b.left.add(games.size() == 1 ? "1 game's own layout (by PlayStation 2 serial)" : games.size() + " games' own layouts (by PlayStation 2 serial)");
    }

    /** XML text unescaped (a prefs file's string) */
    private static String xml(String t) {
        return t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&");
    }

    /** controls.json and skins/ of a version 2 file */
    private static void version2(Bundle b, Map<String, byte[]> entries) {
        if (b.layout != null || b.whole) throw twoLayouts();
        Object root;
        try { root = Json.read(text(entries.get(ENTRY))); } catch (IllegalArgumentException e) { throw damaged("its controls.json is not readable"); }
        if (!(root instanceof Map) || !ControlsDoc.FORMAT.equals(((Map<?, ?>) root).get("format"))) throw new IllegalArgumentException("This file is not an on-screen controller layout.");
        Map<?, ?> m = (Map<?, ?>) root;
        Object v = m.get("version");
        if (!(v instanceof Integer) || (Integer) v < 2) throw damaged("its version is not one");
        if ((Integer) v > VERSION) throw new IllegalArgumentException("This layout was made by a newer version of Peanuts. Update the app to use it.");
        b.whole = true;
        b.revision = m.get("revision") instanceof Integer ? (Integer) m.get("revision") : 2;
        for (Map.Entry<?, ?> e : m.entrySet()) if (!ROOT_FIELDS.contains(String.valueOf(e.getKey()))) b.keep.put(String.valueOf(e.getKey()), e.getValue());
        b.layout = m.get("layout") instanceof Map ? ControlsDoc.read(Json.write(m.get("layout"))) : null;
        if (m.get("settings") instanceof Map) {
            settings(b.settings, (Map<?, ?>) m.get("settings"), SETTINGS.keySet());
            Map<String, Object> other = unknownSettings((Map<?, ?>) m.get("settings"), SETTINGS.keySet());
            if (!other.isEmpty()) b.keep.put("settings", other);
        }
        if (m.get("games") instanceof Map) for (Map.Entry<?, ?> e : ((Map<?, ?>) m.get("games")).entrySet()) {
            String tid = String.valueOf(e.getKey()).toUpperCase(Locale.ROOT);
            if (GameLayouts.key(tid) == null || !(e.getValue() instanceof Map)) continue;
            Map<?, ?> g = (Map<?, ?>) e.getValue();
            Map<String, Object> gk = new LinkedHashMap<>();   // the game's parts this version does not know
            for (Map.Entry<?, ?> f : g.entrySet()) if (!GAME_FIELDS.contains(String.valueOf(f.getKey()))) gk.put(String.valueOf(f.getKey()), f.getValue());
            if (g.get("settings") instanceof Map) {
                Map<String, Object> other = unknownSettings((Map<?, ?>) g.get("settings"), Arrays.asList(ControllerSettings.PER_GAME));
                if (!other.isEmpty()) gk.put("settings", other);
            }
            if (!gk.isEmpty()) {
                @SuppressWarnings("unchecked") Map<String, Object> games = (Map<String, Object>) b.keep.computeIfAbsent("games", x -> new LinkedHashMap<String, Object>());
                games.put(tid, gk);
            }
            if (g.containsKey("presets")) {   // the game's other named layouts, each checked as a layout
                if (!(g.get("presets") instanceof List)) throw damaged("a game's layouts are not a list");
                List<ControlsDoc> ps = new ArrayList<>();
                for (Object o : (List<?>) g.get("presets")) {
                    if (!(o instanceof Map)) throw damaged("a game's named layout is not a layout");
                    ps.add(ControlsDoc.read(Json.write(o)));
                }
                if (ps.size() > Presets.MAX) { b.left.add((ps.size() - Presets.MAX) + " more named layouts of a game (" + Presets.MAX + " are kept)"); ps = new ArrayList<>(ps.subList(0, Presets.MAX)); }
                if (!ps.isEmpty()) b.presets.put(tid, ps);
            }
            if (g.get("layout") instanceof Map) {
                ControlsDoc d = ControlsDoc.read(Json.write(g.get("layout")));
                if (!d.screens.isEmpty()) b.games.put(tid, d);
            }
            if (g.get("settings") instanceof Map) {
                Map<String, Object> s = new TreeMap<>();
                settings(s, (Map<?, ?>) g.get("settings"), Arrays.asList(ControllerSettings.PER_GAME));
                b.gameSettings.put(tid, s);
            }
        }
        if (m.get("source") instanceof Map) source(b, Json.write(m.get("source")));
        if (m.containsKey("pictures")) {
            if (!(m.get("pictures") instanceof Map)) throw damaged("its picture places are not a list of screens");
            for (Map.Entry<?, ?> e : ((Map<?, ?>) m.get("pictures")).entrySet()) {
                String shape = String.valueOf(e.getKey());
                Map<?, ?> xy = e.getValue() instanceof Map ? (Map<?, ?>) e.getValue() : Map.of();
                Object x = xy.get("x"), y = xy.get("y");
                if (!ControlsDoc.isShape(shape) || !(x instanceof Number) || !(y instanceof Number)) throw damaged("the picture's place on screen " + shape + " is not one");
                float fx = ((Number) x).floatValue(), fy = ((Number) y).floatValue();
                if (!(fx >= 0 && fx <= 1 && fy >= 0 && fy <= 1)) throw damaged("the picture's place on screen " + shape + " is outside the screen");
                b.pictures.put(shape, new float[] {fx, fy});
            }
        }
        if (m.containsKey("designs")) {
            if (!(m.get("designs") instanceof List)) throw damaged("its saved designs are not a list");
            for (Object o : (List<?>) m.get("designs")) {
                Map<?, ?> dm = o instanceof Map ? (Map<?, ?>) o : Map.of();
                String name = dm.get("name") instanceof String ? ((String) dm.get("name")).trim() : "";
                if (name.isEmpty() || name.length() > 64 || !(dm.get("look") instanceof Map)) throw damaged("a saved design has no name or no colors");
                b.designs.put(name, ControlsDoc.readLook((Map<?, ?>) dm.get("look")));   // a bad colour: refused in the player's words
            }
        }
        byte[] bd = entries.get(BACKDROP);
        if (bd != null) {   // checked by its first bytes and size here; the app decodes it again (at most 1280 px) before it keeps it
            boolean pic = bd.length >= 4 && (bd[0] == (byte) 0xFF && bd[1] == (byte) 0xD8 || bd[0] == (byte) 0x89 && bd[1] == 'P' && bd[2] == 'N' && bd[3] == 'G');
            if (pic && bd.length <= SkinZip.MAX_PICTURE) b.backdrop = bd;
            else b.left.add("its editor background picture (not a picture this version reads)");
        }
        if (!b.keep.isEmpty() && Json.write(b.keep).length() > MAX_KEEP) { b.keep.clear(); b.left.add("what this version does not know of the file (too large to keep)"); }
        for (Map.Entry<String, byte[]> e : entries.entrySet()) {
            String n = e.getKey();
            if (!n.startsWith(SKINS)) continue;
            String[] p = n.substring(SKINS.length()).split("/");
            if (p.length != 2 || !SkinZip.plain(p[0]) || !SkinZip.plain(p[1])) continue;
            if (!b.skins.containsKey(p[0]) && b.skins.size() >= MAX_SKINS) throw new IllegalArgumentException("This file holds more than " + MAX_SKINS + " skins.");
            b.skins.computeIfAbsent(p[0], x -> new LinkedHashMap<>()).put(p[1], e.getValue());
        }
    }

    /** The settings of a map that are known (keys), each as its pref's type; the others are left out */
    private static void settings(Map<String, Object> to, Map<?, ?> from, java.util.Collection<String> keys) {
        for (Map.Entry<?, ?> e : from.entrySet()) {
            String k = String.valueOf(e.getKey());
            Object v = keys.contains(k) ? typed(SETTINGS.get(k), e.getValue()) : null;
            if (v != null) to.put(k, v);
        }
    }

    /** The settings of a map this version does not know (not in keys), as read: kept, never applied */
    private static Map<String, Object> unknownSettings(Map<?, ?> from, java.util.Collection<String> keys) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : from.entrySet()) if (!keys.contains(String.valueOf(e.getKey()))) m.put(String.valueOf(e.getKey()), e.getValue());
        return m;
    }

    /** A value as its pref's type (f Float, i Integer, b Boolean, s String), null when it is not one or the key is not a setting */
    static Object typed(Character type, Object v) {
        if (type == null || v == null) return null;
        switch (type) {
            case 'f': return v instanceof Number && Float.isFinite(((Number) v).floatValue()) ? ((Number) v).floatValue() : null;
            case 'i': return v instanceof Number && ((Number) v).doubleValue() == Math.rint(((Number) v).doubleValue()) && Math.abs(((Number) v).doubleValue()) < 1e9 ? ((Number) v).intValue() : null;
            case 'b': return v instanceof Boolean ? v : null;
            default: return v instanceof String && ((String) v).length() <= 256 ? v : null;
        }
    }

    private static void source(Bundle b, String json) {
        try {
            Object o = Json.read(json);
            if (o instanceof Map) for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet())
                if (e.getValue() instanceof String && b.source.size() < 8) b.source.put(String.valueOf(e.getKey()), (String) e.getValue());
        } catch (IllegalArgumentException e) { /* none */ }
    }

    // ---- Applying ----

    /** All the bytes of the bundle's skins: what installing them writes at most (the app checks the free storage for it) */
    public static long skinBytes(Bundle b) {
        long n = 0;
        for (Map<String, byte[]> s : b.skins.values()) for (byte[] x : s.values()) n += x.length;
        return n;
    }

    /**
     * The prefs (touch_controls) the bundle changes: each key to its new value (Float, Integer, Boolean, String) or to null to remove it. now: the prefs as
     * they are; all: the layout for all games as drawn now (a converted layout's screens go into it); folders: each skin's key in the bundle to the folder it
     * was installed in
     */
    public static Map<String, Object> edits(Bundle b, Map<String, ?> now, ControlsDoc all, Map<String, String> folders) {
        Map<String, Object> e = new LinkedHashMap<>();
        if (b.whole) for (String k : SETTINGS.keySet()) if (now.containsKey(k)) e.put(k, null);   // a whole file's settings, the rest back to defaults
        for (Map.Entry<String, Object> s : b.settings.entrySet()) e.put(s.getKey(), skin(s.getKey(), s.getValue(), folders));
        if (b.layout != null) {
            ControlsDoc d;
            if (b.screensOnly) { d = ControlsDoc.read(all.write()); d.screens.putAll(b.layout.screens); }
            else {
                d = ControlsDoc.read(b.layout.write());
                if (!Float.isNaN(d.look.opacity)) e.put("opacity", d.look.opacity);   // version 1 keeps them in its look
                if (!Float.isNaN(d.look.size)) e.put("scale", d.look.size);
            }
            d.look.opacity = Float.NaN;   // kept in their own prefs
            d.look.size = Float.NaN;
            e.put(GameLayouts.ALL, d.write());
        }
        for (Map.Entry<String, List<ControlsDoc>> p : b.presets.entrySet()) e.put(Presets.key(p.getKey()), Presets.write(p.getValue()));   // a game's other layouts
        Set<String> ids = new java.util.TreeSet<>(b.games.keySet());
        ids.addAll(b.gameSettings.keySet());
        for (String id : ids) {
            if (b.whole) for (String k : ControllerSettings.owned(now.keySet(), id)) e.put(k, null);
            if (b.games.containsKey(id)) e.put(GameLayouts.key(id), b.games.get(id).write());
            Map<String, Object> s = b.gameSettings.get(id);
            if (s != null) for (Map.Entry<String, Object> x : s.entrySet()) e.put(ControllerSettings.gameKey(x.getKey(), id), skin(x.getKey(), x.getValue(), folders));
        }
        if (b.whole) { if (!b.keep.isEmpty()) e.put(KEEP, Json.write(b.keep)); else if (now.containsKey(KEEP)) e.put(KEEP, null); }   // a newer Peanuts' parts, for Export
        for (Map.Entry<String, float[]> p : b.pictures.entrySet()) e.put("picture@" + p.getKey(), picturePref(p.getValue()));   // other screens keep theirs
        if (!b.designs.isEmpty()) {   // the file's designs in its order, then the player's other ones; one of the same name is the file's (replacedDesigns names it)
            LinkedHashMap<String, ControlsDoc.Look> ds = new LinkedHashMap<>(b.designs);
            for (Map.Entry<String, ControlsDoc.Look> d : Colors.readDesigns(now.get("designs") instanceof String ? (String) now.get("designs") : null).entrySet()) ds.putIfAbsent(d.getKey(), d.getValue());
            e.put("designs", Colors.writeDesigns(ds));
        }
        if (!b.source.isEmpty()) e.put(SOURCE, Json.write(new LinkedHashMap<>(b.source)));
        else if (b.layout != null && !b.screensOnly && now.containsKey(SOURCE)) e.put(SOURCE, null);
        return e;
    }

    /**
     * Only one game's part of a bundle, as a build kit's ux/controls.pnc brings it: the game's own layout (else the file's layout for all games, as a kit
     * is for one game), its other layouts and its settings (else the file's settings a game can have, ControllerSettings.PER_GAME) and the skin that
     * setting names. Never the layout, settings, colours or pictures of all games; what is left is named in left.
     */
    public static Bundle forGame(Bundle b, String titleId) {
        titleId = titleId.toUpperCase(Locale.ROOT);   // as the file and the prefs keep it
        Bundle g = new Bundle();
        g.revision = b.revision;
        ControlsDoc own = b.games.get(titleId);
        if (own == null && b.layout != null && !b.screensOnly) own = b.layout;
        if (own != null) g.games.put(titleId, ControlsDoc.read(own.write()));
        if (b.presets.containsKey(titleId)) g.presets.put(titleId, new ArrayList<>(b.presets.get(titleId)));
        Map<String, Object> s = new TreeMap<>();
        if (b.gameSettings.containsKey(titleId)) s.putAll(b.gameSettings.get(titleId));
        else for (String k : ControllerSettings.PER_GAME) if (b.settings.containsKey(k)) s.put(k, b.settings.get(k));
        if (!s.isEmpty()) g.gameSettings.put(titleId, s);
        Object skin = s.get("skin");
        if (skin instanceof String && b.skins.containsKey(skin)) g.skins.put((String) skin, b.skins.get(skin));
        for (String id : b.games.keySet()) if (!id.equals(titleId)) g.left.add("the layout of " + id);
        if (!b.designs.isEmpty()) g.left.add("its colour designs");
        if (b.backdrop != null) g.left.add("its editor background");
        g.left.addAll(b.left);
        return g;
    }

    /** The pref holding what a build kit last wrote for a game: each pref key to its value as text */
    public static String kitMark(String titleId) { return "kit_controls@" + titleId; }

    /**
     * A build kit's edits (from forGame) made safe for the player: a pref the player has is left as it is (named in kept), unless it still holds what
     * this game's kit wrote last time (kitMark), so the kit's update replaces only its own values. The mark is written anew with what the kit writes.
     */
    public static Map<String, Object> kitEdits(Map<String, Object> edits, Map<String, ?> now, String titleId, Set<String> kept) {
        Map<String, String> mark = new TreeMap<>();
        Object m = now.get(kitMark(titleId));
        if (m instanceof String) {
            try {
                Object o = Json.read((String) m);
                if (o instanceof Map) for (Map.Entry<?, ?> x : ((Map<?, ?>) o).entrySet()) mark.put(String.valueOf(x.getKey()), String.valueOf(x.getValue()));
            } catch (IllegalArgumentException e) { /* a broken mark: everything the player has stays */ }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> wrote = new TreeMap<>();
        for (Map.Entry<String, Object> e : edits.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k == null) continue;
            boolean theirs = now.containsKey(k) && !String.valueOf(now.get(k)).equals(mark.get(k));
            if (theirs || v == null) { if (theirs) kept.add(k); continue; }   // a kit never removes a pref
            out.put(k, v);
            wrote.put(k, String.valueOf(v));
        }
        for (Map.Entry<String, String> x : mark.entrySet())   // what the kit wrote before and the player did not change stays the kit's
            if (!wrote.containsKey(x.getKey()) && x.getValue().equals(String.valueOf(now.get(x.getKey())))) wrote.put(x.getKey(), x.getValue());
        if (!wrote.isEmpty()) out.put(kitMark(titleId), Json.write(new LinkedHashMap<>(wrote)));
        return out;
    }

    /** The player's saved designs the file's replace (the same name), for the question */
    public static List<String> replacedDesigns(Bundle b, Map<String, ?> now) {
        List<String> out = new ArrayList<>();
        Map<String, ControlsDoc.Look> mine = Colors.readDesigns(now.get("designs") instanceof String ? (String) now.get("designs") : null);
        for (String n : b.designs.keySet()) if (mine.containsKey(n)) out.add(n);
        return out;
    }

    /** A skin setting names the folder its skin was installed in */
    private static Object skin(String key, Object v, Map<String, String> folders) {
        return "skin".equals(key) && v instanceof String && folders.containsKey(v) ? folders.get(v) : v;
    }

    /** A skin of the bundle as a zip SkinZip.unpack reads (so every check of a skin's import applies) */
    public static byte[] skinZip(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(out);
        for (Map.Entry<String, byte[]> f : files.entrySet()) entry(z, f.getKey(), f.getValue());
        z.finish();
        return out.toByteArray();
    }

    // ---- Helpers ----

    /** A screen shape turned: "20x11" → "11x20" */
    static String turned(String shape) {
        int x = shape.indexOf('x');
        return x > 0 ? shape.substring(x + 1) + "x" + shape.substring(0, x) : shape;
    }

    private static boolean zip(byte[] b) { return b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4; }

    private static boolean picture(String lower) { return lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpg") || lower.endsWith(".jpeg"); }

    private static String text(byte[] b) {
        String t = new String(b, StandardCharsets.UTF_8);
        return t.startsWith("\uFEFF") ? t.substring(1) : t;
    }

    /** A file's name without its folder and type ("Thumbs.touch.json" → "Thumbs"); "Skin" when nothing is left */
    static String stem(String name) {
        String n = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        String lower = n.toLowerCase(Locale.ROOT);
        for (String t : new String[] {".touch.json", ".zip", ".pnc", ".json", ".cfg"}) if (lower.endsWith(t)) { n = n.substring(0, n.length() - t.length()); break; }
        n = n.trim();
        return n.isEmpty() ? "Skin" : n;
    }

    /** A zip's files by their path, read with limits (MAX_ENTRIES, MAX_UNPACKED, a picture SkinZip.MAX_PICTURE, any other file MAX_TEXT) */
    private static Map<String, byte[]> entries(byte[] zip) {
        Map<String, byte[]> out = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = next(z)) != null; ) {
                if (e.isDirectory()) continue;
                String n = e.getName().replace('\\', '/');
                while (n.startsWith("/")) n = n.substring(1);
                if (out.containsKey(n)) continue;
                if (out.size() >= MAX_ENTRIES) throw new IllegalArgumentException("This zip holds more than " + MAX_ENTRIES + " files: not a controller's.");
                long max = picture(n.toLowerCase(Locale.ROOT)) ? SkinZip.MAX_PICTURE : MAX_TEXT;
                byte[] b = read(z, max, n);
                if ((total += b.length) > MAX_UNPACKED) throw new IllegalArgumentException("This zip unpacks to more than " + (MAX_UNPACKED >> 20) + " MB: not a controller's.");
                out.put(n, b);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("This zip cannot be read.");
        }
        return out;
    }

    private static ZipEntry next(ZipInputStream z) throws IOException {
        try { return z.getNextEntry(); }
        catch (IllegalArgumentException e) { throw new IOException(e); }   // an entry name that is not UTF-8
    }

    /** At most max bytes of one entry, null when it is larger (counted while it is read) */
    private static byte[] upTo(InputStream in, long max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int k; (k = in.read(buf)) > 0; ) {
            b.write(buf, 0, k);
            if (b.size() > max) return null;
        }
        return b.toByteArray();
    }

    private static byte[] read(InputStream in, long max, String name) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int k; (k = in.read(buf)) > 0; ) {
            b.write(buf, 0, k);
            if (b.size() > max) throw new IllegalArgumentException(name + " is larger than " + (max >> 20) + " MB: not a controller's.");
        }
        return b.toByteArray();
    }

    private static IllegalArgumentException twoLayouts() {
        return new IllegalArgumentException("These files hold more than one layout. Pick one layout, and its skin when it has one.");
    }

    private static IllegalArgumentException damaged(String what) { return new IllegalArgumentException("This layout cannot be used: " + what + "."); }
}
