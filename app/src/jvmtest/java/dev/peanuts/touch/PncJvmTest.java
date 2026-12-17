package dev.peanuts.touch;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Pnc on the JVM (no argument; prints "ok" or throws): everything of the controller written as a version 2 file and read back to the same prefs, a
 *  version 1 file of 0.2.0, an ARMSX2 profile alone, with its skin in one zip and picked together, a RetroArch overlay, a skin alone, and what is
 *  refused with the player's words. Every file here is made by this test. */
public final class PncJvmTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
    private static final String LAND = "20x11";
    private static final String GAME = "0100152000022000", OTHER = "01006F8002326000";

    private static byte[] zip(Object... kv) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (int k = 0; k < kv.length; k += 2) {
                z.putNextEntry(new ZipEntry((String) kv[k]));
                z.write(kv[k + 1] instanceof String ? ((String) kv[k + 1]).getBytes(StandardCharsets.UTF_8) : (byte[]) kv[k + 1]);
                z.closeEntry();
            }
        }
        return b.toByteArray();
    }

    private static Pnc.Bundle read(Object... nameBytes) {
        List<Pnc.Input> in = new java.util.ArrayList<>();
        for (int k = 0; k < nameBytes.length; k += 2)
            in.add(new Pnc.Input((String) nameBytes[k], nameBytes[k + 1] instanceof String ? ((String) nameBytes[k + 1]).getBytes(StandardCharsets.UTF_8) : (byte[]) nameBytes[k + 1]));
        return Pnc.read(in, LAND, 800, 440);
    }

    private static void refused(String words, Object... nameBytes) {
        try { read(nameBytes); }
        catch (IllegalArgumentException e) { check(e.getMessage().equals(words), "refused with the player's words: " + e.getMessage()); return; }
        throw new AssertionError("not refused: " + words);
    }

    private static ControlsDoc layout(float ax) {
        ControlsDoc d = new ControlsDoc();
        List<ControlsDoc.Control> cs = Defaults.controls(true);
        for (ControlsDoc.Control c : cs) if (c.id.equals("a")) c.x = ax;
        d.screens.put(LAND, cs);
        d.look.preset = Colors.FOUR;
        return d;
    }

    /** The prefs after the edits are applied */
    private static Map<String, Object> apply(Map<String, Object> prefs, Map<String, Object> edits) {
        Map<String, Object> m = new HashMap<>(prefs);
        for (Map.Entry<String, Object> e : edits.entrySet()) { if (e.getValue() == null) m.remove(e.getKey()); else m.put(e.getKey(), e.getValue()); }
        return m;
    }

    public static void main(String[] args) throws IOException {
        File tmp = Files.createTempDirectory("pnc").toFile();
        try {
            File skins = new File(tmp, "skins");
            check(skins.mkdirs(), "skins folder");
            SkinZip.Skin frost = SkinZip.unpack(new ByteArrayInputStream(zip("skin.json", "{\"name\": \"Frost\", \"author\": \"me\"}", "a.png", PNG, "dpad.png", PNG)), skins, "x");
            SkinZip.commit(skins, frost);
            SkinZip.Skin ice = SkinZip.unpack(new ByteArrayInputStream(zip("b.png", PNG)), skins, "Ice");
            SkinZip.commit(skins, ice);

            // ---- everything written as a version 2 file and read back to the same prefs
            Map<String, Object> prefs = new HashMap<>();
            prefs.put("layout", layout(0.9f).write());
            prefs.put("opacity", 0.55f);
            prefs.put("scale", 1.2f);
            prefs.put("grid", false);
            prefs.put("grid_size", 24);
            prefs.put("skin", "frost");
            prefs.put("spacing_x@landscape", 0.05f);
            ControlsDoc own = layout(0.6f);   // a game's layout with a button's own look and a cross D-pad: both carried
            for (ControlsDoc.Control c : own.screens.get(LAND)) {
                if (c.id.equals("a")) { c.color = "#2EB88A"; c.opacity = 0.35f; }
                if (c.id.equals("dpad")) c.style = ControlsDoc.CROSS;
            }
            prefs.put(GameLayouts.key(GAME), own.write());
            prefs.put("skin@" + GAME, "ice");
            prefs.put("opacity@" + GAME, 0.9f);
            prefs.put("mode@" + OTHER, 2);
            prefs.put("pair", 50);   // the feel: not the page's, not carried
            prefs.put("picture@" + LAND, "0.5 0.0");   // the picture's place per screen, as TouchControls writes it
            prefs.put("picture@11x20", "0.5 0.25");
            LinkedHashMap<String, ControlsDoc.Look> designs = new LinkedHashMap<>();
            designs.put("Night", Colors.preset(Colors.FOUR));
            ControlsDoc.Look sea = Colors.preset(Colors.DEFAULT); sea.preset = Colors.CUSTOM; sea.base = "#1E5A8C"; sea.colors.put("a", "#2EB88A");
            designs.put("Sea", sea);
            prefs.put("designs", Colors.writeDesigns(designs));
            prefs.put("backdrop", "own");   // the editor's background: the player's own picture
            ControlsDoc racing = layout(0.75f), menus = layout(0.55f);   // the game's other named layouts
            racing.name = "Racing"; menus.name = "Menus";
            prefs.put(Presets.key(GAME), Presets.write(List.of(racing, menus)));
            Map<String, Object> from = new LinkedHashMap<>();
            from.put("from", "ARMSX2");
            from.put("file", "Thumbs.touch.json");
            prefs.put(Pnc.SOURCE, dev.peanuts.ctl.Json.write(from));   // as the app writes it
            ControlsDoc drawn = ControlsDoc.read((String) prefs.get("layout"));
            Pnc.Bundle out = Pnc.collect(drawn, prefs, skins);
            ByteArrayOutputStream file = new ByteArrayOutputStream();
            Pnc.write(out, file);
            Pnc.Bundle in = read("My layout.pnc", file.toByteArray());
            String json = new String(controls(file.toByteArray()), StandardCharsets.UTF_8);
            check(json.contains("\"opacity\": 0.55") && !json.contains("0.5500000"), "a float is written by its short form");
            check(in.whole && !in.screensOnly && in.layout.write().equals(drawn.write()), "the layout for all games");
            check(in.settings.equals(out.settings) && in.settings.get("grid_size").equals(24) && !in.settings.containsKey("pair"), "the settings: " + in.settings);

            // ---- a build kit's ux/controls.pnc (forGame): only its game's part, never the layout, settings or designs of all games
            Pnc.Bundle kit = Pnc.forGame(in, GAME);
            check(!kit.whole && kit.layout == null && kit.settings.isEmpty() && kit.designs.isEmpty() && kit.pictures.isEmpty() && kit.backdrop == null, "nothing for all games");
            check(kit.games.keySet().equals(java.util.Set.of(GAME)) && kit.games.get(GAME).write().equals(in.games.get(GAME).write()), "the game's own layout");
            check(kit.presets.get(GAME).size() == 2 && kit.gameSettings.get(GAME).equals(in.gameSettings.get(GAME)), "its other layouts and settings");
            Object kitSkin = kit.gameSettings.get(GAME).get("skin");
            check(kit.skins.size() == 1 && kit.skins.containsKey(kitSkin), "only the skin its setting names: " + kit.skins.keySet() + " for " + kitSkin);
            check(kit.left.contains("its colour designs"), "what is left is named: " + kit.left);
            Map<String, Object> kitEdits = Pnc.edits(kit, prefs, null, new HashMap<>());
            check(!kitEdits.containsKey(GameLayouts.ALL) && !kitEdits.containsKey("opacity") && !kitEdits.containsKey("mode@" + OTHER) && !kitEdits.containsKey("designs")
                    && !kitEdits.containsKey(Pnc.KEEP), "other games and all games untouched: " + kitEdits.keySet());
            check(kitEdits.containsKey(GameLayouts.key(GAME)) && Float.valueOf(0.9f).equals(kitEdits.get("opacity@" + GAME)), "the game's layout and setting written: " + kitEdits);
            Pnc.Bundle forOther = Pnc.forGame(in, OTHER);   // no own layout in the file: a kit is for one game, so its layout for all games becomes the game's
            check(forOther.games.get(OTHER).write().equals(in.layout.write()) && Integer.valueOf(2).equals(forOther.gameSettings.get(OTHER).get("mode")), "a kit's layout for all games is its game's");
            check(Pnc.forGame(in, GAME.toLowerCase(java.util.Locale.ROOT)).games.containsKey(GAME), "the title ID in any case");

            // ---- a kit never replaces what the player has (kitEdits); its update replaces only its own values
            java.util.Set<String> kept = new java.util.TreeSet<>();
            Map<String, Object> safe = Pnc.kitEdits(kitEdits, prefs, GAME, kept);   // the player has their own layout and opacity for GAME
            check(kept.contains(GameLayouts.key(GAME)) && kept.contains("opacity@" + GAME) && !safe.containsKey(GameLayouts.key(GAME)) && !safe.containsKey("opacity@" + GAME), "the player's own stay: " + kept);
            Map<String, Object> first = Pnc.kitEdits(kitEdits, new HashMap<>(), GAME, new java.util.TreeSet<>());
            check(first.containsKey(GameLayouts.key(GAME)) && first.containsKey(Pnc.kitMark(GAME)), "a player with nothing for the game gets the kit's, with its mark");
            Map<String, Object> after = apply(new HashMap<>(), first);
            Map<String, Object> update = new LinkedHashMap<>(kitEdits);
            update.put("opacity@" + GAME, 0.5f);
            java.util.Set<String> kept2 = new java.util.TreeSet<>();
            Map<String, Object> second = Pnc.kitEdits(update, after, GAME, kept2);
            check(kept2.isEmpty() && Float.valueOf(0.5f).equals(second.get("opacity@" + GAME)), "the kit's update replaces its own value: " + kept2);
            after.put("opacity@" + GAME, 0.7f);   // the player changed it
            java.util.Set<String> kept3 = new java.util.TreeSet<>();
            check(!Pnc.kitEdits(update, after, GAME, kept3).containsKey("opacity@" + GAME) && kept3.contains("opacity@" + GAME), "and never the player's change");
            check(in.games.keySet().equals(java.util.Set.of(GAME)) && in.games.get(GAME).write().equals(ControlsDoc.read((String) prefs.get(GameLayouts.key(GAME))).write()), "a game's layout");
            check(in.gameSettings.get(GAME).equals(Map.of("skin", "ice", "opacity", 0.9f)) && in.gameSettings.get(OTHER).equals(Map.of("mode", 2)), "games' settings: " + in.gameSettings);
            check(in.skins.keySet().equals(java.util.Set.of("frost", "ice")) && Arrays.equals(in.skins.get("frost").get("a.png"), PNG) && in.skins.get("frost").containsKey(SkinZip.MANIFEST),
                    "both skins in use, packed: " + in.skins.keySet());
            check("ARMSX2".equals(in.source.get("from")), "what it was converted from");
            ControlsDoc.Control ga = null, gd = null;
            for (ControlsDoc.Control c : in.games.get(GAME).screens.get(LAND)) { if (c.id.equals("a")) ga = c; if (c.id.equals("dpad")) gd = c; }
            check(ga != null && "#2EB88A".equals(ga.color) && ga.opacity == 0.35f && gd != null && ControlsDoc.CROSS.equals(gd.style), "a button's own color and opacity, and the cross D-pad, carried");
            check(in.pictures.keySet().equals(java.util.Set.of(LAND, "11x20")) && in.pictures.get("11x20")[1] == 0.25f, "the picture's place on each screen");
            check(in.designs.keySet().equals(designs.keySet()) && "#2EB88A".equals(in.designs.get("Sea").colors.get("a")), "the saved designs");
            check(json.contains("\"pictures\"") && json.contains("\"designs\"") && !json.contains("0.25000"), "written with short numbers");

            Map<String, Object> changed = new HashMap<>(prefs);
            changed.put("layout", layout(0.5f).write());   // one button moved
            changed.put("opacity", 0.3f);
            changed.put("haptics", false);   // set after the export: back to its default
            changed.put("hide_after@" + GAME, 5);
            changed.put("skin", "");
            changed.put("picture@" + LAND, "0.5 1.0");   // moved since: back as exported
            changed.put("designs", Colors.writeDesigns(java.util.Map.of("Sea", Colors.preset(Colors.LIGHT))));   // a design of the same name: the file's again
            Map<String, String> folders = new HashMap<>();
            for (String k : in.skins.keySet()) folders.put(k, k);   // installed under the same names
            Map<String, Object> back = apply(changed, Pnc.edits(in, changed, ControlsDoc.read((String) changed.get("layout")), folders));
            check(back.equals(prefs), "imported back, the prefs are as exported: " + diff(prefs, back));
            // the editor's own background picture goes with the file when the setting is own, and comes back as its bytes; anything else in its place is named
            byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};
            File ownPic = new File(tmp, "own.jpg");
            Files.write(ownPic.toPath(), jpeg);
            ByteArrayOutputStream withPic = new ByteArrayOutputStream();
            Pnc.write(Pnc.collect(drawn, prefs, skins, ownPic), withPic);
            Pnc.Bundle bp = read("Pic.pnc", withPic.toByteArray());
            check(Arrays.equals(bp.backdrop, jpeg) && "own".equals(bp.settings.get("backdrop")), "the editor's own background carried, its setting own");
            Map<String, Object> notOwn = new HashMap<>(prefs);
            notOwn.put("backdrop", "game");
            ByteArrayOutputStream noPic = new ByteArrayOutputStream();
            Pnc.write(Pnc.collect(drawn, notOwn, skins, ownPic), noPic);
            check(read("NoPic.pnc", noPic.toByteArray()).backdrop == null, "no picture when the background is the last game played");
            Pnc.Bundle junk = read("Junk.pnc", zip(Pnc.ENTRY, "{\"format\": \"peanuts-controls\", \"version\": 2, \"settings\": {\"opacity\": 0.5}}", Pnc.BACKDROP, "not a picture"));
            check(junk.backdrop == null && junk.left.stream().anyMatch(s -> s.contains("editor background")), "a background that is not a picture: named, not kept");
            check(Pnc.replacedDesigns(in, changed).equals(List.of("Sea")), "the question names the design the file replaces");
            check(in.presets.get(GAME).size() == 2 && in.presets.get(GAME).get(1).name.equals("Menus"), "a game's named layouts");
            try { read("Bad.pnc", zip(Pnc.ENTRY, "{\"format\": \"peanuts-controls\", \"version\": 2, \"games\": {\"" + GAME + "\": {\"presets\": [\"Racing\"]}}}")); throw new AssertionError("a named layout that is not one read"); }
            catch (IllegalArgumentException x) { check(x.getMessage().contains("named layout is not a layout"), "refused: " + x.getMessage()); }
            Map<String, Object> mine = new HashMap<>(changed);
            mine.put("designs", Colors.writeDesigns(java.util.Map.of("Dusk", Colors.preset(Colors.RED_BLUE))));
            check(Colors.readDesigns((String) Pnc.edits(in, mine, drawn, folders).get("designs")).keySet().equals(java.util.Set.of("Night", "Sea", "Dusk")), "a design of the player's own stays");
            for (String[] bad : new String[][] {
                    {"{\"20x11\": {\"x\": 0.5, \"y\": 1.5}}", "designs", "[]", "outside the screen"},
                    {"{\"wide\": {\"x\": 0.5, \"y\": 0.5}}", "designs", "[]", "is not one"},
                    {"{}", "designs", "[{\"name\": \"Bad\", \"look\": {\"base\": \"red\"}}]", "colour"},
                    {"{}", "designs", "[{\"look\": {}}]", "no name"}}) {
                String cj = "{\"format\": \"peanuts-controls\", \"version\": 2, \"pictures\": " + bad[0] + ", \"" + bad[1] + "\": " + bad[2] + "}";
                try { read("Bad.pnc", zip(Pnc.ENTRY, cj)); throw new AssertionError("read: " + cj); }
                catch (IllegalArgumentException x) { check(x.getMessage().startsWith("This layout cannot be used") && x.getMessage().contains(bad[3]), "refused: " + x.getMessage()); }
            }

            // ---- a skin installed under another folder: its settings name that folder
            Map<String, String> moved = new HashMap<>(folders);
            moved.put("ice", "ice-2");
            check("ice-2".equals(Pnc.edits(in, prefs, drawn, moved).get("skin@" + GAME)), "a skin's setting follows its folder");

            // ---- version 1 (0.2.0): the layout for all games and its look; games keep theirs
            ControlsDoc v1 = layout(0.7f);
            v1.look.opacity = 0.4f;
            v1.look.size = 0.8f;
            Pnc.Bundle old = read("Old.pnc", v1.write());
            check(!old.whole && old.skins.isEmpty() && old.layout.screens.containsKey(LAND), "a version 1 file");
            Map<String, Object> e1 = Pnc.edits(old, prefs, drawn, Map.of());
            check(e1.get("opacity").equals(0.4f) && e1.get("scale").equals(0.8f) && !e1.containsKey(GameLayouts.key(GAME)) && !e1.containsKey("grid"), "its look's opacity and size: " + e1.keySet());
            check(ControlsDoc.read((String) e1.get("layout")).look.preset.equals(Colors.FOUR) && Float.isNaN(ControlsDoc.read((String) e1.get("layout")).look.opacity), "the look kept, opacity in its pref");
            check(e1.containsKey(Pnc.SOURCE) && e1.get(Pnc.SOURCE) == null, "a file of ours has no source");

            // ---- an ARMSX2 profile: its screens into the layout for all games, the rest kept
            String profile = "{\"name\":\"Thumbs\",\"layout\":{\"buttons\":[{\"id\":\"CIRCLE\",\"x\":0.88,\"y\":0.62,\"size\":64},{\"id\":\"PAUSE\",\"x\":0.8,\"y\":0.05,\"size\":48}]},"
                    + "\"portraitLayout\":{\"buttons\":[{\"id\":\"CROSS\",\"x\":0.7,\"y\":0.8,\"size\":64}]}}";
            Pnc.Bundle ps = read("Thumbs.touch.json", profile);
            check(ps.screensOnly && ps.layout.screens.keySet().equals(java.util.Set.of(LAND, "11x20")) && ps.taken == 1 && ps.left.contains("Pause"), "an ARMSX2 profile");
            check(ps.source.equals(Map.of("from", "ARMSX2", "file", "Thumbs.touch.json")), "its source");
            ControlsDoc other = layout(0.9f);
            other.screens.put("30x14", Defaults.controls(true));
            Map<String, Object> e2 = Pnc.edits(ps, prefs, other, Map.of());
            ControlsDoc merged = ControlsDoc.read((String) e2.get("layout"));
            check(merged.screens.containsKey("30x14") && merged.look.preset.equals(Colors.FOUR) && Math.abs(byId(merged.screens.get(LAND), "a").x - 0.88f) < 1e-4, "merged, look kept");
            check(!e2.containsKey("opacity") && !e2.containsKey("grid"), "settings untouched");

            // ---- an ARMSX2 profile and its skin in one zip, and picked as two files
            byte[] pack = zip("Thumbs/Thumbs.touch.json", profile, "Thumbs/ic_controller_circle_button.png", PNG, "Thumbs/ic_controller_macro1_button.png", PNG);
            Pnc.Bundle both = read("Thumbs pack.zip", pack);
            check(both.layout != null && both.skins.keySet().equals(java.util.Set.of("Thumbs")) && "Thumbs".equals(both.settings.get("skin")), "profile and skin: " + both.skins.keySet());
            check(Pnc.edits(both, prefs, drawn, Map.of("Thumbs", "thumbs")).get("skin").equals("thumbs"), "the skin is used for all games");
            Pnc.Bundle two = read("Thumbs.touch.json", profile, "Skin.zip", zip("ic_controller_cross_button.png", PNG));
            check(two.layout != null && two.skins.containsKey("Skin") && "Skin".equals(two.settings.get("skin")), "picked together");

            // ---- an ARMSX2 backup: streamed, its active profile taken; save states and covers passed over, the other profile and the games' layouts named
            String prefsXml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    <string name=\"touch.active\">Thumbs</string>\n"
                    + "    <string name=\"touch.layout.game.SLUS-20946\">{}</string>\n    <string name=\"touch.layout.game.SLUS-20946.portrait\">{}</string>\n</map>\n";
            byte[] backup = zip(Pnc.ARMSX2_BACKUP, "{\"version\": 1}", "prefs/ARMSX2.xml", prefsXml, "files/sstates/game.p2s", new byte[5 << 20],
                    "files/covers/game.png", PNG, "files/inputprofiles/Default.touch.json", "{\"name\":\"Default\",\"layout\":{\"buttons\":[{\"id\":\"CROSS\",\"x\":0.5,\"y\":0.5,\"size\":64}]}}",
                    "files/inputprofiles/Thumbs.touch.json", profile);
            Pnc.Bundle bk = read("ARMSX2-backup-2.1.zip", backup);
            check(bk.layout != null && Math.abs(byId(bk.layout.screens.get(LAND), "a").x - 0.88f) < 1e-4 && bk.skins.isEmpty(), "the active profile of a backup");
            check(bk.left.contains("its other profiles (Default)") && bk.left.contains("1 game's own layout (by PlayStation 2 serial)"), "the rest named: " + bk.left);
            byte[] slim = Pnc.armsx2Backup(new ByteArrayInputStream(backup));
            check(slim != null && slim.length < 64 * 1024, "streamed down to its profiles and prefs: " + (slim == null ? -1 : slim.length));
            check(Pnc.armsx2Backup(new ByteArrayInputStream(pack)) == null, "a zip that is no backup");

            // ---- a RetroArch overlay, a skin alone, pictures that fill nothing beside a layout
            String cfg = "overlays = 1\noverlay0_normalized = true\noverlay0_descs = 1\noverlay0_desc0 = \"a,0.90,0.60,radial,0.04,0.0711\"\n";
            Pnc.Bundle ra = read("pad.cfg", cfg);
            check(ra.screensOnly && ra.taken == 1 && "RetroArch".equals(ra.source.get("from")), "a RetroArch overlay");
            Pnc.Bundle skin = read("Glow.zip", zip("a.png", PNG));
            check(skin.layout == null && skin.skins.containsKey("Glow") && "Glow".equals(skin.settings.get("skin")), "a skin alone");
            Pnc.Bundle loose = read("Overlay.zip", zip("pad.cfg", cfg, "pad.png", PNG, "back.png", PNG));
            check(loose.layout != null && loose.skins.isEmpty() && loose.left.contains("2 pictures that fill no control"), "pictures that fill nothing are named: " + loose.left);

            // ---- refused
            refused("These files hold more than one layout. Pick one layout, and its skin when it has one.", "a.touch.json", profile, "b.cfg", cfg);
            refused("This layout was made by a newer version of Peanuts. Update the app to use it.", "New.pnc", zip("controls.json", "{\"format\":\"peanuts-controls\",\"version\":3}"));
            refused("This file is not an on-screen controller layout.", "x.json", "{\"hello\":1}");
            refused("This file is not an on-screen controller layout.", "broken.pnc", new byte[] {'P', 'K', 3, 4, 1, 2});
            refused("It has no pictures for the controls. A skin's pictures are named after the control (a.png, dpad.png, stick_knob.png), "
                    + "as an ARMSX2 skin's are (ic_controller_cross_button.png), or listed in its skin.json.", "Junk.zip", zip("cat.png", PNG));
            check(Pnc.turned("20x11").equals("11x20") && Pnc.stem("C:\\x/Thumbs.touch.json").equals("Thumbs") && Pnc.stem(".zip").equals("Skin"), "helpers");
        } finally {
            deleteTree(tmp);
        }
        System.out.println("ok");
    }

    /** A version 2 file's controls.json */
    private static byte[] controls(byte[] pnc) throws IOException {
        try (java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(new ByteArrayInputStream(pnc))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) if (e.getName().equals(Pnc.ENTRY)) return z.readAllBytes();
        }
        throw new AssertionError("no " + Pnc.ENTRY);
    }

    private static ControlsDoc.Control byId(List<ControlsDoc.Control> cs, String id) {
        for (ControlsDoc.Control c : cs) if (c.id.equals(id)) return c;
        throw new AssertionError("no " + id);
    }

    private static String diff(Map<String, Object> a, Map<String, Object> b) {
        Map<String, String> d = new LinkedHashMap<>();
        for (String k : a.keySet()) if (!a.get(k).equals(b.get(k))) d.put(k, a.get(k) + " | " + b.get(k));
        for (String k : b.keySet()) if (!a.containsKey(k)) d.put(k, "(none) | " + b.get(k));
        return d.toString();
    }

    private static void deleteTree(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File c : in) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
