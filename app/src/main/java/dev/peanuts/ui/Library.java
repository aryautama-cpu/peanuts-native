package dev.peanuts.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.util.Log;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import dev.peanuts.app.R;
import dev.peanuts.PeanutsPrefs;
import dev.peanuts.build.BuildListener;
import dev.peanuts.build.BuildPipeline;
import dev.peanuts.build.BuildQueue;
import dev.peanuts.build.BuildRequest;
import dev.peanuts.build.GameEnv;
import dev.peanuts.build.UpdateFound;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Banana's Home is the library (SPEC.md, SPEC3.md): {@link #fill} is the one call MainActivity.refresh makes for its game box. It lays out the tabs (All,
 * Building, Ready, Build needed, Not Supported Yet: words with the accent's bar, as a game's page; a tab only for a state with games, no tabs when one
 * state has them all: HomeFilters), then the games in the view the player chose (HomeViews: Grid, Row, Compact, Carousel or Covers; the View button and
 * Settings › App › Look), ordered Building → Ready by last played → Build needed A to Z → Not Supported Yet A to Z, no sections. Find, Sort, View and Build all
 * are buttons in Home's bar at the top right with FAQ and Settings ({@link #headerTools}, HomeBar), or on a phone held upright in the dock at the bottom (HomeDock). Each cover
 * carries its state as a mark (CoverMarks: a round mark top right, the yellow pill with the hammer while it builds, the NO SUPPORT tape); the words are in
 * the bottom screen's card, in Compact, at Row's and Carousel's large cover, and in the cover's description. A tap plays a ready game (Banana's launch) or opens the game sheet; a long press (or Y) opens Banana's Manage sheet for a listed game. The Building
 * filter exists only while something runs and holds the full cards: the build card (Ondevice's shape: status, a sentence, the bar, Stop/Retry and a disabled Play)
 * and upstream's progress card (Ondevice); everywhere else the building game is a cover with a progress strip and a "Building · N %" chip that opens that filter.
 * The games come from {@link LibraryScanner} (every NSP/XCI/.nup/dump in the game folder) merged with upstream's own list: a scanned game that is ready is put
 * into upstream's list so Play and Manage are Banana's. Until a game folder is set and the setup ended, the first-run setup (SetupPage) is Home's whole page.
 */
public final class Library {
    private static final int ALL = HomeFilters.ALL, BUILDING = HomeFilters.BUILDING, READY = HomeFilters.READY, BUILD = HomeFilters.BUILD, NO_PROFILE = HomeFilters.NO_PROFILE;
    private static final int REQ_NOTIFY = 71;   // the notification permission's request (nobody reads the answer: the next notification shows or does not)
    private static final String GOES_ON = " The build goes on if you leave the app.";

    /** The library of the activity that is showing (one MainActivity at a time; a recreated one gets a new instance that keeps the scan) */
    private static Library current;
    private static List<LibraryScanner.Title> lastTitles = new ArrayList<>();
    /** The newest scan's titles (Settings › Library › Free up space reads them) */
    static List<LibraryScanner.Title> titlesNow() { return lastTitles; }
    /** Each scan for Peanuts Local's rooms (dev.peanuts.local.ScannedGames): Home shows the games the scan finds, and many of them are in no
     *  other list. Title ID upper case, the name (the title ID when the scan has none), the pack folder where there is one */
    private static void handToRooms(List<LibraryScanner.Title> titles) {
        java.util.Map<String, String> names = new java.util.LinkedHashMap<>(), packs = new java.util.LinkedHashMap<>();
        for (LibraryScanner.Title x : titles) {
            String id = x.titleId.toUpperCase(java.util.Locale.ROOT);
            names.put(id, x.name.isEmpty() ? x.titleId : x.name);
            if (x.packDir != null) packs.put(id, x.packDir.getPath());
        }
        dev.peanuts.local.ScannedGames.set(names, packs);
    }
    private static List<CompanionPort.Item> catalog = new ArrayList<>();
    private static boolean catalogFetched, everScanned;
    /** Whether this process scanned the folders once: before that the library has no game that is not in upstream's list (PackImportUi waits for it) */
    static boolean scannedOnce() { return everScanned; }
    /** Home asks for All files access (MainActivity.onResumeViews: none, and a game outside the app's storage or no game yet): accessRow over the tabs */
    private static boolean accessNeeded;

    /** MainActivity.onResumeViews, while Home shows: whether Home asks for All files access; a change draws Home again */
    public static void accessNeeded(Activity a, boolean need) {
        if (need == accessNeeded) return;
        accessNeeded = need;
        if (current != null && current.a == a && current.box != null) { current.shown = null; current.render(); }
    }
    // icons, listed and canon are shared by the main thread and the scan threads (two scans can overlap after the activity is made anew)
    private static final Map<String, Bitmap> icons = Collections.synchronizedMap(new HashMap<>());   // synchronized, not concurrent: a get with a null title ID stays a miss
    private static final Set<String> listed = java.util.concurrent.ConcurrentHashMap.newKeySet();   // launch paths handed to upstream's list already (Upstream.addToList), so a failing add is not retried every refresh
    /**
     * Owner request round 3, hide-only since round 4: upstream's Game list entries this build leaves out of {@link #rows()} — never
     * deleted, never any permission revoked — either because their volume is not mounted right now (removable storage unplugged: hidden at once), or
     * because {@link #staleGames} got positive, repeated proof the file itself is gone (hidden only after two scans at least 60 s apart agree, and
     * never for a SAF-picked .nup or without All files access/an app-storage path — see {@link #staleGames}'s doc). Recomputed from scratch every
     * scan() (cleared, then repopulated), so a returned volume's or a reappeared file's games come back on the next rescan automatically. The new
     * "Hidden: N missing games" toggle in the filter row lets the player show these again and use upstream's own "Game file gone → Remove" dialog on
     * them, by their own choice, instead of this code ever deleting anything on its own
     */
    private static final Set<String> hiddenUnmounted = Collections.synchronizedSet(new HashSet<>());
    /** gameDir → the wall-clock time {@link #staleGames} first got positive proof it was gone (the review's "two scans at least 60 s apart"
     *  gate); removed the moment any check stops confirming "gone", or the entry leaves upstream's list some other way */
    private static final Map<String, Long> missingSince = new java.util.concurrent.ConcurrentHashMap<>();
    private static Build build;   // the running (or stopped) build, kept across activity recreation (the service runs on)
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final java.util.Set<String> pnkChanged = java.util.concurrent.ConcurrentHashMap.newKeySet();   // built games whose .pnk kit changed since (PnkStore.changedSince), every APK
    private static final Map<String, String> kitFixes = new java.util.concurrent.ConcurrentHashMap<>();   // title ID → the step a newer build kit needs (Kits.asks: FIX_BUILD, FIX_CODE, FIX_SHADERS)
    /**
     * Round 5: the stale-hide gate in {@link #staleGames} needs two scans at least 60 s apart, but a full {@link #scan()} only ever runs once per
     * process ({@code everScanned}) unless Settings › Library › Rescan or a folder change triggers another. Upstream's own {@code onResume} only
     * calls {@code refresh()} (which reaches {@link #fill}) when its Game list's *size* changed, so a card whose file silently disappeared without
     * the list shrinking (nothing removed it) never gets a fresh look on resume at all -- confirmed on the Thor, where a stale Octopath card never
     * hid across repeated background/resume cycles. Since this file cannot change upstream's onResume, this timer instead re-runs the cheap stale
     * check on a plain interval, independent of any lifecycle callback: it keeps ticking as long as the process is alive, so by the time a player
     * backgrounds and resumes the app 60+ seconds later, the two scans the gate needs have already happened on their own
     */
    private static final long STALE_TICK_MS = 30_000L;
    private static boolean staleTimerStarted;
    private static final Runnable staleTick = new Runnable() {
        @Override public void run() {
            Library l = current;
            if (l != null && l.box != null && !l.scanning && PeanutsPrefs.gameDir(l.a) != null) l.staleCheck();
            if (l != null) BuildPipeline.followPacker(l.a);   // a paused build queue whose game's job was resumed on upstream's Prepare card goes on (issue #348)
            if (l != null) dev.peanuts.build.ReuseCheck.startAny(l.a);   // a build's kept shaders checked in full while the phone charges (issue #120); it waits while a game runs
            UI.postDelayed(this, STALE_TICK_MS);
        }
    };

    /** A build as the card shows it */
    static final class Build {
        final int id; final String titleId, name;
        String step = "import", detail = "Starting"; int percent; boolean failed; String error = "", code = "";
        boolean reimport;   // Import again: a stop in its import step is not resumed (Resume would build from the old .nup), the sheet is opened instead
        Build(int id, String titleId, String name) { this.id = id; this.titleId = titleId; this.name = name; }
    }

    private final Activity a;
    private LinearLayout box;
    private List<?> games = Collections.emptyList();
    private View ondeviceCard;
    private Predicate<Object> shows = g -> false;
    private Function<Object, View> card = g -> null;
    private Consumer<Object> manage = g -> {};
    private Runnable refresh = () -> {};
    private List<LibraryScanner.Title> titles = lastTitles;
    private boolean scanning;
    private boolean staleChecking;   // one in flight at a time; staleTick skips a tick rather than piling up background threads
    private int filter = ALL;
    // F3: a large screen with no second one (a tablet, an unfolded phone): the covers at the left, the chosen game's pane at the right
    private boolean split;
    private LinearLayout paneBox;    // that pane (null when Home is not split)
    private LinearLayout gridInto;   // where grid() puts its rows: the box, or the split's left column
    private LazyGrid lazy;   // the games' grid of this render, which builds its rows as they come near the screen (null for a strip or the Building cards)
    private View chosenCell;         // split, by touch: the cover the pane shows (its ring stays on)
    private final Map<String, Cover> coverOf = new HashMap<>();   // the covers showing, by title ID
    private static final int PANE = 320;
    private List<Row> showNow = Collections.emptyList();   // the games the last render showed, in their order (the jump by letter)
    private int[] stateCounts = new int[3];   // the last render's Ready, Build needed and Not Supported Yet counts: which chips L/R step through
    private String find = "";
    private boolean showHidden;   // the "Hidden: N missing games · Show/Hide" toggle (found in review): off by default, so a hidden card needs an explicit tap to reveal
    private final Map<String, TextView> tiles = new HashMap<>();   // the tiles of the covers showing, by title ID (icons land while they show)
    private final Map<String, Boolean> companions = new HashMap<>();   // title ID → a companion is installed (read once per pass; cleared by a scan and a build's end)
    // the build card's live parts (null when it is not on screen)
    private TextView buildStatus, buildBody, buildPct;
    private Button buildGoOn;   // the build card's Go on anyway, shown while the packer waits in a heat pause it lifts (BuildPipeline.goOnOffered, GitHub #803)
    private ProgressBar buildBar;
    // the building game's cover parts (null when they do not show: the Building filter shows the card instead)
    private CoverMarks.BuildPill coverPill;   // the running build's pill: its percent is written in place
    private View coverMark;                   // the building cover's mark, whatever it is (it shakes when the build stops)
    private TextView coverWords;              // Compact's words for it
    private TextView factsBuild;              // the large cover's line for it (Row, Carousel)
    private int pillGrown;                    // the build whose pill grew from the round mark already (once, when it starts)
    private View firstCover;   // the grid's first cover of this render (focused after a shoulder-button filter change)
    private boolean focusGrid;
    // ---- Home's views (HomeViews) ----
    private int view = HomeViews.GRID;   // the view this render drew
    private boolean dual;                // a bottom screen shows the chosen game's card (BottomScreen.twoScreens); else the one-screen rule holds
    private String chosenId;             // the chosen game: the strip's, or the cover a controller was on last; kept across views, tabs and rebuilds
    private HomeShelf shelf;             // Row's and Carousel's strip, null in the other views
    private List<Cover> shelfCovers = Collections.emptyList();
    private LinearLayout facts;          // the chosen game's facts at the large cover
    private LinearLayout stage;          // Row and Carousel: the strip and its facts, between the tabs and the key bar (stageBox)
    private boolean stageLocked;         // the stage holds the page at its top (stageBox; let go when even the least cover does not fit, fit)
    private LinearLayout keyBar;         // Row and Carousel on a wide screen with a controller: what A and Y do, at the bottom as on a console's home
    // ---- What a rebuild keeps (the grid is torn down and built again by every render that changes something) ----
    private String shown;   // the signature of what the box shows now (see render); null: build it again whatever it would be
    private final Map<String, View> keyed = new HashMap<>();   // the library's own focusable views by a key that outlives a rebuild ("cover:<title ID>", "chip:<filter>", "find", "hidden")
    private String lostKey, restoreKey;   // the view that lost the focus last, and the one that lost it by being removed (upstream empties the box before fill)
    private long lostAt;
    private boolean restoring;   // the focus is being put back by code: no focus animation, the scale is set
    private boolean animateNext;   // the next rebuild was caused by the user (a filter, Find): its rows enter (Motion.enterRows)
    private int lastCells = -1;   // how many cells the last rebuild showed (-1 before the first): the grid's first appearance after an empty one enters too
    private boolean hadNote;   // the last rebuild showed the scan's or the empty library's line (it fades in only when it is new)
    private Cover crackFor; private View crackMark;   // the cover whose build just ended, and its check, while the peanut cracks on it
    private String popReady;   // the title whose build just ended well: its Ready check pops in at the rebuild that shows it
    private long popReadyAt;
    private static boolean watching;   // the activity lifecycle callbacks are registered (once per process)
    private static boolean queueWatched;   // BuildPipeline.watch has the library's follower (once per process)
    /** The build queue changed (BuildPipeline.watch, issue #348): the game it starts gets the build card, and Home is drawn again */
    private static final Runnable queueChanged = () -> { Library l = current; if (l != null) l.followQueue(); };
    private static String played;   // the title Play was pressed on: Home's next resume puts the focus on its cover
    private static long playedAt;

    private Library(Activity a) { this.a = a; }

    /**
     * The build card's listener for the build of this id: what it hears goes to the card only while the card is that build's (the build queue runs one game
     * after the other, and the end of one can come after the card took the next, issue #348)
     */
    private BuildListener listener(int id) { return new BuildListener() {
        @Override public void progress(String step, int percent, String detail) {
            Build b = build;
            if (b == null || b.id != id) return;
            boolean stepChanged = !step.equals(b.step);
            b.step = step; b.percent = percent; b.detail = detail == null ? "" : detail;
            if (stepChanged || (buildStatus == null && coverPill == null && coverWords == null && factsBuild == null) || box == null) render(); else updateBuildCard(b, false);
            pushBuild();
        }
        @Override public void done(boolean ok, String message, String code) {
            Build b = build;
            if (b == null || b.id != id) return;
            // The end is felt and seen only while one of the app's screens is in front; away from the app the service's notification tells it (BuildPipeline.endChannel)
            if (ok) {
                Toasts.makeText(a, b.name + " is ready to play.", Toast.LENGTH_LONG).show();
                if (inFront) { Haptics.play(anchor(), Haptics.Word.DONE); popReady = b.titleId; popReadyAt = android.os.SystemClock.uptimeMillis(); }
                TextView tile = tiles.get(b.titleId);
                CoverMarks.BuildPill pill = coverPill;
                boolean seen = pill != null && pill.isAttachedToWindow() || coverWords != null && coverWords.isAttachedToWindow();
                if (inFront && Motion.on() && tile != null && seen) {
                    // the building cover is on screen: its pill shrinks back to the green check and the cover pops, and the rescan that moves it among the
                    // Ready games waits until that was seen
                    if (coverWords != null) { coverWords.setText("Ready"); coverWords.setTextColor(PUi.col(a, R.color.pn_leaf)); }
                    if (factsBuild != null) { factsBuild.setText("Ready"); factsBuild.setTextColor(PUi.col(a, R.color.pn_leaf)); }
                    if (pill != null) { pill.percent(100); pill.finish(() -> Motion.pop(tile)); } else Motion.pop(tile);
                    UI.postDelayed(() -> { if (build == b) build = null; companions.clear(); if (current == Library.this) scan(); }, 400);
                } else {
                    build = null; companions.clear();
                    scan();
                }
            } else {
                b.failed = true; b.error = message == null ? "" : message; b.code = code == null ? "" : code;
                render();
                if (b.reimport && !scanning) scan();   // an import again that stopped may have left another base than the one the titles name (the old .nup deleted first): read again
                // a build the user stopped is not a refusal: the press on Stop was its feedback
                if (inFront && !BuildListener.CANCELLED.equals(b.code)) { Haptics.play(anchor(), Haptics.Word.REJECT); if (coverMark != null) Motion.shake(coverMark); }
            }
            pushBuild();
        }
    }; }

    /** A view of the activity's window to play a haptic through when no pressed view is at hand (a build's end) */
    private View anchor() { return box != null && box.isAttachedToWindow() ? box : a.getWindow().getDecorView(); }

    // ---- The app in front, the settings read at a resume, the focus after a game ----

    private static boolean inFront;
    private static Activity top;   // the resumed activity of this process, if any

    /**
     * Once per process: the app's activity lifecycle (this process only; a game runs in its own). While one of the app's screens is resumed a build's end is
     * felt here, else the service's notification alerts (BuildPipeline.front). A resume reads the haptic and motion settings again, and Home's first resume
     * after Play puts the focus on the played game's cover, silently, with the focus scale once as the landing cue.
     */
    private static void watch(Activity a) {
        if (watching) return;
        watching = true;
        if (a.hasWindowFocus()) { top = a; inFront = true; BuildPipeline.front(true); }   // registered by a resumed activity (else its resume follows and says so)
        a.getApplication().registerActivityLifecycleCallbacks(new android.app.Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity x) {
                top = x;
                front(true);
                Haptics.refresh(x); Motion.refresh(x);
                Library l = current;
                // the bottom screen card's play time after a game, and the toast of a session its Stop ended (the game's process writes both as it goes, maybe just after this)
                if (l != null && l.a == x) { l.playTimesAgain(); UI.postDelayed(() -> { if (current == l && top == x) { l.playTimesAgain(); l.sessionToast(); } }, 2500); }
                String id = played;
                if (l == null || l.a != x || id == null) return;
                played = null;
                restoreCover(x, id);
                if (l.box != null && l.box.isAttachedToWindow()) l.refresh.run();
                l.showCover(id);
                View cover = l.keyed.get("cover:" + id);
                TextView tile = l.tiles.get(id);
                if (cover == null && l.shelf != null) {   // Row, Carousel: the strip chooses it
                    for (int i = 0; i < l.shelfCovers.size(); i++) if (l.shelfCovers.get(i).r.id().equalsIgnoreCase(id)) { l.shelf.choose(i, false, false); cover = l.shelf; break; }
                }
                if (cover == null || tile == null || cover.isInTouchMode()) return;
                Haptics.quiet(200);
                l.restoring = true;
                boolean has = cover.isFocused() || cover.requestFocus();
                l.restoring = false;
                if (has) Motion.land(tile);
            }
            @Override public void onActivityPaused(Activity x) {
                if (top == x) { top = null; front(false); }   // from one of the app's screens to another, the next one's resume says in front again
                if (played != null && android.os.SystemClock.uptimeMillis() - playedAt > 3000) played = null;   // Play opened a dialog and no game: nothing to come back from
            }
            private void front(boolean on) { inFront = on; BuildPipeline.front(on); }
            @Override public void onActivityCreated(Activity x, android.os.Bundle b) {}
            @Override public void onActivityStarted(Activity x) {}
            @Override public void onActivityStopped(Activity x) {}
            @Override public void onActivitySaveInstanceState(Activity x, android.os.Bundle b) {}
            @Override public void onActivityDestroyed(Activity x) {}
        });
    }

    // ---- Home's header ----

    /** The width of the cell every captioned button sits in (dp), so two of them look the same distance apart whatever a caption says */
    public static final int HEADER_CELL = 66;

    /** An icon above its caption: the dock's buttons and other pages' headers (Home's own are HomeBar's). The optional key glyph is shown beside the caption. */
    public static View headerAction(Activity a, int iconRes, String label, String description, Drawable key, View.OnClickListener action) {
        LinearLayout column = new LinearLayout(a);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER_HORIZONTAL);
        column.setMinimumWidth(PUi.dp(a, HEADER_CELL));
        column.addView(PUi.iconButton(a, iconRes, description, PUi.Kind.TONAL, action));

        TextView caption = PUi.text(a, label, 10, R.color.pn_accent, 700);
        caption.setSingleLine(true);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(0, PUi.dp(a, 2), 0, 0);
        caption.setMinHeight(PUi.dp(a, 16));
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (key != null) {
            caption.setCompoundDrawablesRelativeWithIntrinsicBounds(key, null, null, null);
            caption.setCompoundDrawablePadding(PUi.dp(a, 4));
        }
        column.addView(caption, PUi.wrap());
        return column;
    }

    // ---- Find, Sort, View, Build all (the start of Home's bar, before FAQ and Settings; on a phone held upright the dock's) ----

    /** One set of the library's buttons: the header bar's (HomeBar, icons) or the dock's (each an icon above its caption) */
    private static final class Tools {
        final boolean dock;
        final View find, sort, view, buildAll;
        final TextView findCaption;
        final ImageView viewIcon;

        Tools(Activity a, boolean dock) {
            this.dock = dock;
            find = tool(a, dock, R.drawable.ic_search, "Find", "Find a game", Haptics.on(Haptics.Word.CLICK, v -> act(a, l -> l.findPressed(dock))));
            sort = tool(a, dock, R.drawable.ic_sort, "Sort", "Sort", Haptics.on(Haptics.Word.CLICK, v -> act(a, Library::sortDialog)));
            view = tool(a, dock, R.drawable.ic_sort, "View", "View", Haptics.on(Haptics.Word.CLICK, v -> act(a, l -> l.nextView(dock ? (View) v.getParent() : v))));   // the name shows under the button
            buildAll = tool(a, dock, R.drawable.ic_build, "Build all", "Build all that need it", v -> act(a, Library::buildAllAsk));
            findCaption = (TextView) ((ViewGroup) find).getChildAt(1);
            findCaption.setMaxWidth(PUi.dp(a, 88));
            findCaption.setEllipsize(TextUtils.TruncateAt.END);
            viewIcon = (ImageView) ((ViewGroup) view).getChildAt(0);
            press(view).setOnLongClickListener(v -> { chooseView(a, () -> act(a, Library::glide)); return true; });   // all five at once
            for (View t : new View[] {find, sort, view, buildAll}) press(t).setOnKeyListener(keys(a));
        }

        /** The library's keys on a button: the D-pad's tick and edge, L and R for the tabs, ZL and ZR (shoulders) */
        static View.OnKeyListener keys(Activity a) {
            return (v, code, ev) -> { Library l = current; return l != null && l.a == a && l.shoulders.onKey(v, code, ev); };
        }

        private static View tool(Activity a, boolean dock, int icon, String label, String description, View.OnClickListener l) {
            if (!dock) return HomeBar.item(a, icon, label, description, null, l);
            View t = headerAction(a, icon, label, description, null, l);   // the dock keeps its captions; its capsule is the buttons' surface, as the bar's
            ((ViewGroup) t).getChildAt(0).setBackground(ThemeParts.pressable(a, ThemeParts.Part.BUTTON, Color.TRANSPARENT, PUi.dp(a, 14), 0, 0));
            return t;
        }

        /** What is pressed: the bar's button itself, or the dock's square above its caption */
        private static View press(View t) { return t instanceof HomeBar.Item ? t : ((ViewGroup) t).getChildAt(0); }

        /** What the buttons say now: Find its words, View the view's icon; on: which show (HomeViews.tools) */
        void show(Activity a, String findText, int homeView, boolean[] on) {
            View[] all = {find, sort, view, buildAll};
            for (int i = 0; i < all.length; i++) all[i].setVisibility(on[i] ? View.VISIBLE : View.GONE);
            findCaption.setText(findText.isEmpty() ? "Find" : findText);
            if (!dock) findCaption.setVisibility(findText.isEmpty() ? View.GONE : View.VISIBLE);   // the bar: Find's words beside its icon while it filters
            press(find).setContentDescription(findText.isEmpty() ? "Find a game" : "Find: " + findText);
            Drawable d = CoverMarks.icon(a, HomeViews.ICONS[homeView], PUi.col(a, R.color.pn_text));
            if (d != null) viewIcon.setImageDrawable(d);
            press(view).setContentDescription("View: " + HomeViews.NAMES[homeView] + ". Press for the next view, hold to choose");
        }
    }

    private static Tools headerTools;

    /** Runs on the library of this activity, when it has one */
    private static void act(Activity a, Consumer<Library> what) {
        Library l = current;
        if (l != null && l.a == a) what.accept(l);
    }

    /**
     * MainActivity.buildHome (hook): Home's bar (HomeBar) with Find, Sort, View, Build all and the app's update; MainActivity adds FAQ, Settings and
     * the user playing now. render() says which of the library's show; on a phone held upright, or with no game in the library, they are hidden (the dock
     * has them, or there is nothing to find)
     */
    public static LinearLayout headerTools(Activity a) {
        headerTools = new Tools(a, false);
        HomeBar bar = new HomeBar(a);
        bar.keys = Tools.keys(a);   // FAQ, Settings and the user playing now, which MainActivity adds, too
        for (View t : new View[] {headerTools.find, headerTools.sort, headerTools.view, headerTools.buildAll}) {
            t.setVisibility(View.GONE);
            bar.addView(t);
        }
        bar.addView(UpdateHint.button(a));   // a newer version of the app, where its download is
        return bar;
    }

    /**
     * MainActivity.buildHome (hook): Home's header with the build line under the title as plain text. Upstream makes it selectable, which makes it a
     * focus stop: a controller's first focus landed on it (the first focusable view of the page) and drew the focus frame round the whole line. The first
     * cover takes the first focus instead (cover, setFocusedByDefault); the tag is still selectable in Settings › About.
     */
    public static LinearLayout homeHeader(LinearLayout header) {
        plainText(header);
        oneLine(header);
        Themes.markIn(header);   // the app's mark in the chosen theme
        return header;
    }

    /** The app's name on one line, smaller when the header's buttons leave it less room (a phone held upright with the update's button) */
    private static boolean oneLine(View v) {
        if (v instanceof TextView && v.isAccessibilityHeading()) {
            TextView t = (TextView) v;
            int max = Math.round(t.getTextSize());
            t.setMaxLines(1);
            t.setAutoSizeTextTypeUniformWithConfiguration(Math.min(max - 1, PUi.dp(t.getContext(), 13)), max, 1, android.util.TypedValue.COMPLEX_UNIT_PX);
            return true;
        }
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) if (oneLine(((ViewGroup) v).getChildAt(i))) return true;
        return false;
    }

    private static void plainText(View v) {
        if (v instanceof TextView && ((TextView) v).isTextSelectable()) {
            TextView t = (TextView) v;
            t.setTextIsSelectable(false);
            v.setFocusable(false);
            t.setText(t.getText().toString().replace("-", "-\u200B"));   // a narrow header (a phone upright) breaks the build line after a hyphen, never inside "dev"
        }
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) plainText(((ViewGroup) v).getChildAt(i));
    }

    // ---- The hook ----

    /**
     * MainActivity.refresh's game box: games is upstream's list, ondeviceCard its progress card when it shows (Ondevice.cardView), shows says whether that card is a
     * game's (Ondevice.shows), card makes a game's own card (gameCard; unused since the covers, kept for the hook's shape), manage opens its Manage sheet, refresh is refresh() itself
     */
    @SuppressWarnings("unchecked")
    public static <G> void fill(Activity a, LinearLayout box, List<G> games, View ondeviceCard, Predicate<G> shows, Function<G, View> card, Consumer<G> manage, Runnable refresh) {
        box.post(() -> LayoutChoice.offer(a));   // how the in-game menus look, asked at the app's start until it is picked (twice at most)
        if (current == null || current.a != a) current = new Library(a);
        Library l = current;
        l.box = box; l.games = new ArrayList<>(games); l.ondeviceCard = ondeviceCard; gen++;
        if (l.everScannedHere) l.kits();   // the app's own list changed (a game added or built): its games' kits too
        Consumer<Object> m = (Consumer<Object>) manage;
        l.shows = (Predicate<Object>) shows; l.card = (Function<Object, View>) card; l.refresh = refresh;
        l.manage = g -> { BottomScreen.page(a); m.accept(g); };   // bottom screen: logo
        if (build != null) {
            if (BuildPipeline.running() == build.id) BuildPipeline.attach(build.id, l.listener(build.id));   // an activity made anew while the service builds
            else if (!build.failed) build = null;   // the service ended while no listener heard it
        }
        // The build queue (issue #348): read once a process, so what a killed process left shows at once and goes on; the game it builds has the card
        if (!queueWatched) { queueWatched = true; BuildPipeline.watch(queueChanged); }
        Pads.watch(a.getApplicationContext(), PADS);   // a controller came, went or is another kind: the key bar and its glyphs follow
        HomePinch.watch(a, () -> { Library x = current; return x != null && x.a == a && x.box != null && x.box.isShown() && HomeViews.zooms(x.view) && x.filter != BUILDING && !SetupPage.needed(a); },
                d -> { Library x = current; return x != null && x.a == a && x.zoom(d); });   // two fingers: larger or smaller covers
        BuildPipeline.queue(a);
        BuildPipeline.resume(a);
        BuildPipeline.followPacker(a);
        l.takeRunning();
        Haptics.refresh(a); Motion.refresh(a);
        dev.peanuts.launch.FrontendFolder.watch(a);   // Settings › Library › Frontend folder follows Home's list from now on
        LibrarySettings.addMissingFonts(a);   // a firmware added before the Chinese and Korean fonts were read
        watch(a);
        dev.peanuts.ctl.PcWatch.start(a);   // the PC link: ctl/pc.json read when it changes and when Home comes to the front (PcBar)
        l.render();
        preloadIcons(a);
        if (!everScanned && !l.scanning && PeanutsPrefs.gameDir(a) != null) l.scan();
        if (!staleTimerStarted) { staleTimerStarted = true; UI.postDelayed(staleTick, STALE_TICK_MS); }
    }

    /** Returning from a game page: let the next Home render find the cover by title ID. */
    public static void restoreCover(Activity a, String id) {
        if (current != null && current.a == a) current.restoreKey = "cover:" + id;
    }

    /** Settings › Library › Rescan, a folder change: the folders are read again */
    static void rescan(Activity a) { rescan(a, null); }

    private static final List<Runnable> afterScan = new ArrayList<>();
    private boolean rescanQueued;

    /** Rescans the library folders and invokes {@code after} on the UI thread once the scan completes. */
    static void rescan(Activity a, Runnable after) {
        if (after != null) {
            synchronized (afterScan) {
                afterScan.add(after);
            }
        }
        if (current == null || current.a != a) {
            drainAfterScan();
            return;
        }
        CompanionPort.resetNames(); catalogFetched = false;
        if (current.scanning) {
            current.rescanQueued = true;
            return;
        }
        current.scan();
    }

    private static void drainAfterScan() {
        List<Runnable> run;
        synchronized (afterScan) {
            if (afterScan.isEmpty()) return;
            run = new ArrayList<>(afterScan);
            afterScan.clear();
        }
        for (Runnable r : run) r.run();
    }

    /** Something the library shows changed (a folder set, keys added): drawn again, and scanned when that is new */
    static void changed(Activity a) {
        if (current == null || current.a != a) return;
        current.render();
        if (!current.scanning) current.scan();
    }

    /** The game sheet of a title (MainActivity's Manage › Build again, a cover's tap): the scanned title, else one made from upstream's list entry */
    static void openSheet(Activity a, String titleId) { GameSheet.open(a, titleId); }

    /** A game the scan found: its name and the file or folder its page stands for until a build lists it (the .nup, the dump folder, else the base's file);
     *  null when the scan does not know it (dev.peanuts.app.GamePagePort.openBuild) */
    public static String[] scannedGame(String titleId) {
        for (LibraryScanner.Title t : lastTitles) {
            if (!t.titleId.equalsIgnoreCase(titleId)) continue;
            File f = t.launch != null ? t.launch : t.base != null ? t.base.file : t.home;
            if (f == null) return null;
            return new String[] {t.name.isEmpty() ? t.titleId : t.name, f.getPath()};
        }
        return null;
    }

    // ---- The covers kept from earlier runs ----

    private static boolean iconsPreloaded;
    /**
     * Once a process: every cover already extracted (files/icons/&lt;title ID&gt;.png) is decoded on a thread of its own and put on its tile, before and beside the scan.
     * The covers used to be read only at the end of the scan thread, behind the folder walk, the companion catalog's network fetch and each game's build id check,
     * so a cold start showed the letter tiles for as long as all of that took.
     */
    private static void preloadIcons(Activity a) {
        if (iconsPreloaded) return;
        iconsPreloaded = true;
        File dir = PeanutsPrefs.iconsDir(a);
        new Thread(() -> {
            File[] fs = dir == null ? null : dir.listFiles();
            if (fs == null) return;
            for (File f : fs) {
                String n = f.getName();
                if (!n.endsWith(".png") || f.length() == 0) continue;
                String id = n.substring(0, n.length() - 4);
                Bitmap b = BitmapFactory.decodeFile(f.getPath());
                if (b == null) continue;
                UI.post(() -> {
                    if (icons.containsKey(id)) return;
                    icons.put(id, b);
                    BottomScreen.icon(id, b);
                    Library l = current; TextView tile = l == null ? null : l.tiles.get(id);
                    if (tile != null) Motion.cover(tile, b);   // a tile on screen crossfades to its art; a tile built from now on has it at once
                });
            }
        }, "peanuts-icons").start();
    }

    // ---- The scan ----

    private void scan() {
        if (scanning) return;
        scanning = true;
        render();
        new Thread(() -> { try {
            List<LibraryScanner.Title> t = new LibraryScanner(a).scan();
            // a scanned game that is ready and not in upstream's list goes into it: its card is then Banana's own
            List<Upstream.Entry> list = Upstream.games(a);
            staleGames(list, a);
            for (LibraryScanner.Title x : t) {
                if (x.status != LibraryScanner.Status.READY || x.launch == null || x.packDir == null || listedIn(list, x)) continue;
                if (!listed.add(x.launch.getPath())) continue;
                Upstream.addToList(a, x.launch, x.packDir, x.titleId, x.name);
            }
            // the games show as soon as the folders are read; the companion catalog (network: a slow or failing GitHub held the whole library empty for a minute)
            // follows in its own post, and only its badges wait for it
            UI.post(() -> {
                lastTitles = t; everScanned = true;
                handToRooms(t);
                dev.peanuts.ctl.Ctl.libraryChanged();
                dev.peanuts.launch.FrontendFolder.changed(a);   // a Rescan brings the Frontend folder up to date too
                if (current != this) { drainAfterScan(); return; }
                titles = t; gen++; scanning = false; companions.clear();
                everScannedHere = true;
                kits();
                if (box != null && box.isAttachedToWindow()) refresh.run(); else render();   // upstream's list again too (Prepare and the add above put games into it)
                PackImportUi.scanned(a);   // a pack picked while Android made the process anew (GitHub issue #44) goes on now that the game is known
                LibrarySettings.scanned();   // Settings › Library › Rescan says what it found
                if (rescanQueued) {
                    rescanQueued = false;
                    scan();
                } else {
                    drainAfterScan();
                }
            });
            for (LibraryScanner.Title x : t) {   // the icons not kept yet (preloadIcons has the others), before anything slow: the catalog and the build ids below
                if (icons.containsKey(x.titleId)) { LibraryScanner.keep(a, x); continue; }   // a .nup without an icon of its own gets this one beside it (issue #158)
                File f = LibraryScanner.icon(a, x);
                Bitmap b = f == null ? null : BitmapFactory.decodeFile(f.getPath());
                if (b == null) continue;
                UI.post(() -> { icons.put(x.titleId, b); BottomScreen.icon(x.titleId, b); TextView tile = tiles.get(x.titleId); if (tile != null) Motion.cover(tile, b); });
            }
            GamePictures.sync(a, t, list);   // the frontend's covers and banners (Settings › Library › Frontend pictures), after the game's own are kept
            if (!catalogFetched) {
                List<CompanionPort.Item> c = CompanionPort.fetch();
                UI.post(() -> {
                    catalog = c; catalogFetched = true;
                    if (current != this) return;
                    companions.clear();
                    if (box != null && box.isAttachedToWindow()) refresh.run(); else render();
                });
            }
            for (LibraryScanner.Title x : t)   // the fonts and build id every ready game's env needs (GameEnv)
                if (x.status == LibraryScanner.Status.READY && x.launch != null) { GameEnv.ensureDefaults(a, x.titleId); GameEnv.ensureBuildId(a, x.titleId, x.launch); }
        } catch (RuntimeException e) {   // a failed scan must not leave the library "scanning" for good
            UI.post(() -> {
                scanning = false;
                if (current == this) {
                    render();
                    PackImportUi.scanned(a);
                    LibrarySettings.scanned();
                    if (rescanQueued) {
                        rescanQueued = false;
                        scan();
                        return;
                    }
                }
                drainAfterScan();
            });   // a waiting pick: its checks say what is wrong
        } }, "peanuts-scan").start();
    }

    /**
     * The lightweight half of {@link #scan()}, run on its own by {@link #staleTick} (round 5): only reads upstream's own Game list
     * ({@link Upstream#list}: the list file alone, no Game.ready and no filesystem walk of the whole library) and runs {@link #staleGames} on it, which itself stats only a handful of
     * paths per entry whose file does not plainly {@code exists()}. Cheap enough to run on a timer; a full {@link #scan()} already does this too, so
     * this is skipped while one is running rather than duplicating the work
     */
    private void staleCheck() {
        if (scanning || staleChecking) return;
        staleChecking = true;
        new Thread(() -> {
            boolean changed = false;
            try {
                // where each game is, not whether it starts (Upstream.list, no Game.ready): staleGames reads only gameDir. Game.ready opened and parsed every
                // built game's .nup every 30 s (a phone with 68 built games: 73 % of a core idle on Home, 67 % of it this thread)
                List<Upstream.Entry> list = Upstream.list(a);
                changed = staleGames(list, a);
            } catch (RuntimeException e) { /* the flag below is reset either way */ }
            boolean redraw = changed;
            UI.post(() -> {
                staleChecking = false;
                if (redraw && current == this && box != null && box.isAttachedToWindow()) render();   // only when a card was hidden or came back
            });
        }, "peanuts-stale").start();
    }

    private static boolean listedIn(List<Upstream.Entry> list, LibraryScanner.Title t) {
        for (Upstream.Entry e : list) if (samePath(e.gameDir, t.launch.getPath()) && !Upstream.otherProgram(e.titleId, t.titleId, e.gameDir)) return true;
        return false;
    }

    /**
     * Now (owner's choice, 2026-11-13): an entry confirmed gone is removed (removeEntry), behind the gates below; an unmounted volume's entries are only hidden.
     * History, round 4 (a blocker found in review of round 3's version): HIDE-ONLY, never remove. Round 3 deleted the upstream list entry itself
     * whenever {@code !File.exists()} on a mounted volume — but {@code File.exists()} is not a reliable "the file is gone" test in this app:
     * <ul>
     * <li>every SAF-picked .nup's {@code gameDir} is a stand-in path whose file is never created ({@code PickedNup}/{@code PickedPath}: only the
     *     stand-in's parent folder exists), so {@code exists()} on it is false by design, always — deleting the record there meant losing the
     *     library entry AND, had {@code PickedNup.forget} still run, the user's picked-file permission, on the very first scan after picking it;</li>
     * <li>without All files access, {@code exists()} is false for everything outside the app's own storage, which would have wiped out the whole
     *     library the moment the permission is off;</li>
     * <li>a transient FUSE/MediaProvider hiccup can make {@code exists()} false for a moment even though the volume is mounted and the file is fine.</li>
     * </ul>
     * None of this is fixed by checking the volume is mounted — in every case above, it is. So this method now only ever **hides** a card (never
     * touches upstream's Game list, never calls {@code Game.save} or {@code PickedNup.forget}), and only when every one of these holds:
     * <ol>
     * <li>the entry is <b>not</b> a {@code PickedNup} stand-in ({@code PickedNup.is}, reflection) — those are never this logic's business; upstream's
     *     own {@code gone()}/{@code PickedNup.problem} already covers them correctly, through its own dialog;</li>
     * <li>this app has All files access ({@code Environment.isExternalStorageManager()}) or the path is inside app storage ({@code CopyPlan.inApp}) —
     *     mirrors upstream's own {@code readable} gate in {@code gone()}: without one of these, "cannot tell" means "not gone", never "gone";</li>
     * <li><b>positive proof of absence</b>: the parent directory exists and {@code listFiles()} returns a non-null listing that does not contain the
     *     file's name — not merely {@code !exists()}, which a permission problem or a provider hiccup can also produce;</li>
     * <li>that proof held on <b>two scans at least 60 seconds apart</b> ({@code missingSince}, kept in memory, keyed by {@code gameDir}; the gate
     *     resets the moment any check above stops confirming "gone").</li>
     * </ol>
     * A card hidden this way is never deleted and never loses anything: the Game list entry stays exactly as it was, and the new "Hidden: N missing
     * games" toggle (the filter row) lets the player show it again and use upstream's own "Game file gone → Remove" dialog themselves, on their own
     * say — satisfying the original owner ask ("let the user see and remove them") without this code ever guessing on their behalf.
     * <p>
     * The unmounted-volume branch is unchanged from round 3 (already correct per review), aside from fixing a path-prefix bug in
     * {@link #volumeMounted}: it hides immediately (no 60-second gate — a volume being absent is itself the positive proof) and never removes.
     */
    private static boolean staleGames(List<Upstream.Entry> list, Activity act) {
        if (act == null) return false;   // nothing to ask the StorageManager/reflection with right now: leave every record exactly as it is, try again next scan
        Set<String> hiddenNow = new HashSet<>();
        Set<String> seenThisPass = new HashSet<>();
        int candidates = 0;
        for (Upstream.Entry e : list) {
            String gameDir = e.gameDir;
            if (gameDir == null || gameDir.isEmpty()) continue;
            seenThisPass.add(gameDir);
            if (new File(gameDir).exists()) { missingSince.remove(gameDir); continue; }   // plainly there: clear any stale bookkeeping, nothing to hide
            candidates++;
            Boolean mounted = volumeMounted(act, gameDir);
            if (mounted == null) continue;   // cannot tell: leave the record and its card exactly as they are, try again next scan
            if (!mounted) { hiddenNow.add(gameDir); continue; }   // its volume is not plugged in right now: hide at once, no 60-second gate needed
            // the volume is mounted, so !exists() is actually worth asking about -- but only with the gates above, never on !exists() alone
            if (pickedNupStandIn(act, gameDir)) { missingSince.remove(gameDir); continue; }
            if (!readableOutsideApp(act, gameDir)) { missingSince.remove(gameDir); continue; }
            if (!confirmedAbsent(act, gameDir)) { missingSince.remove(gameDir); continue; }
            long now = System.currentTimeMillis();
            Long since = missingSince.putIfAbsent(gameDir, now);
            if (since != null && now - since >= 60_000L) { missingSince.remove(gameDir); removeEntry(act, gameDir); }   // confirmed absent on two scans at least 60 s apart: its list entry goes (owner's choice, 2026-11-13)
        }
        missingSince.keySet().retainAll(seenThisPass);   // an entry gone from upstream's list some other way (the user removed it themselves, etc.) drops its bookkeeping too
        boolean changed;
        synchronized (hiddenUnmounted) {
            changed = !hiddenUnmounted.equals(hiddenNow);
            hiddenUnmounted.clear();
            hiddenUnmounted.addAll(hiddenNow);
        }
        if (changed || candidates > 0) Log.i("peanuts", "[library] stale check: " + candidates + " candidates, " + hiddenNow.size() + " hidden (volume not mounted)");
        return changed;   // a removed entry redraws on its own (removeEntry → rescan)
    }

    /**
     * Removes one entry from upstream's Game list, as its own "Game file gone > Remove" does for a game that is not a picked .nup: only the list entry
     * goes; the dump, its pack and the saves stay (Add game brings it back). On the UI thread, where upstream itself loads and saves the list, so the two
     * never write it at once. Reached by reflection (Game is package-private upstream). Any failure leaves the entry as it is.
     */
    private static void removeEntry(Activity act, String gameDir) {
        act.runOnUiThread(() -> {
            try {
                Class<?> g = Class.forName("dev.peanuts.app.Game");
                java.lang.reflect.Method load = g.getDeclaredMethod("load", Context.class), save = g.getDeclaredMethod("save", Context.class, List.class);
                java.lang.reflect.Field dir = g.getDeclaredField("gameDir");
                load.setAccessible(true); save.setAccessible(true); dir.setAccessible(true);
                synchronized (g) {   // Game's own lock (its put/load/save take Game.class): a scan thread adding a game between our load and save would be lost
                    @SuppressWarnings("unchecked") List<Object> games = (List<Object>) load.invoke(null, act);
                    boolean gone = games.removeIf(x -> { try { return gameDir.equals(dir.get(x)); } catch (IllegalAccessException e) { return false; } });
                    if (!gone) return;
                    save.invoke(null, act, games);
                }
                Log.i("peanuts", "[library] removed the entry of a missing game: " + gameDir);
                rescan(act);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w("peanuts", "[library] could not remove the entry of " + gameDir + ": " + e);
            }
        });
    }

    /** Whether path is on a volume Android currently lists (internal storage, or a mounted SD/USB); null when this cannot be told (no StorageManager, or
     *  an exception reading it) — never a guess in either direction: null leaves the record exactly as it is (neither removed nor hidden) until a later
     *  scan can tell for sure. Matches the volume's root exactly or with a path separator after it (a prefix-bug fix from review: without the
     *  separator, "/storage/emulated/0" would also match "/storage/emulated/01…") */
    private static Boolean volumeMounted(Context ctx, String path) {
        try {
            StorageManager sm = ctx.getSystemService(StorageManager.class);
            if (sm == null) return null;
            String target = new File(path).getCanonicalPath();
            for (StorageVolume v : sm.getStorageVolumes()) {
                File dir = v.getDirectory();
                if (dir == null) continue;
                String root = dir.getCanonicalPath();
                if (target.equals(root) || target.startsWith(root + File.separator)) return Boolean.TRUE;
            }
            return Boolean.FALSE;
        } catch (RuntimeException | java.io.IOException e) {
            return null;
        }
    }

    /** {@code PickedNup.is(Context, String)} by reflection: true for a .nup picked through the system file picker (its gameDir is a stand-in path
     *  that is never itself created, PickedNup.java:157 — exists() on it is false always, by design, so this logic must never act on it). An
     *  exception defaults to true: "might be a stand-in" is the safe guess, since treating one as a stand-in only ever means leaving it alone */
    private static boolean pickedNupStandIn(Context ctx, String gameDir) {
        try {
            Class<?> k = Class.forName("dev.peanuts.app.PickedNup");
            Method is = k.getDeclaredMethod("is", Context.class, String.class); is.setAccessible(true);
            return Boolean.TRUE.equals(is.invoke(null, ctx, gameDir));
        } catch (Throwable t) { return true; }
    }

    /** Mirrors upstream's own `readable` gate in {@code MainActivity.gone} (found in review): All files access, or the path is inside this
     *  app's own storage ({@code CopyPlan.inApp}, reflection). Without either, upstream itself treats "cannot tell" as "not gone" — never as "gone" —
     *  and so does this: an exception here also defaults to false, the same "not gone" reading */
    private static boolean readableOutsideApp(Context ctx, String gameDir) {
        try {
            if (android.os.Environment.isExternalStorageManager()) return true;
            Class<?> appStorage = Class.forName("dev.peanuts.app.AppStorage");
            Method root = appStorage.getDeclaredMethod("root", Context.class); root.setAccessible(true);
            File appRoot = (File) root.invoke(null, ctx);
            Class<?> copyPlan = Class.forName("dev.peanuts.app.CopyPlan");
            Method inApp = copyPlan.getDeclaredMethod("inApp", File.class, String.class); inApp.setAccessible(true);
            return Boolean.TRUE.equals(inApp.invoke(null, appRoot, gameDir));
        } catch (Throwable t) { return false; }
    }

    /**
     * Positive proof the file is gone, not merely {@code !exists()}. Round 4 required the immediate parent to exist, which misses the common case
     * (confirmed on the Thor, round 5): the whole game folder is deleted along with the file, e.g. ".../ROMs/switch/OCTOPATH TRAVELER 0/OCTOPATH
     * TRAVELER 0.nup" where "OCTOPATH TRAVELER 0/" is gone too, not just the .nup — the immediate parent can never be listed, so the old check always
     * returned "no proof" and the card never hid. This instead walks up to the nearest existing ancestor and requires two extra things of it:
     * <ol>
     * <li>it must be listable ({@code list()} non-null — a permission problem or a provider hiccup gives null, not an empty array, so that is still
     *     "no proof"), and must not contain the next path component down (the first one that is missing);</li>
     * <li>it must still be on the same mounted volume as the original path (re-checked at the ancestor's own level, since walking up far enough
     *     could in principle cross onto a different volume on some setups), and it must <b>not be the volume's root itself</b> — an unmounted or
     *     not-yet-mounted removable volume can present its mount point as an existing, empty, listable directory, which would otherwise "confirm"
     *     every game on that volume as gone the moment it is unplugged, before {@link #volumeMounted} even gets a chance to say so.</li>
     * </ol>
     */
    private static boolean confirmedAbsent(Context ctx, String gameDir) {
        File missing = new File(gameDir);
        File ancestor = missing.getParentFile();
        File child = missing;
        while (ancestor != null && !ancestor.isDirectory()) {
            child = ancestor;
            ancestor = ancestor.getParentFile();
        }
        if (ancestor == null) return false;   // walked all the way to the root with nothing existing: no proof
        String[] names = ancestor.list();
        if (names == null) return false;
        String nextComponent = child.getName();
        for (String n : names) if (n.equals(nextComponent)) return false;   // the next step down IS there after all: not proof
        Boolean mounted = volumeMounted(ctx, ancestor.getPath());
        if (mounted == null || !mounted) return false;
        if (isVolumeRoot(ctx, ancestor)) return false;
        return true;
    }

    /** Whether dir is exactly a currently-listed volume's own root (not a folder inside one) — an unmounted/not-yet-mounted removable volume can
     *  present its mount point this way, so {@link #confirmedAbsent} must never treat that bare root as proof of anything missing under it. An
     *  exception defaults to true ("assume it is the root"), the reading that only ever costs a missed hide, never a wrong one */
    private static boolean isVolumeRoot(Context ctx, File dir) {
        try {
            StorageManager sm = ctx.getSystemService(StorageManager.class);
            if (sm == null) return true;
            String path = dir.getCanonicalPath();
            for (StorageVolume v : sm.getStorageVolumes()) {
                File d = v.getDirectory();
                if (d != null && path.equals(d.getCanonicalPath())) return true;
            }
            return false;
        } catch (RuntimeException | java.io.IOException e) {
            return true;
        }
    }

    private static final Map<String, String> canon = new java.util.concurrent.ConcurrentHashMap<>();   // path → canonical path (a render compares every listed game with every scanned one)

    private static String canonical(String p) {
        String c = canon.get(p);
        if (c == null) {
            try { c = new File(p).getCanonicalPath(); } catch (java.io.IOException | RuntimeException e) { c = p; }
            canon.put(p, c);
        }
        return c;
    }

    private static boolean samePath(String x, String y) { return x.equals(y) || canonical(x).equals(canonical(y)); }

    /** The scanned title of an ID, else one made from upstream's list entry (a game added with Add game, outside the game folder) */
    private LibraryScanner.Title titleFor(String titleId) {
        for (LibraryScanner.Title t : titles) if (t.titleId.equalsIgnoreCase(titleId)) return t;
        for (Object g : games) {
            Upstream.Entry e = Upstream.entryOf(g);
            if (e == null || !e.titleId.equalsIgnoreCase(titleId)) continue;
            LibraryScanner.Title t = new LibraryScanner.Title(e.titleId);
            File game = new File(e.gameDir);
            t.name = e.name.isEmpty() ? e.titleId : e.name;
            boolean plainNsp = dev.peanuts.app.DumpLayout.plainNsp(game);
            t.base = new LibraryScanner.Source(game, LibraryScanner.BASE, e.titleId, e.titleId, plainNsp ? -1 : 0, "", "");
            t.base.plainNsp = plainNsp;
            t.home = dev.peanuts.build.NspDirect.gameHome(game);
            t.launch = game;
            t.packDir = e.packDir.isEmpty() ? null : new File(e.packDir);
            boolean directMissing = t.base.isDirect() && !dev.peanuts.build.NspDirect.missingFiles(game).isEmpty();
            t.status = !Upstream.hasProfile(e.titleId) ? LibraryScanner.Status.NO_PROFILE
                    : directMissing ? LibraryScanner.Status.BUILD : LibraryScanner.Status.READY;
            if (directMissing) t.versionState = LibraryScanner.VersionState.FILE_GONE;
            return t;
        }
        return null;
    }

    // ---- The control interface (dev.peanuts.ctl, through CtlPort): Home's view state read and set, the build without the sheet ----

    static final String[] FILTER_NAMES = {"all", "building", "ready", "build", "not_in_app"};   // by ALL, BUILDING, READY, BUILD, NO_PROFILE

    /** The library of this activity, null when its Home was never drawn */
    /** Game options › Pictures (GamePictures): a game's cover was chosen again; Home's tile and the bottom screen's card take it at once. Any thread */
    static void coverChanged(String titleId, Bitmap b) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            if (b == null) icons.remove(titleId); else icons.put(titleId, b);
            BottomScreen.icon(titleId, b);
            Library l = current;
            TextView tile = l == null ? null : l.tiles.get(titleId);
            if (tile != null && b != null) Motion.cover(tile, b);
        });
    }

    static Library of(Activity a) { return current != null && current.a == a ? current : null; }
    static Library now() { return current; }

    /** The activity this library draws in */
    Activity activity() { return a; }
    static Build buildNow() { return build; }
    static List<CompanionPort.Item> catalogNow() { return catalog; }
    String filterName() { return FILTER_NAMES[filter]; }
    String findText() { return find; }
    String viewName() { return HomeViews.KEYS[view]; }
    String chosenTitle() { return chosenId; }
    boolean hiddenShown() { return showHidden; }
    boolean scanningNow() { return scanning; }
    int gamesShown() { return rows().size(); }   // Home's All: Settings › Library › Rescan says the same number
    LibraryScanner.Title title(String titleId) { return titleFor(titleId); }

    /** Sets the filter chip and the Find text (null: as it is) and draws Home again; the Building filter exists only while something builds (render puts All back) */
    void view(String filterName, String findText) {
        if (filterName != null) for (int i = 0; i < FILTER_NAMES.length; i++) if (FILTER_NAMES[i].equals(filterName)) filter = i;
        if (findText != null) find = findText;
        render();
    }

    // ---- Home ----

    /** One cover of the grid: upstream's game or a scanned title, or both when they are the same game */
    private static final class Row {
        final Object game; final Upstream.Entry entry; final LibraryScanner.Title title;
        Row(Object game, Upstream.Entry entry, LibraryScanner.Title title) { this.game = game; this.entry = entry; this.title = title; }
        String id() { return title != null ? title.titleId : entry.titleId; }
        String name() { return title != null ? title.name : entry.name; }
        boolean directMissing() {
            if (title != null && title.base != null && title.base.isDirect())
                return !dev.peanuts.build.NspDirect.missingFiles(title.base.file).isEmpty();
            if (entry != null && entry.gameDir != null) {
                File g = new File(entry.gameDir);
                return dev.peanuts.build.NspDirect.isDirect(g) && !dev.peanuts.build.NspDirect.missingFiles(g).isEmpty();
            }
            return false;
        }
        int status() {
            if (game != null) {
                if (!Upstream.hasProfile(entry.titleId)) return NO_PROFILE;
                if (title != null && title.versionState == LibraryScanner.VersionState.FILE_GONE) return BUILD;
                if (title == null && directMissing()) return BUILD;
                return READY;
            }
            return title.status == LibraryScanner.Status.READY ? READY : title.status == LibraryScanner.Status.BUILD ? BUILD : NO_PROFILE;
        }
        long used() { return entry != null ? entry.used : 0; }
    }

    /**
     * A game's state as Home's cover says it while nothing builds (Ready, Build needed, Wrong version, File gone): Home's own rows, upstream's list and the
     * scan; null when Home has no such game or this app does not support it (Settings › About › Games: In your library)
     */
    static String homeState(String titleId) {
        Library lib = current;
        if (lib == null || titleId == null) return null;
        for (Row r : lib.rows()) {
            if (!r.id().equalsIgnoreCase(titleId)) continue;
            int st = r.status();
            if (st == READY) return kitChanged(r) ? "Build needed" : "Ready";
            if (st != BUILD) return null;
            LibraryScanner.VersionState vs = r.title != null ? r.title.versionState : r.directMissing() ? LibraryScanner.VersionState.FILE_GONE : LibraryScanner.VersionState.UNKNOWN;
            return vs == LibraryScanner.VersionState.FILE_GONE ? "File gone" : vs == LibraryScanner.VersionState.UNSUPPORTED ? "Wrong version" : "Build needed";
        }
        return null;
    }

    /** How many of the Activity's current Game entries {@link #hiddenUnmounted} covers right now, regardless of {@link #showHidden} — the filter row's
     *  "Hidden: N missing games" count always reflects what is actually hidden this render, not {@link #hiddenUnmounted}'s raw size (which may include
     *  gameDirs the current {@code games} list does not even have any more) */
    private int hiddenGameCount() {
        int n = 0;
        for (Object g : games) {
            Upstream.Entry e = Upstream.entryOf(g);
            if (e != null && hiddenUnmounted.contains(e.gameDir)) n++;
        }
        return n;
    }


    private List<Row> rows() {
        List<Row> out = new ArrayList<>();
        Set<LibraryScanner.Title> taken = new HashSet<>();
        for (Object g : games) {
            Upstream.Entry e = Upstream.entryOf(g);
            if (e == null) continue;
            if (!showHidden && hiddenUnmounted.contains(e.gameDir)) continue;   // hidden (never removed): either its volume is not mounted right now, or
            // it is confirmed missing but kept for the player to see and Remove themselves (found in review); the "Hidden: N · Show" toggle reveals it
            LibraryScanner.Title hit = null;
            for (LibraryScanner.Title t : titles)
                if (t.launch != null && samePath(e.gameDir, t.launch.getPath()) && !Upstream.otherProgram(e.titleId, t.titleId, e.gameDir)) { hit = t; break; }
            if (hit != null) taken.add(hit);
            out.add(new Row(g, e, hit));
        }
        for (LibraryScanner.Title t : titles) if (!taken.contains(t)) out.add(new Row(null, null, t));
        return out;
    }

    /**
     * Whether this row's game is being built now: upstream's Prepare shows its card for it, or the Peanuts build (running, or stopped until retried) is its,
     * or it waits in the build queue, or the queue stopped it (its card says why until it is built again or dismissed)
     */
    private boolean isBuilding(Row r) {
        if (r.game != null && shows.test(r.game)) return true;
        Build b = build;
        return b != null && r.id().equalsIgnoreCase(b.titleId) || queueItem(r.id()) != null;
    }

    // ---- The build queue (issue #348, dev.peanuts.build.BuildQueue) ----

    /** Where a building row goes in All: upstream's Prepare, the build, the queue in its order, then what stopped */
    private int buildRank(Row r) {
        if (r.game != null && shows.test(r.game)) return 0;
        Build b = build;
        if (b != null && r.id().equalsIgnoreCase(b.titleId)) return b.failed ? 100_000 : 1;
        BuildQueue.Item i = queueItem(r.id());
        BuildQueue q = BuildPipeline.queueNow();
        if (i != null && i.waiting() && q != null) return 2 + q.place(i);
        return 100_001;
    }

    /** What a rebuild depends on of the queue: each game's state and place, and what it waits for */
    private static String queueSignature() {
        BuildQueue q = BuildPipeline.queueNow();
        if (q == null) return "";
        StringBuilder s = new StringBuilder("\nqueue|").append(BuildPipeline.waitReason()).append('|').append(q.held()).append('|').append(q.total());
        for (BuildQueue.Item i : q.items()) s.append('|').append(i.id).append(',').append(i.titleId()).append(',').append(i.state).append(',').append(q.place(i));
        return s.toString();
    }

    /** The game's waiting or stopped item of the build queue, null when it has none or the build card is that item's */
    private BuildQueue.Item queueItem(String titleId) {
        BuildQueue q = BuildPipeline.queueNow();
        BuildQueue.Item i = q == null ? null : q.of(titleId);
        if (i == null || i.running()) return null;
        Build b = build;
        return b != null && b.id == i.id ? null : i;
    }

    /** The queue's waiting games, in the order they build */
    private static List<BuildQueue.Item> queueWaiting() {
        BuildQueue q = BuildPipeline.queueNow();
        return q == null ? new ArrayList<>() : q.waiting();
    }

    /** The queue's stopped games, but the one the build card shows already */
    private static List<BuildQueue.Item> queueStopped() {
        BuildQueue q = BuildPipeline.queueNow();
        List<BuildQueue.Item> l = new ArrayList<>();
        if (q == null) return l;
        Build b = build;
        for (BuildQueue.Item i : q.stopped()) if (b == null || b.id != i.id) l.add(i);
        return l;
    }

    /** "Queued, 3 of 5" ("Queued" when the queue has only it) */
    private static String queuedWords(BuildQueue.Item i) {
        BuildQueue q = BuildPipeline.queueNow();
        String p = q == null ? "" : q.placeText(i);
        return p.isEmpty() ? "Queued" : "Queued, " + p;
    }

    /**
     * Upstream's own Prepare (Ondevice.prepare: Home's Prepare, Storage › Prepare again, a picked dump) while a build runs or waits: the packer runs one job,
     * so it goes into the build queue as a build of that .nup or dump folder (Prepare there does what upstream's card does: what fits is kept, the rest made
     * again). Returns false when nothing builds: upstream's Prepare goes on as it was. dump: the game file the card names
     */
    public static boolean queuePrepare(Activity a, File dump) {
        if (dump == null || !BuildPipeline.busy()) return false;
        String id = Upstream.titleIdOf(dump);
        String name = null;
        for (Upstream.Entry e : Upstream.games(a)) if (samePath(e.gameDir, dump.getPath())) { if (id == null || id.isEmpty()) id = e.titleId; name = e.name; break; }
        for (LibraryScanner.Title t : lastTitles) if (t.launch != null && samePath(t.launch.getPath(), dump.getPath())) { if (id == null || id.isEmpty()) id = t.titleId; if (name == null) name = t.name; break; }
        if (id == null || id.isEmpty()) return false;   // upstream's own check says what is wrong with the dump
        BuildRequest r = new BuildRequest(id.toUpperCase(Locale.ROOT), name != null ? name : dump.getName(), dump, null, null, null, null);
        r.plainNsp = dev.peanuts.app.DumpLayout.plainNsp(dump);
        r.gameDir = PeanutsPrefs.homeFor(a, dump);   // the game folder that holds the file, else the first (issue #546)
        r.buildDestination = PeanutsPrefs.chosenBuildDir(a, r.titleId);
        Library l = current != null && current.a == a ? current : null;
        if (l != null && l.building(r.titleId)) { Toasts.makeText(a, r.name + " is being built now.", Toast.LENGTH_LONG).show(); return true; }
        final int[] mine = {0};
        int qid = BuildPipeline.start(a, r, false, new BuildListener() {
            @Override public void progress(String step, int percent, String detail) {}
            @Override public void done(boolean ok, String message, String code) {
                if (mine[0] != 0) return;   // the game's own end: the build card's listener (attached when it starts) has it
                Haptics.play(a.getWindow().getDecorView(), Haptics.Word.REJECT);
                Toasts.makeText(a, message, Toast.LENGTH_LONG).show();
            }
        });
        mine[0] = qid;
        if (qid == 0) return true;   // refused: the listener says why (a game file that is gone, no title ID)
        BuildQueue.Item qi = BuildPipeline.queued(r.titleId);
        String p = qi == null || BuildPipeline.queueNow() == null ? "" : BuildPipeline.queueNow().placeText(qi);
        Toasts.makeText(a, "Another game is building now, so " + r.name + " builds after it" + (p.isEmpty() ? "." : ", " + p + " in the build queue."), Toast.LENGTH_LONG).show();
        if (l != null) l.followQueue();
        return true;
    }

    // ---- Build all that need it ----

    // Build all's built games: pack folder → whether it fits this app as it is (BuildPipeline.upToDate, read off the main thread once, again after a build)
    private static final Map<String, Boolean> packFits = new HashMap<>();   // the main thread's only
    private static final Set<String> packsBuilt = new HashSet<>();   // queued or built while a check read them: that answer is of the old pack
    private static final Set<String> fitsForgotten = new HashSet<>();   // packs whose kept answer this process forgot when their build was queued
    private static boolean checkingPacks;

    /**
     * Whether Home offers Build all: only when it would build something (buildAllAsk): a game that needs a build or whose build stopped and that does not
     * wait already, or a built game whose pack an update of the app left behind (checked off the main thread; the button shows once that is known)
     */
    private boolean offersBuildAll(List<Row> rows) {
        boolean offer = false;
        List<LibraryScanner.Title> unknown = new ArrayList<>();
        List<String> forget = new ArrayList<>();
        for (Row r : rows) {
            LibraryScanner.Title t = r.title;
            if (t == null || t.base == null || r.status() == NO_PROFILE) continue;
            if (isQueuedOrRunning(r)) {   // its build makes the pack anew: checked again after it
                if (t.packDir != null) { packFits.remove(t.packDir.getPath()); packsBuilt.add(t.packDir.getPath()); if (fitsForgotten.add(t.packDir.getPath())) forget.add(t.packDir.getPath()); }
                continue;
            }
            if (r.status() != READY) { if (!offer && !asksFirst(t)) offer = true; continue; }
            if (t.launch == null || t.packDir == null) continue;
            Boolean fits = packFits.get(t.packDir.getPath());
            if (fits == null) unknown.add(t);
            else offer |= !fits;
        }
        if (!forget.isEmpty()) BuildPipeline.forgetFits(a, forget);   // the kept answer (PackFits) too: the stamp would tell, this is sooner
        if (!unknown.isEmpty()) checkPacks(unknown);
        return offer;
    }

    /** A game Build all leaves out: its page asks first (its file is gone, this app does not list its version, or its .nup does not hold what was chosen there) */
    private boolean asksFirst(LibraryScanner.Title t) {
        return t.home == null || t.versionState == LibraryScanner.VersionState.FILE_GONE || t.versionState == LibraryScanner.VersionState.UNSUPPORTED || GameSheet.wouldAsk(a, t) || GameSheet.differs(a, t);
    }

    /** Whether these built games' packs fit this app (they are read: off the main thread), then the buttons again */
    private void checkPacks(List<LibraryScanner.Title> ts) {
        if (checkingPacks) return;
        checkingPacks = true;
        packsBuilt.clear();
        Context app = a.getApplicationContext();
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);   // after an app update every pack is read once: not against Home's own work
            Map<String, Boolean> read = new HashMap<>();
            // kept across starts (PackFits): a cold start with the same APK, packs, games and kits reads no pack (it read every game's code for 20 minutes and more)
            try { for (LibraryScanner.Title t : ts) read.put(t.packDir.getPath(), BuildPipeline.upToDateKept(app, t.launch, t.titleId, t.packDir)); }
            finally {
                UI.post(() -> {
                    checkingPacks = false;
                    for (Map.Entry<String, Boolean> e : read.entrySet()) if (!packsBuilt.contains(e.getKey())) packFits.put(e.getKey(), e.getValue());
                    Library l = current;   // Home may have been made anew meanwhile
                    if (l != null && !l.a.isFinishing()) { List<Row> rows = l.rows(); l.tools(rows, PeanutsPrefs.gameDir(l.a) != null && PeanutsPrefs.setupDone(l.a) && !rows.isEmpty()); }
                });
            }
        }, "peanuts-build-all-packs").start();
    }

    /** The game builds now or waits in the queue (a stopped one is not: Build all builds it again) */
    private boolean isQueuedOrRunning(Row r) {
        if (r.game != null && shows.test(r.game)) return true;
        Build b = build;
        if (b != null && !b.failed && r.id().equalsIgnoreCase(b.titleId)) return true;
        return BuildPipeline.queued(r.id()) != null;
    }

    /**
     * Build all that need it: every game whose cover says Build needed, every game whose build stopped, and every ready game whose pack an update of the app
     * left behind (its code or shaders are of other tools: Prepare would make that part again), checked off the main thread, then one question that names them,
     * then each into the build queue. Left out, and said so: a game whose file is gone or whose version this app does not list (its sheet asks first)
     */
    /** Builds › Up next's Build all: the same question as Home's (the library of this activity) */
    static void buildAll(Activity a) {
        Library l = current;
        if (l != null && l.a == a) l.buildAllAsk();
    }

    /** A game's cover as the library has it (its icon, once read), null before */
    static Bitmap iconNow(String titleId) { return titleId == null ? null : icons.get(titleId.toUpperCase(Locale.ROOT)); }

    // Build all's check and then its question (null: neither): a tap meanwhile starts nothing, so one question comes, not two over each other. This
    // Home's own: an activity made anew, whose dialogs went without their dismiss, starts free
    private volatile Object buildAllRun;

    private void buildAllAsk() {
        if (buildAllRun != null) return;
        if (!PeanutsPrefs.hasKeys(a) || !PeanutsPrefs.hasFonts(a)) {
            Haptics.play(anchor(), Haptics.Word.REJECT);
            new Sheet(a).setTitle("Build all").setMessage(!PeanutsPrefs.hasKeys(a) ? "Add your keys first in Settings › Console, then build." : "Add your firmware first in Settings › Console, then build.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        // Only what the rows already hold here (the main thread): what reads files or settings (asksFirst, the packs) is read off it, with the sheet shown
        List<LibraryScanner.Title> other = new ArrayList<>(), ready = new ArrayList<>();
        Map<String, Boolean> known = new HashMap<>();   // packFits as this process has it (a pack whose build was queued meanwhile is not in it)
        for (Row r : rows()) {
            LibraryScanner.Title t = r.title;
            if (t == null || t.base == null || isQueuedOrRunning(r) || r.status() == NO_PROFILE) continue;
            if (r.status() == READY) {
                if (t.launch == null || t.packDir == null) continue;
                ready.add(t);
                Boolean f = packFits.get(t.packDir.getPath());
                if (f != null) known.put(t.packDir.getPath(), f);
            } else other.add(t);
        }
        Haptics.play(anchor(), Haptics.Word.TICK);
        Context app = a.getApplicationContext();
        Object run = new Object();
        buildAllRun = run;
        // The sheet shows at once (it waited 400 ms, then said nothing of how far it was: the button seemed to hang), with Cancel. Each game whose pack this
        // app does not know yet is read (seconds each on an SD card); one known from Home's check or an earlier start (PackFits) is not read again
        Sheet.Body box = new Sheet.Body(a);
        TextView what = box.text("Checking your games.");
        ProgressBar bar = PUi.progress(a);
        bar.setIndeterminate(true);
        box.group(bar);
        Runnable stop = () -> { if (buildAllRun == run) buildAllRun = null; };   // Cancel or Back: the reading stops, nothing is asked
        AlertDialog wait = PUi.sheet(a, "Build all", box).setNegativeButton("Cancel", (d, w) -> stop.run()).create();
        wait.setOnCancelListener(d -> stop.run());
        Runnable show = () -> { if (buildAllRun == run && !a.isFinishing() && !a.isDestroyed()) wait.show(); };
        UI.postDelayed(show, BUILD_ALL_SHEET_MS);
        new Thread(() -> {
            List<LibraryScanner.Title> need = new ArrayList<>(), stale = new ArrayList<>(), unknown = new ArrayList<>();
            List<String> asks = new ArrayList<>();
            Map<String, Boolean> read = new HashMap<>(), answers = new HashMap<>();   // read: by this check; answers: every ready game's
            try {
                for (LibraryScanner.Title t : other) {
                    if (buildAllRun != run) return;   // cancelled: nothing is asked
                    if (asksFirst(t)) asks.add(t.name);
                    else need.add(t);
                }
                for (LibraryScanner.Title t : ready) {
                    if (buildAllRun != run) return;
                    Boolean f = known.get(t.packDir.getPath());
                    if (f == null) f = BuildPipeline.fitsKnown(app, t.launch, t.titleId, t.packDir);   // file times only
                    if (f == null) unknown.add(t);
                    else answers.put(t.packDir.getPath(), f);
                }
                int n = 0, total = unknown.size();
                for (LibraryScanner.Title t : unknown) {
                    if (buildAllRun != run) return;
                    String line = checkingText(n, total, t.name);
                    int done = n;
                    UI.post(() -> { what.setText(line); bar.setIndeterminate(false); bar.setMax(total); bar.setProgress(done); });
                    boolean fits = BuildPipeline.upToDateKept(app, t.launch, t.titleId, t.packDir);
                    read.put(t.packDir.getPath(), fits);
                    answers.put(t.packDir.getPath(), fits);
                    n++;
                }
                for (LibraryScanner.Title t : ready) if (Boolean.FALSE.equals(answers.get(t.packDir.getPath()))) stale.add(t);   // in Home's order, as before
            } finally {
                UI.post(() -> {
                    UI.removeCallbacks(show);
                    if (wait.isShowing()) wait.dismiss();
                    for (Map.Entry<String, Boolean> e : read.entrySet()) if (!packsBuilt.contains(e.getKey())) packFits.put(e.getKey(), e.getValue());   // Home's offer knows them too
                    if (buildAllRun != run) return;   // cancelled (a check started after a Cancel is another one's)
                    if (a.isFinishing() || a.isDestroyed()) buildAllRun = null;
                    else buildAllAnswer(need, stale, asks);   // its question frees the next Build all when it closes: a tap before it shows starts nothing
                });
            }
        }, "peanuts-build-all").start();
    }

    /** Build all's sheet comes this soon after the tap (a check that ends sooner shows none: the question comes at once) */
    static final long BUILD_ALL_SHEET_MS = 100;

    /** The sheet's line while it reads a pack: "Checking your built games: 12 of 68, Name" (done: the packs read before this one) */
    static String checkingText(int done, int total, String name) {
        return "Checking your built games: " + (done + 1) + " of " + total + (name == null || name.isEmpty() ? "" : ", " + name);
    }

    private void buildAllAnswer(List<LibraryScanner.Title> need, List<LibraryScanner.Title> stale, List<String> asks) {
        String left = asks.isEmpty() ? "" : "\n\n" + names(asks) + (asks.size() == 1 ? " is" : " are") + " left out: " + (asks.size() == 1 ? "its" : "their")
                + " page asks first, for a file that is gone, an untested game version or an import again.";
        if (need.isEmpty() && stale.isEmpty()) {
            new Sheet(a).setTitle("Build all").setMessage("Every game is built and up to date with this app version." + left).setPositiveButton("OK", null)
                    .setOnDismissListener(d -> buildAllRun = null).show();
            return;
        }
        List<String> n = new ArrayList<>(), s = new ArrayList<>();
        for (LibraryScanner.Title t : need) n.add(t.name);
        for (LibraryScanner.Title t : stale) s.add(t.name);
        int total = need.size() + stale.size();
        StringBuilder m = new StringBuilder();
        if (!n.isEmpty()) m.append(n.size() == 1 ? names(n) + " needs a build." : names(n) + " need a build.");
        if (!s.isEmpty()) m.append(m.length() > 0 ? " " : "").append(names(s)).append(s.size() == 1 ? " is built, but by an earlier app version, so part of its build is made again."
                : " are built, but by an earlier app version, so part of each build is made again.");
        m.append(total == 1 ? "" : " They build one after the other.").append(" Before each one the queue waits while the phone is hot, the battery is low or a game runs.").append(left);
        new Sheet(a).setTitle(total == 1 ? "Build 1 game?" : "Build " + total + " games?").setMessage(m)
                .setPositiveButton("Build all", (d, w) -> {
                    List<LibraryScanner.Title> all = new ArrayList<>(need);
                    all.addAll(stale);
                    List<GameSheet.State> states = new ArrayList<>();
                    for (LibraryScanner.Title t : all) states.add(GameSheet.resumeState(a, t, CompanionPort.forTitle(catalog, t.titleId)));
                    int queued = startBuilds(states);   // all at once: one write of the queue, one redraw of Home (a refusal says why in its own dialog)
                    Haptics.play(anchor(), queued > 0 ? Haptics.Word.HEAVY : Haptics.Word.REJECT);
                    if (queued > 0) {
                        Toasts.makeText(a, queued == 1 ? "1 game is in the build queue." : queued + " games are in the build queue.", Toast.LENGTH_LONG).show();
                        askNotify();
                        filter = BUILDING; focusGrid = true; animateNext = true; render();
                    }
                })
                .setNegativeButton("Cancel", null).setOnDismissListener(d -> buildAllRun = null).show();
    }

    /** "A", "A and B", "A, B and C" */
    private static String names(List<String> l) {
        if (l.size() <= 1) return l.isEmpty() ? "" : l.get(0);
        return String.join(", ", l.subList(0, l.size() - 1)) + " and " + l.get(l.size() - 1);
    }

    /** The game the queue builds now gets the build card (a service that took the next game, an activity made after the app's process ended) */
    private void takeRunning() {
        int r = BuildPipeline.running();
        Build b = build;
        // paused, asked again, or waiting before it starts (heat, the battery, a game): its queue item stands for its card
        if (b != null && b.id != r && BuildPipeline.queued(b.titleId) != null) { build = null; b = null; }
        if (r == 0 || b != null && b.id == r) return;
        BuildQueue.Item it = BuildPipeline.queue(a).get(r);
        if (it == null) return;
        Build n = new Build(r, it.titleId(), it.name());
        n.reimport = it.request.replaceNup != null;
        build = n;
        BuildPipeline.attach(r, listener(r));
    }

    /** The queue changed: the build card follows the game it builds, Home and the bottom screen are drawn again */
    private void followQueue() {
        takeRunning();
        if (box != null) render();
        pushBuild();
    }

    /** Remove from queue: the game leaves it (nothing of its files changes); asks first */
    private void removeAsk(BuildQueue.Item i) {
        PUi.confirmDanger(a, "Remove from the queue?", i.name() + " leaves the build queue and is not built. Its files do not change, and Build adds it again.",
                "Remove", () -> {
                    boolean ok = BuildPipeline.remove(a, i.id);
                    Haptics.play(anchor(), ok ? Haptics.Word.CLICK : Haptics.Word.REJECT);
                    if (!ok) Toasts.makeText(a, i.name() + " is being built now.", Toast.LENGTH_LONG).show();
                });
    }

    /** A stopped item as the build card's Build: its message, code and step, as the build reported them */
    private static Build stoppedBuild(BuildQueue.Item i) {
        Build b = new Build(i.id, i.titleId(), i.name());
        b.failed = true;
        b.error = i.message;
        b.code = i.code;
        b.step = i.step.isEmpty() ? "import" : i.step;
        b.reimport = i.request.replaceNup != null;
        return b;
    }

    /**
     * Home's game box, built again. A render that would show what the box shows already is skipped (the 30 second stale check, a build's progress while
     * neither its card nor its cover shows): {@link #signature} says what a rebuild depends on. A rebuild keeps the controller's focus (by title ID for a
     * cover, by filter for a chip) and the page's scroll position; one the user caused (a filter, Find) lets its first rows enter.
     */
    private void render() {
        if (box == null) return;
        dev.peanuts.ctl.Ctl.screen();   // the control interface's status file follows the filter, Find and what builds
        if (SetupPage.needed(a)) {   // the first-run setup: its own page in place of the library (SetupPage keeps it, and builds a step again only when what it shows changed)
            Motion.clear();
            if (lazy != null) { lazy.stop(); lazy = null; }
            tiles.clear(); keyed.clear(); coverOf.clear(); gridPos.clear(); showNow = Collections.emptyList(); shown = null; lastCells = 0; hadNote = false;
            paneBox = null; chosenCell = null; gridInto = null; shelf = null; shelfCovers = Collections.emptyList(); facts = null; stage = null; keyBar = null; firstCover = null;
            stageBox(false);   // and what Home floats over its page: the name bar, the letter rail, the header's and the dock's buttons
            HomeDock.nameBar(frame(), null, null, null);
            LetterRail.show(frame(), null, 0, 0, null);
            tools(Collections.emptyList(), false);
            SetupPage.fill(a, box);
            return;
        }
        SetupPage.leave(box);
        View pc = ondeviceCard;
        List<Row> rows = rows();
        if (rows.isEmpty()) BottomScreen.idle(false);   // bottom screen: logo

        Build b = build;
        if (b != null && b.failed && b.step.equals("prepare")) pc = null;   // a build that stopped in Prepare: one card, this build's (its Retry builds again), not upstream's failed card beside it
        boolean buildCard = b != null && !(b.step.equals("prepare") && pc != null && !b.failed);   // during Prepare upstream's own card is the card
        List<BuildQueue.Item> waiting = queueWaiting(), stoppedQ = queueStopped();   // the build queue's other games (issue #348): Up next, and the ones it stopped
        int building = (pc != null ? 1 : 0) + (buildCard ? 1 : 0) + waiting.size() + stoppedQ.size();
        if (building == 0 && filter == BUILDING) filter = ALL;   // the last job finished: the filter goes away
        if (building == 0) ScreensOff.hide();   // nothing builds any more: the screens come back by themselves
        int all = rows.size(), ready = 0, toBuild = 0, noProfile = 0;
        List<Row> bl = new ArrayList<>(), rd = new ArrayList<>(), bd = new ArrayList<>(), np = new ArrayList<>();
        for (Row r : rows) {
            boolean shown = find.isEmpty() || r.name().toLowerCase(Locale.ROOT).contains(find.toLowerCase(Locale.ROOT));
            if (isBuilding(r)) { if (shown) bl.add(r); continue; }   // the other filters never show it
            switch (r.status()) {
                case READY: ready++; if (shown) rd.add(r); break;
                case BUILD: toBuild++; if (shown) bd.add(r); break;
                default: noProfile++; if (shown) np.add(r);
            }
        }
        boolean[] chipsOn = HomeFilters.chips(building, ready, toBuild, noProfile);   // no "Build needed 0", and no "All 12" beside "Ready 12"
        stateCounts = new int[] {ready, toBuild, noProfile};
        filter = HomeFilters.shown(filter, chipsOn);   // a chosen filter whose last game left it goes back to All, as Building does
        Collections.sort(bl, (x, y) -> Integer.compare(buildRank(x), buildRank(y)));   // upstream's Prepare first, like its card, then the build, the queue in its order, what stopped
        playTimes = dev.peanuts.launch.PlayTime.all(a);   // once per render: Sort by play time and the bottom screen's card of a focused cover
        noteAdded(rows);
        String sort = PeanutsPrefs.librarySort(a);
        Comparator<Row> order = LibrarySort.order(sort, Row::name, Row::used, this::added, this::playMs);
        List<Row> allRows = LibrarySort.all(bl, rd, bd, np, order, PeanutsPrefs.librarySortGrouped(a));   // sorts rd, bd and np too
        List<Row> show = new ArrayList<>();   // the cover grid: one grid, the filters are the sections (the Building filter shows the full cards instead)
        switch (filter) {
            case BUILDING: break;
            case READY: show.addAll(rd); break;
            case BUILD: show.addAll(bd); break;
            case NO_PROFILE: show.addAll(np); break;
            default: show.addAll(allRows);
        }
        int hidden = hiddenGameCount();
        view = HomeViews.of(PeanutsPrefs.homeView(a));
        dual = BottomScreen.twoScreens(a);
        split = HomeViews.split(view, dual, docked(), widthDp(), heightDp()) && filter != BUILDING;
        int cols = HomeViews.shelf(view) ? Math.max(1, show.size()) : HomeViews.columns(view, split ? gridDp() : widthDp(), PeanutsPrefs.homeZoom(a, HomeViews.KEYS[view]));   // a pinch's change kept per view   // the bottom screen slides the way the D-pad went: a strip is one row
        gridPos.clear();
        for (int i = 0; i < show.size(); i++) gridPos.put(show.get(i).id(), i);
        showNow = filter == BUILDING ? Collections.emptyList() : new ArrayList<>(show);
        gridCols = Math.max(1, cols);
        if (!rows.isEmpty() && filter != BUILDING) BottomScreen.only(gridPos.keySet());

        // nothing visible changed: the views stay, with their focus, their scroll position and whatever is animating
        String sig = signature(show, pc, b, buildCard, building, all, ready, toBuild, noProfile, hidden, cols) + queueSignature();
        boolean user = animateNext;
        animateNext = false;
        if (sig != null && sig.equals(shown) && box.getChildCount() > 0) {
            if (b != null) updateBuildCard(b, false);
            focusGrid = false;
            return;
        }

        // what the rebuild keeps: the focused view's key (upstream's refresh has emptied the box already: then the one that lost the focus by that), the scroll position
        String keep = restoreKey;
        View focused = box.findFocus();
        if (focused != null) for (Map.Entry<String, View> e : keyed.entrySet()) if (e.getValue() == focused) keep = e.getKey();
        android.widget.ScrollView page = null;
        for (android.view.ViewParent p = box.getParent(); p != null && page == null; p = p.getParent()) if (p instanceof android.widget.ScrollView) page = (android.widget.ScrollView) p;
        int scrollY = page == null ? 0 : page.getScrollY();

        Motion.clear();
        box.removeAllViews();
        tiles.clear(); keyed.clear(); coverOf.clear(); paneBox = null; chosenCell = null; gridInto = null;
        if (lazy != null) { lazy.stop(); lazy = null; }
        lostKey = null; restoreKey = null;   // the removal above is not a focus lost to restore at the next rebuild
        buildStatus = null; buildBody = null; buildPct = null; buildBar = null; buildGoOn = null; coverPill = null; coverMark = null; coverWords = null; factsBuild = null;
        firstCover = null;
        shelf = null; shelfCovers = Collections.emptyList(); facts = null; stage = null; keyBar = null;
        stageBox(false);   // shelf() takes the window's height for Row and Carousel again
        HomeDock.nameBar(frame(), null, null, null);
        if (ondeviceCard != null && ondeviceCard.getParent() instanceof ViewGroup) ((ViewGroup) ondeviceCard.getParent()).removeView(ondeviceCard);
        shown = sig;

        // the library's buttons (the header's, or the dock's on a phone upright) and the tabs
        boolean any = !rows.isEmpty();
        tools(rows, any);
        LinearLayout chipRow = PUi.row(a);
        if (chipsOn[ALL]) chip(chipRow, "All " + all, ALL);
        if (building > 0) {
            SpannableString s = new SpannableString("Building " + building);
            if (filter != BUILDING) s.setSpan(new ForegroundColorSpan(PUi.col(a, R.color.pn_primary)), 9, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);   // the count in banana: something runs
            chip(chipRow, s, BUILDING);
        }
        if (chipsOn[READY]) chip(chipRow, "Ready " + ready, READY);
        if (chipsOn[BUILD]) chip(chipRow, "Build needed " + toBuild, BUILD);
        if (chipsOn[NO_PROFILE]) chip(chipRow, a.getString(R.string.not_supported_yet) + " " + noProfile, NO_PROFILE);
        if (hidden > 0) {
            // Found in review: lets the player see and remove a confirmed-missing (or currently unreachable) game themselves, through upstream's
            // own "Game file gone → Remove" dialog, instead of this code ever deleting the record on its own
            Button hideB = PUi.button(a, PUi.joined(hidden + " hidden", showHidden ? "Hide" : "Show"),
                    PUi.Kind.QUIET, v -> { Haptics.play(v, Haptics.Word.CLICK); showHidden = !showHidden; render(); });
            hideB.setOnKeyListener(shoulders);
            focusRing(hideB, Color.TRANSPARENT);
            track(hideB, "hidden", null);
            LinearLayout.LayoutParams hlp = PUi.wrap();
            hlp.gravity = Gravity.CENTER_VERTICAL;
            if (chipRow.getChildCount() > 0) hlp.leftMargin = PUi.dp(a, 8);
            chipRow.addView(hideB, hlp);
        }
        if (chipRow.getChildCount() == 0) { HomeDock dk = HomeDock.of(frame()); if (dk != null) dk.pinTabs(null, null); }
        Row last = filter == ALL && find.isEmpty() ? lastPlayed(rows) : null;   // Continue: the game played last
        View goOn = last != null && !docked() ? continuePill(last) : null;
        if (goOn != null && chipRow.getChildCount() == 0) {   // no tabs: Continue alone, at the end of their line
            LinearLayout line = PUi.row(a);
            line.addView(PUi.spacer(a));
            line.addView(goOn, PUi.wrap());
            PUi.add(box, accessNeeded ? underAccess(line, 0) : line, 0);
        }
        if (accessNeeded && goOn == null && chipRow.getChildCount() == 0) PUi.add(box, accessRow(), 0);   // no line to cover: the row is the first line
        if (chipRow.getChildCount() > 0) {   // no tabs when one state has every game: the games move up
            HorizontalScrollView chips = new HorizontalScrollView(a);
            chips.setHorizontalScrollBarEnabled(false);
            chips.setOverScrollMode(View.OVER_SCROLL_NEVER);
            chips.setClipToPadding(false);
            chips.addView(chipRow, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams clp = PUi.fill();
            clp.leftMargin = -PUi.dp(a, 4);   // the first tab's words line up with the covers
            if (goOn == null) PUi.add(box, accessNeeded ? underAccess(chips, PUi.dp(a, 4)) : chips, 0, clp);
            else {   // a wide screen: Continue at the end of the tabs' line, where it takes no room from the games
                LinearLayout line = PUi.row(a);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.addView(chips, PUi.weight());
                LinearLayout.LayoutParams gl = PUi.wrap();
                gl.leftMargin = PUi.dp(a, 12);
                line.addView(goOn, gl);
                PUi.add(box, accessNeeded ? underAccess(line, PUi.dp(a, 4)) : line, 0, clp);
            }
            HomeDock dk = HomeDock.of(frame());
            if (dk != null && dk.getVisibility() == View.VISIBLE) dk.pinTabs(chips, pinnedTabs(all, building, ready, toBuild, noProfile, chipsOn));   // a phone upright: the tabs stay at the top
            View on = keyed.get("chip:" + filter);
            if (on != null) chips.post(() -> { if (on.getRight() > chips.getWidth() + chips.getScrollX() || on.getLeft() < chips.getScrollX()) chips.smoothScrollTo(Math.max(0, on.getLeft() - PUi.dp(a, 16)), 0); });   // large type: the chosen tab stays in sight
        }
        TextView note = null;   // the scan's line, or the empty library's: it fades in when the last rebuild did not have it
        if (scanning) {
            int n = PeanutsPrefs.roots(a).size();
            note = PUi.add(box, PUi.small(a, "Looking in " + n + (n == 1 ? " folder…" : " folders…")), 8);
        } else if (rows.isEmpty() && pc == null) {
            List<String> dirs = PeanutsPrefs.gameDirs(a);
            note = PUi.add(box, PUi.small(a, (dirs.size() == 1 ? "No games found in " + dirs.get(0) + ". Put NSP, NSZ, XCI, XCZ, .nup files or dump folders there"
                    : "No games found in your " + dirs.size() + " game folders. Put NSP, NSZ, XCI, XCZ, .nup files or dump folders in one of them") + ", then Rescan (Settings › Library)."), 8);
        }
        if (note != null && !hadNote) Motion.fadeIn(note);
        hadNote = note != null;
        if (last != null && docked() && !HomeViews.shelf(view) && filter != BUILDING) PUi.add(box, continueCard(last), 6);   // a phone upright: a card over the games
        PUi.add(box, PcBar.bar(a), 0);   // what the PC does for this device, while it is connected (a card on the second screen instead)
        int firstRow = box.getChildCount();   // the grid's first row in the box (Motion.enterRows)

        // the Building filter: the full cards, two per row
        if (filter == BUILDING) {
            List<View> full = new ArrayList<>();
            if (pc != null) full.add(pc);
            if (buildCard) full.add(buildCard(b));
            if (!full.isEmpty()) grid(full, fullColumns(), PUi.GAP, PUi.GAP);
            if (!buildCard) {   // upstream's own Prepare card stands for the build while it makes the shaders: Builds is a button of its own
                LinearLayout open = PUi.row(a);
                open.setGravity(Gravity.CENTER_VERTICAL);
                Button ob = PUi.button(a, "Open Builds", PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> BuildsPage.open(a, b != null ? b.titleId : null)));
                ob.setOnKeyListener(shoulders);
                track(ob, "open_builds", null);
                open.addView(ob, PUi.wrap());
                TextView ol = PUi.small(a, "Each step, the queue and what stopped.");
                ol.setPadding(PUi.dp(a, 12), 0, 0, 0);
                open.addView(ol, PUi.weight());
                PUi.add(box, open, 12);
            }
            int bcols = HomeViews.columns(HomeViews.GRID, widthDp(), PeanutsPrefs.homeZoom(a, HomeViews.KEYS[HomeViews.GRID]));   // Grid's columns in every view: the others have none, or smaller covers without names
            int bcell = (gridDp() - 40 - PUi.GAP * (bcols - 1)) / bcols;
            List<View> bcells = new ArrayList<>();
            for (Row r : bl) bcells.add(coverCell(r, bcell, true));   // the ones that wait and stopped too: a tap opens Builds on them
            if (!bcells.isEmpty()) grid(bcells, bcols, 16, PUi.GAP);
            dockRoom(any);
            afterRender(chipRow, keep, page, scrollY, user, firstRow);
            return;
        }

        if (show.isEmpty() && !find.isEmpty()) noHit();   // Find matched nothing: a sentence and Clear, not an empty page
        else if (HomeViews.shelf(view)) shelf(show);
        else if (view == HomeViews.COMPACT) {
            splitStart();
            lazyGrid(show.size(), cols, 10, PUi.GAP, 48, i -> compactCell(show.get(i)));
            splitEnd(show);
        } else {
            boolean named = view != HomeViews.COVERS;   // Covers: many small covers without names (the bottom screen, a long press or the name bar names them)
            int gap = named ? PUi.GAP : 10;
            int cell = (gridDp() - 40 - gap * (cols - 1)) / cols;   // Banana's 20 dp gutters
            splitStart();
            lazyGrid(show.size(), cols, named ? 16 : gap, gap, cell, i -> coverCell(show.get(i), cell, named));
            splitEnd(show);
        }
        PUi.add(box, PcBar.shelf(a), PUi.SECTION_GAP);   // the games the PC can bring, while it is connected
        dockRoom(any);
        // the letter rail: a long list sorted by name, in the views that scroll; ZL and ZR jump by letter with a controller in every view
        boolean rail = !HomeViews.shelf(view) && LibrarySort.AZ.equals(sort) && show.size() >= RAIL_FROM && find.isEmpty()
                && (filter != ALL || !PeanutsPrefs.librarySortGrouped(a));   // All grouped by state is three A-Z runs: no rail can read in that order
        FrameLayout fr = frame();
        LinkedHashMap<String, Integer> letters = rail ? HomeOrder.letters(rowNames(show)) : null;
        if (fr != null) fr.post(() -> LetterRail.show(fr, letters, PUi.dp(a, docked() ? 150 : 130), PUi.dp(a, docked() ? 110 : 24), (letter, i) -> goTo(i, false)));
        boolean first = lastCells == 0 && !show.isEmpty();   // the games show after an empty library (the first scan ended): they enter as after a filter change
        lastCells = show.size();
        afterRender(chipRow, keep, page, scrollY, user || first, firstRow);
    }

    /**
     * What a rebuild depends on, as one string: the filter, Find, the counts on the chips, the scan's and the empty library's lines, the build (its percent
     * apart: {@link #updateBuildCard} writes that into the views that are there), upstream's progress card, and every cover showing in its order with its
     * name, state and companion badge. {@link #gen} stands for the lists themselves: the covers' taps hold the list entries they were built from, so a new
     * list of games (every fill) or of scanned titles is always built again.
     */
    private String signature(List<Row> show, View pc, Build b, boolean buildCard, int building, int all, int ready, int toBuild, int noProfile, int hidden, int cols) {
        StringBuilder s = new StringBuilder(64 + show.size() * 48);
        s.append(gen).append('|').append(filter).append('|').append(find).append('|').append(showHidden).append('|').append(hidden).append('|').append(cols).append('|').append(widthDp())
                .append('|').append(view).append(dual).append(docked()).append(a.getResources().getConfiguration().screenHeightDp)
                .append('|').append(PeanutsPrefs.librarySort(a)).append(PeanutsPrefs.librarySortGrouped(a))
                .append('|').append(Pads.connected(a)).append(Pads.style(a))
                .append('|').append(all).append(',').append(ready).append(',').append(toBuild).append(',').append(noProfile).append(',').append(building)
                .append('|').append(scanning ? PeanutsPrefs.roots(a).size() : -1).append('|').append(PeanutsPrefs.gameDirs(a))
                .append('|').append(pc == null ? 0 : System.identityHashCode(pc)).append('|').append(buildCard)
                .append('|').append(dev.peanuts.build.Kits.unsignedState(a));   // the covers' Unsigned kit mark (a pack's own record changes only with a build, which draws again)
        if (b != null) s.append('|').append(b.id).append(',').append(b.step).append(',').append(b.failed).append(',').append(b.code).append(',').append(b.error.hashCode());
        for (Row r : show) {
            dev.peanuts.launch.PlayLedger.Entry pe = play(r.id());
            s.append('\n').append(r.id()).append('\t').append(r.name()).append('\t').append(r.status()).append('\t').append(isBuilding(r) ? 1 : 0)
                    .append(r.game != null && shows.test(r.game) ? 1 : 0).append(companionInstalled(r) ? 1 : 0)
                    .append(r.title == null ? "-" : String.valueOf(r.title.versionState)).append(isNew(r) ? 'N' : '-')
                    .append(':').append(r.used()).append(':').append(pe == null ? 0L : pe.ms);
        }
        return s.toString();
    }

    /** A controller came, went or changed: drawn again when the key bar or its glyphs differ (the signature holds them) */
    private static final Runnable PADS = () -> { Library l = current; if (l != null && !l.a.isFinishing()) l.render(); };

    private static int gen;   // counts the lists a signature stands for: bumped by every fill (upstream's games) and every scan's result (the titles)

    /**
     * After a rebuild: the focus goes back where it was (a shoulder-button filter change puts it on the first cover instead), silently and with no focus
     * animation; without a focus to put back the page keeps its scroll position (the removal moved the focus, and the page with it, to the page's first
     * view); and the first rows enter when the user caused the rebuild.
     */
    private void afterRender(LinearLayout chipRow, String keep, android.widget.ScrollView page, int scrollY, boolean enter, int firstRow) {
        if (keep != null && keep.startsWith("cover:")) showCover(keep.substring(6));
        boolean placed = focusGrid;
        focusAfterRender(chipRow);
        View v = placed || keep == null ? null : keyed.get(keep);
        if (v == null && !placed && keep != null && keep.startsWith("cover:") && keyed.containsKey("shelf")) v = keyed.get("shelf");   // a strip has one focusable
        if (v == null && !placed && keep != null && keep.startsWith("chip:")) v = keyed.containsKey("chip:" + filter) ? keyed.get("chip:" + filter) : firstCover;   // its chip went with its last game: the chosen chip, else the first game
        if (v != null && !box.isInTouchMode()) {
            Haptics.quiet(200);
            restoring = true;
            placed = v.requestFocus();   // before the layout: the page then scrolls only as far as showing it needs, which is not at all when it did not move
            restoring = false;
        }
        if (!placed && !enter && page != null && scrollY > 0) {
            android.widget.ScrollView sv = page;
            android.view.ViewTreeObserver vto = sv.getViewTreeObserver();   // removed from the observer it was added to, also when the page was built anew before the layout
            vto.addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() {
                    if (vto.isAlive()) vto.removeOnGlobalLayoutListener(this);
                    if (sv.getScrollY() != scrollY) sv.scrollTo(0, scrollY);
                }
            });
        }
        if (enter) Motion.enterRows(box, firstRow);
    }

    /** After a shoulder-button filter change the first cover (else the chosen chip) takes the focus, so the controller stays in the grid */
    private void focusAfterRender(LinearLayout chipRow) {
        if (!focusGrid) return;
        focusGrid = false;
        View f = firstCover;
        if (f == null) for (int i = 0; i < chipRow.getChildCount(); i++) if (chipRow.getChildAt(i).isSelected()) f = chipRow.getChildAt(i);
        if (f == null && chipRow.getChildCount() > 0) f = chipRow.getChildAt(0);
        if (f != null) {
            Haptics.quiet(200);
            restoring = true;
            f.requestFocus();
            restoring = false;
        }
    }

    /**
     * One of the library's own focusable views under a key that outlives a rebuild. A view that loses the focus and is removed in the same moment lost it
     * to the removal (upstream's refresh empties the box before {@link #fill}): the next rebuild puts the focus on the view with that key. tile: a cover's
     * tile, whose focus and press animations end with the view.
     */
    private void track(View v, String key, View tile) {
        keyed.put(key, v);
        if (tile == null) v.setOnFocusChangeListener((x, f) -> noteFocus(key, f));   // a cover's own listener calls noteFocus
        v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View x) {}
            @Override public void onViewDetachedFromWindow(View x) {
                if (key.equals(lostKey) && android.os.SystemClock.uptimeMillis() - lostAt < 50) restoreKey = key;
                if (tile != null) tile.animate().cancel();
            }
        });
    }

    private void noteFocus(String key, boolean gained) {
        if (gained) { lostKey = null; restoreKey = null; }
        else { lostKey = key; lostAt = android.os.SystemClock.uptimeMillis(); }
    }

    /** The tabs again, for the top of a phone's page while it scrolls (HomeDock.pinTabs): a finger's, the controller has L and R */
    private View pinnedTabs(int all, int building, int ready, int toBuild, int noProfile, boolean[] chipsOn) {
        LinearLayout row = PUi.row(a);
        int[] which = {ALL, BUILDING, READY, BUILD, NO_PROFILE};
        CharSequence[] words = {"All " + all, "Building " + building, "Ready " + ready, "Build needed " + toBuild, a.getString(R.string.not_supported_yet) + " " + noProfile};
        for (int i = 0; i < which.length; i++) {
            boolean shows = which[i] == BUILDING ? building > 0 : chipsOn[which[i]];
            if (!shows) continue;
            int f = which[i];
            View t = tab(words[i], f);
            t.setFocusable(false);
            t.setOnClickListener(v -> {
                if (filter == f) return;
                Haptics.play(v, Haptics.Word.CLICK);
                filter = f; animateNext = true;
                android.widget.ScrollView s = page();
                if (s != null) s.scrollTo(0, 0);   // the tab's games from their start
                render();
            });
            LinearLayout.LayoutParams lp = PUi.wrap();
            if (row.getChildCount() > 0) lp.leftMargin = PUi.dp(a, 14);
            row.addView(t, lp);
        }
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hs.addView(row);
        return hs;
    }


    /** New: the library saw it less than two weeks ago and it was never started (HomeOrder.isNew); the cover says so until its first start */
    private boolean isNew(Row r) { return !isBuilding(r) && r.status() != NO_PROFILE && HomeOrder.isNew(added(r), r.used(), System.currentTimeMillis()); }


    /** The ready game played last (upstream's Game.used), null when none was played */
    private Row lastPlayed(List<Row> rows) {
        Row best = null;
        for (Row r : rows) if (r.game != null && r.used() > 0 && r.status() == READY && !isBuilding(r) && (best == null || r.used() > best.used())) best = r;
        return best;
    }

    /** Continue on a wide screen: a slim pill at the end of the tabs' line with the game's small cover and name; A or a tap plays it */
    private View continuePill(Row r) {
        LinearLayout p = PUi.row(a);
        p.setGravity(Gravity.CENTER_VERTICAL);
        int pad = PUi.dp(a, 6);
        p.setPadding(pad, pad, PUi.dp(a, 14), pad);
        TextView tile = PUi.tile(a, r.name(), 30);
        Bitmap bm = icons.get(r.id());
        if (bm != null) PUi.tileIcon(tile, bm);
        p.addView(tile, new LinearLayout.LayoutParams(PUi.dp(a, 30), PUi.dp(a, 30)));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(PUi.text(a, "Continue", 11, R.color.pn_accent, 800));
        TextView n = PUi.text(a, r.name(), 14, R.color.pn_text, 700);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setMaxWidth(PUi.dp(a, Math.max(220, widthDp() * 2 / 5)));   // a game's whole name where the tabs leave room (220 dp cut the Thor's short)
        words.addView(n);
        LinearLayout.LayoutParams wl = PUi.wrap();
        wl.leftMargin = PUi.dp(a, 10);
        p.addView(words, wl);
        p.setBackground(ThemeParts.pressable(a, ThemeParts.Part.PILL, PUi.col(a, R.color.pn_tint), PUi.dp(a, 21), 0, 0));   // the theme's pill, as Home's bar
        focusRing(p, PUi.col(a, R.color.pn_tint));
        p.setFocusable(true);
        p.setClickable(true);
        p.setContentDescription("Continue " + r.name());
        p.setOnClickListener(v -> { Haptics.play(v, Haptics.Word.HEAVY); Motion.press(tile); play(r); });
        p.setOnKeyListener(shoulders);
        track(p, "continue", null);
        return p;
    }

    /** Home's "Allow file access" (accessNeeded): one line no taller than the tabs it covers, the whole row Allow; the lock, the words (on a wide screen
     *  what the access is for too) and a small Allow at the end */
    private View accessRow() {
        LinearLayout c = PUi.row(a);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setPadding(PUi.dp(a, 14), PUi.dp(a, 4), PUi.dp(a, 6), PUi.dp(a, 4));
        c.setBackground(PUi.ripple(a, PUi.round(PUi.col(a, R.color.pn_warn_tint), PUi.dp(a, 20), 0, 0)));
        c.setFocusable(true);
        c.setOnClickListener(Haptics.on(Haptics.Word.TICK, v -> LibrarySettings.openAccessSettings(a)));
        c.setContentDescription("Allow file access: dump folders need it, .nup files do not. Opens Android's settings");
        focusRing(c, PUi.col(a, R.color.pn_warn_tint));
        track(c, "access", null);
        Drawable icon = Icons.get(a, "lock", Icons.Ink.NORMAL);   // null in a build without the Peanuts icons
        if (icon != null) {
            ImageView lock = new ImageView(a);
            lock.setImageDrawable(icon);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(PUi.dp(a, 22), PUi.dp(a, 22));
            ll.setMarginEnd(PUi.dp(a, 10));
            c.addView(lock, ll);
        }
        TextView title = PUi.text(a, "Allow file access", 15, R.color.pn_text, 800);
        title.setSingleLine(true);
        c.addView(title, PUi.wrap());
        if (widthDp() >= 600) {   // a phone upright has room for the words alone
            TextView why = PUi.text(a, "Dump folders need it, .nup files do not.", 13, R.color.pn_text_2, 500);
            why.setSingleLine(true);
            why.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams wl = PUi.weight();
            wl.setMarginStart(PUi.dp(a, 12));
            c.addView(why, wl);
        } else c.addView(PUi.spacer(a));
        TextView allow = PUi.text(a, "Allow", 14, R.color.pn_on_primary, 800);
        allow.setBackground(PUi.round(PUi.col(a, R.color.pn_primary), PUi.dp(a, 999), 0, 0));
        allow.setPadding(PUi.dp(a, 16), PUi.dp(a, 6), PUi.dp(a, 16), PUi.dp(a, 6));
        LinearLayout.LayoutParams al = PUi.wrap();
        al.setMarginStart(PUi.dp(a, 10));
        c.addView(allow, al);
        return c;
    }

    /** The tabs' line with accessRow over it, in its place: the line keeps its height (invisible: no taps, focus or TalkBack under the row), so the games
     *  below do not move; on a wide screen the row covers Continue too. inset: the line's own shift left, which the row does not take */
    private View underAccess(View line, int inset) {
        line.setVisibility(View.INVISIBLE);
        FrameLayout f = new FrameLayout(a);
        f.addView(line, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams rl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        rl.leftMargin = inset;
        f.addView(accessRow(), rl);
        return f;
    }

    /** Continue on a phone held upright: a card over the games with the cover, the name, the play time, and Play */
    private View continueCard(Row r) {
        LinearLayout c = PUi.row(a);
        c.setGravity(Gravity.CENTER_VERTICAL);
        int pad = PUi.dp(a, 12);
        c.setPadding(pad, pad, pad, pad);
        c.setBackground(PUi.round(PUi.col(a, R.color.pn_tint), PUi.dp(a, 20), 0, 0));
        TextView tile = PUi.tile(a, r.name(), 64);
        Bitmap bm = icons.get(r.id());
        if (bm != null) PUi.tileIcon(tile, bm);
        c.addView(tile, new LinearLayout.LayoutParams(PUi.dp(a, 64), PUi.dp(a, 64)));
        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(PUi.text(a, "Continue", 12, R.color.pn_accent, 800));
        TextView n = PUi.text(a, r.name(), 17, R.color.pn_text, 800);
        n.setMaxLines(2);
        n.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(n);
        dev.peanuts.launch.PlayLedger.Entry e = play(r.id());
        if (e != null) words.addView(PUi.text(a, HomeViews.playLine(e.ms, e.lastRun)[0] + " played", 13, R.color.pn_text_2, 500));
        LinearLayout.LayoutParams wl = PUi.weight();
        wl.leftMargin = PUi.dp(a, 12);
        wl.rightMargin = PUi.dp(a, 8);
        c.addView(words, wl);
        Button go = PUi.button(a, "Play", PUi.Kind.PRIMARY, v -> { Haptics.play(v, Haptics.Word.HEAVY); Motion.press(tile); play(r); });
        go.setCompoundDrawablesRelativeWithIntrinsicBounds(PUi.icon(a, R.drawable.ic_play, R.color.pn_on_primary), null, null, null);
        go.setCompoundDrawablePadding(PUi.dp(a, 6));
        c.addView(go, PUi.wrap());
        track(go, "continue", null);
        return c;
    }

    /** A cover's words for TalkBack with its place in the list, as the strip says it: "…, Grid, 3 of 12" */
    private String placed(Cover k) {
        Integer at = gridPos.get(k.r.id());
        return at == null || showNow.isEmpty() ? k.description() : k.description() + ", " + HomeViews.NAMES[view] + ", " + (at + 1) + " of " + showNow.size();
    }



    /** A tab's look: its words (the accent and bold when chosen) over a short bar in the accent, as a game's page's tabs */
    private LinearLayout tab(CharSequence label, int which) {
        boolean on = filter == which;
        LinearLayout tab = new LinearLayout(a);
        tab.setOrientation(LinearLayout.VERTICAL);
        TextView t = PUi.text(a, label, 16, on ? R.color.pn_accent : R.color.pn_text_2, on ? 700 : 600);
        t.setSingleLine(true);
        t.setPadding(PUi.dp(a, 6), PUi.dp(a, 10), PUi.dp(a, 6), PUi.dp(a, 6));
        tab.addView(t);
        View bar = new View(a);
        bar.setBackground(PUi.round(PUi.col(a, R.color.pn_accent), PUi.dp(a, 2), 0, 0));
        bar.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PUi.dp(a, 3));
        bl.leftMargin = bl.rightMargin = PUi.dp(a, 6);
        bl.bottomMargin = PUi.dp(a, 6);
        tab.addView(bar, bl);
        tab.setBackground(PUi.ripple(a, PUi.round(Color.TRANSPARENT, PUi.dp(a, 12), 0, 0)));
        tab.setClickable(true);
        tab.setSelected(on);
        tab.setContentDescription(label + (on ? ", tab, selected" : ", tab"));
        return tab;
    }

    /** A tab: its words (the accent and bold when chosen) over a short bar in the accent, as a game's page's tabs; L and R step through them */


    private void chip(LinearLayout row, CharSequence label, int which) {
        LinearLayout tab = tab(label, which);
        tab.setFocusable(true);
        tab.setOnClickListener(v -> { if (filter == which) return; Haptics.play(v, Haptics.Word.CLICK); filter = which; animateNext = true; render(); });
        tab.setOnKeyListener(shoulders);
        focusRing(tab, Color.TRANSPARENT);
        track(tab, "chip:" + which, null);
        LinearLayout.LayoutParams lp = PUi.wrap();
        if (row.getChildCount() > 0) lp.leftMargin = PUi.dp(a, 14);
        row.addView(tab, lp);
    }

    /** The covers' focus ring on a filter-row button, at its edge; a filled button's fill steps inside it */
    private void focusRing(View v, int fill) {
        int r = PUi.dp(a, 14), w = PUi.dp(a, 3), gap = PUi.dp(a, 2);
        LayerDrawable focused = new LayerDrawable(new Drawable[] {PUi.round(Color.TRANSPARENT, r, PUi.col(a, R.color.pn_primary), w),
                PUi.round(fill, r - w - gap, 0, 0)});
        focused.setLayerInset(1, w + gap, w + gap, w + gap, w + gap);   // layer insets, not an InsetDrawable: those would become the button's padding
        StateListDrawable s = new StateListDrawable();
        if (!ThemeParts.glides(a)) s.addState(new int[] {android.R.attr.state_focused}, focused);
        else s.addState(new int[] {android.R.attr.state_focused}, v.getBackground());
        s.addState(new int[] {android.R.attr.state_activated}, focused);   // split: the pane's game (chips are never activated)
        s.addState(new int[0], v.getBackground());
        v.setBackground(s);
    }

    /** A key on any of the library's own focusable views (covers, chips, Find): the D-pad's focus haptic first (it never takes the key), then L/R
     *  shoulder: the previous/next filter chip; ZL/ZR: the previous/next letter (sorted by name), else a screenful of games back or on */
    private final View.OnKeyListener shoulders = (v, code, ev) -> {
        Haptics.focusKey(v, ev);
        if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (code == KeyEvent.KEYCODE_BUTTON_L2) { jumpLetter(v, -1, ev.getRepeatCount() > 0); return true; }   // held: on letter by letter
        if (code == KeyEvent.KEYCODE_BUTTON_R2) { jumpLetter(v, 1, ev.getRepeatCount() > 0); return true; }
        if (ev.getRepeatCount() != 0) return false;
        if (code == KeyEvent.KEYCODE_BUTTON_L1) { stepFilter(v, -1); return true; }
        if (code == KeyEvent.KEYCODE_BUTTON_R1) { stepFilter(v, 1); return true; }
        return false;
    };

    /** The letter rail shows from this many games on (a shorter list is in sight with a swipe or two) */
    private static final int RAIL_FROM = 24;

    private static List<String> rowNames(List<Row> rows) {
        List<String> out = new ArrayList<>(rows.size());
        for (Row r : rows) out.add(r.name());
        return out;
    }

    /**
     * ZL/ZR: sorted by name, the first game of the previous/next letter (HomeOrder.jump), its letter shown large for a moment; in another order a screenful
     * of games back or on. At the end of the list: the edge's haptic
     */
    private void jumpLetter(View v, int d, boolean held) {
        List<Row> list = showNow;
        if (list.isEmpty()) return;
        Integer at = chosenId == null ? null : gridPos.get(chosenId);
        int from = at == null ? 0 : at, n = list.size();
        boolean az = LibrarySort.AZ.equals(PeanutsPrefs.librarySort(a));
        int to;
        if (at == null && d > 0) to = 0;
        else if (az) to = HomeOrder.jump(rowNames(list), from, d);
        else {
            int page = HomeViews.shelf(view) ? 5 : Math.max(1, gridCols) * 3;
            to = Math.max(0, Math.min(n - 1, from + d * page));
            if (to == from) to = -1;
        }
        if (to < 0) { if (!held) Haptics.play(v, Haptics.Word.EDGE); return; }
        Haptics.play(v, Haptics.Word.TICK);
        if (az) LetterRail.bubble(frame(), HomeOrder.letter(list.get(to).name()));
        goTo(to, true);
    }

    /** The game at index i of the list showing: the strip chooses it, a grid's cover takes the focus (a controller) or the page scrolls to it (touch) */
    private void goTo(int i, boolean focus) {
        if (i < 0 || i >= showNow.size()) return;
        Row r = showNow.get(i);
        chosenId = r.id();
        if (shelf != null) { shelf.choose(i, true, true); return; }
        showCover(r.id());
        View c = keyed.get("cover:" + r.id());
        if (c == null) return;
        if (focus && !box.isInTouchMode()) { Haptics.quiet(200); c.requestFocus(); return; }
        android.widget.ScrollView pg = page();
        if (pg == null || pg.getChildCount() == 0) return;
        android.graphics.Rect rect = new android.graphics.Rect();
        c.getDrawingRect(rect);
        pg.offsetDescendantRectToMyCoords(c, rect);
        int y = Math.max(0, rect.top - PUi.dp(a, docked() ? 150 : 120));
        if (Motion.on()) pg.smoothScrollTo(0, y); else pg.scrollTo(0, y);
    }

    /** L/R: the previous/next chip there is; with no other chip nothing happens, not even the click */
    private void stepFilter(View v, int d) {
        Build b = build;
        boolean pcShows = ondeviceCard != null && !(b != null && b.failed && b.step.equals("prepare"));   // as render(): a build stopped in Prepare shows its own card only
        boolean buildCard = b != null && !(b.step.equals("prepare") && pcShows && !b.failed);
        boolean hasBuilding = pcShows || buildCard || !queueWaiting().isEmpty() || !queueStopped().isEmpty();
        int next = HomeFilters.step(filter, HomeFilters.chips(hasBuilding ? 1 : 0, stateCounts[0], stateCounts[1], stateCounts[2]), d);
        if (next == filter) return;
        Haptics.play(v, Haptics.Word.CLICK);
        filter = next;
        focusGrid = true;
        animateNext = true;
        render();
    }

    // ---- Sort ----

    /** When each game came into the library (LibrarySort.firstSeen, kept in PeanutsPrefs), by title ID: read again once per list (gen) for Recently added */
    private final Map<String, Long> addedAt = new HashMap<>();
    private int addedGen = -1;

    /** Reads every game's first-seen time and keeps one for each game the library has not seen before (its file's time, else now) */
    private void noteAdded(List<Row> rows) {
        if (addedGen == gen) return;
        addedGen = gen;
        addedAt.clear();
        Map<String, Long> fresh = new HashMap<>();
        long now = System.currentTimeMillis();
        for (Row r : rows) {
            long t = PeanutsPrefs.firstSeen(a, r.id());
            if (t <= 0) {
                File f = r.title != null ? (r.title.launch != null ? r.title.launch : r.title.base != null ? r.title.base.file : null)
                        : r.entry != null && !r.entry.gameDir.isEmpty() ? new File(r.entry.gameDir) : null;
                t = LibrarySort.firstSeen(f == null ? 0 : f.lastModified(), now);
                fresh.put(r.id(), t);
            }
            addedAt.put(r.id(), t);
        }
        if (!fresh.isEmpty()) PeanutsPrefs.firstSeen(a, fresh);
    }

    private long added(Row r) { Long t = addedAt.get(r.id()); return t == null ? 0 : t; }

    private long playMs(Row r) {
        dev.peanuts.launch.PlayLedger.Entry e = playTimes.get(r.id().toUpperCase(Locale.ROOT));
        return e == null ? 0 : e.ms;
    }

    private void sortDialog() {
        String cur = PeanutsPrefs.librarySort(a);
        Sheet.Body wrap = new Sheet.Body(a);
        android.widget.RadioGroup g = new android.widget.RadioGroup(a);
        for (int i = 0; i < LibrarySort.MODES.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(a);
            rb.setId(View.generateViewId());
            rb.setText(LibrarySort.HINTS[i] == null ? LibrarySort.LABELS[i] : PUi.joined(LibrarySort.LABELS[i], LibrarySort.HINTS[i]));
            rb.setMinHeight(PUi.dp(a, 48));
            rb.setTag(LibrarySort.MODES[i]);
            g.addView(rb);
            if (i == LibrarySort.index(cur)) rb.setChecked(true);
        }
        wrap.group(g);
        android.widget.Switch apart = new android.widget.Switch(a);
        apart.setText("Keep Ready, Build needed and Not supported yet apart");
        apart.setChecked(PeanutsPrefs.librarySortGrouped(a));
        apart.setMinHeight(PUi.dp(a, 48));
        wrap.group(apart);
        g.setOnCheckedChangeListener((x, id) -> {
            View v = g.findViewById(id);
            if (v == null) return;
            Haptics.play(v, Haptics.Word.CLICK);
            PeanutsPrefs.librarySort(a, (String) v.getTag());
            animateNext = true; render();
        });
        apart.setOnCheckedChangeListener((x, on) -> { Haptics.play(x, Haptics.Word.CLICK); PeanutsPrefs.librarySortGrouped(a, on); animateNext = true; render(); });
        PUi.sheet(a, "Sort", wrap).setPositiveButton("Done", null).show();
    }

    private void findDialog() {
        EditText e = new EditText(a);
        e.setHint("A game's name");
        e.setText(find);
        e.setSingleLine(true);
        e.setSelection(find.length());
        Sheet.Body wrap = new Sheet.Body(a);
        wrap.group(e);
        AlertDialog d = PUi.sheet(a, "Find", wrap).setPositiveButton("Find", (x, w) -> { find = e.getText().toString().trim(); animateNext = true; render(); })
                .setNegativeButton("Cancel", null).setNeutralButton(find.isEmpty() ? null : "Clear", (x, w) -> { find = ""; animateNext = true; render(); }).create();
        e.setOnEditorActionListener((v, id, ev) -> { find = e.getText().toString().trim(); d.dismiss(); animateNext = true; render(); return true; });
        d.show();
        e.requestFocus();
    }

    private int widthDp() { Configuration c = a.getResources().getConfiguration(); return c.screenWidthDp; }
    private int fullColumns() { return widthDp() >= 700 ? 2 : 1; }

    /** Views in rows of cols weighted cells, colGap dp apart, rowGap dp between rows; an odd last cell keeps its width (empty cells fill the rest) */
    private void grid(List<View> cards, int cols, int rowGap, int colGap) {
        for (int i = 0; i < cards.size(); i += cols) {
            LinearLayout r = new LinearLayout(a);
            r.setOrientation(LinearLayout.HORIZONTAL);
            for (int k = 0; k < cols; k++) r.addView(i + k < cards.size() ? cards.get(i + k) : LazyGrid.filler(a), LazyGrid.params(a, k, colGap));
            PUi.add(gridInto != null ? gridInto : box, r, i == 0 ? 10 : rowGap);
        }
    }

    /** The games' grid: count cells in rows of cols, cell(i) made only when its row comes near the screen (LazyGrid). rowDp: the least a row is high */
    private void lazyGrid(int count, int cols, int rowGap, int colGap, int rowDp, java.util.function.IntFunction<View> cell) {
        LinearLayout into = gridInto != null ? gridInto : box;
        lazy = new LazyGrid(page(), into, count, cols, colGap, PUi.dp(a, rowDp + rowGap), cell);
        List<? extends View> rs = lazy.rows();
        for (int i = 0; i < rs.size(); i++) PUi.add(into, rs.get(i), i == 0 ? 10 : rowGap);
    }

    /** Game id's cover in the grid is built now (its row may not have come near the screen yet): a jump to it, the focus or the pane put back on it */
    private void showCover(String id) {
        Integer i = id == null ? null : gridPos.get(id);
        if (lazy != null && i != null) lazy.show(i);
    }

    /** Right-pane cover size in dp: caps below PANE on shorter landscape screens so the title and action buttons stay above the navigation bar */
    private int paneDp() { return Math.max(160, Math.min(PANE, heightDp() - 420)); }
    private int paneWidthDp() { return Math.max(240, paneDp()); }

    /** The width the grid has, in dp: Home's column, less the pane when Home is split */
    private int gridDp() { return Math.min(widthDp(), 900) - (split ? paneWidthDp() + 16 : 0); }

    /** Split: a row in the box with the grid's column at the left and the pane at the right; grid() fills the column */
    private void splitStart() {
        if (!split) return;
        LinearLayout row = PUi.row(a);
        row.setGravity(Gravity.TOP);   // PUi.row() centers vertically, which pushes the right pane below the fold when the grid has multiple rows
        LinearLayout left = new LinearLayout(a);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setClipChildren(false);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        paneBox = new LinearLayout(a);
        paneBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(PUi.dp(a, paneWidthDp()), ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.leftMargin = PUi.dp(a, 16);
        pl.topMargin = PUi.dp(a, 10);
        row.addView(paneBox, pl);
        PUi.add(box, row, 0);
        gridInto = left;
    }

    /** Split: the pane shows the chosen game (else the first), and stays in sight while the covers scroll beside it */
    private void splitEnd(List<Row> show) {
        gridInto = null;
        if (paneBox == null || show.isEmpty()) return;
        showCover(chosenId);
        Cover k = chosenId != null && coverOf.containsKey(chosenId) ? coverOf.get(chosenId) : coverOf.get(show.get(0).id());
        if (k != null && !k.r.id().equals(chosenId)) {
            chosenId = k.r.id();
            chosenCell = keyed.get("cover:" + chosenId);
            if (chosenCell != null) chosenCell.setActivated(true);
        }
        fillPane(k, false);
        android.widget.ScrollView pg = page();
        LinearLayout pane = paneBox;
        if (pg != null) pg.setOnScrollChangeListener((v, x, y, ox, oy) -> {   // the pane keeps to the top of the page while the left column scrolls on
            if (pane.getParent() == null) return;
            android.graphics.Rect r = new android.graphics.Rect();
            ((View) pane.getParent()).getDrawingRect(r);
            pg.offsetDescendantRectToMyCoords((View) pane.getParent(), r);
            int top = r.top, room = ((View) pane.getParent()).getHeight() - pane.getHeight() - PUi.dp(a, 10);
            pane.setTranslationY(Math.max(0, Math.min(Math.max(0, room), y - top + PUi.dp(a, 12))));
        });
    }

    /** The pane: the chosen game's cover large, its name, its state and play time, and what A and Y do */
    private void fillPane(Cover k, boolean fade) {
        if (paneBox == null || k == null) return;
        paneBox.removeAllViews();
        int cover = paneDp();
        TextView tile = PUi.tile(a, k.name, cover);
        Bitmap bm = icons.get(k.r.id());
        if (bm != null) PUi.tileIcon(tile, bm);
        tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(PUi.dp(a, cover), PUi.dp(a, cover));
        tp.gravity = Gravity.CENTER_HORIZONTAL;
        paneBox.addView(tile, tp);
        TextView n = PUi.text(a, k.name, 22, R.color.pn_text, 800);
        n.setMaxLines(3);
        n.setEllipsize(TextUtils.TruncateAt.END);
        PUi.add(paneBox, n, 14);
        PUi.add(paneBox, PUi.text(a, k.state, 15, k.stateColor, 600), 4);
        dev.peanuts.launch.PlayLedger.Entry e = play(k.r.id());
        if (e != null) PUi.add(paneBox, playText(e), 4);
        String p = k.primaryLabel();
        LinearLayout keys = PUi.row(a);
        if (p != null) {
            Button go = PUi.button(a, p, PUi.Kind.PRIMARY, v -> { Haptics.play(v, k.plays ? Haptics.Word.HEAVY : Haptics.Word.CLICK); k.tap.run(); });
            go.setFocusable(false);   // the controller stays on the covers: A and Y are its keys
            keys.addView(go, PUi.weight());
        }
        String q = k.secondLabel();
        Runnable second = k.secondAction();
        if (q != null && second != null) {
            Button more = PUi.button(a, q, PUi.Kind.QUIET, v -> { Haptics.play(v, Haptics.Word.CLICK); second.run(); });
            more.setFocusable(false);
            LinearLayout.LayoutParams ml = PUi.weight();
            if (keys.getChildCount() > 0) ml.leftMargin = PUi.dp(a, 10);
            keys.addView(more, ml);
        }
        PUi.add(paneBox, keys, 16);
        if (fade && Motion.on()) { paneBox.setAlpha(0.4f); paneBox.animate().alpha(1f).setDuration(160).start(); }
    }

    /** Split, by touch: a tap on another cover chooses it for the pane (a tap on the chosen one does its A) */
    private void chooseCell(View v, Cover k) {
        if (chosenCell != null && chosenCell != v) chosenCell.setActivated(false);
        chosenCell = v;
        v.setActivated(true);
        chosenId = k.r.id();
        Haptics.play(v, Haptics.Word.TICK);
        fillPane(k, true);
        bottom(k.r, k.tap, k.hold);
    }

    // ---- The covers ----

    /** Every title's total play time (dev.peanuts.launch.PlayTime), read again at each render of the grid */
    private Map<String, dev.peanuts.launch.PlayLedger.Entry> playTimes = Collections.emptyMap();

    /** The session a game's Stop left (dev.peanuts.launch.PlayTime.sessionNote), shown once */
    private void sessionToast() {
        String note = dev.peanuts.launch.PlayTime.sessionNote(a);
        if (note != null) Toasts.makeText(a, note, Toast.LENGTH_LONG).show();
    }

    /** The bottom screen's card shows the focused game's total, read again after a game (playTimesAgain) */
    private void playTimesAgain() {
        Map<String, dev.peanuts.launch.PlayLedger.Entry> prev = playTimes;
        Map<String, dev.peanuts.launch.PlayLedger.Entry> next = dev.peanuts.launch.PlayTime.all(a);
        boolean changed = next.size() != prev.size();
        if (!changed) for (Map.Entry<String, dev.peanuts.launch.PlayLedger.Entry> e : next.entrySet()) {
            dev.peanuts.launch.PlayLedger.Entry old = prev.get(e.getKey());
            if (old == null || old.ms != e.getValue().ms || old.last != e.getValue().last) { changed = true; break; }
        }
        playTimes = next;
        for (Map.Entry<String, dev.peanuts.launch.PlayLedger.Entry> e : playTimes.entrySet()) BottomScreen.playTime(e.getKey(), e.getValue());
        if (changed && played == null && box != null && box.isAttachedToWindow()) render();   // when played != null, onActivityResumed runs refresh immediately after
    }

    /** The title's play time for the bottom screen's card, null when the game was never played with this app */
    private dev.peanuts.launch.PlayLedger.Entry play(String titleId) {
        dev.peanuts.launch.PlayLedger.Entry e = playTimes.get(titleId.toUpperCase(Locale.ROOT));
        return e == null || e.ms <= 0 ? null : e;
    }

    // ---- One game's cover, as every view draws it ----

    /** A cover container whose gliding focus ring hugs its inner scaled tile instead of the padded outer frame */
    private static final class CoverFrame extends FrameLayout implements FocusGlide.Part {
        TextView tile;
        CoverFrame(Context c) { super(c); }
        @Override public boolean focusRect(android.graphics.RectF out) {
            if (tile == null || tile.getWidth() == 0) return false;
            float sx = tile.getScaleX(), sy = tile.getScaleY();
            float x = tile.getLeft() + tile.getTranslationX() + tile.getPivotX() * (1f - sx);
            float y = tile.getTop() + tile.getTranslationY() + tile.getPivotY() * (1f - sy);
            out.set(x, y, x + tile.getWidth() * sx, y + tile.getHeight() * sy);
            return true;
        }
        @Override public float focusRadius() { return ThemeParts.radius(getContext(), ThemeParts.Part.COVER, PUi.dp(getContext(), 16)); }
    }

    /** One game's cover: its tile at a size with its mark, its state in words, and what a tap, a long press and Y do */
    private final class Cover {
        Row r;
        FrameLayout frame;
        TextView tile;
        String name;
        CharSequence state;   // the state in words: the description, Compact, the large cover's line, the name bar
        int stateColor;
        boolean plays, building, ownBuild, stopped, queued, queueStopped, companion, askFound, kitFix;
        boolean letter;   // no picture: the letter tile, banana yellow like the yellow marks
        boolean fresh;    // New (HomeOrder.isNew): never started, seen less than two weeks ago
        UpdateFound.Found found;
        BuildQueue.Item qi;
        Runnable tap, hold;

        String description() { return name + ", " + state + (fresh ? ", new" : "") + (companion ? ", companion installed" : ""); }

        /** Y: Stop on a running build, Remove from queue on a waiting one, while the bottom screen offers them; else the long press */
        Runnable second() {
            Runnable stop = ownBuild && !stopped && BottomScreen.showing() ? stopAsk(name) : queued && BottomScreen.showing() ? () -> removeAsk(qi) : null;
            return stop != null ? stop : hold;
        }

        /** A, as the bottom screen's card says it; null when the game has none (listed, not supported: Game page is its Y) */
        String primaryLabel() {
            int st = r.status();
            if (building) return "Open Builds";
            if (st == READY) return askFound ? "Update…" : kitFix ? "Rebuild…" : r.game != null ? "Play" : "Open";
            if (st == BUILD) return "Build…";
            return r.game != null ? null : "Details";
        }

        int primaryIcon() {
            int st = r.status();
            return !building && st == READY && r.game != null && !askFound && !kitFix ? R.drawable.ic_play : !building && (st == BUILD || askFound || kitFix) ? R.drawable.ic_build : 0;
        }

        /** Y's words on one screen (where it is the long press, or Stop), null when it is the same as A */
        String secondLabel() {
            if (ownBuild && !stopped) return "Stop";
            if (queued) return "Remove from queue";
            if (r.status() == BUILD) return null;
            return r.game != null ? "Game page" : null;
        }

        Runnable secondAction() { return ownBuild && !stopped ? stopAsk(name) : queued ? () -> removeAsk(qi) : hold; }
    }

    /**
     * One game's cover at coverDp (padDp around it: a grid cell's room for the focus ring), with its mark (marks: Compact's small one has none, its row says
     * it), the NO SUPPORT tape on a game without a profile, the companion badge; and its tap (plays a ready game, opens Builds for a building one, its
     * page otherwise) and long press (Manage when listed, the sheet when scanned)
     */
    private Cover cover(Row r, int coverDp, int padDp, boolean marks) {
        Cover k = new Cover();
        k.r = r;
        int st = r.status();
        Build b = build;
        k.building = isBuilding(r);
        k.ownBuild = k.building && b != null && r.id().equalsIgnoreCase(b.titleId);   // the Peanuts build's game (else upstream's Prepare: no percent to show)
        k.stopped = k.ownBuild && b.failed;
        // the build queue's other games (issue #348): waiting with its place, or stopped by the queue while it built on
        k.qi = k.building && !k.ownBuild && !(r.game != null && shows.test(r.game)) ? queueItem(r.id()) : null;
        k.queued = k.qi != null && k.qi.waiting();
        k.queueStopped = k.qi != null && k.qi.stopped();
        k.name = r.name();
        k.companion = companionInstalled(r);
        // P1 (version truth): a "Build needed" cover splits into "File gone" and "Wrong version" when the scan knows enough (r.title set); a listed-only row
        // (r.title == null) keeps today's plain "Build needed" since LibraryScanner never looked at it
        LibraryScanner.VersionState vs = r.title != null ? r.title.versionState : r.directMissing() ? LibraryScanner.VersionState.FILE_GONE : LibraryScanner.VersionState.UNKNOWN;
        boolean fileGone = vs == LibraryScanner.VersionState.FILE_GONE, wrongVersion = vs == LibraryScanner.VersionState.UNSUPPORTED;
        String buildWords = fileGone ? "File gone" : wrongVersion ? "Wrong version" : "Build needed";
        k.state = k.building ? (k.stopped || k.queueStopped ? "Build stopped" : k.queued ? queuedWords(k.qi) : PUi.joined("Building", k.ownBuild ? b.percent + " %" : "in progress"))
                : st == READY ? "Ready" : st == BUILD ? buildWords : a.getString(R.string.not_supported_yet);
        k.stateColor = k.building ? (k.stopped || k.queueStopped ? R.color.pn_danger : k.queued ? R.color.pn_text_2 : R.color.pn_accent)
                : st == READY ? R.color.pn_text : st == BUILD ? (fileGone || wrongVersion ? R.color.pn_danger : R.color.pn_accent) : R.color.pn_danger;   // Ready reads by its green check
        // a newer update or new add-ons beside a built game's .nup (issue #120): the cover says so, and a tap asks before it takes them in ("Not now" asks no more for these)
        k.found = !k.building && st == READY ? found(r) : null;
        k.askFound = k.found != null && !k.found.key().equals(PeanutsPrefs.foundSeen(a, r.id()));
        if (k.found != null) k.state = PUi.joined(k.state, UpdateFound.what(k.found, updateName(r, k.found)) + (k.askFound ? "" : ", for later"));   // as the bottom screen's card
        // a newer build kit changed what this game's build reads (a fix, dev.peanuts.build.Kits): the cover says so, and a tap asks (Play now asks again the next day)
        k.kitFix = !k.building && kitFix(r);
        if (k.kitFix && kitChanged(r)) { k.state = "Build needed, the build kit changed"; k.stateColor = R.color.pn_accent; }
        else if (k.kitFix) k.state = PUi.joined(k.state, "A fix is ready");
        // an unsigned build kit (Settings › App › Build kits): the cover says so, or that its pack needs a signed kit now that they are off
        String unsignedMark = k.building ? null : dev.peanuts.build.Kits.mark(a, r.id(), markPack(r));
        if (unsignedMark != null) k.state = PUi.joined(k.state, unsignedMark);

        CoverFrame cover = new CoverFrame(a);
        int pad = PUi.dp(a, padDp);
        cover.setPadding(pad, pad, pad, pad);
        cover.setClipToPadding(false);   // the focused tile grows into the room around it (Motion.focus)
        TextView tile = PUi.tile(a, k.name, coverDp);
        tile.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PUi.dp(a, coverDp)));
        cover.tile = tile;
        Bitmap bm = icons.get(r.id());
        if (bm != null) PUi.tileIcon(tile, bm);
        k.letter = bm == null;
        tiles.put(r.id(), tile);
        cover.addView(tile);
        k.tile = tile;
        if (!k.building && st == NO_PROFILE) {   // no profile: the cover greyed under the NO SUPPORT tape (peanuts only on a small one)
            CoverMarks.greyed(tile);
            cover.addView(new CoverMarks.Tape(a, PUi.dp(a, 16)), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PUi.dp(a, coverDp)));
        } else if (marks) {
            View m = mark(k, CoverMarks.size(coverDp));
            if (m != null) cover.addView(m);
        }
        if (k.companion && marks) cover.addView(companionBadge(false));
        k.fresh = isNew(r);
        if (k.fresh && marks) cover.addView(CoverMarks.newPill(a, CoverMarks.size(coverDp), k.letter));
        if (crackFor == k && crackMark != null) {   // its build ended in front of the player: the peanut cracks open on the cover, then the check pops in
            View check = crackMark;
            crackFor = null; crackMark = null;
            CrackingPeanut nut = new CrackingPeanut(a);
            int s = PUi.dp(a, Math.max(40, coverDp * 0.46f));
            cover.addView(nut, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
            nut.postDelayed(() -> {
                nut.animate().alpha(0f).setDuration(220).withEndAction(() -> { if (nut.getParent() instanceof ViewGroup) ((ViewGroup) nut.getParent()).removeView(nut); }).start();
                check.setAlpha(1f);
                Motion.popIn(check);
            }, 1250);
        }

        Runnable manageOrSheet = r.game != null ? () -> toPage(r, null) : () -> sheet(r.title);
        k.plays = !k.building && st == READY && r.game != null;
        if (k.building) { k.tap = () -> BuildsPage.open(a, r.id()); k.hold = manageOrSheet; }   // Builds shows it (its steps, its place, why it stopped); hold: its page's Build area says it too
        else if (st == READY) { UpdateFound.Found f = k.found; k.tap = k.askFound ? () -> askFound(r, f) : k.kitFix ? () -> askKitFix(r) : k.plays ? () -> play(r) : () -> sheet(r.title); k.hold = manageOrSheet; }
        else if (st == BUILD) { k.tap = r.title != null ? () -> sheet(r.title) : () -> toPage(r, null); k.hold = k.tap; }
        else { k.tap = manageOrSheet; k.hold = manageOrSheet; }   // listed: Banana's Manage (the sentence, Remove from list); scanned: the sheet (Profile.missing's sentence)
        k.frame = cover;
        return k;
    }

    /**
     * The cover's one mark, top right (CoverMarks): only one state shows, a build before an update before Ready. On a letter tile (no picture yet, or none:
     * an app without keys) the yellow marks get an edge in the letter's colour, or yellow on yellow would leave only their icon; a picture that comes later
     * keeps the edge until Home is drawn again
     */
    private View mark(Cover k, int markDp) {
        Build b = build;
        int st = k.r.status();
        int edge = k.letter ? R.color.pn_on_primary : 0;
        View m;
        if (k.queued) m = CoverMarks.queued(a, markDp, BuildPipeline.queueNow() == null ? 0 : BuildPipeline.queueNow().place(k.qi));
        else if (k.stopped || k.queueStopped) m = round(markDp, R.color.pn_danger_tint, R.color.pn_danger, "stop", R.color.pn_danger);
        else if (k.building) {
            CoverMarks.BuildPill pill = new CoverMarks.BuildPill(a, markDp, k.ownBuild ? Math.max(0, b.percent) : -1, k.letter);
            if (k.ownBuild) { coverPill = pill; if (pillGrown != b.id) { pillGrown = b.id; pill.grow(); } }   // it grows from the round mark once, when the build starts
            m = pill;
        } else if (st == READY && k.found != null) m = k.askFound ? round(markDp, R.color.pn_primary, edge, "update", R.color.pn_on_primary) : round(markDp, R.color.pn_tint, 0, "update", R.color.pn_accent);
        else if (st == READY && k.kitFix) m = round(markDp, R.color.pn_primary, edge, "update", R.color.pn_on_primary);   // a newer build kit: a tap asks, as an update's (askKitFix)
        else if (st == READY) {
            m = round(markDp, R.color.pn_leaf, 0, "check", R.color.pn_on_leaf);
            if (popReady != null && popReady.equalsIgnoreCase(k.r.id())) {   // its build ended a moment ago, in front of the user: the check is new
                if (android.os.SystemClock.uptimeMillis() - popReadyAt < 60_000L) {
                    if (Motion.on()) { m.setAlpha(0f); crackFor = k; crackMark = m; }   // cover() cracks the peanut first
                    else Motion.popIn(m);
                }
                popReady = null;
            }
        } else if (st == BUILD) {
            LibraryScanner.VersionState vs = k.r.title != null ? k.r.title.versionState : k.r.directMissing() ? LibraryScanner.VersionState.FILE_GONE : LibraryScanner.VersionState.UNKNOWN;
            if (vs == LibraryScanner.VersionState.FILE_GONE) m = round(markDp, R.color.pn_danger_tint, R.color.pn_danger, "folder", R.color.pn_danger);
            else if (vs == LibraryScanner.VersionState.UNSUPPORTED) m = round(markDp, R.color.pn_danger_tint, R.color.pn_danger, "layers", R.color.pn_danger);
            else m = round(markDp, R.color.pn_primary, edge, "build", R.color.pn_on_primary);
        } else return null;
        FrameLayout.LayoutParams lp = CoverMarks.place(a, markDp);
        if (m instanceof ImageView) lp.width = PUi.dp(a, markDp);
        m.setLayoutParams(lp);
        if (k.ownBuild) coverMark = m;
        return m;
    }

    private ImageView round(int markDp, int fill, int stroke, String icon, int ink) {
        return CoverMarks.round(a, markDp, PUi.col(a, fill), stroke == 0 ? 0 : PUi.col(a, stroke), icon, PUi.col(a, ink));
    }

    /** A tap or A, a long press, and Y (and L/R) on a cover or a row; tile: the one that dips at the press */
    private void bind(View v, Cover k, View tile) {
        // a tap or A: Play is the weighty word, at the press, whatever dialog may come first; the tile dips while the launch or the sheet goes on
        v.setOnClickListener(x -> {
            if (split && paneBox != null && box.isInTouchMode() && !k.r.id().equals(chosenId)) { chooseCell(x, k); return; }   // first the pane, then A
            Haptics.play(x, k.plays ? Haptics.Word.HEAVY : Haptics.Word.CLICK);
            if (!k.building && tile != null) Motion.press(tile);
            k.tap.run();
        });
        v.setOnLongClickListener(x -> { k.hold.run(); return true; });   // the system plays its own long-press haptic for a true: nothing added, or it plays twice
        v.setOnKeyListener((x, code, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0 && code == KeyEvent.KEYCODE_BUTTON_Y) {
                Haptics.play(x, Haptics.Word.HEAVY);
                k.second().run();
                return true;
            }
            return shoulders.onKey(x, code, ev);
        });
    }



    /** A game's page, at an area (null: its tiles): the cover flies from Home into the page's own (FlipCovers.toPage) */
    private void toPage(Row r, String area) {
        Bitmap bm = icons.get(r.id());
        android.graphics.Rect from = FlipCovers.inWindow(tiles.get(r.id()));
        if (area != null) GamePage.openAt(area);
        manage.accept(r.game);
        if (from != null && bm != null) {
            ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
            decor.post(() -> FlipCovers.toPage(decor, from, bm, PUi.dp(a, 16)));
        }
    }

    /**
     * Where Home's parts are now, in the page frame's pixels (the control port's status, home.layout; scripts/home_layout.py checks it on
     * emulators: the header never cut, nothing scrolls in Row and Carousel, no cover under the tabs, everything inside the window, at any type size)
     */
    Map<String, Object> layout() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        FrameLayout fr = frame();
        android.widget.ScrollView pg = page();
        if (fr == null || pg == null || box == null || pg.getChildCount() == 0) return m;
        m.put("window", java.util.Arrays.asList(fr.getWidth(), fr.getHeight()));
        m.put("density", a.getResources().getDisplayMetrics().density);
        m.put("font_scale", a.getResources().getConfiguration().fontScale);
        View content = pg.getChildAt(0);
        m.put("scroll", java.util.Arrays.asList(pg.getScrollY(), Math.max(0, content.getHeight() + pg.getPaddingTop() + pg.getPaddingBottom() - pg.getHeight())));
        m.put("box", box(fr, box));
        View tab = null;
        for (int f = 0; f < FILTER_NAMES.length && tab == null; f++) tab = keyed.get("chip:" + f);
        if (tab != null && tab.getParent() instanceof View) {   // the tabs' line as it shows: its sideways scroll (large type scrolls the tabs), not the row inside
            View line = (View) tab.getParent();
            if (line.getParent() instanceof HorizontalScrollView) line = (View) line.getParent();
            m.put("tabs", box(fr, line));
        }
        List<Object> covers = new ArrayList<>();
        for (Map.Entry<String, TextView> e : tiles.entrySet()) {
            List<Integer> r = box(fr, e.getValue());
            if (r == null) continue;
            Map<String, Object> c = new java.util.LinkedHashMap<>();
            c.put("id", e.getKey());
            c.put("rect", r);
            covers.add(c);
            if (covers.size() >= 60) break;
        }
        m.put("covers", covers);
        if (shelf != null) m.put("strip", box(fr, shelf));
        if (stage != null) m.put("stage", box(fr, stage));
        if (keyBar != null) m.put("keybar", box(fr, keyBar));
        if (paneBox != null) m.put("pane", box(fr, paneBox));
        View go = keyed.get("continue");
        if (go != null) m.put("continue", box(fr, go));
        m.put("split", split);
        m.put("locked", stageLocked);
        m.put("docked", docked());
        m.put("cols", gridCols);
        return m;
    }

    /** A view's rectangle in the frame (left, top, right, bottom in px), null when it is not laid out */
    private static List<Integer> box(FrameLayout fr, View v) {
        if (v == null || !v.isAttachedToWindow() || v.getWidth() == 0) return null;
        int[] f = new int[2], p = new int[2];
        fr.getLocationInWindow(f);
        v.getLocationInWindow(p);
        int l = p[0] - f[0], t = p[1] - f[1];
        return java.util.Arrays.asList(l, t, l + v.getWidth(), t + v.getHeight());
    }

    /**
     * One cell of Grid (named) or Covers: the cover in a cell with room for the focus ring, the name under it in Grid. The cover is the focusable, clickable
     * thing; a 3 dp banana ring and a banana name show the focus, and the bottom screen shows the focused game's card (on one screen, Covers names it in a bar)
     */
    private View coverCell(Row r, int cellDp, boolean named) {
        Cover k = cover(r, cellDp - 8, 4, true);   // the cell less the 4 dp the focus ring needs on each side: the cover stays square
        FrameLayout cover = k.frame;
        TextView tile = k.tile;
        int p4 = PUi.dp(a, 4);
        cover.setHapticFeedbackEnabled(Haptics.enabled());   // the system's own long-press haptic follows the app's setting too
        cover.setClickable(true);
        cover.setFocusable(true);
        cover.setContentDescription(placed(k));
        // the ripple under the cover (masked to its 16 dp corners) and the focus ring, 3 dp outside the cover's edge
        StateListDrawable ring = new StateListDrawable();
        float ringR = ThemeParts.radius(a, ThemeParts.Part.COVER, PUi.dp(a, 20));
        if (!ThemeParts.glides(a))   // a gliding ring (a theme's parts) shows the controller's place itself
            ring.addState(new int[] {android.R.attr.state_focused}, PUi.round(Color.TRANSPARENT, ringR, PUi.col(a, R.color.pn_primary), PUi.dp(a, 3)));
        else
            ring.addState(new int[] {android.R.attr.state_focused}, new ColorDrawable(Color.TRANSPARENT));
        ring.addState(new int[] {android.R.attr.state_activated}, PUi.round(Color.TRANSPARENT, ringR, PUi.col(a, R.color.pn_primary), PUi.dp(a, 3)));   // split: the pane's game
        ring.addState(new int[0], new ColorDrawable(Color.TRANSPARENT));
        RippleDrawable ripple = new RippleDrawable(ColorStateList.valueOf(ThemeParts.press(a)), null, new InsetDrawable(PUi.round(Color.BLACK, ThemeParts.radius(a, ThemeParts.Part.COVER, PUi.dp(a, 16)), 0, 0), p4));
        cover.setForeground(new LayerDrawable(new Drawable[] {ripple, ring}));

        int nameColor = !k.building && r.status() == NO_PROFILE ? R.color.pn_text_2 : R.color.pn_text;
        TextView n = null;
        if (named) {
            n = PUi.text(a, k.name, 14, nameColor, 600);
            n.setMaxLines(2);
            n.setEllipsize(TextUtils.TruncateAt.END);
            n.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
            n.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
            n.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        TextView nameView = n;
        String key = "cover:" + r.id();
        cover.setOnFocusChangeListener((v, f) -> {
            if (nameView != null) nameView.setTextColor(PUi.col(a, f ? R.color.pn_primary : nameColor));   // at once: a colour animation would redraw the text every frame
            noteFocus(key, f);
            Motion.focus(tile, f, restoring);
            if (f) {
                if (chosenCell != null && chosenCell != v) { chosenCell.setActivated(false); chosenCell = null; }
                chosenId = r.id(); bottom(r, k.tap, k.hold); if (split) fillPane(k, true);
            }
            nameBar(k, f);
        });
        track(cover, key, tile);
        coverOf.put(r.id(), k);
        bind(cover, k, tile);
        if (split && r.id().equals(chosenId)) { cover.setActivated(true); chosenCell = cover; }

        LinearLayout cell = new LinearLayout(a);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.addView(cover, PUi.fill());
        if (n != null) {
            LinearLayout.LayoutParams nlp = PUi.fill();
            nlp.setMargins(p4, p4, p4, 0);
            cell.addView(n, nlp);
        }
        if (firstCover == null) { firstCover = cover; cover.setFocusedByDefault(true); }   // a controller's first focus on Home: the first game (homeHeader)
        return cell;
    }

    /** Covers on one screen with a controller: the slim bar names the cover it is on (its cover carries no name); it goes when the focus leaves the covers */
    private void nameBar(Cover k, boolean on) {
        if (view != HomeViews.COVERS || dual) return;
        FrameLayout f = frame();
        if (on) {
            if (box != null && box.isInTouchMode()) return;
            String p = k.primaryLabel(), q = k.secondLabel();
            HomeDock.nameBar(f, k.name, k.state, PUi.joined(p == null ? null : "A " + p, q == null ? null : "Y " + q));
            return;
        }
        UI.post(() -> {
            View now = box == null ? null : box.findFocus();
            for (Map.Entry<String, View> e : keyed.entrySet()) if (e.getValue() == now && e.getKey().startsWith("cover:")) return;   // on another cover: it named that one
            HomeDock.nameBar(f, null, null, null);
        });
    }

    // ---- Compact ----

    /**
     * One row of Compact: a small cover (the tape has only peanuts there), the name on one line, the state in words, the play time at the right ("Not played"
     * quieter). For big libraries: the names and states read without scrolling. The row is the focusable thing, with the covers' ring
     */
    private View compactCell(Row r) {
        boolean phone = docked();
        int thumb = phone ? 52 : 48;
        Cover k = cover(r, thumb, 0, false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(PUi.dp(a, phone ? 70 : 64));
        row.setPadding(PUi.dp(a, 9), PUi.dp(a, 8), PUi.dp(a, 16), PUi.dp(a, 8));
        row.setBackground(PUi.ripple(a, PUi.round(PUi.col(a, R.color.pn_card), PUi.dp(a, 18), PUi.col(a, R.color.pn_card_stroke), Math.max(1, PUi.dp(a, 1)))));
        focusRing(row, PUi.col(a, R.color.pn_card));
        row.setClickable(true);
        row.setFocusable(true);
        row.setHapticFeedbackEnabled(Haptics.enabled());
        row.setContentDescription(placed(k));
        row.addView(k.frame, new LinearLayout.LayoutParams(PUi.dp(a, thumb), PUi.dp(a, thumb)));
        coverOf.put(r.id(), k);
        if (split && r.id().equals(chosenId)) { row.setActivated(true); chosenCell = row; }

        LinearLayout words = new LinearLayout(a);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(PUi.dp(a, 14), 0, PUi.dp(a, 10), 0);
        TextView n = PUi.text(a, k.name, 16, !k.building && r.status() == NO_PROFILE ? R.color.pn_text_2 : R.color.pn_text, 600);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(n);
        LinearLayout line = PUi.row(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        if (!k.building && r.status() == READY && k.found == null) {
            ImageView ok = round(16, R.color.pn_leaf, 0, "check", R.color.pn_on_leaf);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(PUi.dp(a, 16), PUi.dp(a, 16));
            olp.rightMargin = PUi.dp(a, 6);
            ok.setLayoutParams(olp);
            ok.setElevation(0);
            line.addView(ok);
        }
        TextView st = PUi.text(a, k.state, 14, k.stateColor, 600);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(st, PUi.wrap());
        if (k.ownBuild) { coverWords = st; coverMark = st; }
        LinearLayout.LayoutParams llp = PUi.fill();
        llp.topMargin = PUi.dp(a, 2);
        words.addView(line, llp);
        row.addView(words, PUi.weight());

        dev.peanuts.launch.PlayLedger.Entry e = playTimes.get(r.id().toUpperCase(Locale.ROOT));
        long ms = e == null ? 0 : e.ms;
        LinearLayout time = PUi.row(a);
        time.setGravity(Gravity.CENTER_VERTICAL);
        Drawable clock = CoverMarks.icon(a, "clock", PUi.col(a, R.color.pn_text_2));
        if (clock != null) {
            ImageView c = new ImageView(a);
            c.setImageDrawable(clock);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(PUi.dp(a, 16), PUi.dp(a, 16));
            clp.rightMargin = PUi.dp(a, 6);
            time.addView(c, clp);
        }
        TextView t = PUi.text(a, HomeViews.playShort(ms), 14, ms > 0 ? R.color.pn_text : R.color.pn_text_2, ms > 0 ? 600 : 400);
        t.setSingleLine(true);
        if (ms <= 0) time.setAlpha(0.75f);
        time.addView(t);
        time.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(time, PUi.wrap());

        String key = "cover:" + r.id();
        row.setOnFocusChangeListener((v, f) -> {
            noteFocus(key, f);
            if (f) {
                if (chosenCell != null && chosenCell != v) { chosenCell.setActivated(false); chosenCell = null; }
                chosenId = r.id(); bottom(r, k.tap, k.hold); if (split) fillPane(k, true);
            }
        });
        track(row, key, k.tile);
        bind(row, k, k.tile);
        if (firstCover == null) { firstCover = row; row.setFocusedByDefault(true); }
        return row;
    }

    // ---- Row and Carousel: the strip, and the chosen game's facts at its large cover ----

    private LinearLayout factsKeys;   // where the facts' buttons go: under the facts, or under the large cover when the facts stand beside it

    /**
     * Row and Carousel (HomeShelf): every game's cover in one strip, the chosen one large. The chosen game's name and state stand at its large cover; on one
     * screen (no bottom screen for its card: a phone, a tablet, the Thor with its second screen off, a TV) its play time and its buttons too, nothing copied
     * from the bottom screen. Row on one wide screen puts them beside the large cover, over the small ones; the buttons go under it
     */
    private void shelf(List<Row> show) {
        if (show.isEmpty()) return;
        boolean carousel = view == HomeViews.CAROUSEL, upright = heightDp() > widthDp(), beside = !upright && !carousel;   // Row on a wide screen: the name over the small covers
        int content = Math.min(widthDp(), 900) - 40;
        int big = HomeViews.bigCover(view, content, heightDp(), upright, HomeViews.below(view, dual)), small = Math.round(smallFor(PUi.dp(a, big), beside) / a.getResources().getDisplayMetrics().density);
        List<Cover> ks = new ArrayList<>();
        List<View> views = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (Row r : show) {
            Cover k = cover(r, big, 0, true);
            for (int i = 0; i < k.frame.getChildCount(); i++) {   // the tile and the tape fill the cover, whatever size fit() gives it
                View c = k.frame.getChildAt(i);
                if (c == k.tile || c instanceof CoverMarks.Tape) c.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            ks.add(k); views.add(k.frame); ids.add(r.id());
        }
        shelfCovers = ks;
        int at = HomeViews.indexOf(ids, chosenId);
        HomeShelf[] made = new HomeShelf[1];
        HomeShelf sh = new HomeShelf(a, carousel, new HomeShelf.Listener() {
            @Override public void chosen(int i, boolean byUser) {
                if (shelf != made[0] || i < 0 || i >= ks.size()) return;
                Cover k = ks.get(i);
                chosenId = k.r.id();
                fillFacts(k);
                if (made[0].isFocused() || byUser) bottom(k.r, k.tap, k.hold);
            }
            @Override public void tap(int i) {
                if (i < 0 || i >= ks.size()) return;
                Cover k = ks.get(i);
                Haptics.play(made[0], k.plays ? Haptics.Word.HEAVY : Haptics.Word.CLICK);
                k.tap.run();
            }
            @Override public void hold(int i) { if (i >= 0 && i < ks.size()) ks.get(i).hold.run(); }
            @Override public CharSequence describe(int i) { return i >= 0 && i < ks.size() ? ks.get(i).description() + ", " + HomeViews.NAMES[view] : ""; }
        });
        made[0] = sh;
        shelf = sh;
        sh.set(views, at, PUi.dp(a, big), PUi.dp(a, small), PUi.dp(a, carousel ? 16 : 14));
        chosenId = ids.get(at);
        sh.setFocusedByDefault(true);   // a controller's first focus on Home: the strip (homeHeader)
        if (firstCover == null) firstCover = sh;
        track(sh, "shelf", null);
        sh.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0 && code == KeyEvent.KEYCODE_BUTTON_Y) {
                Haptics.play(v, Haptics.Word.HEAVY);
                ks.get(sh.chosen()).second().run();
                return true;
            }
            return shoulders.onKey(v, code, ev);
        });
        facts = new LinearLayout(a);
        facts.setOrientation(LinearLayout.VERTICAL);
        stageBox(true);
        stage = new LinearLayout(a);   // the strip and its facts in the middle of the room the tabs and the key bar leave
        stage.setOrientation(LinearLayout.VERTICAL);
        stage.setGravity(Gravity.CENTER_VERTICAL);
        stage.setClipChildren(false);
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        if (box.getChildCount() > 0) stl.topMargin = PUi.dp(a, 8);
        box.addView(stage, stl);
        if (beside) {
            FrameLayout f = new FrameLayout(a);
            f.setClipChildren(false);
            f.addView(sh, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(PUi.dp(a, 48), PUi.dp(a, big - small - 10)));
            lp.leftMargin = PUi.dp(a, big + 18);
            f.addView(facts, lp);
            PUi.add(stage, f, 0);
            factsKeys = PUi.row(a);
            PUi.add(stage, factsKeys, 10);
        } else {
            PUi.add(stage, sh, 0);
            PUi.add(stage, facts, 12);
            factsKeys = facts;
        }
        if (!docked() && Pads.connected(a)) {   // a wide screen with a controller: what the keys do, at the bottom, as a console's home says it
            keyBar = new LinearLayout(a);
            keyBar.setOrientation(LinearLayout.HORIZONTAL);
            keyBar.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            keyBar.setMinimumHeight(PUi.dp(a, 40));
            keyBar.setBackground(keyBarLine());
            LinearLayout.LayoutParams klp = PUi.fill();
            klp.topMargin = PUi.dp(a, 8);
            box.addView(keyBar, klp);
        }
        unclip(sh);
        fillFacts(ks.get(at));
        fit(sh, view, beside, upright ? big : Math.round(content * (carousel ? 0.34f : 0.36f)));
    }

    /**
     * Once laid out, the large cover takes the stage's height (the room the window leaves between the tabs and the key bar: a status bar, a navigation
     * bar, the header's height and large type all differ), less what stands under it, up to widest; HomeViews guessed it first, and the strip is laid out
     * again only when the guess was off by more than a hair. Nothing stands out of the window, so the page has nothing to scroll and a focus moves nothing
     */
    /** The least large cover on a stage, in dp: the Thor's 411 dp top screen with the facts and Play under a Carousel's cover still holds it */
    private static final int LEAST = 80;

    private void fit(HomeShelf sh, int forView, boolean beside, int widest) {
        LinearLayout st = stage;
        android.view.ViewTreeObserver vto = sh.getViewTreeObserver();   // the window's, while the strip is attached: removed from it, not from a detached strip's own
        vto.addOnGlobalLayoutListener(new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                if (vto.isAlive()) vto.removeOnGlobalLayoutListener(this);
                if (shelf != sh || stage != st || st == null || view != forView || facts == null || sh.count() == 0 || st.getHeight() == 0) return;
                int under = beside ? (factsKeys == null || factsKeys.getChildCount() == 0 ? 0 : factsKeys.getHeight() + PUi.dp(a, 10)) : facts.getHeight() + PUi.dp(a, 12);
                android.widget.ScrollView pg = page();
                if (pg != null && pg.getScrollY() != 0) pg.scrollTo(0, 0);   // a focus before this layout may have moved it
                // the stage's room is what the window leaves under its top, not the stage's own height: the page measures its content unbounded, so a
                // stage whose strip is too tall stands as tall as the strip, and the page would scroll by the difference
                int stH = st.getHeight();
                if (pg != null) {
                    int[] p = new int[2], s = new int[2];
                    pg.getLocationInWindow(p);
                    st.getLocationInWindow(s);
                    int keys = keyBar != null && keyBar.getParent() != null ? keyBar.getHeight() + PUi.dp(a, 8) : 0;
                    int avail = pg.getHeight() - pg.getPaddingBottom() - keys - (s[1] - p[1]);
                    if (avail > 0) stH = Math.min(stH, avail);
                }
                int room = stH - under - PUi.dp(a, 12);   // a little air above and below the strip (its focus frame grows into it)
                int big = HomeViews.stageCover(room, PUi.dp(a, widest), PUi.dp(a, LEAST));
                if (room < PUi.dp(a, LEAST) && pg != null && stageLocked) {   // large type in a low window: even the least cover leaves no room, so the page
                    pg.setOnScrollChangeListener(null);                    // scrolls again and nothing is out of reach
                    stageLocked = false;
                }
                if (Math.abs(big - sh.getHeight()) <= PUi.dp(a, 4)) return;
                int small = smallFor(big, beside);
                sh.resize(big, small);
                if (beside && facts.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) facts.getLayoutParams();
                    lp.leftMargin = big + PUi.dp(a, 18);
                    lp.height = Math.max(PUi.dp(a, 48), big - small - PUi.dp(a, 10));
                    facts.setLayoutParams(lp);
                }
            }
        });
    }

    /**
     * Row and Carousel hold still, as a console's home does: Home's box takes exactly the room upstream's page leaves under the header (the page fills
     * its window), the stage in its middle grows into it and the key bar sits at its bottom, so nothing is left to scroll and a focus never pushes the
     * header off. Every other view gives the box back its own height
     */
    private void stageBox(boolean on) {
        if (box == null || !(box.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        android.widget.ScrollView pg = page();
        if (pg != null && !docked()) {   // a wide screen: the page stays at its top (a rounding's pixel, a swipe on the strip); upright the dock follows the scroll (HomeDock.follow)
            if (on) { pg.setOnScrollChangeListener((v, x, y, ox, oy) -> { if (y != 0) v.scrollTo(0, 0); }); pg.scrollTo(0, 0); }
            else pg.setOnScrollChangeListener(null);
        }
        stageLocked = on && pg != null && !docked();
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) box.getLayoutParams();
        int h = on ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT;
        float w = on ? 1f : 0f;
        if (lp.height == h && lp.weight == w) return;
        lp.height = h;
        lp.weight = w;
        box.setLayoutParams(lp);
    }

    /** The key bar's hairline at its top, across the page as a console's footer */
    private Drawable keyBarLine() {
        int c = (PUi.col(a, R.color.pn_text_2) & 0x00FFFFFF) | 0x40000000;
        GradientDrawable line = new GradientDrawable();
        line.setColor(c);
        android.graphics.drawable.LayerDrawable d = new android.graphics.drawable.LayerDrawable(new Drawable[] {line});
        d.setLayerGravity(0, Gravity.TOP | Gravity.FILL_HORIZONTAL);
        d.setLayerHeight(0, Math.max(1, PUi.dp(a, 1)));
        return d;
    }

    /** The key bar: a key's glyph and its word, the way a console's footer names them; a finger can tap it too */
    private void keyHint(String key, String word, Runnable r, boolean heavy) {
        if (keyBar == null || word == null || r == null) return;
        LinearLayout h = PUi.row(a);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(PUi.dp(a, 10), PUi.dp(a, 6), PUi.dp(a, 10), PUi.dp(a, 6));
        ImageView g = new ImageView(a);
        g.setImageDrawable(BottomScreen.keyGlyph(a, key, 22));
        h.addView(g, new LinearLayout.LayoutParams(PUi.dp(a, 22), PUi.dp(a, 22)));
        TextView t = PUi.text(a, word, 15, R.color.pn_text, 600);
        t.setSingleLine(true);
        LinearLayout.LayoutParams tl = PUi.wrap();
        tl.leftMargin = PUi.dp(a, 8);
        h.addView(t, tl);
        h.setOnClickListener(v -> { Haptics.play(v, heavy ? Haptics.Word.HEAVY : Haptics.Word.CLICK); r.run(); });
        h.setFocusable(false);   // the strip has the controller: these are its keys
        h.setContentDescription(word);
        keyBar.addView(h, PUi.wrap());
    }

    /** The strip's covers show to the window's edges: its parents up to the page's scroll view do not cut them at the gutter */
    private static void unclip(View v) {
        for (android.view.ViewParent p = v.getParent(); p instanceof ViewGroup; p = p.getParent()) {
            ((ViewGroup) p).setClipChildren(false);
            if (p instanceof android.widget.ScrollView) break;
        }
    }

    /**
     * The chosen game's facts at its large cover: its name, its state with when it was last played; on one screen also its play time as one quiet line ("3 h
     * 43 min played, 7 min last time") and its buttons: Play and Game page under it on a phone upright, A and Y with their words on a wide screen
     */
    private void fillFacts(Cover k) {
        if (facts == null || k == null) return;
        facts.removeAllViews();
        if (factsKeys != null && factsKeys != facts) factsKeys.removeAllViews();
        factsBuild = null;
        boolean carousel = view == HomeViews.CAROUSEL, upright = heightDp() > widthDp();
        int along = carousel ? Gravity.CENTER_HORIZONTAL : Gravity.START;
        facts.setGravity(along);
        String p = k.primaryLabel(), q = k.secondLabel();
        Runnable primary = k.tap, second = k.secondAction();
        if (keyBar != null) {   // the console's footer: what A and Y do for this game
            keyBar.removeAllViews();
            keyHint("A", p, primary, k.plays);
            keyHint("Y", q, second, false);
        }
        TextView n = PUi.text(a, k.name, upright ? 24 : dual ? 18 : 21, R.color.pn_text, 800);
        n.setMaxLines(upright ? 2 : 1);   // a wide screen's stage keeps its height whatever the name
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setGravity(along);
        n.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);   // the strip says it
        facts.addView(n, PUi.wrap());

        LinearLayout line = PUi.row(a);
        line.setGravity(Gravity.CENTER_VERTICAL | along);
        int st = k.r.status();
        if (!k.building && st == READY && k.found == null) {
            ImageView ok = round(20, R.color.pn_leaf, 0, "check", R.color.pn_on_leaf);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(PUi.dp(a, 20), PUi.dp(a, 20));
            olp.rightMargin = PUi.dp(a, 8);
            ok.setElevation(0);
            line.addView(ok, olp);
        }
        TextView sw = PUi.text(a, k.state, 15, k.stateColor, 600);
        sw.setSingleLine(true);
        sw.setEllipsize(TextUtils.TruncateAt.END);
        line.addView(sw, PUi.wrap());
        if (k.ownBuild) factsBuild = sw;
        dev.peanuts.launch.PlayLedger.Entry e = playTimes.get(k.r.id().toUpperCase(Locale.ROOT));
        if (!k.building && st == READY && k.r.game != null) {
            long last = e != null && e.last > 0 ? e.last : k.r.used();
            TextView when = PUi.text(a, HomeViews.played(last, System.currentTimeMillis()), 15, R.color.pn_text_2, 400);
            when.setSingleLine(true);
            LinearLayout.LayoutParams wl = PUi.wrap();
            wl.leftMargin = PUi.dp(a, 12);
            line.addView(when, wl);
        }
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams lineLp = PUi.wrap();
        lineLp.topMargin = PUi.dp(a, 4);
        facts.addView(line, lineLp);
        if (dual) return;   // the bottom screen's card has the rest

        if (e != null && e.ms > 0) {   // the play time, the numbers bold: its own line upright, on the state's line on a wide screen (room is in height there)
            TextView pt = playText(e);
            if (upright) {
                pt.setGravity(along);
                LinearLayout.LayoutParams plp = PUi.wrap();
                plp.topMargin = PUi.dp(a, 4);
                facts.addView(pt, plp);
            } else {
                pt.setSingleLine(true);
                pt.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams plp = PUi.wrap();
                plp.leftMargin = PUi.dp(a, 16);
                line.addView(pt, plp);
            }
        }

        if (p == null && q == null) return;
        if (upright) {   // a phone upright: Play and Game page under the facts, as large buttons
            View pb = null, qb = null;
            if (p != null) {
                PUi.Action act = PUi.action(a, k.primaryIcon(), p, PUi.Kind.PRIMARY, v -> { Haptics.play(v, k.plays ? Haptics.Word.HEAVY : Haptics.Word.CLICK); primary.run(); });
                pb = act;
            }
            if (q != null) qb = PUi.button(a, q, PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> second.run()));
            LinearLayout.LayoutParams blp = PUi.fill();
            blp.topMargin = PUi.dp(a, 16);
            if (pb != null && qb != null) {
                qb.setMinimumHeight(PUi.dp(a, 56));
                ((Button) qb).setMinHeight(PUi.dp(a, 56));
                facts.addView(PUi.pair(a, pb, qb), blp);
            } else facts.addView(pb != null ? pb : qb, blp);
            return;
        }
        // a wide screen on its own without a controller: Play and Game page as buttons, under the large cover in Row (its facts stand beside it), on the
        // state's line in Carousel; with a controller the key bar says them
        if (keyBar != null) return;
        boolean pad = Pads.connected(a);
        LinearLayout keys = factsKeys != null && factsKeys != facts ? factsKeys : line;
        LinearLayout row = keys;
        row.setGravity(Gravity.CENTER_VERTICAL | along);
        if (row == line) {
            View gap = new View(a);
            row.addView(gap, new LinearLayout.LayoutParams(PUi.dp(a, 18), 1));
        }
        if (p != null) row.addView(keyButton(pad ? "A" : null, p, primary, k.plays, true, k.primaryIcon()), PUi.wrap());
        if (q != null) {
            LinearLayout.LayoutParams ql = PUi.wrap();
            if (p != null) ql.leftMargin = PUi.dp(a, 12);
            row.addView(keyButton(pad ? "Y" : null, q, second, false, false, 0), ql);
        }
    }

    /** "3 h 43 min played    7 min last time", the numbers bold */
    private TextView playText(dev.peanuts.launch.PlayLedger.Entry e) {
        String[] pl = HomeViews.playLine(e.ms, e.lastRun);
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        for (int i = 0; i < 4; i++) {
            if (pl[i].isEmpty()) continue;
            if (i == 2) sb.append("    ");
            int from = sb.length();
            sb.append(pl[i]);
            sb.setSpan(new ForegroundColorSpan(PUi.col(a, i % 2 == 0 ? R.color.pn_text : R.color.pn_text_2)), from, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (i % 2 == 0) sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), from, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return PUi.text(a, sb, 15, R.color.pn_text_2, 400);
    }

    /** The small covers beside the large one; where the facts stand beside it (Row on one wide screen) they leave those facts two lines of room above them */
    private int smallFor(int big, boolean beside) {
        int small = Math.round(big * (view == HomeViews.CAROUSEL ? 0.69f : 0.67f));
        return beside ? Math.max(Math.round(big * 0.45f), Math.min(small, big - PUi.dp(a, 70))) : small;
    }

    /**
     * The large cover's A and Y on a wide screen: with a controller its key's glyph before the words, quiet (the keys are the way, the buttons are there for
     * a finger too); without one a real button, Play in yellow with its icon, the other one tonal
     */
    private Button keyButton(String key, String label, Runnable r, boolean heavy, boolean first, int icon) {
        View.OnClickListener l = v -> { Haptics.play(v, heavy ? Haptics.Word.HEAVY : Haptics.Word.CLICK); r.run(); };
        Button b;
        if (key != null) {
            b = PUi.button(a, label, PUi.Kind.QUIET, l);
            b.setTextColor(PUi.col(a, R.color.pn_text));
            b.setTextSize(17);
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(BottomScreen.keyGlyph(a, key, 26), null, null, null);
            b.setCompoundDrawablePadding(PUi.dp(a, 8));
        } else {
            PUi.Kind kind = first ? PUi.Kind.PRIMARY : PUi.Kind.TONAL;
            b = PUi.button(a, label, kind, l);
            if (icon != 0) {
                b.setCompoundDrawablesRelativeWithIntrinsicBounds(PUi.icon(a, icon, first ? R.color.pn_on_primary : R.color.pn_text), null, null, null);
                b.setCompoundDrawablePadding(PUi.dp(a, 8));
            }
        }
        b.setFocusable(false);   // the strip has the controller: A and Y are its keys
        return b;
    }

    // ---- The view, the buttons, the dock ----

    /** The page's scroll view (MainActivity's page) and its frame, where the dock, the name bar and the view's name float */
    private android.widget.ScrollView page() {
        for (android.view.ViewParent p = box == null ? null : box.getParent(); p != null; p = p.getParent()) if (p instanceof android.widget.ScrollView) return (android.widget.ScrollView) p;
        return null;
    }

    private FrameLayout frame() {
        android.widget.ScrollView s = page();
        return s != null && s.getParent() instanceof FrameLayout ? (FrameLayout) s.getParent() : null;
    }

    /** A phone held upright: the library's buttons are the dock's */
    private boolean docked() { Configuration c = a.getResources().getConfiguration(); return HomeViews.dock(c.screenWidthDp, c.screenHeightDp, c.smallestScreenWidthDp); }

    private int heightDp() { return a.getResources().getConfiguration().screenHeightDp; }

    private Tools dockTools;
    private HomeDock dockOwner;

    /** The header bar's buttons, or the dock's: what they say, and whether they show (a library with games; on a phone upright the dock, else the bar) */
    private void tools(List<Row> rows, boolean any) {
        boolean docked = docked(), several = rows.size() > 1, canBuildAll = any && offersBuildAll(rows);
        if (headerTools != null) headerTools.show(a, find, view, HomeViews.tools(any && !docked, several, !find.isEmpty(), canBuildAll));
        FrameLayout f = frame();
        HomeDock d = docked && any && f != null ? HomeDock.in(f) : HomeDock.of(f);
        if (d == null) return;
        if (d != dockOwner) {   // a new page, a new dock: its own buttons
            dockOwner = d;
            dockTools = new Tools(a, true);
            d.buttons(dockTools.find, dockTools.sort, dockTools.view, dockTools.buildAll);
        }
        d.shown(docked && any);
        if (docked && any) { dockTools.show(a, find, view, HomeViews.tools(true, several, !find.isEmpty(), canBuildAll)); d.follow(page()); }
    }

    /** A phone upright: room under the last row for the dock, so nothing stays under it */
    private void dockRoom(boolean any) {
        HomeDock d = HomeDock.of(frame());
        if (!any || d == null || d.getVisibility() != View.VISIBLE) return;
        View room = new View(a);
        box.addView(room, new LinearLayout.LayoutParams(1, d.room()));
    }

    /** Find matched nothing: a sentence and Clear instead of an empty page */
    private void noHit() {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView t = PUi.body(a, "No game's name has “" + find + "”.");
        t.setGravity(Gravity.CENTER);
        c.addView(t, PUi.fill());
        Button clear = PUi.button(a, "Clear", PUi.Kind.TONAL, v -> {
            Haptics.play(v, Haptics.Word.CLICK);
            find = "";
            HomeDock d = HomeDock.of(frame());
            if (d != null) d.close();
            animateNext = true;
            render();
        });
        clear.setOnKeyListener(shoulders);
        focusRing(clear, PUi.col(a, R.color.pn_tint));
        track(clear, "find_clear", null);
        int supported = AboutPage.matches(a, find);   // games this app builds that the player has not added: Settings › About › Games finds them
        if (supported == 0) PUi.add(c, clear, 12, PUi.wrap());
        else {
            TextView s = PUi.small(a, (supported == 1 ? "1 supported game matches" : supported + " supported games match") + " “" + find + "”.");
            s.setGravity(Gravity.CENTER);
            PUi.add(c, s, 6);
            String words = find;
            Button show = PUi.button(a, supported == 1 ? "Show it" : "Show them", PUi.Kind.TONAL, v -> {
                Haptics.play(v, Haptics.Word.CLICK);
                AboutPage.search(words);
                if (BottomScreen.toSettings()) SettingsPage.go(a, "About");
            });
            show.setOnKeyListener(shoulders);
            focusRing(show, PUi.col(a, R.color.pn_tint));
            track(show, "find_games", null);
            LinearLayout two = PUi.row(a);
            two.addView(clear, PUi.wrap());
            LinearLayout.LayoutParams sp = PUi.wrap();
            sp.setMarginStart(PUi.dp(a, 10));
            two.addView(show, sp);
            PUi.add(c, two, 12, PUi.wrap());
        }
        PUi.add(box, c, 32);
        if (firstCover == null) firstCover = clear;
    }

    /** Find: the dock's search field on a phone upright (it filters as one types), else the Find dialog */
    private void findPressed(boolean fromDock) {
        HomeDock d = HomeDock.of(frame());
        if (fromDock && d != null) {
            d.find(find, text -> { if (text.equals(find)) return; find = text; render(); }, this::render);
            return;
        }
        findDialog();
    }

    /** The View button: the next view; its name shows for a moment under the button (above the dock on a phone) */
    private void nextView(View anchor) {
        int next = HomeViews.next(HomeViews.of(PeanutsPrefs.homeView(a)));
        PeanutsPrefs.homeView(a, HomeViews.KEYS[next]);
        glide();
        HomeDock.toast(frame(), anchor, HomeViews.NAMES[next]);
    }

    /** A pinch's step: one column more (d 1) or fewer (d -1) in this view, kept; the covers glide to their new size. False at the view's end */
    private boolean zoom(int d) {
        String key = HomeViews.KEYS[view];
        int w = split ? gridDp() : widthDp();   // the width render() lays the grid out in (a split leaves the pane its room)
        int z = PeanutsPrefs.homeZoom(a, key), base = HomeViews.columns(view, w);
        int now = HomeViews.columns(view, w, z), want = HomeViews.columns(view, w, z + d);
        if (want == now) { Haptics.play(box, Haptics.Word.EDGE); return false; }
        PeanutsPrefs.homeZoom(a, key, want - base);
        Haptics.play(box, Haptics.Word.CLICK);
        glide();
        return true;
    }

    /** Another view was chosen: Home is drawn in it, and the covers in sight glide from their old places to their new ones (FlipCovers) */
    private void glide() {
        Map<String, android.graphics.Rect> was = FlipCovers.capture(frame(), tiles);
        animateNext = was.isEmpty();   // the glide is the change's motion; without it the rows enter as after a filter change
        render();
        FlipCovers.run(frame(), was, tiles, icons, PUi.dp(a, 16));
    }

    /**
     * The five views at once (the View button held, Settings › App › Look › Home view): the one in use is ticked; a choice is kept and Home shows it at once.
     * after: once a view was chosen (Settings writes its row again)
     */
    static void chooseView(Activity a, Runnable after) {
        int cur = HomeViews.of(PeanutsPrefs.homeView(a));
        Sheet.Body wrap = new Sheet.Body(a);
        android.widget.RadioGroup g = new android.widget.RadioGroup(a);
        for (int i = 0; i < HomeViews.COUNT; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(a);
            rb.setId(View.generateViewId());
            rb.setText(HomeViews.NAMES[i]);
            rb.setMinHeight(PUi.dp(a, 48));
            rb.setTag(i);
            Drawable d = CoverMarks.icon(a, HomeViews.ICONS[i], PUi.col(a, R.color.pn_text));
            if (d != null) { rb.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, d, null); rb.setCompoundDrawablePadding(PUi.dp(a, 12)); }
            g.addView(rb, new android.widget.RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (i == cur) rb.setChecked(true);
        }
        wrap.group(g);
        AlertDialog[] dlg = new AlertDialog[1];
        g.setOnCheckedChangeListener((x, id) -> {
            View v = g.findViewById(id);
            if (v == null) return;
            Haptics.play(v, Haptics.Word.CLICK);
            PeanutsPrefs.homeView(a, HomeViews.KEYS[(Integer) v.getTag()]);
            if (after != null) after.run();
            if (dlg[0] != null) v.postDelayed(dlg[0]::dismiss, 160);
        });
        dlg[0] = PUi.sheet(a, "Home view", wrap).setNegativeButton("Cancel", null).show();
    }

    /** The answer of BottomScreen.twoScreens may have changed (Bottom screen in Settings, the second screen off or on): Home is drawn again if it changed */
    static void screensChanged() {
        Library l = current;
        if (l != null && l.box != null && l.box.isAttachedToWindow()) l.render();
    }

    /** Allow unsigned build kits turned on or off, an unsigned kit accepted or removed (KitsUi, KitImportUi): Home draws the covers' Unsigned kit mark again */
    static void kitsChanged() {
        Library l = current;
        if (l != null && l.box != null) l.render();
    }

    /** What an Import again would add to a built game (GameSheet.found) */
    private UpdateFound.Found found(Row r) { return GameSheet.found(a, r.title); }

    /** The update's name as the game's page shows it (the profile's), else its number */
    private static String updateName(Row r, UpdateFound.Found f) {
        String n = r.title == null ? null : r.title.profileBuilds.get(f.update);
        return n != null && !n.isEmpty() ? n : String.valueOf(f.update);
    }

    /** Ask, then build: Build takes the finds in (Import again, whose build keeps what did not change), Play plays as it is, Not now asks no more for these */
    /**
     * Build kits for the games on Home (dev.peanuts.build.KitsAhead): every game's ID for the kits ready ahead, and the built ones' packs, whose newer kits
     * (Kits.fix) are looked for off the UI thread; a fix of what a build reads shows on its cover
     */
    private boolean everScannedHere;   // kits() waits for this Library's first scan: before it, Home's rows lack the folders' games

    private void kits() {
        List<String> ids = new ArrayList<>();
        Map<String, File> packs = new HashMap<>();
        for (Row r : rows()) {
            String id = r.id() == null ? "" : r.id().toUpperCase(java.util.Locale.ROOT);
            if (id.isEmpty()) continue;
            if (!ids.contains(id)) ids.add(id);
            File pack = r.entry != null && r.entry.packDir != null && !r.entry.packDir.isEmpty() ? new File(r.entry.packDir)   // (Kits.fix: none without the pack's kit record)
                    : r.title != null && r.title.status == LibraryScanner.Status.READY ? r.title.packDir : null;
            if (pack != null) packs.put(id, pack);
        }
        boolean remote = dev.peanuts.build.Kits.remote();
        if (remote) {
            SmallerApp.offer(a, ids, packs);   // the first start after an update from an app that carried the tables
            dev.peanuts.build.KitsAhead.library(a, ids, packs);   // a new game's kit comes now, the others with the daily check; the manifest once a start
        }
        new Thread(() -> {
            Map<String, String> fixes = new HashMap<>();
            java.util.Set<String> changed = new java.util.HashSet<>();
            for (Map.Entry<String, File> e : packs.entrySet()) {
                if (dev.peanuts.build.PnkStore.changedSince(a, e.getKey(), e.getValue())) changed.add(e.getKey());   // a .pnk kit installed, updated or removed since the build
                if (!remote) continue;
                String fix = dev.peanuts.build.KitsAhead.judged(a, e.getKey(), e.getValue(), s -> android.util.Log.i("PeanutsKits", s));   // a pending fix waits for its kit
                if (dev.peanuts.build.Kits.asks(fix)) fixes.put(e.getKey(), fix);
            }
            UI.post(() -> {
                if (fixes.equals(kitFixes) && changed.equals(pnkChanged)) return;
                kitFixes.clear(); kitFixes.putAll(fixes);
                pnkChanged.clear(); pnkChanged.addAll(changed);
                packFits.clear();   // a newer kit can leave a built pack behind (Prepare.upToDate asks Kits.fix): Build all checks them again
                if (current == this) render();
            });
        }, "kits-fixes-home").start();
    }

    /**
     * What helps when a build stopped for a missing build kit (BuildListener.NO_KIT), on the build card and the Builds page: Try again, or before the player
     * allowed downloads the yes itself, and Use a kit file…. Both go on with the build (resume). Retry alone stopped again while downloads were off (#1377)
     */
    static View[] kitButtons(Activity a, Runnable resume, String titleId) {
        View left = dev.peanuts.build.Kits.allowed(a) ? PUi.button(a, "Try again", PUi.Kind.TONAL, v -> resume.run())
                : PUi.button(a, "Allow build kit downloads", PUi.Kind.TONAL, v -> {   // the player's yes to downloads of build kits (Kits.allowed): then the build goes on
                    if (dev.peanuts.build.Kits.allow(a, true)) dev.peanuts.build.KitsAhead.schedule(a);
                    resume.run();
                });
        return new View[] {left, PUi.button(a, "Use a kit file…", PUi.Kind.SOFT, Haptics.on(Haptics.Word.CLICK, v -> kitFile(a, titleId, resume)))};
    }

    /** Use a kit file…: which file it is and where it comes from, then the file picker (a phone without internet, or a player who does not want downloads) */
    private static void kitFile(Activity a, String titleId, Runnable taken) {
        String name = dev.peanuts.build.Kits.fileName(a, titleId);
        if (name == null) { KitImportUi.pick(a, taken); return; }
        new Sheet(a).setTitle("Use a kit file")
                .setMessage("Download " + name + " on another device, copy it to this one, then pick it here. It is in the release called kits on Peanuts Native's GitHub page.")
                .setPositiveButton("Pick the file", (d, w) -> KitImportUi.pick(a, taken))
                .setNeutralButton("Open that page", (d, w) -> {
                    try { a.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(KITS_PAGE))); }
                    catch (RuntimeException e) { Toasts.makeText(a, "This device has no browser.", Toast.LENGTH_LONG).show(); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private static final String KITS_PAGE = dev.peanuts.build.Kits.PAGE;

    /**
     * The cover's question about a newer build kit (Kits.fix): the step it needs (update the shaders, rebuild the code, or both: the build keeps what did not
     * change), or play the game as it is built
     */
    private void askKitFix(Row r) {
        if (kitChanged(r)) {   // the .pnk kit the player installed, updated or removed: the build is of another kit
            PUi.sheet(a, "Build " + r.name() + " again?", wrapText(dev.peanuts.build.PnkStore.KIT_CHANGED + " Your game files and saves stay as they are."))
                    .setPositiveButton("Rebuild now", (x, w) -> resumeBuild(r.title))
                    .setNegativeButton("Play now", (x, w) -> { if (r.game != null) play(r); else render(); }).show();
            return;
        }
        String now = dev.peanuts.build.Kits.version(a, r.id());
        String[] step = dev.peanuts.build.Kits.fixStep(kitFixes.get(r.id()));
        String what = "Build kit " + now + " changes how " + r.name() + " is built. " + step[1] + " Your game files and saves stay as they are.";
        Sheet.Body wrap = new Sheet.Body(a);
        wrap.text(what);
        java.util.List<dev.peanuts.build.KitNotes.Version> h = dev.peanuts.build.Kits.history(a, r.id());
        if (!h.isEmpty() && h.get(0).version.equals(now)) wrap.group(KitsUi.version(a, null, null, h.get(0).notes, false));
        AlertDialog.Builder d = PUi.sheet(a, "A fix for " + r.name() + " is ready", wrap)
                .setPositiveButton(step[0], (x, w) -> resumeBuild(r.title))
                .setNegativeButton("Play now", (x, w) -> { PeanutsPrefs.kitFixSeen(a, r.id(), today()); if (r.game != null) play(r); else render(); });
        if (!h.isEmpty())
            d.setNeutralButton("What's new", (x, w) -> KitsUi.history(a, r.id(), r.name(), dev.peanuts.build.Kits.keptVersion(r.title != null ? r.title.packDir : null)));
        d.show();
    }

    private Sheet.Body wrapText(String text) { Sheet.Body b = new Sheet.Body(a); b.text(text); return b; }

    private static long today() { return System.currentTimeMillis() / 86_400_000L; }

    /** A built game whose newer build kit (kits()) is not put off for today: its cover and card say "A fix is ready", A asks (askKitFix) */
    /**
     * The pack Kits.mark reads (its kit record says whether an unsigned kit built it): upstream's own entry first, as kits() and the control interface's status
     * take it, else the scan's. Before the first scan a listed game has no title, and a title's packDir is set only when upstream's entry is ready, so the
     * scan's alone left the cover without Needs a signed kit that its page shows
     */
    private static File markPack(Row r) {
        if (r.entry != null && r.entry.packDir != null && !r.entry.packDir.isEmpty()) return new File(r.entry.packDir);
        return r.title != null ? r.title.packDir : null;
    }

    private boolean kitFix(Row r) { return r.status() == READY && (kitChanged(r) || kitFixes.containsKey(r.id()) && PeanutsPrefs.kitFixSeen(a, r.id()) != today()); }

    /** A built game whose .pnk kit changed since its build (kits(), PnkStore.changedSince): it needs a build, which "Play now" does not put off */
    private static boolean kitChanged(Row r) { return r.status() == READY && r.id() != null && pnkChanged.contains(r.id().toUpperCase(java.util.Locale.ROOT)); }

    private void askFound(Row r, UpdateFound.Found f) {
        AlertDialog.Builder d = new Sheet(a).setTitle(UpdateFound.what(f, updateName(r, f))).setMessage(UpdateFound.ask(f, r.name()))
                .setPositiveButton("Build", (x, w) -> GameSheet.importAgain(a, this, r.title, CompanionPort.forTitle(catalog, r.id()), null, f, false))
                .setNegativeButton("Not now", (x, w) -> { PeanutsPrefs.foundSeen(a, r.id(), f.key()); render(); });
        if (r.game != null) d.setNeutralButton("Play", (x, w) -> play(r));
        d.show();
    }

    /** Play for a listed, ready game: Banana's own launch (the pack search, the checks, its dialogs); its Manage sheet if that cannot be reached */
    private void play(Row r) {
        if (dev.peanuts.build.Kits.MARK_OFF.equals(dev.peanuts.build.Kits.mark(a, r.id(), markPack(r)))) {   // built with an unsigned kit, now off
            AlertDialog.Builder d = new Sheet(a).setTitle(r.name() + " needs a signed kit")
                    .setMessage("It was built with an unsigned build kit, and Allow unsigned build kits is off. Rebuild it with its signed kit, or turn unsigned kits on again "
                            + "in Settings › App › Build kits. Nothing was deleted.")
                    .setNegativeButton("Cancel", null);
            if (r.title != null) d.setPositiveButton("Rebuild", (x, w) -> resumeBuild(r.title));
            d.show();
            return;
        }
        // PN_BUILD_ID as the scan sets it: a game added without a folder scan (picked, or by adb) has none, and a companion module that lists whole build ids refuses it
        File dump = r.title != null && r.title.launch != null ? r.title.launch : r.entry != null && r.entry.gameDir != null && !r.entry.gameDir.isEmpty() ? new File(r.entry.gameDir) : null;
        if (dump != null) dev.peanuts.build.GameEnv.ensureBuildId(a, r.id(), dump);
        FontGate.check(a, r.id(), r.name(), () -> {
            played = r.id(); playedAt = android.os.SystemClock.uptimeMillis();   // Home's next resume puts the focus on this cover (watch)
            LaunchLift.arm(a, tiles.get(r.id()), r.id(), r.name());   // the cover lifts into the start screen once the game really starts (Screens.startGame)
            BottomScreen.launching(r.id(), r.name(), icons.get(r.id()), startsPage(r));
            if (Upstream.launch(a, r.game)) Motion.launched(a);
            else { BottomScreen.launchCancelled(); Haptics.play(anchor(), Haptics.Word.REJECT); manage.accept(r.game); }
        });
    }

    /** The green two-screen badge, bottom-right of a cover whose game has a companion installed (above the strip while it builds) */
    private View companionBadge(boolean aboveStrip) {
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setBackground(PUi.round(PUi.col(a, R.color.pn_leaf), PUi.dp(a, 6), 0, 0));
        v.setElevation(PUi.dp(a, 1));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (int i = 0; i < 2; i++) {
            View s = new View(a);
            s.setBackground(PUi.round(PUi.col(a, R.color.pn_on_leaf), PUi.dp(a, 1), 0, 0));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(PUi.dp(a, 12), PUi.dp(a, 5));
            if (i > 0) lp.topMargin = PUi.dp(a, 2);
            v.addView(s, lp);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(PUi.dp(a, 22), PUi.dp(a, 22), Gravity.BOTTOM | Gravity.END);
        int p8 = PUi.dp(a, 8);
        lp.setMargins(p8, p8, p8, aboveStrip ? PUi.dp(a, 20) : p8);
        v.setLayoutParams(lp);
        return v;
    }

    /** A row's companion root: the scanned title's, else the "peanuts" folder beside a listed game's pack; null when neither is known */
    private static File companionRoot(Row r) {
        File pack = r.title == null && !r.entry.packDir.isEmpty() ? new File(r.entry.packDir) : null;
        return r.title != null ? r.title.companionRoot() : pack == null || pack.getParentFile() == null ? null : new File(pack.getParentFile(), "peanuts");
    }

    /**
     * The game's process shows the start page on the bottom screen: for its companion, or while its start screen waits for the first frame when the game keeps
     * its cover there (Settings › Screens › Games without a companion, GameScreen.apply)
     */
    private boolean startsPage(Row r) {
        return startsCompanion(r) || PeanutsPrefs.bottomScreenInGames(a) && dev.peanuts.smooth.Smooth.hides(a, dev.peanuts.smooth.SmoothItems.START_LOG);
    }

    /** As the game's process decides (Companion.firstPage): a package beside the pack names this title, its second screen is not Off */
    private boolean startsCompanion(Row r) {
        if (dev.peanuts.settings.CompanionSection.secondScreen(a, r.id()).equals(dev.peanuts.settings.CompanionSection.OFF)) return false;
        File root = companionRoot(r);
        return root != null && dev.peanuts.settings.CompanionSection.packageFor(root, r.id()) != null;
    }

    /** Whether a companion is installed for this title (Installer.installedVersion under the title's companion root), cached until the next scan or build */
    private boolean companionInstalled(Row r) {
        Boolean c = companions.get(r.id());
        if (c == null) {
            CompanionPort.Item it = CompanionPort.forTitle(catalog, r.id());
            File root = companionRoot(r);
            c = it != null && root != null && CompanionPort.installedVersion(root, it.packageName) != null;
            companions.put(r.id(), c);
        }
        return c;
    }

    // ---- Bottom screen ----

    /** Asks first, Cancel focused */
    private Runnable stopAsk(String name) {
        return () -> PUi.confirmDanger(a, "Stop the build?", "The build of " + name + " stops. What it made so far is kept, and the next build goes on from there.",
                "Stop", () -> { Haptics.play(anchor(), Haptics.Word.CLICK); BuildPipeline.cancel(a); });
    }

    /** The focused cover's card; A = the cover's tap, Y = its second action */
    private void bottom(Row r, Runnable tap, Runnable hold) {
        BottomScreen.Card k = new BottomScreen.Card();
        k.titleId = r.id(); k.name = r.name(); k.icon = icons.get(r.id());
        Integer at = gridPos.get(r.id());
        k.pos = at == null ? -1 : at; k.cols = gridCols;
        int st = r.status();
        BuildQueue.Item qi = isBuilding(r) && !(r.game != null && shows.test(r.game)) ? queueItem(r.id()) : null;
        if (qi != null && qi.waiting()) {   // waits in the build queue (issue #348): its place, and A removes it
            k.kind = BottomScreen.Card.K_BUILD; k.queued = true;
            k.state = queuedWords(qi);
            k.found = "It builds when the games before it are done.";
            k.primary = tap; k.primaryLabel = "Open Builds";   // A: the cover's tap
            k.second = () -> removeAsk(qi); k.secondLabel = "Remove from queue";   // Y: as Stop is a building cover's Y
            BottomScreen.focus(k, null);
            return;
        }
        if (isBuilding(r)) {
            k.kind = BottomScreen.Card.K_BUILDING;
            BottomScreen.focus(k, qi != null ? buildInfo(stoppedBuild(qi), r.name()) : buildInfo(r.id(), r.name()));
            return;
        }
        if (st == READY) {
            k.kind = BottomScreen.Card.K_READY; k.state = "Ready";
            k.companion = companionVersion(r); k.played = r.used(); k.play = play(r.id());
            k.primary = tap; k.primaryLabel = r.game != null ? "Play" : "Open"; k.primaryIcon = r.game != null ? R.drawable.ic_play : 0;
            if (r.game != null) { k.second = hold; k.secondLabel = "Game page"; k.together = together(r, () -> bottom(r, tap, hold)); }
            UpdateFound.Found f = found(r);   // as on the cover: what was found, and A asks first while it is not "Not now"
            if (f != null) {
                boolean ask = !f.key().equals(PeanutsPrefs.foundSeen(a, r.id()));
                k.update = UpdateFound.what(f, updateName(r, f)) + (ask ? "" : ", for later");
                if (ask) { k.primaryLabel = "Update…"; k.primaryIcon = R.drawable.ic_build; }
            } else if (kitFix(r)) { k.update = kitChanged(r) ? "The build kit changed" : "A fix is ready"; k.primaryLabel = "Rebuild…"; k.primaryIcon = R.drawable.ic_build; }   // A asks, as on the cover
        } else if (st == BUILD) {
            k.kind = BottomScreen.Card.K_BUILD;
            LibraryScanner.VersionState vs = r.title != null ? r.title.versionState : r.directMissing() ? LibraryScanner.VersionState.FILE_GONE : LibraryScanner.VersionState.UNKNOWN;
            k.state = vs == LibraryScanner.VersionState.FILE_GONE ? "File gone" : vs == LibraryScanner.VersionState.UNSUPPORTED ? "Wrong version" : "Build needed";
            k.found = vs == LibraryScanner.VersionState.FILE_GONE ? "Its file is no longer where it was found." : found(r.title);
            k.primary = tap; k.primaryLabel = "Build…"; k.primaryIcon = R.drawable.ic_build;   // the sheet, as the tap
        } else {
            k.kind = BottomScreen.Card.K_NO_PROFILE; k.state = a.getString(R.string.not_supported_yet);
            if (r.game != null) { k.second = hold; k.secondLabel = "Game page"; }
        }
        String unsignedMark = dev.peanuts.build.Kits.mark(a, r.id(), markPack(r));   // as on the cover
        if (unsignedMark != null) k.state = k.state == null || k.state.isEmpty() ? unsignedMark : k.state + ", " + unsignedMark;
        BottomScreen.focus(k, null);
    }

    /**
     * Peanuts Local (T2): Play together for a ready game whose main imports nn::ldn, the game page's sheet with Home's own Play; null for any other game, or
     * while its pack is read (then again: the card made anew, if its cover still has the focus)
     */
    private Runnable together(Row r, Runnable again) {
        Upstream.Entry e = r.entry;
        if (e == null || e.gameDir == null || e.gameDir.isEmpty() || e.packDir == null || e.packDir.isEmpty()) return null;
        Boolean on = dev.peanuts.local.PlayTogether.offered(r.id(), e.packDir, () -> { if (BottomScreen.shows(r.id())) again.run(); });
        return Boolean.TRUE.equals(on) ? () -> dev.peanuts.local.PlayTogether.open(a, r.id(), r.name(), e.gameDir, e.packDir, () -> play(r)) : null;
    }

    /** Build page; upstream's Prepare only points to its card */
    private BottomScreen.BuildInfo buildInfo(String titleId, String name) {
        BottomScreen.BuildInfo i = new BottomScreen.BuildInfo();
        i.titleId = titleId; i.name = name; i.icon = icons.get(titleId);
        i.open = () -> BuildsPage.open(a, titleId);
        i.screensOff = () -> ScreensOff.show(a);
        Build b = build;
        if (b == null || !titleId.equalsIgnoreCase(b.titleId)) {
            i.step = PUi.joined("Building", "in progress"); i.body = "Builds shows how far it is."; i.indeterminate = true;
            return i;
        }
        return buildInfo(b, i);
    }

    /** The bottom screen's page of a build the queue stopped (its item, not the build card's own) */
    private BottomScreen.BuildInfo buildInfo(Build b, String name) {
        BottomScreen.BuildInfo i = new BottomScreen.BuildInfo();
        i.titleId = b.titleId; i.name = name; i.icon = icons.get(b.titleId);
        i.open = () -> BuildsPage.open(a, b.titleId);
        i.screensOff = () -> ScreensOff.show(a);
        return buildInfo(b, i);
    }

    private BottomScreen.BuildInfo buildInfo(Build b, BottomScreen.BuildInfo i) {
        String name = i.name;
        i.percent = b.percent; i.failed = b.failed; i.step = stepWords(b);
        if (b.failed) {
            // details and fixes stay on the build card
            i.body = BuildListener.CANCELLED.equals(b.code) ? "The build stopped. Resume in Builds goes on from there." : "The build stopped. Builds says why and what helps.";
        } else {
            String d = b.detail.trim();
            i.body = (d.isEmpty() ? "Working" : d.endsWith(".") ? d.substring(0, d.length() - 1) : d) + ". It goes on with the screens off.";
            i.stop = stopAsk(name);
        }
        return i;
    }

    private void pushBuild() {
        Build b = build;
        if (b == null) { BottomScreen.build(null); return; }
        LibraryScanner.Title t = titleFor(b.titleId);
        BottomScreen.build(buildInfo(b.titleId, t != null ? t.name : b.name));
    }

    /** "Found the game and update 1.4.1." */
    private String found(LibraryScanner.Title t) {
        if (t == null || t.base == null) return "";
        if (t.versionState == LibraryScanner.VersionState.FILE_GONE) return "Its file is no longer where it was found.";
        LibraryScanner.Source up = LibraryScanner.update(a, t);   // the one that goes in (issue #867)
        long u = up == null ? 0 : up.version;
        List<String> items = new ArrayList<>();
        // a dump folder carries its update inside
        items.add(u == 0 && LibraryScanner.baseVersion(t) > 0 ? "the game at " + versionWords(t, LibraryScanner.baseVersion(t)) : "the game");
        if (u > 0) items.add("update " + versionWords(t, u));
        dev.peanuts.build.FileChoice c = GameSheet.choice(a, t);
        java.util.Set<String> dlc = new HashSet<>();
        for (LibraryScanner.Source d : t.dlcs) if (c.dlc(d.titleId)) dlc.add(d.titleId);
        int n = dlc.size();
        if (n > 0) items.add(n == 1 ? "1 DLC" : n + " DLC");
        StringBuilder s = new StringBuilder("Found ");
        for (int i = 0; i < items.size(); i++) s.append(i == 0 ? "" : i == items.size() - 1 ? " and " : ", ").append(items.get(i));
        s.append('.');
        if (t.versionState == LibraryScanner.VersionState.UNSUPPORTED && t.recommendedVersion > 0) s.append(" This app supports ").append(versionWords(t, t.recommendedVersion)).append('.');
        return s.toString();
    }

    /** "1.4.1" if the profile names it, else "v5" */
    private static String versionWords(LibraryScanner.Title t, long v) {
        String d = t.supportedBuilds.get(v);
        if (d != null && !d.isEmpty()) return d;
        return (v & 0xFFFF) == 0 ? "v" + (v >> 16) : "v" + v;
    }

    private final Map<String, String> companionVersions = new HashMap<>();
    private final Map<String, Integer> gridPos = new HashMap<>();   // cover order: the bottom screen slides the way the D-pad went
    private int gridCols = 1;

    /** Installed companion version, null if none; cached like companionInstalled */
    private String companionVersion(Row r) {
        boolean fresh = !companions.containsKey(r.id());
        if (!companionInstalled(r)) return null;
        String v = fresh ? null : companionVersions.get(r.id());
        if (v == null) {
            CompanionPort.Item it = CompanionPort.forTitle(catalog, r.id());
            File root = companionRoot(r);
            v = it == null || root == null ? null : CompanionPort.installedVersion(root, it.packageName);
            if (v == null) v = "";
            companionVersions.put(r.id(), v);
        }
        return v.isEmpty() ? null : v;
    }

    // ---- The build card (Ondevice's shape) ----

    private static CharSequence stepWords(Build b) {
        if (b.failed) return "Build stopped";
        switch (b.step) {
            case "prepare": return PUi.joined("Building", "making the game");
            case "companion": return PUi.joined("Building", "installing the dual-screen companion");
            case "done": return "Ready";
            default: return PUi.joined("Building", "importing the game");
        }
    }

    private View buildCard(Build b) {
        LibraryScanner.Title t = titleFor(b.titleId);
        String name = t != null ? t.name : b.name;
        LinearLayout c = PUi.card(a);
        int p16 = PUi.dp(a, 16);
        c.setPadding(p16, p16, p16, p16);
        LinearLayout top = PUi.row(a);
        TextView tile = PUi.tile(a, name, 52);
        Bitmap bm = icons.get(b.titleId);
        if (bm != null) PUi.tileIcon(tile, bm);
        tiles.put(b.titleId, tile);
        top.addView(tile);
        LinearLayout info = new LinearLayout(a);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(PUi.dp(a, 14), 0, PUi.dp(a, 4), 0);
        TextView n = PUi.text(a, name, 17, R.color.pn_text, 700);
        n.setMaxLines(2);
        n.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(n);
        CharSequence about = t == null ? "" : PUi.joined(t.versionText(), t.base != null ? t.base.publisher : null);
        if (about.length() > 0) info.addView(PUi.small(a, about));
        buildStatus = PUi.status(a, "", R.color.pn_accent);
        buildStatus.setPadding(0, PUi.dp(a, 2), 0, 0);
        info.addView(buildStatus);
        top.addView(info, PUi.weight());
        top.addView(PUi.more(a, "Manage " + name, Haptics.on(Haptics.Word.CLICK, v -> { if (t != null) sheet(t); })));
        c.addView(top);
        buildBody = PUi.body(a, "");
        PUi.add(c, buildBody, 12);
        buildBar = Strip.card(a);
        buildBar.setMax(100);
        PUi.add(c, buildBar, 10);
        buildPct = PUi.small(a, "");
        PUi.add(c, buildPct, 6);
        PUi.Details details = PUi.details(a, b.failed ? b.error : "");
        PUi.add(c, details, 4);
        View right;
        View left;
        if (b.failed) {
            // Every button here must do what its label says (found in review — before this, "Build anyway"/"Pick the recommended
            // update"/"Pick the file again"/"Resume" all just reopened the sheet, same as plain "Retry"). Only two actions are actually honest to offer from
            // the card without a file picker of its own: open the sheet (unchanged — it already has the Version row, the re-pick chevrons and the relabeled
            // Build/"Build anyway" button, so "open the sheet" is never a dead end), or really resume the job (now implemented, below)
            Runnable openSheet = () -> { if (t != null) sheet(t); };
            String code = b.reimport && b.step.equals("import") && !BuildListener.OUT_OF_SPACE.equals(b.code) ? BuildListener.FILE_MISSING : b.code;   // an import again that stopped: the sheet has Import again; Resume would build from the old .nup
            switch (code) {
                case BuildListener.ADDON_MISSING: {
                    // Prepare stopped and asks (dev.peanuts.build.AutoRelax): the shaders come with add-on content that was not imported. What mends it, by
                    // what is there: no update and DLC folder set, its folder picker; DLC found for the game, Import again; else the sheet (its DLC row adds a file).
                    // Try anyway is the other choice, asked once with what it costs
                    boolean nup = t != null && t.base != null && t.base.canReimport();
                    if (nup && PeanutsPrefs.addonDirs(a).isEmpty() && !GameSheet.dlcFound(t))
                        left = PUi.button(a, "Add a DLC folder", PUi.Kind.TONAL, Haptics.on(Haptics.Word.TICK, v -> LibraryFolders.pick(a, dev.peanuts.folders.FolderKinds.ADDONS, false)));
                    else if (nup && GameSheet.dlcFound(t))
                        left = PUi.button(a, "Import again with DLC", PUi.Kind.TONAL, Haptics.on(Haptics.Word.TICK, v -> GameSheet.importAgain(a, this, t, CompanionPort.forTitle(catalog, t.titleId), null)));
                    else left = PUi.button(a, "Open the game page", PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    right = PUi.button(a, "Try anyway", PUi.Kind.SOFT, v -> PUi.confirmDanger(a, "Try anyway?", "This builds " + name + " without the shaders that come with its DLC. "
                            + "The base game runs, and what the DLC adds is drawn without them. Import again with DLC makes them later. "
                            + "Your game files and saves do not change.", "Try anyway", () -> tryAnyway(t)));
                    break;
                }
                case BuildListener.FILE_MISSING:
                case BuildListener.FILE_DAMAGED:
                case BuildListener.WRONG_VERSION:
                case BuildListener.INVALID_DUMP:
                case BuildListener.VERSION_UNPLAYABLE:   // the update it plays from is added there; Retry stops the same way (#2184)
                    left = PUi.button(a, "Open the game page", PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    right = null;
                    break;
                case BuildListener.OUT_OF_SPACE:
                    left = PUi.button(a, "Free up space", PUi.Kind.TONAL, v -> {
                        Haptics.play(v, Haptics.Word.CLICK);
                        try { a.startActivity(new android.content.Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)); }
                        catch (RuntimeException e) { Toasts.makeText(a, "Open Settings › Library › Storage to free some space.", Toast.LENGTH_LONG).show(); }
                    });
                    right = PUi.button(a, "Retry", PUi.Kind.SOFT, Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    break;
                case BuildListener.NO_KIT: {   // the build kit was not there and not downloaded: nothing was started
                    View[] k = kitButtons(a, () -> resumeBuild(t), b.titleId);
                    left = k[0];
                    right = k[1];
                    break;
                }
                case BuildListener.STALLED:
                case BuildListener.CANCELLED:
                    left = PUi.button(a, "Resume", PUi.Kind.TONAL, v -> resumeBuild(t));   // its haptic is resumeBuild's: the weighty word when it starts, the refusal when not
                    right = null;
                    break;
                default:
                    left = PUi.button(a, "Retry", PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> openSheet.run()));
                    right = null;
            }
        } else {
            left = PUi.button(a, "Open Builds", PUi.Kind.TONAL, Haptics.on(Haptics.Word.CLICK, v -> BuildsPage.open(a, b.titleId)));
            right = PUi.button(a, "Stop", PUi.Kind.SOFT, v -> stopAsk(name).run());
        }
        PUi.add(c, PUi.pair(a, left, right), 14);
        // a heat pause Go on anyway lifts (#803): the card's own button, first under the bar; the body says why (Prepare.pausedLine)
        if (!b.failed) {
            buildGoOn = PUi.button(a, "Go on anyway", PUi.Kind.PRIMARY, v -> { Haptics.play(v, Haptics.Word.HEAVY); BuildPipeline.goOnAnyway(a); v.setVisibility(View.GONE); });
            buildGoOn.setContentDescription("Go on anyway: build " + name + " without pausing for heat");
            buildGoOn.setVisibility(View.GONE);
            PUi.add(c, buildGoOn, 10);
        }
        if (!b.failed && docked()) {   // a phone upright has no Screens off in its header: it is here
            Button off = PUi.button(a, "Screens off", PUi.Kind.QUIET, Haptics.on(Haptics.Word.CLICK, v -> ScreensOff.show(a)));
            off.setCompoundDrawablesRelativeWithIntrinsicBounds(PUi.icon(a, R.drawable.ic_screens_off, R.color.pn_accent), null, null, null);
            off.setCompoundDrawablePadding(PUi.dp(a, 6));
            PUi.add(c, off, 8, PUi.wrap());
        }
        // a build that stopped or failed: its build log, or its newest game run when it has one too (BuildLogUi.shareLog asks which)
        if (b.failed) {
            LinearLayout quiet = PUi.row(a);
            quiet.addView(PUi.button(a, "Share log", PUi.Kind.QUIET, Haptics.on(Haptics.Word.TICK, v -> BuildLogUi.shareLog(a, b.titleId, name, null, null))), PUi.wrap());
            // the build queue keeps a stopped game's card until it is built again (issue #348): Dismiss lets it go, and nothing else changes
            BuildQueue q = BuildPipeline.queueNow();
            BuildQueue.Item qi = q == null ? null : q.get(b.id);
            if (qi != null && qi.stopped()) {
                LinearLayout.LayoutParams dl = PUi.wrap();
                dl.leftMargin = PUi.dp(a, 8);
                quiet.addView(PUi.button(a, "Dismiss", PUi.Kind.QUIET, v -> {
                    Haptics.play(v, Haptics.Word.TICK);
                    if (build != null && build.id == b.id) build = null;
                    if (!BuildPipeline.remove(a, b.id)) render();
                }), dl);
            }
            PUi.add(c, quiet, 8, PUi.wrap());
        }
        updateBuildCard(b, true);
        return c;
    }

    /** The build's state into the card and the cover that show it; fresh: the views were just built (a bar shows its value as it is, later values animate their fill) */
    private void updateBuildCard(Build b, boolean fresh) {
        if (coverPill != null && !b.failed) coverPill.percent(b.percent);   // the building cover's pill, Compact's words and the large cover's line (the Building filter not chosen)
        for (TextView w : new TextView[] {coverWords, factsBuild}) {
            if (w == null) continue;
            w.setText(b.failed ? "Build stopped" : PUi.joined("Building", b.percent + " %"));
            w.setTextColor(PUi.col(a, b.failed ? R.color.pn_danger : R.color.pn_accent));
        }
        if (buildStatus == null) return;
        PUi.status(buildStatus, stepWords(b), b.failed ? R.color.pn_danger : b.step.equals("done") ? R.color.pn_leaf : R.color.pn_accent);
        if (buildGoOn != null) buildGoOn.setVisibility(!b.failed && BuildPipeline.goOnOffered(b.titleId) ? View.VISIBLE : View.GONE);   // #803
        if (b.failed) {
            String first = b.error.split("\n")[0].trim();
            LibraryScanner.Title bt = titleFor(b.titleId);
            boolean btNup = bt != null && bt.base != null && bt.base.canReimport();
            String action = b.reimport && b.step.equals("import") && !BuildListener.OUT_OF_SPACE.equals(b.code) ? " Open the game page and tap Import again."
                    : BuildListener.ADDON_MISSING.equals(b.code) ? (btNup && PeanutsPrefs.addonDirs(a).isEmpty() && !GameSheet.dlcFound(bt) ? " No update and DLC folder is set. Tap Add a DLC folder, then import the game again."
                            : btNup && GameSheet.dlcFound(bt) ? " DLC for this game was found. Tap Import again with DLC to add it." : " Add the DLC on the game page's DLC card.")
                    : BuildListener.FILE_DAMAGED.equals(b.code) || BuildListener.NO_KIT.equals(b.code) || BuildListener.VERSION_UNPLAYABLE.equals(b.code) ? ""   // its message says what to do (Compressed.failure, Kits.fetch, PrepareText: the update to add)
                    : BuildListener.FILE_MISSING.equals(b.code) ? " Open the game page to pick the file again."
                    : BuildListener.WRONG_VERSION.equals(b.code) ? (first.contains("Build anyway") ? "" : " To try it anyway, open the game page and tap Build anyway. Or choose the version it recommends on its Update card.")
                    : BuildListener.INVALID_DUMP.equals(b.code) ? (bt != null && bt.base != null && dev.peanuts.build.VersionFolder.is(bt.base.file) ? ""   // its message says where the files go (GitHub issue #370)
                            : " Details says why. Open the game page to check the files, or dump the game again.")
                    : BuildListener.OUT_OF_SPACE.equals(b.code) ? (first.contains("Free up") || first.contains("Free some") ? "" : " Free up some space, then tap Retry.")   // the packer's own sentence says "Free some space" (PrepareText)
                    : BuildListener.STALLED.equals(b.code) || BuildListener.CANCELLED.equals(b.code) ? (first.contains("Resume") ? "" : " Tap Resume to go on from where it stopped.")
                    : BuildListener.TOOL_STOPPED.equals(b.code) || first.contains("Tap ") || first.contains(" tap ") ? "" : " Tap Retry to build again.";   // a first line that says what to tap gets no second instruction
            buildBody.setText((first.isEmpty() ? "The build stopped." : first) + action);
            buildBar.setVisibility(View.GONE);
            buildPct.setVisibility(View.GONE);
        } else {
            String d = b.detail.trim();
            buildBody.setText((d.isEmpty() ? "Working" : d.endsWith(".") ? d.substring(0, d.length() - 1) : d) + "." + GOES_ON);
            buildBar.setVisibility(View.VISIBLE);
            Motion.progress(buildBar, b.percent, fresh);
            buildPct.setVisibility(View.VISIBLE);
            buildPct.setText(b.percent + " %");
        }
    }

    // ---- The sheet and the build ----

    /** The game's page at its Build area (it was the game's sheet, a dialog) */
    private void sheet(LibraryScanner.Title t) {
        if (t == null) return;
        GameSheet.open(a, t.titleId);
    }

    /** Whether this title is being built now */
    boolean building(String titleId) { Build b = build; return b != null && !b.failed && b.titleId.equalsIgnoreCase(titleId); }

    /** Whether this title waits in the build queue: its item (its place), else null */
    static BuildQueue.Item queued(String titleId) { return BuildPipeline.queued(titleId); }

    /** The sheet's Build: the state to the pipeline, which builds it now or puts it into the queue; the card shows the rest. Returns why it could not start, or null */
    String startBuild(GameSheet.State s) { return startBuild(s, true); }

    /** Same: a toast says the place of a game that goes into the queue, and the notification permission is asked */
    String startBuild(GameSheet.State s, boolean say) {
        String why = refusal(s);
        if (why != null) return why;
        final int[] mine = {0};   // this request's id once the pipeline took it: its own end and progress go to the card of that build only
        int id = BuildPipeline.start(a, request(s), s.buildAnyway, startListener(mine));   // a refusal comes back through this (id 0); a started build's listener is attached in took
        mine[0] = id;
        if (id == 0) return null;   // the pipeline says why, in its own dialog
        took(s, id, say);
        render();
        if (say) askNotify();
        return null;
    }

    /**
     * Build all's games into the pipeline as one change ({@link BuildPipeline#startAll}): the queue's file written once and Home drawn once. One {@link
     * #startBuild} a game drew Home again for each of them, and the queue's watcher once more each (about 100 rebuilds of the whole grid for 50 games, on the
     * main thread). Returns how many build now or wait; a refusal by the pipeline says why in its own dialog, as startBuild's
     */
    private int startBuilds(List<GameSheet.State> states) {
        List<GameSheet.State> go = new ArrayList<>();
        List<BuildRequest> reqs = new ArrayList<>();
        List<Boolean> anyway = new ArrayList<>();
        List<BuildListener> ls = new ArrayList<>();
        List<int[]> mines = new ArrayList<>();
        for (GameSheet.State s : states) {
            if (refusal(s) != null) continue;
            int[] mine = {0};
            go.add(s); reqs.add(request(s)); anyway.add(s.buildAnyway); ls.add(startListener(mine)); mines.add(mine);
        }
        if (go.isEmpty()) return 0;
        int[] ids = BuildPipeline.startAll(a, reqs, anyway, ls);
        boolean any = false;
        for (int k = 0; k < ids.length; k++) {
            mines.get(k)[0] = ids[k];
            if (ids[k] != 0) { took(go.get(k), ids[k], false); any = true; }
        }
        int queued = 0;
        for (GameSheet.State s : states) if (building(s.titleId) || BuildPipeline.queued(s.titleId) != null) queued++;
        if (any && queued == 0) render();   // (the caller draws Home when a game builds or waits)
        return queued;
    }

    /** Why this game's build cannot start now, null when it can */
    private String refusal(GameSheet.State s) {
        if (building(s.titleId)) return s.name + " is being built now. Wait for it to finish.";
        if (dev.peanuts.pack.PackImport.busy(s.titleId)) return "Import pack is working on " + s.name + ". Wait for it to finish, then build.";   // GitHub issue #44: the import writes the pack folder this build would use
        // Keys and firmware fonts are a one-time setup requirement (owner, 2026-11-13), checked here as a cheap file-presence gate for every entry point
        // that can start a build (the sheet's Build/Build anyway/Rebuild, and Resume below): GameSheet already disables its Build button for the same
        // reason, so this is only a last line of defense, never a per-build re-validation against the importer.
        if (!PeanutsPrefs.hasKeys(a)) return "Add your keys first in Settings › Console, then build.";
        if (!PeanutsPrefs.hasFonts(a)) return "Add your firmware first in Settings › Console, then build.";
        return null;
    }

    /** The sheet's state as the pipeline's request */
    private BuildRequest request(GameSheet.State s) {
        BuildRequest r = new BuildRequest();
        r.titleId = s.titleId; r.name = s.name; r.base = s.base; r.update = s.update;
        r.plainNsp = s.plainNsp;
        r.dlcs = new ArrayList<>(s.dlcs);
        r.gameDir = PeanutsPrefs.homeFor(a, s.base);   // the game folder that holds the game's file, else the first (issue #546)
        r.buildDestination = PeanutsPrefs.chosenBuildDir(a, s.titleId);
        r.companionPackage = s.installCompanion ? s.companionPackage : null;
        r.take = s.take;
        r.replaceNup = s.replaceNup; r.deleteOldFirst = s.deleteOldFirst;   // Import again (GameSheet.importAgain)
        return r;
    }

    /** The listener a start hands the pipeline: a refusal (mine[0] still 0) in a dialog, else what it hears goes to the card of that build */
    private BuildListener startListener(int[] mine) {
        return new BuildListener() {
            @Override public void progress(String step, int percent, String detail) { if (mine[0] != 0) listener(mine[0]).progress(step, percent, detail); }
            @Override public void done(boolean ok, String message, String code) {
                if (mine[0] != 0) { listener(mine[0]).done(ok, message, code); return; }
                if (dev.peanuts.ctl.Ctl.buildRefused(message)) return;   // a control command asked for this build: the refusal is its answer, not a dialog
                Haptics.play(anchor(), Haptics.Word.REJECT);
                new Sheet(a).setTitle("Build").setMessage(message).setPositiveButton("OK", null).show();
            }
        };
    }

    /** The pipeline took the game (id): the build card when it starts now, else its place in the queue (a toast when say) */
    private void took(GameSheet.State s, int id, boolean say) {
        if (BuildPipeline.running() == id) {
            build = new Build(id, s.titleId, s.name);
            build.reimport = s.replaceNup != null;
            BuildPipeline.attach(id, listener(id));
        } else {   // into the build queue (issue #348): its cover says its place; the card follows it when it starts (followQueue)
            if (build != null && build.failed && build.titleId.equalsIgnoreCase(s.titleId)) build = null;   // its stopped card: this build stands for it
            BuildQueue.Item qi = BuildPipeline.queued(s.titleId);
            String p = qi == null || BuildPipeline.queueNow() == null ? "" : BuildPipeline.queueNow().placeText(qi);
            if (say) Toasts.makeText(a, s.name + (p.isEmpty() ? " waits in the build queue." : " is in the build queue, " + p + "."), Toast.LENGTH_LONG).show();
        }
    }

    /** The build's notifications (its progress, and its end while the app is not in front) need the permission; asked as upstream's Prepare asks (Ondevice) */
    private void askNotify() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)   // Android 12: no such permission, nothing to ask
            a.requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
    }

    /**
     * The failed card's "Resume" (STALLED/CANCELLED only): actually resumes the job instead of just reopening the sheet (found in review).
     * Rebuilds the same {@link GameSheet.State} the last build used, from the title and its persisted sheet choices (no open sheet needed — the job itself
     * was already saved by Prepare and picks up where it stopped, Prepare.java's job.json resume path), and hands it straight to {@link #startBuild}
     */
    void resumeBuild(LibraryScanner.Title t) {
        if (t == null) { Haptics.play(anchor(), Haptics.Word.REJECT); Toasts.makeText(a, "Open the game from Home to resume it.", Toast.LENGTH_LONG).show(); return; }
        if (GameSheet.differs(a, t)) { GameSheet.importAgain(a, this, t, CompanionPort.forTitle(catalog, t.titleId), null); return; }   // what goes in was changed since (issue #867)
        GameSheet.State s = GameSheet.resumeState(a, t, CompanionPort.forTitle(catalog, t.titleId));
        String why = startBuild(s);
        if (why != null) { Haptics.play(anchor(), Haptics.Word.REJECT); new Sheet(a).setTitle("Build").setMessage(why).setPositiveButton("OK", null).show(); }
        else if (building(t.titleId)) Haptics.play(anchor(), Haptics.Word.HEAVY);   // it started (a refusal by the pipeline says so in its own dialog)
    }

    /**
     * The build card's "Try anyway" after its question (ADDON_MISSING): the same build again with the player's consent, which Prepare gives the stopped job
     * (Prepare.run0: a failed job whose failure offers Try anyway). The control interface's job try_anyway comes the same way (CtlPort.build)
     */
    void tryAnyway(LibraryScanner.Title t) {
        if (t == null) { Haptics.play(anchor(), Haptics.Word.REJECT); Toasts.makeText(a, "Open the game from Home to try it anyway.", Toast.LENGTH_LONG).show(); return; }
        GameSheet.State s = GameSheet.resumeState(a, t, CompanionPort.forTitle(catalog, t.titleId));
        s.buildAnyway = true;
        String why = startBuild(s);
        if (why != null) { Haptics.play(anchor(), Haptics.Word.REJECT); new Sheet(a).setTitle("Build").setMessage(why).setPositiveButton("OK", null).show(); }
        else if (building(t.titleId)) Haptics.play(anchor(), Haptics.Word.HEAVY);
    }
}
