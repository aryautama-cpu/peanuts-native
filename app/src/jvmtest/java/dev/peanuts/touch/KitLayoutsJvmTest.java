package dev.peanuts.touch;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** KitLayouts on the JVM (no argument; prints "ok" or throws): a build kit's layouts from two .pnc files, the layout a game draws, a kit's update and
 *  removal, and an edit of a kit layout kept as the player's own. Every file here is made by this test. */
public final class KitLayoutsJvmTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    private static final String GAME = "0100152000022000";

    private static ControlsDoc layout(String name, float ax) {
        ControlsDoc d = new ControlsDoc();
        d.name = name;
        List<ControlsDoc.Control> cs = Defaults.controls(true);
        for (ControlsDoc.Control c : cs) if (c.id.equals("a")) c.x = ax;
        d.screens.put("20x11", cs);
        return d;
    }

    /** A .pnc as a kit's ux/ holds it, read back and cut to the game (as TouchPage.keepKitControls does) */
    private static Pnc.Bundle file(Pnc.Bundle b) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Pnc.write(b, out);
        List<Pnc.Input> in = new ArrayList<>();
        in.add(new Pnc.Input("x.pnc", out.toByteArray()));
        return Pnc.forGame(Pnc.read(in, "20x11", 800, 440), GAME);
    }

    /** prefs after edits, as the app writes them (null removes) */
    private static Map<String, Object> apply(Map<String, Object> prefs, Map<String, Object> edits) {
        for (Map.Entry<String, Object> e : edits.entrySet()) { if (e.getValue() == null) prefs.remove(e.getKey()); else prefs.put(e.getKey(), e.getValue()); }
        return prefs;
    }

    public static void main(String[] args) throws Exception {
        check("kit_layouts@0100152000022000".equals(KitLayouts.key(GAME.toLowerCase(java.util.Locale.ROOT))) && "layout_choice@0100152000022000".equals(KitLayouts.choiceKey(GAME))
                && KitLayouts.key("nope") == null, "the prefs, the title ID in capitals");

        // ---- several layouts from two files: the game's own and its others from the first, the file's layout for all games from the second
        Pnc.Bundle a = new Pnc.Bundle();
        a.games.put(GAME, layout("Racing", 0.8f));
        a.presets.put(GAME, new ArrayList<>(List.of(layout("Menus", 0.7f), layout("Racing", 0.6f))));
        a.gameSettings.put(GAME, new java.util.TreeMap<>(Map.of("opacity", 0.9f)));
        Pnc.Bundle b = new Pnc.Bundle();
        b.layout = layout("One hand", 0.5f);
        List<Pnc.Bundle> files = List.of(file(a), file(b));
        List<ControlsDoc> kit = KitLayouts.collect(files, GAME);
        List<String> names = new ArrayList<>();
        for (ControlsDoc d : kit) names.add(d.name);
        check(names.equals(List.of("Racing", "Menus", "Racing 2", "One hand")), "every layout, a name twice numbered: " + names);
        check(files.get(0).games.isEmpty() && files.get(0).presets.isEmpty() && files.get(0).gameSettings.containsKey(GAME), "taken out of the files, their settings stay");
        check(Pnc.edits(files.get(0), new HashMap<>(), null, new HashMap<>()).keySet().stream().noneMatch(k -> k.startsWith("layout") || k.startsWith("presets")),
                "what is left writes no layout of the game");

        // ---- the first install: a player without a layout of their own draws the kit's first
        Map<String, Object> prefs = apply(new HashMap<>(), KitLayouts.install(new HashMap<>(), GAME, "Mario Kart 8 Deluxe", kit));
        check(KitLayouts.choice(prefs, GAME).equals("kit:Racing") && KitLayouts.layout(prefs, GAME, "kit:Racing").write().equals(kit.get(0).write()), "the kit's first is drawn");
        check(!prefs.containsKey(GameLayouts.key(GAME)), "the game's own layout is never written by a kit");
        check(KitLayouts.choices(prefs, GAME).equals(List.of("standard", "kit:Racing", "kit:Menus", "kit:Racing 2", "kit:One hand")) && KitLayouts.offered(prefs, GAME), "the page's list: " + KitLayouts.choices(prefs, GAME));
        check(KitLayouts.label(prefs, GAME, "kit:Menus").equals("Menus, from the Mario Kart 8 Deluxe kit") && KitLayouts.label(prefs, GAME, "standard").equals("Standard")
                && KitLayouts.label(prefs, GAME, "own").equals("Yours"), "the labels");
        check(!KitLayouts.offered(new HashMap<>(), GAME) && KitLayouts.choice(new HashMap<>(), GAME).equals("standard"), "a game with nothing: Standard, no choice offered");

        // ---- the player's own wins: a game with its own layout keeps drawing it, a choice made stays
        Map<String, Object> own = new HashMap<>();
        own.put(GameLayouts.key(GAME), layout("Mine", 0.4f).write());
        apply(own, KitLayouts.install(own, GAME, "Kit", kit));
        check(KitLayouts.choice(own, GAME).equals("own") && KitLayouts.choices(own, GAME).get(1).equals("own"), "their own layout stays in use: " + KitLayouts.choice(own, GAME));
        Map<String, Object> chose = new HashMap<>();
        chose.put(KitLayouts.choiceKey(GAME), "standard");
        apply(chose, KitLayouts.install(chose, GAME, "Kit", kit));
        check(KitLayouts.choice(chose, GAME).equals("standard"), "Standard chosen stays");

        // ---- an update: the kit's layouts replaced; a chosen name kept, a gone one falls back
        prefs.put(KitLayouts.choiceKey(GAME), "kit:Menus");
        List<ControlsDoc> next = List.of(layout("Menus", 0.3f), layout("New", 0.2f));
        apply(prefs, KitLayouts.install(prefs, GAME, "Mario Kart 8 Deluxe", next));
        check(KitLayouts.choice(prefs, GAME).equals("kit:Menus") && KitLayouts.layout(prefs, GAME, "kit:Menus").write().equals(next.get(0).write()), "Menus kept, the update's Menus drawn");
        check(KitLayouts.read(prefs, GAME).layouts.size() == 2 && KitLayouts.layout(prefs, GAME, "kit:Racing") == null, "the layouts before are gone");
        apply(prefs, KitLayouts.install(prefs, GAME, "Mario Kart 8 Deluxe", List.of(layout("Other", 0.1f))));
        check("standard".equals(prefs.get(KitLayouts.choiceKey(GAME))) && KitLayouts.choice(prefs, GAME).equals("standard"), "Menus gone: Standard, as there is no own layout");
        own.put(KitLayouts.choiceKey(GAME), "kit:Racing");
        apply(own, KitLayouts.install(own, GAME, "Kit", List.of(layout("Other", 0.1f))));
        check(KitLayouts.choice(own, GAME).equals("own"), "Racing gone: their own");
        own.put(KitLayouts.choiceKey(GAME), "kit:Nothing");
        check(KitLayouts.choice(own, GAME).equals("own"), "a choice of a layout that is not there draws their own");

        // ---- removal: the layouts and a choice of one go; the game draws its own, else Standard
        own.put(KitLayouts.choiceKey(GAME), "kit:Other");
        apply(own, KitLayouts.remove(own, GAME));
        check(!own.containsKey(KitLayouts.key(GAME)) && !own.containsKey(KitLayouts.choiceKey(GAME)) && KitLayouts.choice(own, GAME).equals("own") && own.containsKey(GameLayouts.key(GAME)), "removed: their own");
        apply(chose, KitLayouts.remove(chose, GAME));
        check("standard".equals(chose.get(KitLayouts.choiceKey(GAME))) && KitLayouts.choices(chose, GAME).size() == 1, "Standard chosen stays; nothing left to offer");
        check(KitLayouts.install(new HashMap<>(), GAME, "Kit", List.of()).isEmpty(), "a kit without layouts writes nothing");
        check(KitLayouts.read(Map.of(KitLayouts.key(GAME), "not json"), GAME).layouts.isEmpty(), "a broken pref: no kit layouts");

        // ---- an edit of a kit layout: a copy becomes the player's own (TouchControls.saveGame), theirs before kept among the others, the kit's unchanged
        Map<String, Object> ed = apply(new HashMap<>(), KitLayouts.install(new HashMap<>(), GAME, "Kit", kit));
        ed.put(GameLayouts.key(GAME), layout("Racing", 0.4f).write());   // the player's own, by chance of the same name
        ed.put(KitLayouts.choiceKey(GAME), "kit:Racing");
        ControlsDoc drawn = KitLayouts.layout(ed, GAME, KitLayouts.choice(ed, GAME));
        Presets.Set s = Presets.saveAs(new Presets.Set(ControlsDoc.read((String) ed.get(GameLayouts.key(GAME))), new ArrayList<>()), drawn, drawn.name);
        ControlsDoc mine = GameLayouts.with(s.active, "20x11", Defaults.controls(true));
        check(s.active.name.equals("Racing 2") && s.others.size() == 1 && s.others.get(0).name.equals("Racing"), "the copy named apart, their own before kept");
        check(!mine.write().equals(drawn.write()) && KitLayouts.layout(ed, GAME, "kit:Racing").write().equals(kit.get(0).write()), "the change in the copy, the kit's layout as it came");
        drawn.screens.clear();
        check(!KitLayouts.layout(ed, GAME, "kit:Racing").screens.isEmpty(), "the layout drawn is a copy: changing it never changes the kit's");
        System.out.println("ok");
    }
}
