package dev.peanuts.touch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import dev.peanuts.ctl.Json;

/**
 * The controller layouts a game's build kit brings (its ux/*.pnc files), kept apart from the player's: the pref "kit_layouts@<title ID>" holds the kit's
 * name and its layouts, each by its own name, and a kit's install, update or removal replaces only that pref. Which layout the game draws is the player's
 * choice in "layout_choice@<title ID>": standard (the layout for all games), own (the game's own layout, layout@, GameLayouts) or kit:<name>. A game
 * without a choice draws its own layout when it has one, else the layout for all games, as before kits brought layouts. A kit layout is never edited: the
 * editor's change to it goes into a copy, the player's own layout (TouchControls.saveGame). Pure Java: checked on the JVM (KitLayoutsJvmTest).
 */
public final class KitLayouts {
    private KitLayouts() {}

    public static final String STANDARD = "standard", OWN = "own", KIT = "kit:";

    /** The pref of a game's kit layouts; null for a title ID that is not one */
    public static String key(String titleId) { return GameLayouts.key(titleId) == null ? null : "kit_layouts@" + titleId.toUpperCase(Locale.ROOT); }
    /** The pref of the layout a game draws (STANDARD, OWN or KIT + a kit layout's name); null for a title ID that is not one */
    public static String choiceKey(String titleId) { return GameLayouts.key(titleId) == null ? null : "layout_choice@" + titleId.toUpperCase(Locale.ROOT); }   // a kit's install and a game's page may spell it differently

    /** A kit's layouts as kept: the kit's name (for "from the … kit") and its layouts, each with a name of its own */
    public static final class Kit {
        public final String name;
        public final List<ControlsDoc> layouts;
        Kit(String name, List<ControlsDoc> layouts) { this.name = name; this.layouts = layouts; }
        public ControlsDoc named(String n) {
            for (ControlsDoc d : layouts) if (d.name.equals(n)) return d;
            return null;
        }
    }

    /** A game's kit layouts from the prefs; none (an empty kit) when it has none or the pref cannot be read */
    public static Kit read(Map<String, ?> prefs, String titleId) {
        List<ControlsDoc> out = new ArrayList<>();
        String name = "";
        Object pref = key(titleId) == null ? null : prefs.get(key(titleId));
        if (pref instanceof String) {
            try {
                Object root = Json.read((String) pref);
                if (root instanceof Map) {
                    Map<?, ?> m = (Map<?, ?>) root;
                    if (m.get("kit") instanceof String) name = (String) m.get("kit");
                    if (m.get("layouts") instanceof List) for (Object o : (List<?>) m.get("layouts")) {
                        if (!(o instanceof Map) || out.size() >= Presets.MAX) continue;
                        try { out.add(ControlsDoc.read(Json.write(o))); } catch (IllegalArgumentException e) { /* left out */ }
                    }
                }
            } catch (IllegalArgumentException e) { /* a broken pref: no kit layouts, the game draws what it would without */ }
        }
        return new Kit(name, out);
    }

    /**
     * The layouts a kit's files bring for its game, in the files' order: each file's (Pnc.forGame) own layout of the game, then its other layouts. A name
     * twice gets a number ("Racing 2"), as the player's Save as does; at most Presets.MAX. The bundles' layouts are taken out of them, so what stays in a
     * bundle (its settings and skins) can be kept as before without writing the game's own layout.
     */
    public static List<ControlsDoc> collect(List<Pnc.Bundle> forGame, String titleId) {
        List<ControlsDoc> out = new ArrayList<>();
        List<String> taken = new ArrayList<>();
        titleId = titleId.toUpperCase(Locale.ROOT);   // as forGame keeps it
        for (Pnc.Bundle b : forGame) {
            List<ControlsDoc> in = new ArrayList<>();
            if (b.games.containsKey(titleId)) in.add(b.games.get(titleId));
            if (b.presets.containsKey(titleId)) in.addAll(b.presets.get(titleId));
            b.games.remove(titleId);
            b.presets.remove(titleId);
            for (ControlsDoc d : in) {
                if (d.screens.isEmpty() || out.size() >= Presets.MAX) continue;
                ControlsDoc c = ControlsDoc.read(d.write());
                String n = Presets.clean(c.name);
                if (n.isEmpty()) n = "Layout";
                String u = n;
                for (int k = 2; taken.contains(u); k++) u = n + " " + k;
                c.name = u;
                taken.add(u);
                out.add(c);
            }
        }
        return out;
    }

    /**
     * The prefs a kit's install or update changes (each to its value, or null to remove it): its layouts replace the kit's ones before. The game draws the
     * kit's first layout when the player has no own layout for it and never chose; a choice of a kit layout that the update no longer has falls back to the
     * player's own layout, else the layout for all games. Without layouts it is remove.
     */
    public static Map<String, Object> install(Map<String, ?> now, String titleId, String kitName, List<ControlsDoc> layouts) {
        if (layouts.isEmpty()) return remove(now, titleId);
        Map<String, Object> e = new LinkedHashMap<>();
        List<Object> l = new ArrayList<>();
        for (ControlsDoc d : layouts) l.add(Json.read(d.write()));
        Map<String, Object> pref = new LinkedHashMap<>();
        pref.put("kit", kitName == null ? "" : kitName);
        pref.put("layouts", l);
        e.put(key(titleId), Json.write(pref));
        Object c = now.get(choiceKey(titleId));
        if (!(c instanceof String)) {
            if (!hasOwn(now, titleId)) e.put(choiceKey(titleId), KIT + layouts.get(0).name);
        } else if (((String) c).startsWith(KIT)) {
            String n = ((String) c).substring(KIT.length());
            boolean still = false;
            for (ControlsDoc d : layouts) still |= d.name.equals(n);
            if (!still) e.put(choiceKey(titleId), hasOwn(now, titleId) ? OWN : STANDARD);
        }
        return e;
    }

    /** The prefs a kit's removal changes: its layouts go; a choice of one of them goes too, so the game draws its own layout, else the layout for all games */
    public static Map<String, Object> remove(Map<String, ?> now, String titleId) {
        Map<String, Object> e = new LinkedHashMap<>();
        if (now.containsKey(key(titleId))) e.put(key(titleId), null);
        Object c = now.get(choiceKey(titleId));
        if (c instanceof String && ((String) c).startsWith(KIT)) e.put(choiceKey(titleId), null);
        return e;
    }

    /** Whether the game has a layout of its own the player made (layout@<title ID> that can be read and has a screen) */
    public static boolean hasOwn(Map<String, ?> prefs, String titleId) {
        Object s = GameLayouts.key(titleId) == null ? null : prefs.get(GameLayouts.key(titleId));
        if (!(s instanceof String)) return false;
        try { return !ControlsDoc.read((String) s).screens.isEmpty(); } catch (IllegalArgumentException e) { return false; }
    }

    /** The layout the game draws: its choice when that layout is there, else its own layout when it has one, else STANDARD */
    public static String choice(Map<String, ?> prefs, String titleId) {
        Object c = choiceKey(titleId) == null ? null : prefs.get(choiceKey(titleId));
        if (STANDARD.equals(c)) return STANDARD;
        if (c instanceof String && ((String) c).startsWith(KIT) && read(prefs, titleId).named(((String) c).substring(KIT.length())) != null) return (String) c;
        return hasOwn(prefs, titleId) ? OWN : STANDARD;
    }

    /** The kit layout a choice names (a copy, the kit's stays as it came), else null */
    public static ControlsDoc layout(Map<String, ?> prefs, String titleId, String choice) {
        if (choice == null || !choice.startsWith(KIT)) return null;
        ControlsDoc d = read(prefs, titleId).named(choice.substring(KIT.length()));
        return d == null ? null : ControlsDoc.read(d.write());
    }

    /** What the game's page lists, in order: STANDARD, OWN when the game has its own layout, then each kit layout */
    public static List<String> choices(Map<String, ?> prefs, String titleId) {
        List<String> out = new ArrayList<>();
        out.add(STANDARD);
        if (hasOwn(prefs, titleId)) out.add(OWN);
        for (ControlsDoc d : read(prefs, titleId).layouts) out.add(KIT + d.name);
        return out;
    }

    /** Whether the game's page offers a choice: the game has kit layouts or its own layout */
    public static boolean offered(Map<String, ?> prefs, String titleId) { return choices(prefs, titleId).size() > 1; }

    /** A choice as the player reads it: Standard, Yours, or "Racing, from the Mario Kart 8 Deluxe kit" (a comma: the app's screens join values with PUi.joined, which this plain Java has not) */
    public static String label(Map<String, ?> prefs, String titleId, String choice) {
        if (OWN.equals(choice)) return "Yours";
        if (choice == null || !choice.startsWith(KIT)) return "Standard";
        String kit = read(prefs, titleId).name;
        return choice.substring(KIT.length()) + (kit.isEmpty() ? ", from its kit" : ", from the " + kit + " kit");
    }
}
