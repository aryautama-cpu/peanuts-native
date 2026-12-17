package dev.peanuts.app;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A game's page (MainActivity.gameSettings: ⋯ on its card, or a long press; Back returns to Home): the game's name with Play, then tabs. **Performance** is the game's
 * settings for speed and picture: resolution, upscaler, frame rate cap, GPU driver and the testers' settings; **Game** the profile's options, Game language and
 * controls. All are stored per title ID (Prefs.gameKey,
 * GpuDriver.choice). Each starts as "Default", which follows the main screen's Settings (global), or this phone's recommendation (Recommend); a value set here wins
 * for this game only. The in-game panel's frame rate cap is this game's too. GameActivity reads them at start. **Saves** and **Storage** are the game's
 * actions (MainActivity.gameTab).
 * <p>
 * Performance: a chip with the GPU and the driver the game starts with, Recommended / Custom where the profile recommends settings for this phone, then the
 * sections Picture, Speed and Advanced; Game has Game options and Controls. A phone shows them one under the other, Advanced folded; a wide window (an unfolded foldable, a
 * tablet, landscape) shows a rail of the sections at the left and the one picked at the right. A row is one line of title over a line that says its value (a
 * switch's line says what its state does: Ui.Setting.says).
 */
final class GameSettings {
    private GameSettings() {}

    static final String PERFORMANCE = "performance", GAME = "game", SAVES = "saves", STORAGE = "storage";

    /** The tab, the section the rail shows on a wide window, and whether Advanced is open on a narrow one: kept while the app runs, so the page built again after a choice keeps its place */
    private static String tab = PERFORMANCE;
    private static String shown = "picture";
    private static boolean advancedOpen;
    private static boolean custom;   // the player picked Custom while nothing was changed yet (else the choice follows the changed count)
    private static String customFor;

    /** Opens a game's page (a tap on its tile) at its first tab */
    static void open(MainActivity a, Game g) {
        tab = Profile.missing(g.titleId, g.name) == null ? PERFORMANCE : SAVES;   // a game this app has no profile for has no settings
        a.gameSettings(g);
    }

    static void openOn(MainActivity a, Game g, String t) { tab = t; GamePagePort.at(t); a.gameSettings(g); }   // at a tab: a user's save in Settings › Users opens its game's Saves tab (UserSaves.open); the page in areas opens at Saves

    private static final java.util.Map<String, Boolean> UPDATE = new java.util.concurrent.ConcurrentHashMap<>();   // pack folder: the last answer of the check below
    private static final dev.peanuts.ui.OffMain UPDATE_CHECK = new dev.peanuts.ui.OffMain(
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "peanuts-shader-update")), new android.os.Handler(android.os.Looper.getMainLooper())::post);

    /**
     * An optional shader update (Pack.shaderUpdateAvailable): this app version makes its games' shaders in a newer way; the game plays with the ones it has until the player
     * updates them. Shown on every tab of the game's page, under the tabs, with the button and no time promised (a game's whole shader set is made again on the phone).
     * Whether to offer it reads the header of every older library of the pack (ShaderLibs.playable): on an SD card a build was writing to, that held the main thread
     * past Android's 5 s (an ANR on 0.1.10). The page shows the answer last read for the pack and asks again off the main thread (OffMain); an answer that changed
     * builds the page once more, while it still shows the game
     */
    private static void shaderUpdateCard(MainActivity a, LinearLayout content, Game g) {
        if (Profile.of(g.titleId) == null) return;
        String key = g.packDir, id = g.titleId;
        File game = new File(g.gameDir), pack = new File(g.packDir);
        Boolean shown = UPDATE.get(key);
        // shortcut: a check of another game still running starts none for this one (OffMain); its card comes with the page's next build, upgrade to a queue if that shows
        UPDATE_CHECK.run(() -> game.exists() && Pack.shaderUpdateAvailable(pack, id), () -> !a.isFinishing(), now -> {
            Boolean was = UPDATE.put(key, now);
            if (now != (was != null && was)) a.gameSettingsAgainFor(id);
        }, e -> android.util.Log.w("GameSettings", "shader update check: " + e));   // no card: the game plays as it is
        if (shown == null || !shown) return;
        LinearLayout card = Ui.add(content, Ui.card(a), 12);
        card.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
        card.addView(Ui.text(a, "Shader update available", 15, R.color.pn_text, 700));
        TextView t = Ui.add(card, Ui.small(a, "Optional: the game plays as it does now. This version of " + a.getString(R.string.app_name) + " makes shaders with an updated translator. "   // the app's own name (upstream: "Banana Native")
                + "Updating makes this game's shaders again on the phone, which can take a long time for a big game: keep the phone charging."), 6);
        t.setTextSize(13);
        Ui.add(card, Ui.action(a, 0, "Update shaders", Ui.Kind.PRIMARY, v -> a.updateShaders(g)), 10);
    }

    /** A controller's L1 / R1: the next (+1) or previous (-1) tab of the game's page, round; false when there is nothing to switch to */
    static boolean stepTab(Game g, int delta) {
        if (dev.peanuts.mods.CheatsPage.stepTab(g.titleId, delta)) return true;   // on Mods & Cheats, L1 / R1 switch Cheats and Mods
        { Boolean s = GamePagePort.step(g, delta); if (s != null) return s; }   // the page in areas: L1 / R1 step its areas (dev.peanuts.ui.GamePage)
        String[] keys = Profile.missing(g.titleId, g.name) == null ? new String[] {PERFORMANCE, GAME, SAVES, STORAGE} : new String[] {SAVES, STORAGE};
        int cur = Math.max(0, Arrays.asList(keys).indexOf(tab));
        int next = PadPanel.tab(cur, delta, keys.length);
        if (next == cur) return false;
        tab = keys[next];
        return true;
    }

    /** One section of the page: its rail entry and label, its card of rows, and a small line under the card */
    private static final class Section {
        final String key, emoji, label;
        final LinearLayout rows;
        final List<String> titles = new ArrayList<>();
        String info;

        Section(MainActivity a, String key, String emoji, String label) { this.key = key; this.emoji = emoji; this.label = label; rows = Ui.listCard(a); }

        boolean empty() { return rows.getChildCount() == 0; }

        Ui.Setting add(Ui.Setting s) { rows.addView(s.view); titles.add(s.title.getText().toString()); return s; }
    }

    /** Builds the page into content (Ui.page's column); again builds it once more after a choice (keeping the place), close returns to Home */
    static void build(MainActivity a, LinearLayout content, Game g, Runnable again, Runnable close) {
        if (GamePagePort.build(a, content, g, again, close)) return;   // the page in areas: the game at the left, its areas at the right (dev.peanuts.ui.GamePage)
        if (dev.peanuts.mods.CheatsPage.build(a, content, g.titleId, g.name, g.gameDir, g.packDir, again, close)) return;   // Mods & Cheats open: its page here (Back returns)
        String id = g.titleId;
        if (!id.equals(customFor)) { customFor = id; custom = false; }
        boolean wide = a.getResources().getConfiguration().screenWidthDp >= 600 && !GamePagePort.harvesting();   // its rows taken for the page in areas: the column with every section
        String missing = Profile.missing(id, g.name);
        content.addView(header(a, g, missing == null, wide, close));
        String[] keys = missing == null ? new String[] {PERFORMANCE, GAME, SAVES, STORAGE} : new String[] {SAVES, STORAGE};
        String[] labels = missing == null ? new String[] {"Performance", "Game", "Saves", "Storage"} : new String[] {"Saves", "Storage"};
        int t = Math.max(0, Arrays.asList(keys).indexOf(tab));
        tab = keys[t];
        Ui.add(content, Ui.tabs(a, labels, t, k -> { tab = keys[k]; a.gameSettingsTop(); }), 4);
        if (missing != null) Ui.add(content, Ui.small(a, missing), 12);
        if (Edition.offered(g)) {   // a set with a Switch 2 Edition (program 1) whose profile this APK has: which one Play starts (Edition); one save for both
            LinearLayout ed = Ui.add(content, Ui.listCard(a), 12);
            boolean on = Edition.on(a, id);
            Ui.Setting s = new Ui.Setting(a, "🎮", "Switch 2 Edition", null)
                    .value(on ? "Play starts the Switch 2 Edition (its own pack). Same save as the Switch game." : "Play starts the Switch game. Turn on for the Switch 2 Edition; the save is shared.")
                    .toggle(a, on, (b, x) -> { Edition.set(a, id, x); again.run(); });
            ed.addView(s.view);
        }
        shaderUpdateCard(a, content, g);
        if (!tab.equals(PERFORMANCE) && !tab.equals(GAME)) { a.gameTab(content, g, tab.equals(SAVES)); return; }
        boolean perf = tab.equals(PERFORMANCE);
        if (perf) Ui.add(content, Ui.statusChip(a, chipText(a, id)), 12, Ui.wrap());
        TextView hint = Ui.add(content, Ui.small(a, "For this game only. Default follows Settings."), 6);
        hint.setPadding(Ui.dp(a, 4), 0, Ui.dp(a, 4), 0);

        // Recommended settings for this phone (game.tsv recommend rows: Recommend, Prefs.recommended): Recommended / Custom over the recommended values in a line, and on each
        // row of such a setting a tag (Recommended, or Changed with a "Recommended: …" line), kept current by refresh after every toggle. Without a recommendation, no choice
        java.util.Map<String, Ui.Setting> recRows = new java.util.HashMap<>();
        Runnable[] refresh = {() -> {}};
        List<Recommend.State> states = Prefs.recStates(a, id);
        String recLine = Recommend.line(states, (s, v) -> Prefs.recCardName(a, id, s, v));
        if (recLine != null) {
            // the card shows on Performance; on Game it is built off the page, so the rows it tags (Full vegetation) keep their Recommended / Changed tags
            LinearLayout card = Ui.add(perf ? content : new LinearLayout(a), Ui.card(a), 12);
            card.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
            card.addView(Ui.text(a, "Recommended for this phone", 15, R.color.pn_text, 700));
            Ui.Segmented[] seg = new Ui.Segmented[1];
            seg[0] = Ui.add(card, new Ui.Segmented(a, new String[] {"Recommended", "Custom"}, 0, k -> {
                if (k == 1) { custom = true; refresh[0].run(); return; }   // Custom keeps the player's values: nothing to change
                if (Recommend.changedCount(Prefs.recStates(a, id)) == 0) { custom = false; refresh[0].run(); return; }
                new dev.peanuts.ui.Sheet(a).setTitle("Use recommended \u00b7 " + g.name)
                        .setMessage("The settings you changed for this game that have a recommendation for this phone take it again. Your other settings stay.")
                        .setPositiveButton("Use recommended", (x, w) -> { Prefs.backToRecommended(a, id); custom = false; again.run(); })
                        .setNegativeButton("Cancel", (x, w) -> seg[0].select(1)).setOnCancelListener(x -> seg[0].select(1)).show();
            }), 10);
            TextView values = Ui.add(card, Ui.body(a, recLine), 8);
            values.setTextSize(14);
            TextView changed = Ui.add(card, Ui.small(a, ""), 2);
            refresh[0] = () -> {
                List<Recommend.State> now = Prefs.recStates(a, id);
                for (Recommend.State st : now) { Ui.Setting r = recRows.get(st.setting); if (r != null) decorate(a, id, r, st); }
                int n = Recommend.changedCount(now);
                String l = Recommend.line(now, (s, v) -> Prefs.recCardName(a, id, s, v)), c = Recommend.changedLine(n);
                if (n > 0) custom = false;   // the changed count decides from here on
                seg[0].select(n > 0 || custom ? 1 : 0);
                if (l != null) values.setText(l);
                changed.setText(c != null ? c + " Recommended puts them back." : custom ? "Your own values stay: change any setting below." : "");
                changed.setVisibility(changed.length() == 0 ? View.GONE : View.VISIBLE);
            };
        }

        Section picture = new Section(a, "picture", "🖼️", "Picture"), speed = new Section(a, "speed", "⏱️", "Speed"),
                options = new Section(a, "options", "🌿", "Game options"), controls = new Section(a, "controls", "🕹️", "Controls"),
                advanced = new Section(a, "advanced", "🧪", "Advanced");
        picture.info = "The in-game panel changes the upscaler and the window while the game runs; the rest applies at the next start.";
        speed.info = "The in-game panel changes the frame rate cap, Hold 60 fps, Full game speed and frame generation while the game runs.";
        Profile prof = Profile.of(id);
        if (prof == null || prof.options.stream().noneMatch(o -> o.live)) options.info = "These apply at the next start.";
        advanced.info = "For testing and troubleshooting.";

        // ---- Picture ----
        List<ResPresets.Preset> rps = ResPresets.presets(prof);
        boolean simple = Prefs.simpleRes(a, id);   // a game with Resolution presets and the tester rows off (Settings › Help): Resolution's choices alone, no Advanced, Upscaler or Dynamic resolution
        if (!rps.isEmpty()) {   // a profile with res_preset rows: one Resolution (window and 3D scene together, ResPresets); Advanced shows the two settings apart
            String rc = Prefs.resolutionChoice(a, id);
            picture.add(track(recRows, Recommend.RES_PRESET, prepared(new Ui.Setting(a, "🖼️", "Resolution", v -> presets(a, g, again)), presetValue(a, g, rps, rc, simple)).note(ResPresets.NOTE).chevron(a)));
            if (ResPresets.ADVANCED.equals(rc) && !simple) {
                if (prof.hasResolution()) picture.add(new Ui.Setting(a, "🪟", "Window", v -> resolution(a, g, again)).value(windowLabel(a, id)).chevron(a).sub());
                if (!SceneRes.presets(prof).isEmpty())
                    picture.add(prepared(new Ui.Setting(a, "🎬", "3D scene", v -> scene(a, g, again)), sceneValue(a, g, SceneRes.presets(prof))).chevron(a).sub());
            }
        } else {
            if (prof != null && prof.hasResolution())   // only where it does something: a profile with window_fn or graphics_scale rows
                picture.add(new Ui.Setting(a, "🖼️", "Resolution", v -> resolution(a, g, again)).value(windowLabel(a, id)).chevron(a));
            if (!SceneRes.presets(prof).isEmpty())   // a profile with scene_scale rows but no presets: the 3D scene below the window by the game's own palette (SceneRes)
                picture.add(prepared(new Ui.Setting(a, "🎬", "3D scene", v -> scene(a, g, again)), sceneValue(a, g, SceneRes.presets(prof))).chevron(a));
        }
        { Ui.Setting cm = ScreenMode.row(a, g, again); if (cm != null) picture.add(cm); }   // Console mode (Docked / Handheld)
        { Ui.Setting rs = ResScale.row(a, g, again); if (rs != null) picture.add(rs); }   // Resolution scale (the host's DM_RES_SCALE)
        if (simple) {   // the Upscaler stays as stored (GameActivity reads the preference); only testers change it for a game with Resolution presets
        } else if (Prefs.dlssGame(id)) {   // a game on the DLSS stand-in (game.tsv dlss_standin): its Upscaler is the stand-in (GSR2's sliders under GSR 2, the sharpness under FSR 1)
            int dm = GameUpscaler.dlssMode(a, id);
            picture.add(track(recRows, Recommend.UPSCALER, new Ui.Setting(a, "🔍", "Upscaler", v -> dlssMode(a, g, again)).value(shortName(DlssTune.MODE_NAMES[dm])).chevron(a)));
            if (DlssTune.showsClarity(dm))
                picture.add(new Ui.Setting(a, "🌀", "Motion clarity", v -> clarity(a, g, again)).value(dflt(GameUpscaler.ownClarity(a, id), DlssTune.clarityName(GameUpscaler.clarity(a, id)))).chevron(a).sub());
            if (DlssTune.showsSharp(dm))
                picture.add(new Ui.Setting(a, "✨", DlssTune.sharpTitle(dm), v -> dlssSharp(a, g, again)).value(dflt(GameUpscaler.ownDlssSharp(a, id), DlssTune.sharpName(GameUpscaler.dlssSharp(a, id)))).chevron(a).sub());
        } else {
            picture.add(track(recRows, Recommend.UPSCALER, new Ui.Setting(a, "🔍", "Upscaler", v -> upscaler(a, g, again)).value(shortName(GameUpscaler.MODES[GameUpscaler.mode(a, id)])).chevron(a)));
            if (GameUpscaler.mode(a, id) == GameUpscaler.MODE_FSR)   // only with FSR 1 chosen
                picture.add(new Ui.Setting(a, "✨", "FSR sharpness", v -> sharpness(a, g, again)).value(dflt(GameUpscaler.ownSharp(a, id), GameUpscaler.sharpName(a, id))).chevron(a).sub());
        }
        picture.add(new Ui.Setting(a, "📺", "Display", v -> display(a, g, again)).value(displayLabel(a, g)).chevron(a));   // displayLabel (Fill; the opened card's, #701 review)
        picture.add(new Ui.Setting(a, "📼", "CRT filter", v -> crt(a, g, again)).value(CrtFilter.label(CrtFilter.mode(a, id))).chevron(a));   // CrtFilter
        if (!aspects(prof).isEmpty())   // a profile with a native aspect mod (game.tsv variant rows labelled w:h)
            picture.add(new Ui.Setting(a, "🔳", "Aspect ratio", v -> aspect(a, g, again)).value(aspectLabel(a, id)).chevron(a));

        // ---- Speed ----
        Ui.Setting cap = speed.add(track(recRows, Recommend.FPS_CAP, new Ui.Setting(a, "⏱️", "Frame rate cap", v -> cap(a, g, again)).value(capLabel(a, id)).chevron(a)));
        if (Prefs.limited(id) && Prefs.presentOnly(id)) { cap.badge("Experimental"); speed.info += " " + Prefs.PRESENT_ONLY_NOTE; }
        if (Prefs.limited(id) && Prefs.fpsVariant(id)) speed.info += " " + Prefs.FPS_VARIANT_NOTE;   // the cap starts another version of the game (Profile.fpsVariant)
        if (Prefs.steps(id)) {   // a framework of whole steps a frame (fps_steps): Hold 60 fps keeps one step at the cap of 60. The in-game panel changes it live
            Ui.Setting hold = new Ui.Setting(a, "🎯", "Hold 60 fps", null).toggle(a, Prefs.hold60(a, id), (b, on) -> { Prefs.hold60(a, id, on); refresh[0].run(); });
            hold.says("Never drops to 30; less even under 60", "Drops to 30 when 60 does not hold");
            speed.add(track(recRows, Recommend.HOLD60, hold));
        }
        if (Prefs.paced(id)) {   // the game's speed follows its measured frame rate (fps_decouple sead); off: as on the console. The in-game panel changes it live
            Ui.Setting full = new Ui.Setting(a, "🏃", "Full game speed", null).toggle(a, Prefs.decouple(a, id), (b, on) -> Prefs.decouple(a, id, on));
            full.says("Normal speed when the frame rate drops", "Slows down with the frame rate");
            speed.add(full);
        }
        if (Prefs.drsGame(id) && !simple)   // the host's dynamic resolution slider: testers only for a game with Resolution presets (Quality is the game's own dynamic resolution)
            speed.add(track(recRows, Recommend.DRS, new Ui.Setting(a, "📏", "Dynamic resolution", v -> drs(a, g, again)).value(drsValue(Prefs.drs(a, id))).chevron(a)));
        if (BuildConfig.NX_LSFG)   // the generator for this game (Lsfg.choice), a list as the Upscaler's; its target, multiplier and motion estimation stay Settings' for every game
            speed.add(new Ui.Setting(a, "✨", "Frame generation", v -> frameGen(a, g, again)).value(Lsfg.summary(a, id)).chevron(a));
        speed.add(track(recRows, Recommend.DRIVER, new Ui.Setting(a, "🎮", "GPU driver", v -> dev.peanuts.ui.DriverActivity.openForGame(a, g.titleId, g.name)).value(driverShort(a, id)).chevron(a)));   // the full GPU driver page, scoped to this game

        // ---- Game options: the profile's own switches ----
        if (prof != null && prof.vegetationDetail) {
            Ui.Setting vegetation = new Ui.Setting(a, "🌿", "Full vegetation", null)
                    .toggle(a, Prefs.fullVegetation(a, id), (button, on) -> { Prefs.fullVegetation(a, id, on); refresh[0].run(); });
            vegetation.says("All grass and foliage", "Less grass and foliage, less GPU work");
            options.add(track(recRows, Recommend.VEGETATION, vegetation));
        }
        if (Prefs.skipLayersGame(id)) {   // a game whose profile names layers the picture covers anyway (game.tsv skip_layers)
            Ui.Setting hid = new Ui.Setting(a, "🚀", "Hidden layers off", null).toggle(a, Prefs.skipLayers(a, id), (b, on) -> { Prefs.skipLayers(a, id, on); refresh[0].run(); });
            hid.badge("Experimental").says("Skips layers drawn over later", "Draws every layer");
            options.add(track(recRows, Recommend.SKIP_LAYERS, hid));
        }
        if (prof != null && !prof.options.isEmpty()) {
            File packDir = g.packDir != null ? new File(g.packDir) : null;
            java.util.Map<String, Ui.Setting> rowSettings = new java.util.LinkedHashMap<>();
            boolean[] updating = new boolean[1];

            Runnable updateRows = () -> {
                updating[0] = true;
                try {
                    for (Profile.Option opt : prof.options) {
                        Ui.Setting s = rowSettings.get(opt.env);
                        if (s == null) continue;
                        Profile.Option source = Profile.findImpliedBy(prof.options, opt, env -> Prefs.gameOption(a, id, env));
                        boolean supported = opt.isSupported(packDir);
                        s.value(opt.description);   // always what it does; what it needs, or what turned it on, on a line of its own
                        // needs=<marker>: the rewriter's patch of the game's code that Prepare makes (main.fixups.tsv), not the shaders
                        s.status(!supported ? "Needs Prepare again: patches the game's code (Storage › Prepare again)" : source != null ? "Turned on by " + source.label : null);
                        if (source != null) {
                            s.toggle.setChecked(true);
                            s.toggle.setEnabled(false);
                            s.view.setAlpha(0.6f);
                        } else {
                            s.toggle.setChecked(Prefs.gameOption(a, id, opt.env));
                            s.toggle.setEnabled(true);
                            s.view.setAlpha(1.0f);
                        }
                    }
                } finally {
                    updating[0] = false;
                }
            };

            java.util.Set<String> groupsShown = new java.util.HashSet<>();   // option groups
            for (Profile.Option opt : prof.options) {
                // an option group is one row at its first member's place, a radio choice like the Frame rate cap (optionGroup)
                if (!opt.group.isEmpty()) {
                    Profile.OptionGroup grp = null;
                    for (Profile.OptionGroup x : prof.optionGroups) if (x.name.equals(opt.group)) grp = x;
                    if (grp != null && groupsShown.add(grp.name)) options.add(optionGroupRow(a, g, prof, grp, packDir, again));
                    continue;
                }

                Ui.Setting setting = new Ui.Setting(a, optionIcon(opt.env), opt.label, null)
                        .toggle(a, Prefs.gameOption(a, id, opt.env), (button, checked) -> {
                            if (updating[0]) return;
                            Prefs.gameOption(a, id, opt.env, checked);
                            updateRows.run();
                            refresh[0].run();
                        });
                rowSettings.put(opt.env, setting);
                options.add(track(recRows, Recommend.OPTION + opt.env, setting));
            }
            updateRows.run();
        }

        // was "if (Prefs.cheatsGame(id)) CheatsUi.rows(a, g, options::add, again);": every game's cheats are on Mods & Cheats (the row below, dev.peanuts.mods.CheatsPage)
        if (LinkPlay.has(id))
            options.add(new Ui.Setting(a, "🔗", "Link Play", v -> LinkPlay.dialog(a, g, again)).value(LinkPlay.label(a, id)).chevron(a));
        options.add(new Ui.Setting(a, "🌐", "Game language", v -> language(a, g, again)).value(GameLanguage.label(Prefs.gameLang(a, id), phoneTag())).chevron(a));   // not a tester's knob: with the game's options, never folded
        if (dev.peanuts.amiibo.AmiiboSwitch.offered(a, id)) options.add(new Ui.Setting(a, "🏷️", "amiibo", null).toggle(a, dev.peanuts.amiibo.AmiiboSwitch.on(a, id), (b, on) -> dev.peanuts.amiibo.AmiiboSwitch.game(a, id, on)).says(dev.peanuts.amiibo.AmiiboSwitch.ON, dev.peanuts.amiibo.AmiiboSwitch.OFF));   // amiibo for this game (#582), with its options above Mods & Cheats: off unless turned on here or for every game in Settings › Users

        // ---- Controls ----
        controls.add(new Ui.Setting(a, "📳", "Rumble", null).toggle(a, Prefs.rumble(a, id), (b, on) -> Prefs.rumble(a, id, on)).says("The controller, or the phone without one", "No rumble"));
        controls.add(new Ui.Setting(a, "🕹️", "Button mapping", v -> PadMapUi.forGame(a, g, again)).value(PadMapUi.label(a, id)).chevron(a));
        controls.add(new Ui.Setting(a, "🎮", "On-screen controller", v -> TouchPage.open(a, id, g.name)).value(TouchPage.gameLabel(a, id)).chevron(a));   // this game's own settings and layout
        java.util.Map<String, ?> touch = Prefs.open(a, "touch_controls").getAll();
        if (dev.peanuts.touch.KitLayouts.offered(touch, id))   // its build kit brought layouts, or the player made one: which one the game draws
            controls.add(new Ui.Setting(a, "🧩", "Controller layout", v -> controllerLayout(a, g, again))
                    .value(dev.peanuts.touch.KitLayouts.label(touch, id, dev.peanuts.touch.KitLayouts.choice(touch, id))).chevron(a));
        controls.add(new Ui.Setting(a, "🎯", "Motion sensitivity", v -> motionSens(a, g, again)).value(Prefs.MOTION_NAMES[Prefs.motionSens(a, id)]).note("How far the phone's gyro turns the aim; from the next start").chevron(a));
        // the Xbox button labels row is removed (owner 2026-11-26; Prefs.dropXboxSwap)

        // ---- Advanced: for testers ----
        advanced.add(new Ui.Setting(a, "⏲️", "GPU timing", v -> gpuTiming(a, g, again)).value(gpuTsLabel(a, id)).note("What the game's GPU timestamps measure: per segment lets its dynamic resolution see the real GPU time").chevron(a));
        // Speed-ups that pay off most on Qualcomm's driver (fewer draws for the GPU, less CPU a render pass); off by default (with either on, a tester lost the GPU on Adreno 830
        // with Turnip in 1-2 of 5 starts: open), each one can be turned on alone
        advanced.add(new Ui.Setting(a, "🧩", "Instanced draws", null).toggle(a, Prefs.instancedDraws(a, id), (b, on) -> Prefs.instancedDraws(a, id, on))
                .says("Repeated meshes drawn as one", "One draw per mesh"));
        advanced.add(new Ui.Setting(a, "🧱", "Classic render passes", null).toggle(a, Prefs.classicPasses(a, id), (b, on) -> Prefs.classicPasses(a, id, on))
                .says("Less CPU a pass on Qualcomm's driver", "Dynamic rendering"));
        Ui.Setting pso = new Ui.Setting(a, "🧵", "Background pipelines", null).toggle(a, Prefs.psoAsync(a, id), (b, on) -> { Prefs.psoAsync(a, id, on); refresh[0].run(); })
                .says("A short pop-in, not a stutter", "Made when first drawn: may stutter");
        advanced.add(track(recRows, Recommend.PSO_ASYNC, pso));
        advanced.add(new Ui.Setting(a, "💾", "RAM saver", null).toggle(a, Prefs.ramSaver(a, id), (b, on) -> Prefs.ramSaver(a, id, on))
                .says("Texture data in a file: needs GBs free", "Texture data in compressed RAM"));
        advanced.add(new Ui.Setting(a, "⚡", "Use fast cores", null).toggle(a, Prefs.pinThreads(a, id), (b, on) -> Prefs.pinThreads(a, id, on))
                .says("Busy threads off the small cores", "Android places the threads"));
        advanced.add(new Ui.Setting(a, "⏸️", "Pause on return", null).toggle(a, Prefs.pauseOnReturn(a, id), (b, on) -> Prefs.pauseOnReturn(a, id, on))
                .says("Back from the background: paused until a tap", "Back from the background: runs at once"));
        Ui.Setting advRow = new Ui.Setting(a, "🛠️", "Advanced switches", null).chevron(a);   // every switch for this game, by area, with search (AdvancedPage.java)
        advRow.view.setOnClickListener(v -> AdvancedPage.show(a, id, g.name, again));
        advRow.value(AdvancedSettings.count(a, id) == 0 ? "Search every switch; each starts at Auto" : AdvancedSettings.count(a, id) + " set");
        advanced.add(advRow);
        String env = Prefs.gameEnv(a, id);
        int envLines = env.isEmpty() ? 0 : env.split("\n").length;
        advanced.add(new Ui.Setting(a, "📝", "Extra environment", v -> env(a, g, again))
                .value(envLines == 0 ? "None" : envLines + (envLines == 1 ? " line: " : " lines: ") + env.replace('\n', ' ')).chevron(a));

        options.rows.addView(dev.peanuts.mods.CheatsPage.entry(a, id, g.name, g.gameDir, g.packDir, again));   // Mods & Cheats, above Companion: its page has the cheats and the Mods section (install, on/off, delete; a code mod's build with mods)
        options.rows.addView(dev.peanuts.settings.CompanionSection.view(a, id, dev.peanuts.settings.CompanionSection.root(g.packDir)));   // the Companion section (install/update/remove, second screen)
        Section[] all = GamePagePort.harvesting() ? new Section[] {picture, speed, options, controls, advanced} : perf ? new Section[] {picture, speed, advanced} : new Section[] {options, controls};   // Performance: what changes speed and picture; Game: the game's own options, language and controls   // the page in areas takes every section's rows from one build
        View reset = recLine != null ? null : Ui.button(a, "Reset to defaults", Ui.Kind.SOFT, v -> new dev.peanuts.ui.Sheet(a).setTitle("Reset to defaults \u00b7 " + g.name)
                .setMessage("The game will follow global settings. Extra environment lines are kept.")
                .setPositiveButton("Reset", (x, w) -> { Prefs.resetGame(a, id); again.run(); }).setNegativeButton("Cancel", null).show());
        if (wide) rail(a, content, all, reset, again);
        else column(a, content, all, reset);
        refresh[0].run();   // the tags, the Recommended: lines and the choice's changed line
    }

    /**
     * The page's header: Back, the game's name and Play. A wide window has them in one row; a phone has Back and Play in a row and the name under them across the whole
     * width, two lines at most (a long name a little smaller), so a name like "The Legend of Zelda: Ocarina of Time" is not cut
     */
    private static LinearLayout header(MainActivity a, Game g, boolean play, boolean wide, Runnable close) {
        LinearLayout out = new LinearLayout(a);
        out.setOrientation(LinearLayout.VERTICAL);
        LinearLayout h = Ui.row(a);
        h.setMinimumHeight(Ui.dp(a, 56));
        h.addView(Ui.back(a, v -> close.run()));
        TextView t = Ui.text(a, g.name, g.name.length() > 30 ? 19 : 22, R.color.pn_text, 800);
        t.setMaxLines(2);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setAccessibilityHeading(true);
        if (wide) {
            t.setPadding(Ui.dp(a, 14), 0, Ui.dp(a, 8), 0);
            h.addView(t, Ui.weight());
        } else h.addView(Ui.spacer(a));
        if (play) {
            android.widget.Button b = Ui.button(a, "Play", Ui.Kind.PRIMARY, dev.peanuts.ui.Feel.launch(v -> a.launch(g)));   // Play is the heavy word, and Home fades out over the game
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(Ui.icon(a, R.drawable.ic_play, R.color.pn_on_primary), null, null, null);
            b.setCompoundDrawablePadding(Ui.dp(a, 4));
            b.setPadding(Ui.dp(a, 14), 0, Ui.dp(a, 18), 0);
            h.addView(b, Ui.wrap());
        }
        out.addView(h);
        if (!wide) {
            t.setPadding(Ui.dp(a, 4), 0, Ui.dp(a, 4), 0);
            Ui.add(out, t, 4);
        }
        // the dump's version and publisher ("1.2.1 · Nintendo": a .nup's meta block, a folder's control data), under the name once read
        TextView meta = Ui.small(a, "");
        meta.setPadding(Ui.dp(a, wide ? 62 : 4), 0, Ui.dp(a, 4), 0);
        meta.setVisibility(View.GONE);
        Ui.add(out, meta, 2);
        GameMeta.loadControl(new File(g.gameDir), Edition.control(a, g), m -> { String l = m.line(); if (l != null) { meta.setText(l); meta.setVisibility(View.VISIBLE); } });
        return out;
    }

    /** A phone: the sections one under the other, each a label over its card and its line; Advanced folded under its label until opened (Show / Hide) */
    private static void column(MainActivity a, LinearLayout content, Section[] all, View reset) {
        for (Section s : all) {
            if (s.empty()) continue;
            if (!s.key.equals("advanced")) {
                Ui.add(content, Ui.section(a, s.label), 20);
                Ui.add(content, s.rows, 6);
                if (s.info != null) info(a, content, s.info);
                continue;
            }
            LinearLayout head = Ui.row(a);   // its label and Show / Hide: the whole line is the touch target
            head.setMinimumHeight(Ui.dp(a, 44));
            head.setBackground(Ui.ripple(a, Ui.round(android.graphics.Color.TRANSPARENT, Ui.dp(a, 12), 0, 0)));
            head.addView(Ui.section(a, s.label), Ui.weight());
            TextView act = Ui.text(a, "", 13, R.color.pn_accent, 700);
            act.setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 4), 0);
            head.addView(act);
            ImageView ch = new ImageView(a);
            ch.setImageDrawable(Ui.icon(a, R.drawable.ic_chevron, R.color.pn_accent));
            ch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            head.addView(ch, new LinearLayout.LayoutParams(Ui.dp(a, 20), Ui.dp(a, 20)));
            head.setClickable(true);
            head.setFocusable(true);
            Ui.add(content, head, 12);
            TextView sum = info(a, content, s.info + " " + String.join(", ", s.titles) + ".");
            Ui.add(content, s.rows, 6);
            Runnable show = () -> {
                s.rows.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
                sum.setText(advancedOpen ? s.info : s.info + " " + String.join(", ", s.titles) + ".");
                act.setText(advancedOpen ? "Hide" : "Show " + s.titles.size());
                ch.setRotation(advancedOpen ? -90 : 90);
                head.setContentDescription(advancedOpen ? "Hide Advanced" : "Show Advanced, " + s.titles.size() + " settings");
            };
            head.setOnClickListener(v -> { advancedOpen = !advancedOpen; show.run(); });
            show.run();
        }
        if (reset != null) Ui.add(content, reset, 20, Ui.wrap());
    }

    /** A wide window: a rail of the sections at the left, the one picked at the right (its label, its card, its line), like a settings app */
    private static void rail(MainActivity a, LinearLayout content, Section[] all, View reset, Runnable again) {
        Section cur = null;
        for (Section s : all) if (!s.empty() && s.key.equals(shown)) cur = s;
        if (cur == null) for (Section s : all) if (!s.empty()) { cur = s; break; }
        if (cur == null) return;
        LinearLayout body = Ui.add(content, Ui.row(a), 16);
        body.setGravity(Gravity.TOP);
        LinearLayout nav = new LinearLayout(a);
        nav.setOrientation(LinearLayout.VERTICAL);
        for (Section s : all) {
            if (s.empty()) continue;
            Ui.add(nav, Ui.navItem(a, s.emoji, s.label, s == cur, v -> { shown = s.key; again.run(); }), 2);
        }
        body.addView(nav, new LinearLayout.LayoutParams(Ui.dp(a, 210), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout right = new LinearLayout(a);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rp = Ui.weight();
        rp.setMarginStart(Ui.dp(a, 20));
        body.addView(right, rp);
        right.addView(Ui.section(a, cur.label));
        Ui.add(right, cur.rows, 6);
        if (cur.info != null) info(a, right, cur.info);
        if (reset != null) Ui.add(right, reset, 20, Ui.wrap());
    }

    /** The small line under a section's card */
    private static TextView info(MainActivity a, LinearLayout parent, String s) {
        TextView t = Ui.add(parent, Ui.small(a, s), 6);
        t.setTextSize(12);
        t.setPadding(Ui.dp(a, 4), 0, Ui.dp(a, 4), 0);
        return t;
    }

    /** A profile option's tile, by what its switch's name says it touches (RES: the picture's size, POOL / MEM: memory, FPS / RATE: the frame rate); a plain slider otherwise */
    static String optionIcon(String env) {
        String e = env.toUpperCase(java.util.Locale.ROOT);
        return e.contains("RES") ? "🔭" : e.contains("POOL") || e.contains("MEM") ? "🧠" : e.contains("FPS") || e.contains("RATE") ? "⏩" : "🎚️";
    }

    /** A row whose value may end in "· needs Prepare again" (presetValue, sceneValue): the value alone, and why on a line of its own: the 3D scene sizes are made from the game's files at Prepare */
    private static Ui.Setting prepared(Ui.Setting s, String v) {
        String tail = " \u00b7 needs Prepare again";
        boolean need = v.endsWith(tail);
        s.value(need ? v.substring(0, v.length() - tail.length()) : v);
        return s.status(need ? "Needs Prepare again: makes this 3D scene size from your game files (Storage › Prepare again)" : null);
    }

    /** Dynamic resolution's value: Off, or the range the render size moves in (Prefs.DRS_NAMES: the lowest size, as % of the window; always up to 100 %) */
    static String drsValue(int i) { return i <= 0 ? "Off" : "Between " + Prefs.DRS_NAMES[i] + " and 100% of the window"; }

    /** A list's choice without its explanation in brackets, as a row's value ("FSR 1 (sharp, fast)" reads "FSR 1"); the list shows it whole */
    static String shortName(String s) { int i = s.indexOf(" ("); return i > 0 ? s.substring(0, i) : s; }

    /** The GPU driver row's value: System, or the installed driver's name and version */
    static String driverShort(MainActivity a, String id) { GpuDriver.Info i = GpuDriver.selected(a, id); return i == null ? "System" : i.label(); }

    /** The Performance tab's chip: the GPU (GLES's renderer, GpuGl) and the driver this game starts with (an installed one's name, else the system driver's from the kept facts) */
    static String chipText(MainActivity a, String id) {
        GpuDriver.Info i = GpuDriver.selected(a, id);
        String d = i != null ? i.label() : Readiness.driverWord(Prefs.facts(a, Recommend.SYSTEM));
        if (d == null) d = "System driver";
        String n = GpuGl.name();
        return n != null ? n + " · " + d : d;
    }

    static String windowLabel(MainActivity a, String id) {
        String w = Prefs.gameWindow(a, id);
        Profile p = Profile.of(id);
        if (p != null && p.modeOf(w) >= 0) return p.modeLabel(p.modeOf(w));   // the two-choice form (Profile.modes): Docked or Handheld
        String l = Prefs.windowName(w, false);
        return l;
    }

    static String capLabel(MainActivity a, String id) {
        if (!Prefs.limited(id) && Prefs.ownRate(a, id)) return "Game owned";
        if (Prefs.limited(id)) {   // a stored 90 or 120 the display cannot show is kept, the game runs at the display's highest rate (fps cap audit B5)
            int v = Prefs.paceCap(a, id), hz = Prefs.displayMaxHz(a);
            return Prefs.paceLabel(v) + (FrameRateCaps.onScreen(v, hz) != v ? ", runs at " + FrameRateCaps.limitRate(v, hz) + " fps on this screen" : "");
        }
        int v = Prefs.fpsCap(a, id);
        Profile p = Profile.of(id);
        if (v < 0 && p != null && p.fpsTarget > 0) return p.fpsTarget + " fps";   // the profile's own target, which the game starts at (fps cap audit B3)
        return MainActivity.capLabel(v);
    }

    /** Registers a row of a recommended setting: refresh gives it its tag and its "Recommended: …" line */
    private static Ui.Setting track(java.util.Map<String, Ui.Setting> rows, String setting, Ui.Setting s) { rows.put(setting, s); return s; }

    /** A recommended setting's row: the tag before its value (Recommend.tag: Recommended, or Changed in the warning tint) and, when changed, a muted "Recommended: <short name>" line */
    static void decorate(MainActivity a, String id, Ui.Setting row, Recommend.State st) {
        String t = Recommend.tag(st);
        row.tag(a, t, "Changed".equals(t));
        row.note(st.changed() ? "Recommended: " + Prefs.recName(a, id, st.setting, st.recommended) : null);
    }

    static final String[] GPU_TS = {"segment", "submission"};

    private static String gpuTsName(String mode) { return mode.equals("segment") ? "Per segment" : "Per submission"; }

    static String gpuTsLabel(MainActivity a, String id) {
        String m = Prefs.gpuTs(a, id);
        Profile p = Profile.of(id);
        return m != null ? gpuTsName(m) : "Game default · " + gpuTsName(p == null ? "segment" : p.gpuTs);
    }

    /**
     * GPU timing: what the game's GPU timestamps measure (DM_NVN_GPU_TS; game.tsv gpu_timestamps is the default). Per segment: each timestamp gets the GPU time of
     * its place in the submission, so a game's dynamic resolution and frame pacing see the real GPU time; per submission: every timestamp of a submission gets
     * its completion time (the older behaviour)
     */
    private static void gpuTiming(MainActivity a, Game g, Runnable done) {
        Profile p = Profile.of(g.titleId);
        String[] labels = {"Game default (" + gpuTsName(p == null ? "segment" : p.gpuTs) + ")", "Per segment", "Per submission"};
        String m = Prefs.gpuTs(a, g.titleId);
        int checked = m == null ? 0 : 1 + Math.max(0, Arrays.asList(GPU_TS).indexOf(m));
        dev.peanuts.ui.Sheet.Body box = new dev.peanuts.ui.Sheet.Body(a);
        AlertDialog[] d = new AlertDialog[1];
        box.text("Per segment: the game's timestamps see the real GPU time, so its dynamic resolution can adapt. Per submission: one time for the whole "
                + "submission (the older behaviour). A DM_NVN_GPU_TS line in env.txt wins.");
        android.widget.RadioGroup rg = new android.widget.RadioGroup(a);
        for (int k = 0; k < labels.length; k++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(a);
            rb.setText(labels[k]);
            rb.setId(k + 1);
            rg.addView(rb);
        }
        rg.check(checked + 1);
        rg.setOnCheckedChangeListener((x, w) -> {
            Prefs.gpuTs(a, g.titleId, w <= 1 ? null : GPU_TS[w - 2]);
            d[0].dismiss();
            done.run();
        });
        box.group(rg);
        d[0] = Ui.sheet(a, "GPU timing · " + g.name, box).setNegativeButton("Cancel", null).show();
    }

    /** The pack's scene_res rows (Pack.scenes), empty without a pack or from one that cannot be read */
    private static java.util.Map<String, String> packScenes(Game g) {
        File pd = g.packDir != null ? new File(g.packDir) : null;
        try { return pd != null ? Pack.read(pd).scenes : java.util.Map.of(); } catch (java.io.IOException | RuntimeException e) { return java.util.Map.of(); }
    }

    /** Game settings' value of Resolution: the preset in force with its window and 3D scene, Advanced with its two values; and Prepare again when the pack lacks the overlay */
    private static String presetValue(MainActivity a, Game g, List<ResPresets.Preset> ps, String rc, boolean simple) {
        if (ResPresets.ADVANCED.equals(rc)) return simple ? "Custom setup (window and 3D scene set apart)" : "Advanced: window and 3D scene apart";
        ResPresets.Preset p = ResPresets.of(ps, rc);
        if (p == null) return "";
        String l = ResPresets.label(ps, rc);
        File pd = g.packDir != null ? new File(g.packDir) : null;
        return !p.overlay() || SceneRes.overlay(packScenes(g), pd, p.id) != null ? l : l + " \u00b7 needs Prepare again";
    }

    /**
     * Resolution: the profile's presets (ResPresets), each setting the window and the 3D scene together and labelled by what the player gets (its second line: the window and
     * the scene's size, "about" until measured), and Advanced, which keeps Window and 3D scene apart for testers (Game settings then shows both). From the next start; the
     * in-game panel changes the window at once
     */
    private static void presets(MainActivity a, Game g, Runnable done) {
        List<ResPresets.Preset> ps = ResPresets.presets(Profile.of(g.titleId));
        if (ps.isEmpty()) return;
        java.util.Map<String, String> rows = packScenes(g);
        File pd = g.packDir != null ? new File(g.packDir) : null;
        String recPreset = Prefs.rec(a, g.titleId, Recommend.RES_PRESET);   // this phone's recommended preset (Prefs.recommended), named in its line
        dev.peanuts.ui.Sheet.Body box = new dev.peanuts.ui.Sheet.Body(a);
        AlertDialog[] d = new AlertDialog[1];
        boolean simple = Prefs.simpleRes(a, g.titleId);
        box.text(ResPresets.NOTE + " Menus and text follow the window. Sizes marked about are estimates. The 3D pictures are made from your game files when the game is prepared.");
        android.widget.RadioGroup rg = new android.widget.RadioGroup(a);
        for (int k = 0; k <= (simple ? ps.size() - 1 : ps.size()); k++) {   // the tester rows add Advanced after the presets
            android.widget.RadioButton rb = new android.widget.RadioButton(a);
            if (k < ps.size()) {
                ResPresets.Preset p = ps.get(k);
                boolean missing = p.overlay() && SceneRes.overlay(rows, pd, p.id) == null;
                rb.setText(ResPresets.itemText(p, k == 0, p.id.equals(recPreset)) + (missing ? " \u00b7 needs Prepare again" : ""));
            } else rb.setText("Advanced (for testers)\nwindow and 3D scene set apart");
            rb.setId(k + 1);
            rg.addView(rb);
        }
        String rc = Prefs.resolutionChoice(a, g.titleId);
        ResPresets.Preset cur = ResPresets.of(ps, rc);
        if (cur != null) rg.check(ps.indexOf(cur) + 1);
        else if (!simple) rg.check(ps.size() + 1);   // Advanced; a player's saved custom setup shows none checked
        rg.setOnCheckedChangeListener((x, w) -> {
            Prefs.resPreset(a, g.titleId, w <= ps.size() ? ps.get(w - 1).id : ResPresets.ADVANCED);
            d[0].dismiss();
            done.run();
        });
        box.group(rg);
        d[0] = Ui.sheet(a, "Resolution \u00b7 " + g.name, box).setNegativeButton("Cancel", null).show();
    }

    /** Game settings' value of Advanced › 3D scene: the choice's label, and when the pack has no overlay for it (made before the option, or the pack step refused the palette), what to do */
    private static String sceneValue(MainActivity a, Game g, List<SceneRes.Preset> ps) {
        String choice = Prefs.sceneRes(a, g.titleId), label = SceneRes.label(ps, choice);
        SceneRes.Preset p = SceneRes.of(ps, choice);
        if (p == null || p.arg()) return label;   // game arguments (scene_arg) need nothing from Prepare
        File pd = g.packDir != null ? new File(g.packDir) : null;
        return SceneRes.overlay(ps, packScenes(g), pd, choice) != null ? label : label + " · needs Prepare again";
    }

    /**
     * Advanced › 3D scene (or 3D scene, for a game with scene_scale rows and no presets): the 3D scene drawn at a scale of the window crop, by the game's own dynamic resolution palette rewritten when the game was prepared (packer/scene_res.py,
     * DM_ROMFS_OVERLAY); the crop, the menus and the upscaler stay as they are. Game default: the game's own palette. From the next start. For a game with scene_arg rows, the
     * scale the game's engine takes as arguments (DM_GAME_ARGS_ADD), nothing made at Prepare
     */
    private static void scene(MainActivity a, Game g, Runnable done) {
        List<SceneRes.Preset> ps = SceneRes.presets(Profile.of(g.titleId));
        if (ps.isEmpty()) return;
        String[] labels = new String[ps.size() + 1];
        labels[0] = "Game default (its own dynamic resolution)";
        for (int k = 0; k < ps.size(); k++) labels[k + 1] = ps.get(k).label;
        SceneRes.Preset cur = SceneRes.of(ps, Prefs.sceneRes(a, g.titleId));
        dev.peanuts.ui.Sheet.Body box = new dev.peanuts.ui.Sheet.Body(a);
        AlertDialog[] d = new AlertDialog[1];
        boolean args = ps.stream().allMatch(SceneRes.Preset::arg);
        box.text(args
                ? "The 3D scene as a share of the picture, set through the game's own settings: higher is sharper and slower, menus and text stay sharp. "
                  + "Sizes are the most the game draws; under load its dynamic resolution lowers them. Applies at the next start. A DM_GAME_ARGS_ADD line in env.txt wins."
                : "The 3D scene as a scale of the window's upscaler output, before the upscaler takes it to the window: lower is faster and softer. Menus and text stay sharp. "
                  + "Made from your game files when the game is prepared; applies at the next start. A DM_ROMFS_OVERLAY line in env.txt wins.");
        android.widget.RadioGroup rg = new android.widget.RadioGroup(a);
        for (int k = 0; k < labels.length; k++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(a);
            rb.setText(labels[k]);
            rb.setId(k + 1);
            rg.addView(rb);
        }
        rg.check(cur == null ? 1 : ps.indexOf(cur) + 2);
        rg.setOnCheckedChangeListener((x, w) -> {
            Prefs.sceneRes(a, g.titleId, w <= 1 ? null : ps.get(w - 2).name);
            keepAdvanced(a, g);
            d[0].dismiss();
            done.run();
        });
        box.group(rg);
        d[0] = Ui.sheet(a, "3D scene · " + g.name, box).setNegativeButton("Cancel", null).show();
    }

    static String phoneTag() { return java.util.Locale.getDefault().toLanguageTag(); }

    // per-game language defaults to global console language
    /** Game language (DM_LANG, GameLanguage): the global console language first (the default), then the console's languages; a game without the one picked uses one it has */
    static void language(android.app.Activity a, Game g, Runnable done) {   // the in-game panel's shortcut too
        String[] labels = new String[GameLanguage.CODES.length + 1];
        labels[0] = "Default (" + GameLanguage.label(Prefs.consoleLang(a), phoneTag()) + ")";
        System.arraycopy(GameLanguage.NAMES, 0, labels, 1, GameLanguage.NAMES.length);
        String m = Prefs.ownGameLang(a, g.titleId);
        int checked = m == null ? 0 : 1 + Math.max(0, Arrays.asList(GameLanguage.CODES).indexOf(m));
        new dev.peanuts.ui.Sheet(a).setTitle("Game language \u00b7 " + g.name).setSingleChoiceItems(labels, checked, (x, w) -> {
            Prefs.gameLang(a, g.titleId, w == 0 ? null : GameLanguage.CODES[w - 1]);
            x.dismiss();
            done.run();
        }).setNegativeButton("Cancel", null).show();
    }

    /** Controller layout: Standard (the layout for all games), the player's own for this game, or one its build kit brought (KitLayouts); the game draws it from its next start */
    private static void controllerLayout(android.app.Activity a, Game g, Runnable done) {
        android.content.SharedPreferences p = Prefs.open(a, "touch_controls");
        java.util.Map<String, ?> now = p.getAll();
        List<String> choices = dev.peanuts.touch.KitLayouts.choices(now, g.titleId);
        String[] labels = new String[choices.size()];
        for (int k = 0; k < labels.length; k++) labels[k] = dev.peanuts.touch.KitLayouts.label(now, g.titleId, choices.get(k));
        int checked = Math.max(0, choices.indexOf(dev.peanuts.touch.KitLayouts.choice(now, g.titleId)));
        new dev.peanuts.ui.Sheet(a).setTitle("Controller layout \u00b7 " + g.name).setSingleChoiceItems(labels, checked, (x, w) -> {
            p.edit().putString(dev.peanuts.touch.KitLayouts.choiceKey(g.titleId), choices.get(w)).commit();   // commit: a game's process reads it
            x.dismiss();
            done.run();
        }).setNegativeButton("Cancel", null).show();
    }

    /** A choice made under Advanced (a game with presets) stores Advanced, so the choices are not taken for a preset they happen to match (ResPresets.current) */
    private static void keepAdvanced(MainActivity a, Game g) {
        if (!ResPresets.presets(Profile.of(g.titleId)).isEmpty()) Prefs.resPreset(a, g.titleId, ResPresets.ADVANCED);
    }

    /** The window list's title: Window under a game's Advanced (it has presets), Resolution otherwise */
    private static String windowTitle(Game g) { return ResPresets.presets(Profile.of(g.titleId)).isEmpty() ? "Resolution" : "Window"; }

    private static void resolution(MainActivity a, Game g, Runnable done) {
        Profile mp = Profile.of(g.titleId);
        String[] modes = mp != null ? mp.modes() : null;
        if (modes != null) {   // a game with one docked and one handheld row (Profile.modes): those two choices only, as Display shows its two
            new dev.peanuts.ui.Sheet(a).setTitle(windowTitle(g) + " \u00b7 " + g.name).setSingleChoiceItems(new String[] {mp.modeLabel(0), mp.modeLabel(1)},
                    mp.modeOf(Prefs.gameWindow(a, g.titleId)), (x, w) -> {
                Prefs.gameWindow(a, g.titleId, modes[w]);
                keepAdvanced(a, g);
                x.dismiss();
                done.run();
            }).setNegativeButton("Cancel", null).show();
            return;
        }
        String[] labels = new String[Prefs.WINDOWS.length + 1];
        labels[0] = "Default (" + Prefs.windowName(Prefs.defaultWindow(a, g.titleId), false) + ")";
        { Profile lp = Profile.of(g.titleId); for (int li = 0; li < Prefs.WINDOWS.length; li++) labels[li + 1] = lp != null ? lp.windowLabel(Prefs.WINDOWS[li], Prefs.WINDOW_NAMES[li]) : Prefs.WINDOW_NAMES[li]; }   // a choice the game draws at another size says so (Profile.windowLabel)
        int checked = Prefs.ownWindow(a, g.titleId) ? 1 + Math.max(0, Arrays.asList(Prefs.WINDOWS).indexOf(Prefs.gameWindow(a, g.titleId))) : 0;
        new dev.peanuts.ui.Sheet(a).setTitle(windowTitle(g) + " \u00b7 " + g.name).setSingleChoiceItems(labels, checked, (x, w) -> {
            Prefs.gameWindow(a, g.titleId, w == 0 ? null : Prefs.WINDOWS[w - 1]);
            keepAdvanced(a, g);
            x.dismiss();
            done.run();
        }).setNegativeButton("Cancel", null).show();
    }

    /** Display: Fit keeps the game's 16:9 picture with bars on a screen of another shape; Stretch fills the screen (DM_VK_STRETCH), the touch mapping with it */
    // Display › Fill. A game whose view follows the picture's shape (aspect or aspect_plan rows) draws for the screen's own shape, so the picture
    // fills the screen with nothing stretched and no bars. It is Aspect ratio's Screen shape under another name (the same stored choice, ScreenShape.CHOICE), read at the
    // game's start; Fit and Stretch leave that choice, and a fixed Aspect ratio shape stays what it was.
    static final String FILL_NAME = "Fill the screen (the game draws for this screen's shape; from the next start)";
    // Fill only for the pack's own main build (Profile.fillable, issue #362): a profile whose aspect_plan rows are for another version (Breath of the Wild's are
    // 1.6.0's) offered it, and the game then started at 16:9
    static boolean fillable(Profile p, String mainBuild) { return p != null && p.fillable(mainBuild); }
    static boolean fillable(android.content.Context a, String id) { return fillable(Profile.of(id), mainBuild(a, id)); }
    static String noFill(android.content.Context a, String id) { return Profile.noFill(Profile.of(id), mainBuild(a, id)); }   // Display's line where Fill is not offered, else null
    static boolean filling(android.content.Context a, String id) { Profile p = Profile.of(id); return p != null && p.filling(mainBuild(a, id), ScreenShape.CHOICE.equals(Prefs.aspect(a, id))); }
    // The opened card's own build (#701 review): two cards of one title on different builds (a 1.6.0 folder and a 1.9.0 .nup) took the card played last here,
    // so the dialog could offer Fill while its checked item and the row's value came from the other card
    static boolean filling(android.content.Context a, Game g) { Profile p = Profile.of(g.titleId); return p != null && p.filling(mainBuild(g), ScreenShape.CHOICE.equals(Prefs.aspect(a, g.titleId))); }
    /** The main build of the title's pack (BuildCheck.builds; its list entry played last), null when there is none or it cannot be read */
    static String mainBuild(android.content.Context a, String id) {
        Game hit = null;
        for (Game g : Game.load(a)) if (g.titleId.equalsIgnoreCase(id) && (hit == null || g.used > hit.used)) hit = g;
        return hit == null ? null : mainBuild(hit);
    }
    static String mainBuild(Game g) {
        if (g == null || g.packDir == null || g.packDir.isEmpty()) return null;
        try {
            return BuildCheck.builds(Pack.read(new File(g.packDir))).get("main");
        } catch (java.io.IOException | RuntimeException e) {
            return null;   // no pack yet, or not readable: Fill is offered as the profile has it
        }
    }
    static String displayLabel(android.content.Context a, String id) { return filling(a, id) ? "Fill the screen" : Prefs.DISPLAY_NAMES[Prefs.stretch(a, id) ? 1 : 0]; }
    static String displayLabel(android.content.Context a, Game g) { return filling(a, g) ? "Fill the screen" : Prefs.DISPLAY_NAMES[Prefs.stretch(a, g.titleId) ? 1 : 0]; }
    /** Display's choice w: 0 Fit, 1 Stretch, 2 Fill (a fillable game only). The dialog below and the adb control's set display (dev.peanuts.ctl.Up) both store it here */
    static void setDisplay(android.content.Context a, String id, int w) { storeDisplay(a, id, w, filling(a, id)); }
    static void setDisplay(android.content.Context a, Game g, int w) { storeDisplay(a, g.titleId, w, filling(a, g)); }   // the dialog's: Fill as the opened card has it (#701 review)
    private static void storeDisplay(android.content.Context a, String id, int w, boolean wasFilling) {
        Prefs.stretch(a, id, w == 1);
        if (w == 2) Prefs.aspect(a, id, ScreenShape.CHOICE);   // Fill
        else if (wasFilling) Prefs.aspect(a, id, null);   // Fit or Stretch after Fill: the game as shipped again
    }

    private static void display(MainActivity a, Game g, Runnable done) {
        String why = Profile.noFill(Profile.of(g.titleId), mainBuild(g));   // null for a game that can fill, else the line that says why Fill is not offered
        boolean fill = why == null;   // a third choice for a game that can fill (this pack's build, #362)
        boolean guess = fill && Profile.of(g.titleId).aspectUntested;   // rows nobody has run on a device (not in release/aspect-tested.tsv)
        String[] labels = {Prefs.DISPLAY_NAMES[0], Prefs.DISPLAY_NAMES[1], fill ? FILL_NAME + (guess ? ". Untested on this game: it may look wrong or not start; pick Fit to go back" : "") : why};
        // where Fill is not offered, its line is greyed and can be neither picked nor focused (capItems, as Frame rate cap's)
        android.widget.ListAdapter names = capItems(a, labels, new boolean[] {true, true, fill});
        new dev.peanuts.ui.Sheet(a).setTitle("Display: " + g.name).setSingleChoiceItems(names, filling(a, g) ? 2 : Prefs.stretch(a, g.titleId) ? 1 : 0, (x, w) -> {   // names, Fill (the opened card's, #701 review)
            setDisplay(a, g, w);   // setDisplay (Fill)
            x.dismiss();
            done.run();
        }).setNegativeButton("Cancel", null).show();
    }

    // xbox(), the Xbox button labels picker, is removed (owner 2026-11-26)

    // an option group's row (game.tsv option_group): its label, the choice (Default or a member's label) as the value, what the choice does under it, and
    // a single-choice dialog as the Frame rate cap's; restart options only (game.py), so it applies at the next start
    private static Ui.Setting optionGroupRow(MainActivity a, Game g, Profile prof, Profile.OptionGroup grp, File packDir, Runnable again) {
        List<Profile.Option> members = Profile.groupMembers(prof.options, grp.name);
        Profile.Option cur = Profile.groupChoice(prof.options, grp.name, env -> Prefs.gameOption(a, g.titleId, env));
        Ui.Setting s = new Ui.Setting(a, optionIcon(members.get(0).env), grp.label, v -> optionGroup(a, g, prof, grp, again)).chevron(a);
        s.value(cur == null ? "Default" : cur.label).note(cur == null ? grp.description : cur.description);
        s.status(cur != null && !cur.isSupported(packDir) ? "Needs Prepare again: patches the game's code (Storage › Prepare again)" : null);
        return s;
    }

    private static void optionGroup(MainActivity a, Game g, Profile prof, Profile.OptionGroup grp, Runnable done) {
        List<Profile.Option> members = Profile.groupMembers(prof.options, grp.name);
        Profile.Option cur = Profile.groupChoice(prof.options, grp.name, env -> Prefs.gameOption(a, g.titleId, env));
        String[] labels = new String[members.size() + 1];
        boolean[] enabled = new boolean[labels.length];
        labels[0] = "Default"; enabled[0] = true;
        int checked = 0;
        for (int k = 0; k < members.size(); k++) {
            labels[k + 1] = members.get(k).label; enabled[k + 1] = true;
            if (members.get(k) == cur) checked = k + 1;
        }
        new dev.peanuts.ui.Sheet(a).setTitle(grp.label + " \u00b7 " + g.name).setSingleChoiceItems(capItems(a, labels, enabled), checked, (x, w) -> {
            Prefs.gameOptionGroup(a, g.titleId, grp.name, w == 0 ? null : members.get(w - 1).env);
            x.dismiss();
            done.run();
        }).setNegativeButton("Cancel", null).show();
    }


    private static android.widget.ListAdapter capItems(MainActivity a, String[] labels, boolean[] enabled) {
        return new android.widget.ArrayAdapter<String>(a, android.R.layout.simple_list_item_single_choice, labels) {
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int position) { return enabled[position]; }
            @Override public View getView(int position, View convert, ViewGroup parent) {
                View v = super.getView(position, convert, parent); v.setEnabled(enabled[position]); v.setAlpha(enabled[position] ? 1f : 0.4f); return v;
            }
        };
    }

    private static void cap(MainActivity a, Game g, Runnable done) {
        if (Prefs.limited(g.titleId)) {   // a frame limit, no locking (Prefs.PACE_CAPS)
            int[] choices = FrameRateCaps.menu(), allowed = Prefs.paceCaps(g.titleId);
            boolean[] enabled = new boolean[choices.length + 1]; enabled[0] = true;
            String[] labels = new String[choices.length + 1];
            int pl = Prefs.profileLimit(g.titleId);   // the profile's own default (fps_limit), else the main screen's
            Integer rc = Prefs.recCap(a, g.titleId);
            // Describe the game-owned default for an optional presentation cap.
            Profile p = Profile.of(g.titleId);
            if (rc != null) labels[0] = "Recommended (" + Prefs.paceLabel(rc) + ")";
            else if (FrameRateCaps.ownedBefore(p)) labels[0] = "Default (" + Prefs.paceLabel(FrameRateCaps.defaultLimit(p)) + ")";   // opt-in present pacing and fps_owned_default: 60 fps, 30 without 60
            else if (pl > 0) labels[0] = "Default (this game's: " + Prefs.paceLabel(Prefs.paceOf(pl)) + ")";
            else labels[0] = "Default (Settings: " + Prefs.paceLabel(Prefs.paceOf(Prefs.fpsCap(a))) + ")";
            int checked = 0, cur = Prefs.paceCap(a, g.titleId), hz = Prefs.displayMaxHz(a);
            // a rate the game has but this display cannot show is greyed with the reason; a stored one stays checked (it runs at the display's rate: capLabel)
            for (int k = 0; k < choices.length; k++) {
                boolean has = FrameRateCaps.contains(allowed, choices[k]);
                enabled[k + 1] = has && FrameRateCaps.contains(FrameRateCaps.onScreen(allowed, hz), choices[k]);
                labels[k + 1] = Prefs.paceLabel(choices[k]) + (enabled[k + 1] ? "" : has ? ", this screen shows up to " + FrameRateCaps.screenMax(hz) + " fps" : ", unavailable for this game");   // a comma, not a middle dot (build-text-style.md)
                if (Prefs.ownFpsCap(a, g.titleId) && choices[k] == cur) checked = k + 1;
            }
            new dev.peanuts.ui.Sheet(a).setTitle("Frame rate cap \u00b7 " + g.name).setSingleChoiceItems(capItems(a, labels, enabled), checked, (x, w) -> {
                if (!enabled[w]) return;
                Prefs.fpsCap(a, g.titleId, w == 0 ? null : choices[w - 1]);
                x.dismiss(); done.run();
            }).setNegativeButton("Cancel", null).show();
            return;
        }
        int[] choices = FrameRateCaps.targetMenu(), offered = Prefs.offeredCaps(a, g.titleId);   // 40 and 45 where the game's engine rows hold them (Prefs.offeredCaps)
        // before a first run the host has not said (#2238): a cap the pack does not confirm may still come with the run (Unreal's 40 and 45, a Frostbite main)
        String why = Prefs.ownRate(a, g.titleId) || Prefs.hostRates(a, g.titleId) >= 0 ? ", unavailable for this game" : ", unknown until the first run";
        int n = choices.length;
        boolean[] enabled = new boolean[n + 2]; enabled[0] = enabled[1] = true;
        String[] labels = new String[n + 2];
        Integer rc = Prefs.recCap(a, g.titleId);
        Profile tp = Profile.of(g.titleId);
        int dflt = FrameRateCaps.targetDefault(tp, Prefs.of(a).contains("fps_cap") ? Prefs.fpsCap(a) : null);
        // the profile's own target when the main screen's cap was never set (fps cap audit B3: EA SPORTS FC 27 starts at its 30)
        labels[0] = rc != null || dflt >= 0 || tp == null ? firstLabel(rc != null ? MainActivity.capLabel(rc) : null, MainActivity.capLabel(Prefs.fpsCap(a))) : "Default (this game's: " + tp.fpsTarget + " fps)";
        labels[1] = MainActivity.capLabel(-1);
        int checked = 0;
        boolean own = Prefs.ownFpsCap(a, g.titleId);
        int cur = Prefs.fpsCap(a, g.titleId);
        if (own && cur < 0) checked = 1;
        for (int k = 0; k < n; k++) {
            labels[k + 2] = (choices[k] == 0 ? "Game owned" : MainActivity.capLabel(choices[k]));   // frame rate caps (0.1.8)
            enabled[k + 2] = FrameRateCaps.contains(offered, choices[k]);
            if (!enabled[k + 2]) labels[k + 2] += FrameRateCaps.contains(FrameRateCaps.targetCaps(tp, FrameRateCaps.ALL_RATES), choices[k]) ? why : ", unavailable for this game";   // 90, 120 and a rate fps_modes leaves out: never
            if (own && choices[k] == cur) checked = k + 2;
        }
        new dev.peanuts.ui.Sheet(a).setTitle("Frame rate cap \u00b7 " + g.name).setSingleChoiceItems(capItems(a, labels, enabled), checked, (x, w) -> {
            if (!enabled[w]) return;
            Prefs.fpsCap(a, g.titleId, w == 0 ? null : w == 1 ? -1 : choices[w - 2]);
            x.dismiss();
            done.run();
        }).setNegativeButton("Cancel", null).show();
    }

    private static void env(MainActivity a, Game g, Runnable done) {
        EditText t = new EditText(a);
        t.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        t.setMinLines(4);
        t.setTypeface(android.graphics.Typeface.MONOSPACE);
        t.setTextSize(13);
        t.setHint("DM_WATCH_STALL=25");
        t.setText(Prefs.gameEnv(a, g.titleId));
        dev.peanuts.ui.Sheet.Body box = new dev.peanuts.ui.Sheet.Body(a);
        box.text("KEY=VALUE lines for the host, one a line (# starts a comment). They come after env.txt and win over it, for " + g.name + " only.");
        box.group(t);
        Ui.sheet(a, "Extra environment · " + g.name, box).setPositiveButton("Save", (x, w) -> { Prefs.gameEnv(a, g.titleId, t.getText().toString()); done.run(); })
                .setNeutralButton("Clear", (x, w) -> { Prefs.gameEnv(a, g.titleId, null); done.run(); }).setNegativeButton("Cancel", null).show();
    }

    static String dflt(boolean own, String v) { return v; }   // a row shows the value alone; the list's first choice says Default (Settings: …)

    /** The first choice of a list, which removes the game's own value: "Recommended (x)" where this phone has a recommendation (Prefs.recommended), else "Default (Settings: y)" */
    private static String firstLabel(String recName, String settingsValue) { return recName != null ? "Recommended (" + recName + ")" : "Default (Settings: " + settingsValue + ")"; }
    private static String recLabel(String[] names, String[] words, String recommended) { int i = Recommend.index(words, recommended); return i >= 0 && i < names.length ? names[i] : null; }

    /** A choice with firstLabel's choice first: picking it removes the game's own value (set(null)) */
    private static void choose(MainActivity a, String title, String[] items, String first, boolean own, int cur, java.util.function.Consumer<Integer> set, Runnable done) {
        String[] labels = new String[items.length + 1];
        labels[0] = first;
        System.arraycopy(items, 0, labels, 1, items.length);
        new dev.peanuts.ui.Sheet(a).setTitle(title).setSingleChoiceItems(labels, own ? cur + 1 : 0, (x, w) -> { set.accept(w == 0 ? null : w - 1); x.dismiss(); done.run(); })
                .setNegativeButton("Cancel", null).show();
    }

    private static void upscaler(MainActivity a, Game g, Runnable done) {   // the Upscaler (GameUpscaler: DM_VK_NDSR and the present's scaling); the in-game panel changes it live
        choose(a, "Upscaler · " + g.name, GameUpscaler.MODES, firstLabel(recLabel(GameUpscaler.MODES, Recommend.UPSCALERS, Prefs.rec(a, g.titleId, Recommend.UPSCALER)), GameUpscaler.MODES[GameUpscaler.mode(a)]), GameUpscaler.ownMode(a, g.titleId), GameUpscaler.mode(a, g.titleId),
               v -> GameUpscaler.mode(a, g.titleId, v), done);
    }

    private static void frameGen(MainActivity a, Game g, Runnable done) {   // the generator (Lsfg.choice: DM_LSFG, DM_FG_BACKEND); the in-game panel changes it live
        int[] o = FrameGenChoice.offered(BuildConfig.NX_ZEROFG);
        choose(a, "Frame generation \u00B7 " + g.name, FrameGenChoice.labels(BuildConfig.NX_ZEROFG), firstLabel(null, FrameGenChoice.name(Lsfg.choice(a))), Lsfg.ownChoice(a, g.titleId),
               FrameGenChoice.index(Lsfg.choice(a, g.titleId), BuildConfig.NX_ZEROFG), v -> {
                   Lsfg.choice(a, g.titleId, v == null ? null : o[v]);
                   if (Lsfg.needsDll(a, g.titleId)) a.pickLosslessDll();   // LSFG needs the player's own DLL: the picker at once, never ZeroFG instead
               }, done);
    }

    private static void sharpness(MainActivity a, Game g, Runnable done) {   // FSR's RCAS sharpening (GameUpscaler, DM_VK_NDSR_SHARP)
        choose(a, "FSR sharpness · " + g.name, GameUpscaler.SHARP_NAMES, firstLabel(null, GameUpscaler.sharpName(GameUpscaler.sharp(a))), GameUpscaler.ownSharp(a, g.titleId),
               GameUpscaler.sharpIndex(GameUpscaler.sharp(a, g.titleId)), v -> GameUpscaler.sharp(a, g.titleId, v == null ? null : GameUpscaler.SHARPS[v]), done);
    }

    private static void crt(MainActivity a, Game g, Runnable done) {   // the CRT filter (CrtFilter, DM_VK_CRT); the in-game panel changes it live
        choose(a, "CRT filter · " + g.name, CrtFilter.MODES, firstLabel(null, CrtFilter.label(CrtFilter.mode(a))), CrtFilter.ownMode(a, g.titleId), CrtFilter.mode(a, g.titleId),
               v -> CrtFilter.mode(a, g.titleId, v), done);
    }

    private static void dlssMode(MainActivity a, Game g, Runnable done) {   // the DLSS stand-in's mode (GameUpscaler.dlssMode, DM_VK_DLSS); the in-game panel changes it live
        choose(a, "Upscaler · " + g.name, DlssTune.MODE_NAMES, firstLabel(recLabel(DlssTune.MODE_NAMES, Recommend.DLSS_MODES, Prefs.rec(a, g.titleId, Recommend.UPSCALER)), DlssTune.MODE_NAMES[DlssTune.MODE_DEFAULT]), GameUpscaler.ownDlssMode(a, g.titleId), GameUpscaler.dlssMode(a, g.titleId),
               v -> GameUpscaler.dlssMode(a, g.titleId, v), done);
    }

    static final String CLARITY_LEFT = "Steady", CLARITY_RIGHT = "Clear";   // the Motion clarity slider's ends: more history (steadier) / less ghosting
    private static void clarity(MainActivity a, Game g, Runnable done) {   // the GSR2 stand-in's clarity step (DlssTune, DM_VK_GSR2_CLARITY); the in-game panel changes it live
        StepSlider.dialog(a, "Motion clarity", " · " + g.name, DlssTune.clarityNames(), GameUpscaler.clarity(a, g.titleId), CLARITY_LEFT, CLARITY_RIGHT,
                          DlssTune.clarityName(DlssTune.CLARITY_DEFAULT), GameUpscaler.ownClarity(a, g.titleId), v -> GameUpscaler.clarity(a, g.titleId, v), done);
    }
    private static void dlssSharp(MainActivity a, Game g, Runnable done) {   // the DLSS stand-in's RCAS (DlssTune, DM_VK_DLSS_SHARP; GSR 2's and FSR 1's); the in-game panel changes it live
        StepSlider.dialog(a, DlssTune.sharpTitle(GameUpscaler.dlssMode(a, g.titleId)), " · " + g.name, DlssTune.sharpNames(), GameUpscaler.dlssSharp(a, g.titleId), "Softer", "Sharper",
                          DlssTune.sharpName(DlssTune.SHARP_DEFAULT), GameUpscaler.ownDlssSharp(a, g.titleId), v -> GameUpscaler.dlssSharp(a, g.titleId, v), done);
    }

    private static void motionSens(MainActivity a, Game g, Runnable done) {   // the phone's gyro scale (Prefs.MOTION_PCT, DM_MOTION_SENS); read when the game starts
        StepSlider.dialog(a, "Motion sensitivity", " · " + g.name, Prefs.MOTION_NAMES, Prefs.motionSens(a, g.titleId), "Slower", "Faster",
                          Prefs.MOTION_NAMES[Prefs.MOTION_DEFAULT], Prefs.ownMotionSens(a, g.titleId), v -> Prefs.motionSens(a, g.titleId, v), done);
    }
    private static void drs(MainActivity a, Game g, Runnable done) {   // the render size's range (Prefs.DRS), from the next start; the in-game panel changes it live
        DrsSlider.dialog(a, " · " + g.name, Prefs.drs(a, g.titleId), firstLabel(recLabel(Prefs.DRS_NAMES, Recommend.DRS_VALUES, Prefs.rec(a, g.titleId, Recommend.DRS)), Prefs.DRS_NAMES[Prefs.drs(a)]), Prefs.ownDrs(a, g.titleId), v -> Prefs.drs(a, g.titleId, v), done);
    }

    /** The profile's aspect variants' labels ("4:3"): its variant rows labelled w:h */
    static List<String> aspects(Profile p) {
        List<String> out = new ArrayList<>();
        if (p == null) return out;
        for (String v : p.variants.split(",")) { int eq = v.indexOf('='); if (eq > 0 && v.substring(eq + 1).matches("[0-9]+:[0-9]+")) out.add(v.substring(eq + 1)); }
        for (String v : p.cameraAspects.split(",")) if (v.matches("[0-9]+:[0-9]+") && !out.contains(v)) out.add(v);   // the host follows these with the game's 3D cameras (no module variant)
        if (!p.cameraAspects.isEmpty()) out.add(ScreenShape.CHOICE);   // last: the window's own shape, for a game that follows any shape
        return out;
    }

    static String aspectLabel(android.content.Context a, String id) {
        String l = Prefs.aspect(a, id);
        Profile p = Profile.of(id);
        if (ScreenShape.CHOICE.equals(l) && aspects(p).contains(l)) return "Screen shape";
        return l == null || !aspects(p).contains(l) ? "16:9 (as shipped)" : l + (p.aspectVariant(l) != null ? " (native)" : " (3D view)");
    }

    /** Aspect ratio: as shipped, or a native aspect mod (the pack holds both, so it takes effect at the next start without Prepare); 4:3 shows the picture at 4:3, filling a
     *  4:3 screen and with side bars on a wider one (Display › Stretch still fills the screen). Screen shape (a game whose cameras follow any shape) is the game window's own
     *  shape, taken at the start (ScreenShape), so the picture fills the screen */
    private static void aspect(MainActivity a, Game g, Runnable done) {
        List<String> as = aspects(Profile.of(g.titleId));
        String[] labels = new String[as.size() + 1];
        labels[0] = "16:9 (as shipped)";
        for (int k = 0; k < as.size(); k++) labels[k + 1] = ScreenShape.CHOICE.equals(as.get(k)) ? "Screen shape (the picture fills the window; applies at the next start)"
                    : as.get(k) + (Profile.of(g.titleId).aspectVariant(as.get(k)) != null ? " (native: cameras and menus laid out for " + as.get(k) + ")"
                    : " (3D view follows it; HUD and menus keep their 16:9 layout)");
        String cur = Prefs.aspect(a, g.titleId);
        int checked = cur == null ? 0 : Math.max(0, as.indexOf(cur) + 1);
        new dev.peanuts.ui.Sheet(a).setTitle("Aspect ratio \u00b7 " + g.name).setSingleChoiceItems(labels, checked, (x, w) -> {
            Prefs.aspect(a, g.titleId, w == 0 ? null : as.get(w - 1));
            x.dismiss();
            done.run();
        }).setNegativeButton("Cancel", null).show();
    }
}
