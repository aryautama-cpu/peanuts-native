package dev.peanuts.build;

import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import dev.peanuts.PeanutsPrefs;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * The build: a foreground service ("Building &lt;name&gt;" with a progress bar) in the launcher's process that runs the steps in order on one worker thread, each
 * resumable (a step whose output is there already is skipped):
 * <ol>
 * <li><b>import</b> — an NSP/XCI base becomes &lt;gameDir&gt;/&lt;Name&gt;/&lt;Name&gt;.nup with its update and DLC inside ({@link Importer}: dev.peanuts.importer.Native.writeNup
 *     after Native.keys on &lt;files&gt;/keys/prod.keys); skipped when the .nup is there and newer than every input. A .nup or a dump folder passes through.
 *     Import again ({@link Reimport}, {@link BuildRequest#replaceNup}) makes a .nup that is there anew: the new file is written beside it and takes its place
 *     only when the import is complete, and the pack made from the old file is marked ({@link PackNote}) so that Prepare makes its shaders again.</li>
 * <li><b>prepare</b> — the on-device Prepare ({@link Prepare}): upstream's job in &lt;dump&gt;/../&lt;title ID&gt;-work/ondevice/job.json, run by its PackService (":pack"),
 *     watched until the pack is done, then the game into the launcher's list.</li>
 * <li><b>companion</b> — the chosen catalog package into &lt;title ID&gt;-work/peanuts/&lt;Name&gt;/ ({@link Companions}); skipped when that version is installed.</li>
 * </ol>
 * The queue (issue #348, {@link BuildQueue}): a build asked while another runs waits its turn instead of being refused, and the queue is kept in the app's own
 * storage, so a killed app or process goes on with it (a sticky restart, or the next start of the app: {@link BuildPipeline#resume}). One game at a time, in order:
 * <ul>
 * <li>a game whose build fails or is stopped is marked (its build card says why), and the next one starts. So is one whose build crashes or hangs
 *     ({@link BuildWatch}: an Error is caught, a packer that hangs or ended and was not started again is stopped, a native crash while importing stops that
 *     game at once);</li>
 * <li>before each game the queue waits while the phone is hot or the battery is low and not charging (upstream's PackPolicy, the packer's own rule, with the
 *     Go on anyway remembered for the device, #93), while a game of this app runs (an import and a Prepare beside it take its memory: 8 GB phones, #124), and
 *     while a build with mods runs (it shares the packer); it goes on by itself;</li>
 * <li>a game whose .nup does not fit the free space of its folder, or whose pack would have less than {@link #MIN_PACK_FREE} to be made in, stops before anything
 *     is written;</li>
 * <li>the notification names the game and its place ("2 of 5"); Cancel stops this game, Cancel all the queue. Only the queue's end alerts, once, with what is
 *     ready and what stopped.</li>
 * </ul>
 * ACTION_CANCEL stops the running build between steps (the packer's job stays saved; the build card resumes it). Needs the manifest entry
 * (dev/peanuts/settings/HOOKS.md) and, for Android 13+, the notification permission for the bar to show.
 */
public final class BuildService extends Service {
    public static final String ACTION_BUILD = "dev.peanuts.build.BUILD", ACTION_CANCEL = "dev.peanuts.build.CANCEL", ACTION_CANCEL_ALL = "dev.peanuts.build.CANCEL_ALL",
            ACTION_GO_ON = "dev.peanuts.build.GO_ON", ACTION_PAUSE = "dev.peanuts.build.PAUSE";
    private static final String TAG = Prepare.TAG, CHANNEL = "peanuts_build";
    private static final int NOTE = 7001;
    private static final int PARKED = NOTE + 2;   // the night's wait without the service: its own id, as Android removes or posts NOTE late after stopForeground
    /** Below this much free space where the pack is made, Prepare is not started: no game's pack and its working files fit in less */
    static final long MIN_PACK_FREE = 512L * 1024 * 1024;
    /** How often a wait between two games looks again (the battery and thermal broadcasts wake it sooner) */
    private static final long WAIT_MS = 30_000;

    /** Whether this process has the service now (BuildPipeline.resume starts it when the queue has a game waiting and it does not) */
    static volatile boolean alive;

    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager nm;
    private Thread worker;   // the queue's worker; set and cleared on the main thread only (onStartCommand, the worker's end)
    private volatile Prepare prepare;
    // The game's percent by the time each part of its build takes (BuildPercent)
    private volatile BuildPercent percent = new BuildPercent(null, 0, false);
    private volatile boolean cancelled, cancelAll, timedOut, heatGoOn, pausing;
    private volatile boolean parked;   // the worker ended for the night's wait with an exact alarm set: the service ends, the alarm starts it again (nightAlarm)
    private volatile int id;
    private volatile String name = "";
    private boolean buildAnyway;   // this run's explicit consent (the item's Build anyway), never inferred
    private volatile boolean lastOk;
    private volatile String lastMessage = "";
    // The game's build log (BuildLog, Share build log): what this run did, in <app files>/build-logs/<title ID>.log beside logcat
    private volatile String logId;
    private int notCaptured;   // run-time shaders the capture start did not reach, left out of this build's pack (stepRuntimeShaders)
    private long runStart;
    private String logKey = "";
    private volatile boolean afterFailedPrepare;   // the companion installs after Prepare failed: the build stopped in Prepare, so its step stays Prepare's (#1442)
    // #2603: this run imports a .nup in place of playing the NSP/XCI directly because the game holds other programs this app runs (directTakes), with the .nup's
    // size for the card's words; and the direct folder the .nup replaces, which goes only once this build has ended ready
    private String nupForPrograms;
    private long nupForProgramsBytes;
    private File directToDrop;
    private int logBucket = -1;
    // The wait between two games: the readings PackPolicy decides on, what the queue waits for now
    private final Object waitLock = new Object();
    private volatile int batteryPct = 100, thermal;
    private volatile boolean charging = true;
    private volatile String waitReason;
    private boolean policyBroken;
    private PowerManager pm;
    private PowerManager.WakeLock wake;
    private final PowerManager.OnThermalStatusChangedListener thermalListener = s -> { thermal = s; wakeWait(); };
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { battery(i); wakeWait(); }
    };

    /** Runs the queue: the game just added, or the ones a killed process left */
    static Intent run(Context c) { return new Intent(c, BuildService.class).setAction(ACTION_BUILD); }

    @Override public void onCreate() {
        super.onCreate();
        alive = true;
        nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Building games", NotificationManager.IMPORTANCE_LOW));
        pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "peanuts:build");
        wake.setReferenceCounted(false);
        // From API 33 not exported; on Android 12 the app's signature permission (the system, which sends this, passes every permission check)
        battery(dev.peanuts.InternalBroadcast.register(this, batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED)));
        thermal = pm.getCurrentThermalStatus();
        pm.addThermalStatusListener(getMainExecutor(), thermalListener);
    }

    @Override public void onDestroy() {
        alive = false;
        try { unregisterReceiver(batteryReceiver); } catch (RuntimeException e) { /* not registered */ }
        pm.removeThermalStatusListener(thermalListener);
        if (wake.isHeld()) wake.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_BUILD : intent.getAction();   // no intent: Android started the service again after its process ended (sticky)
        if (ACTION_CANCEL.equals(action) || ACTION_CANCEL_ALL.equals(action) || ACTION_PAUSE.equals(action)) {
            if (ACTION_CANCEL_ALL.equals(action)) {
                cancelAll = true;
                int n = BuildPipeline.queue(this).removeWaiting();
                if (n > 0) Log.i(TAG, "queue: Cancel all: " + n + " waiting game" + (n == 1 ? "" : "s") + " removed");
                BuildPipeline.changed();
                wakeWait();
            }
            if (ACTION_PAUSE.equals(action)) {   // the control interface's job pause: the whole queue pauses, the game in hand goes on first at Resume
                pausing = true;
                BuildPipeline.queue(this).hold();
                BuildPipeline.changed();
                wakeWait();
            }
            if (id != 0) {   // a game runs: it stops between steps
                cancelled = true;
                Importer.cancel(true);   // an import stops within a second (issue #149; it used to run to its end first)
                Prepare p = prepare;
                if (p != null) {
                    boolean own = p.jobStarted();   // before its start the packer runs another game's job, which is not this Stop's
                    p.cancel();
                    if (own) pausePacker();   // the packer's job pauses too: it went on in the background, and the next game's Prepare would wait for it
                }
            }
            Thread w = worker;
            if (w != null) w.interrupt();
            else { unpark(this); stopSelf(startId); }   // Cancel all or Pause on a queue parked for the night
            return w != null ? START_STICKY : START_NOT_STICKY;
        }
        if (ACTION_GO_ON.equals(action)) {   // the wait's Go on anyway: the heat wait is lifted for this run of the queue (CRITICAL or worse still waits)
            heatGoOn = true;
            Log.i(TAG, "queue: Go on anyway (from the notification): the heat wait is lifted until the queue ends");
            wakeWait();
            if (worker == null) { stopSelf(startId); return START_NOT_STICKY; }   // a stale notification: nothing waits here
            return START_STICKY;
        }
        BuildQueue q = BuildPipeline.queue(this);
        try {
            BuildQueue.Item next = q.running() != null ? q.running() : q.next();
            String parkedFor = BuildPipeline.waitReason();   // a queue parked for the night keeps its wait's notification while it looks again
            startForeground(NOTE, next == null ? note(0, "Starting") : worker == null ? parkedFor != null ? waitNote(next, parkedFor) : note(next, 0, "Starting") : current(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            nm.cancel(PARKED);   // the service's own notification shows the wait now
        } catch (RuntimeException e) {   // ForegroundServiceStartNotAllowedException, or the manifest lacks the service type
            Log.w(TAG, "startForeground refused: " + e);
            BuildQueue.Item next = q.next();
            if (next != null) BuildLogShare.line(this, next.titleId(), "queue: Android refused the build's foreground service (" + e + "): the game waits in the queue until the app is opened");
            BuildPipeline.notStarted();
            if (worker == null) stopSelf(startId);
            return worker == null ? START_NOT_STICKY : START_STICKY;
        }
        if (worker != null) { wakeWait(); return START_STICKY; }   // the worker takes the new game when its turn comes; a wait looks again (a setting changed, the night's alarm)
        if (q.next() == null || q.held()) {   // nothing to do (a start from a stale queue, Cancel all came first, the queue is paused)
            unpark(this);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        cancelAll = false;
        timedOut = false;
        heatGoOn = false;
        pausing = false;
        nightAlarm(this, false);   // a parked queue runs again (Overnight off, the alarm itself): the worker sets the alarm anew if it parks again
        worker = new Thread(this::loop, "peanuts-build");
        worker.start();
        return START_STICKY;
    }

    /** Android 15+'s daily limit for dataSync services: the game that runs goes back to the front of the queue, and the service ends within the seconds Android gives */
    @Override public void onTimeout(int startId, int fgsType) {
        Log.w(TAG, "queue: Android's daily limit for builds was reached: the queue stops and goes on when the app is opened");
        timedOut = true;
        cancelAll = true;
        if (id != 0) {
            cancelled = true;
            Importer.cancel(true);
            Prepare p = prepare;
            if (p != null) p.cancel();
        }
        Thread w = worker;
        if (w != null) w.interrupt();
        wakeWait();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (w == null) stopSelf();
    }

    // ---- The queue ----

    /** The worker: one game after the other, each after its wait, until none waits or Cancel all */
    private void loop() {
        BuildQueue q = BuildPipeline.queue(this);
        if (q.saveFailed != null) Log.w(TAG, "queue: its file could not be written (" + q.saveFailed + ")");
        BuildQueue.Item last = null;
        try {
            prefetchKits(q);
            while (!cancelAll && !q.held()) {
                BuildQueue.Item next = q.next();
                if (next == null) break;
                if (!waitTurn(q, next) || q.held()) break;
                next = q.next();   // the one that waited may have been removed meanwhile
                if (next == null) break;
                runItem(q, next);
                last = next;
                Thread.interrupted();   // a Cancel meant for that game does not reach the next
            }
        } finally {
            wakeHeld(false);
            final BuildQueue.Item fl = last;
            main.post(() -> ended(q, fl));
        }
    }

    /** The worker's end, on the main thread: a game added after the worker looked runs on; else the end's notification, and the service stops */
    private void ended(BuildQueue q, BuildQueue.Item last) {
        worker = null;
        // parked for the night: the wait, its alarm and its notification stay (Overnight turned off meanwhile: the queue runs on)
        boolean park = parked && !cancelAll && !timedOut && !q.held() && q.next() != null && PeanutsPrefs.buildOvernight(this);
        parked = false;
        if (!park) {
            waitReason = null;
            nightAlarm(this, false);
            BuildPipeline.waiting(null, 0);
        }
        // a game added while the worker ended (Cancel all emptied the queue: one that waits now was added after it) runs on
        if (!park && !timedOut && !q.held() && q.next() != null) {
            cancelAll = false;
            pausing = false;
            worker = new Thread(this::loop, "peanuts-build");
            worker.start();
            return;
        }
        if (park) Log.i(TAG, "queue: parked until the night: the service ends, its alarm starts it again");
        else if (q.held() && q.next() != null) nm.notify(NOTE + 1, pausedNote(q));
        else if (last != null && !timedOut) {
            int total = q.total();
            if (total <= 1) nm.notify(NOTE + 1, done(lastOk, lastMessage, !lastOk && cancelled));   // one game: its own end, as before the queue
            else nm.notify(NOTE + 1, queueDone(q.readyCount() == total, q.summary(), cancelAll));
        }
        BuildPipeline.changed();
        stopForeground(STOP_FOREGROUND_REMOVE);
        nm.cancel(NOTE);   // a progress line posted after the daily limit took the service out of the foreground is not removed with it
        if (park) {   // the wait's notification without the service: the player may swipe it away
            Notification n = waitNote(q.next(), BuildQueue.WAIT_NIGHT);
            n.flags &= ~Notification.FLAG_ONGOING_EVENT;
            nm.notify(PARKED, n);   // under NOTE it was sometimes gone or ongoing: Android's removal (REMOVE) or late post (DETACH) of NOTE came after it (Thor run)
        }
        stopSelf();
    }

    /**
     * Waits before a game while the phone is hot or the battery low (PackPolicy), a game of this app runs, a build with mods runs, or a pack of this game is
     * being imported (Import pack, GitHub issue #44); true when the game may start, false when the queue is to stop (Cancel all, Android's daily limit)
     */
    private boolean waitTurn(BuildQueue q, BuildQueue.Item first) {
        String was = null;
        long hotSince = 0;   // when the heat wait began or was last at SEVERE or worse (uptime): it goes on at MODERATE only after PackPolicy.COOL_MS (#803)
        while (!cancelAll && !q.held()) {
            final BuildQueue.Item next = q.next();   // each round: the game it waited for may have been removed meanwhile (its pack import is then not waited for)
            if (next == null) return true;   // the loop finds nothing to run and ends
            if (!BuildQueue.WAIT_HEAT.equals(was) || thermal >= android.os.PowerManager.THERMAL_STATUS_SEVERE) hotSince = android.os.SystemClock.uptimeMillis();
            String r = waitFor(was, next, android.os.SystemClock.uptimeMillis() - hotSince);
            if (BuildQueue.WAIT_NIGHT.equals(was) && !BuildQueue.WAIT_NIGHT.equals(r)) nightAlarm(this, false);   // the night's wait is over (the night began, Overnight off): its alarm goes
            if (r == null) {
                if (was != null) {
                    BuildLogShare.line(this, next.titleId(), "queue: going on after the wait (" + was + "; " + readings() + ")");
                    Log.i(TAG, "queue: going on after the " + was + " wait: " + readings());
                }
                waitReason = null;
                BuildPipeline.waiting(null, 0);
                return true;
            }
            if (!r.equals(was) || next != first) {
                first = next;
                Log.i(TAG, "queue: waiting before " + next.name() + ": " + r + " (" + readings() + ")");
                BuildLogShare.line(this, next.titleId(), "queue: waiting before the build: " + BuildQueue.waitText(r) + " (" + readings() + ")");
                waitReason = r;
                BuildPipeline.waiting(r, next.id);
                main.post(() -> { if (worker != null) nm.notify(NOTE, waitNote(next, r)); });
            }
            // the night's wait parks the queue when its alarm is exact (Alarms & reminders allowed later: the next round parks it)
            if (r.equals(BuildQueue.WAIT_NIGHT) && (!r.equals(was) || BuildPipeline.exactAlarms(this)) && nightAlarm(this, true)) { parked = true; return false; }
            was = r;
            // a wait for the charger or the night lets the phone sleep: plugging it in wakes the wait, the night's alarm too
            wakeHeld(!r.equals(BuildQueue.WAIT_BATTERY) && !r.equals(BuildQueue.WAIT_CHARGER) && !r.equals(BuildQueue.WAIT_NIGHT));
            synchronized (waitLock) {
                try { waitLock.wait(WAIT_MS); } catch (InterruptedException e) { /* Cancel all, or the daily limit: the loop looks */ }
            }
        }
        return false;
    }

    /** What the queue waits for before next now, null when nothing: was is what it waited for at the last look (the heat wait lasts until MODERATE, PackPolicy) */
    private String waitFor(String was, BuildQueue.Item next, long hotMs) {
        String r = policy(BuildQueue.WAIT_HEAT.equals(was) ? "thermal" : BuildQueue.WAIT_BATTERY.equals(was) ? "battery" : null, hotMs);
        if ("battery".equals(r)) return BuildQueue.WAIT_BATTERY;
        if ("thermal".equals(r)) return BuildQueue.WAIT_HEAT;
        // the player's own waits (Settings › Library › Builds): night first, as plugging in does not end it
        if (PeanutsPrefs.buildOvernight(this) && !BuildQueue.night(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY))) return BuildQueue.WAIT_NIGHT;
        if (PeanutsPrefs.buildOnlyCharging(this) && !charging) return BuildQueue.WAIT_CHARGER;
        if (ModBuildPipeline.running() != 0) return BuildQueue.WAIT_MODS;
        if (gameRunning()) return BuildQueue.WAIT_GAME;
        if (dev.peanuts.pack.PackImport.busy(next.titleId())) return BuildQueue.WAIT_PACK;   // the import writes the pack folder this build would use (the sheet's Build waits the same way)
        return null;
    }

    /** Upstream's PackPolicy.reason (the packer's pause rule) on this service's readings: "battery", "thermal" or null */
    private String policy(String was, long hotMs) {
        boolean override = heatGoOn || heatGoOnRemembered();
        try {   // hotMs: how long the heat wait has lasted, for the pause's cool-down (PackPolicy.COOL_MS, #803)
            return (String) Upstream.call(Upstream.k("PackPolicy"), null, "reason", new Class<?>[] {int.class, boolean.class, int.class, String.class, boolean.class, long.class},
                    batteryPct, charging, thermal, was, override, hotMs);
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!policyBroken) { policyBroken = true; Log.w(TAG, "queue: the packer's pause rule cannot be read (" + e + "): the queue does not wait for heat or the battery"); }
            return null;
        }
    }

    /** Whether Go on anyway lifts this heat wait (PackPolicy.canOverride: not at CRITICAL or worse) */
    private boolean canGoOn() {
        try {
            return Boolean.TRUE.equals(Upstream.call(Upstream.k("PackPolicy"), null, "canOverride", new Class<?>[] {String.class, int.class}, "thermal", thermal));
        } catch (ReflectiveOperationException | RuntimeException e) { return false; }
    }

    /**
     * The packer's remembered Go on anyway (PackService's prefs peanuts_heat / go_on_anyway, #93), read from its file: the ":pack" process writes it,
     * and this process's own SharedPreferences would keep what it read first
     */
    private boolean heatGoOnRemembered() {
        File f = new File(getDataDir(), "shared_prefs/peanuts_heat.xml");
        try { return f.isFile() && new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).matches("(?s).*name=\"go_on_anyway\"\\s+value=\"true\".*"); }
        catch (IOException | RuntimeException e) { return false; }
    }

    /** Whether a game of this app runs (its ":game" process alive and not cached: GameActivity ends the process when the game closes) */
    private boolean gameRunning() {
        try {
            ActivityManager am = getSystemService(ActivityManager.class);
            List<ActivityManager.RunningAppProcessInfo> procs = am == null ? null : am.getRunningAppProcesses();
            if (procs == null) return false;
            String want = getPackageName() + ":game";
            for (ActivityManager.RunningAppProcessInfo p : procs) if (want.equals(p.processName) && p.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED) return true;
        } catch (RuntimeException e) { /* no answer: no wait */ }
        return false;
    }

    private void battery(Intent i) {
        if (i == null) return;
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level >= 0 && scale > 0) batteryPct = level * 100 / scale;
        charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    private String readings() {
        return "thermal status " + thermal + ", battery " + batteryPct + " %" + (charging ? ", charging" : "") + (heatGoOn ? ", Go on anyway" : "");
    }

    private void wakeWait() { synchronized (waitLock) { waitLock.notifyAll(); } }

    /**
     * The alarm at the start of Overnight's hours (BuildQueue.untilNight) while the queue waits for the night; true when it is exact. Exact (Alarms & reminders
     * allowed: Android 12 and 13 by themselves, 14+ when the player allows it, LibrarySettings asks): the queue parks, the service ends and the alarm starts it
     * again, so the day's wait does not count against Android 15+'s 6 hours a day of dataSync. Otherwise inexact, a few minutes late at most: the service waits
     * with the phone asleep (no wake lock) until the alarm's start wakes it (onStartCommand). shortcut: a restart of the phone drops the alarm, the queue then
     * goes on when the app is opened (as any queue after a restart); a boot receiver if players miss it
     */
    static boolean nightAlarm(Context c, boolean on) {
        android.app.AlarmManager am = c.getSystemService(android.app.AlarmManager.class);
        if (am == null) return false;
        PendingIntent pi = PendingIntent.getForegroundService(c, NIGHT_ALARM, run(c), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        long at = System.currentTimeMillis() + BuildQueue.untilNight(java.util.Calendar.getInstance());
        try {
            if (!on) am.cancel(pi);
            else if (am.canScheduleExactAlarms()) { am.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi); return true; }
            else am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, at, pi);
        } catch (RuntimeException e) { Log.w(TAG, "queue: the night's alarm: " + e); }
        return false;
    }

    /** A queue parked for the night with nothing left to wait (Cancel all, Pause, its last game removed): its alarm, its wait and its notification go */
    static void unpark(Context c) {
        BuildQueue q = BuildPipeline.queue(c);
        if (q.next() != null && !q.held()) return;
        nightAlarm(c, false);
        BuildPipeline.waiting(null, 0);
        NotificationManager n = c.getSystemService(NotificationManager.class);
        if (n != null) { n.cancel(NOTE); n.cancel(PARKED); }
    }

    private static final int NIGHT_ALARM = 20;   // its request code (openBuilds has 10 and 11, the actions 1 to 3)

    /** The packer's Pause for the job this game prepares (as its notification's Pause): its job is kept, the game's Resume goes on with it */
    private void pausePacker() {
        try {
            Class<?> s = Upstream.k("PackService");
            startService(new Intent(this, s).setAction(Upstream.str(Upstream.getStatic(s, "ACTION_PAUSE"))).putExtra(Upstream.str(Upstream.getStatic(s, "EXTRA_FROM")), "launcher"));
        } catch (ReflectiveOperationException | RuntimeException e) { Log.w(TAG, "the packer's pause: " + e); }
    }

    /** The partial wake lock: held while a game builds and while the queue waits for heat or a game, so the screen can be off all night; not while it waits for a charger */
    private void wakeHeld(boolean on) {
        try {
            if (on && !wake.isHeld()) wake.acquire(6 * 60 * 60 * 1000L);   // a long build is far shorter; a lock that outlives a stuck worker ends by itself
            else if (!on && wake.isHeld()) wake.release();
        } catch (RuntimeException e) { Log.w(TAG, "wake lock: " + e); }
    }

    /** One game of the queue: its build, then how it ended into the queue and to the screens that follow it */
    private void runItem(BuildQueue q, BuildQueue.Item next) {
        cancelled = false;   // before the id: a Cancel from here on is this game's
        // its last run ended with the app's process (the queue put it back at the front when the file was read): what ended it, before start() takes its time
        boolean cut = next.cut;
        next.cut = false;
        String cutStep = next.step;
        android.app.ApplicationExitInfo cutEnd = cut ? lastEnd(next.started) : null;
        q.start(next.id, System.currentTimeMillis());
        BuildQueue.Item got = q.get(next.id);   // the game asked again meanwhile keeps its place with the newer request
        final BuildQueue.Item it = got != null ? got : next;
        id = it.id;
        name = it.name();
        buildAnyway = it.buildAnyway;
        BuildPipeline.started(it.id, it.titleId(), name);
        wakeHeld(true);
        String place = q.placeText(it);
        main.post(() -> { if (worker != null) nm.notify(NOTE, note(it, 0, "Starting")); });
        int cutReason = cutEnd == null ? 0 : cutEnd.getReason();
        String cutThread = cutReason == BuildWatch.CRASH_NATIVE ? crashThread(cutEnd) : null;   // the thread that crashed, from its tombstone
        if (cut) BuildLogShare.line(this, it.titleId(), "queue: the last run of " + name + " ended with the app's process in its " + (cutStep.isEmpty() ? "first" : cutStep) + " step ("
                + (cutEnd == null ? "Android has no record of why" : BuildLogBundle.reason(cutReason) + ", status " + cutEnd.getStatus() + (cutEnd.getDescription() == null ? "" : ", " + cutEnd.getDescription()))
                + (cutThread == null ? "" : ", in the thread " + cutThread) + "); start " + it.tries + " of " + BuildQueue.MAX_TRIES);
        String[] end;
        if (cut && BuildWatch.stopsAtOnce(cutReason, cutStep, cutThread)) {
            // the importer crashed on these files (in the import's thread, or the tombstone does not say): a run again would crash the same way, and a second
            // crash within a minute ends Android's restarts of this service, so the queue would wait until the app is opened. The game stops, what the import
            // wrote is deleted, and the queue goes on with the next one. A crash in another thread runs the game again, as after any other end
            File part = importPart(it.request);
            if (part != null && part.isFile()) { BuildLogShare.line(this, it.titleId(), "queue: deleting what the import wrote: " + part); part.delete(); }
            if (part != null) deleteUnpacked(part);
            BuildLogShare.line(this, it.titleId(), "queue: the importer crashed on these game files: " + name + " stops, the queue goes on with the next game");
            end = new String[] {"The app crashed while importing " + name + "'s game files, so the queue went on without it. What the import wrote was deleted. " + Prepare.RETRY_SHARE, BuildListener.OTHER};
        } else end = run(it.request, place);
        boolean ok = "".equals(end[1]);
        String code = ok ? "" : end[1], message = end[0];
        // A pause is not this game's end: the packer's own Pause (its notification, Home's Prepare card), the control interface's job pause, or a pause
        // Android made (the daily limit, a start it refused). The game goes back to the front and the queue keeps it; Stop and Cancel stop this game only
        boolean packerPaused = !ok && BuildListener.CANCELLED.equals(code) && !cancelled;
        if (timedOut && !ok) {
            q.requeue(it.id);
            message = "Paused: Android allows only so much background work a day. The build of " + name + " goes on when you open the app.";
            code = BuildListener.CANCELLED;
            ok = false;
        } else if (!ok && (pausing || packerPaused)) {
            q.requeue(it.id);
            q.hold();
            log("queue: paused" + (packerPaused ? " (the packer's job paused)" : "") + "; " + name + " goes on first when the queue is resumed");
        } else q.finish(it.id, ok, code, message, System.currentTimeMillis());
        if (q.saveFailed != null) log("queue: its file could not be written (" + q.saveFailed + ")");
        lastOk = ok;
        lastMessage = message;
        int fid = it.id;
        id = 0;
        BuildPipeline.finish(fid, ok, message, code);
    }

    /** Android's record of how this app's own process ended since `since` (wall clock, ms), the newest such end; null when there is none */
    private android.app.ApplicationExitInfo lastEnd(long since) {
        if (since <= 0) return null;
        try {
            ActivityManager am = getSystemService(ActivityManager.class);
            if (am == null) return null;
            for (android.app.ApplicationExitInfo e : am.getHistoricalProcessExitReasons(getPackageName(), 0, 16)) {
                if (e.getTimestamp() < since) break;   // Android returns the newest end first
                if (getPackageName().equals(e.getProcessName())) return e;
            }
        } catch (RuntimeException e) { Log.w(TAG, "queue: Android's record of the app's end: " + e); }
        return null;
    }

    /** The name of the thread a native crash happened in, from its tombstone (Android 12+ keeps it with the record); null when it has none */
    private static String crashThread(android.app.ApplicationExitInfo e) {
        if (e == null) return null;
        try { return BuildWatch.crashThread(e.getTraceInputStream(), 32 << 20); }
        catch (IOException | RuntimeException x) { return null; }
    }

    /** Where the import of r writes its .part (stepImport's tmp: beside the .nup it makes), null when r imports nothing */
    private File importPart(BuildRequest r) {
        if (r == null || !r.needsImport()) return null;
        File buildGameDir = destination(r), replace = r.replaceNup;
        File out = replace != null ? replace.getAbsoluteFile() : buildGameDir != null ? new File(buildGameDir, nupName(r) + ".nup")
                : r.gameDir == null ? null : new File(new File(r.gameDir, nupName(r)), nupName(r) + ".nup");
        return out == null ? null : new File(out.getParentFile(), out.getName() + ".part");
    }

    /** The hang time (BuildWatch): half an hour, or with the fake engine the test file's seconds (files/test-hang-seconds) */
    static long hangMs(Context c) {
        boolean fake = "fake".equals(dev.peanuts.app.BuildConfig.NX_PACK_ENGINE);
        String t = null;
        if (fake) try { t = new String(java.nio.file.Files.readAllBytes(new File(c.getFilesDir(), BuildWatch.TEST_FILE).toPath()), StandardCharsets.UTF_8); } catch (IOException | RuntimeException e) { /* none */ }
        return BuildWatch.hangMs(fake, t);
    }

    /** "30 minutes", "3 hours", or a test time's seconds */
    static String minutes(long ms) { return ms >= 2 * 3_600_000 ? ms / 3_600_000 + " hours" : ms >= 120_000 ? ms / 60_000 + " minutes" : ms / 1000 + " seconds"; }

    /** One line in logcat and in the game's build log */
    private void log(String s) {
        Log.i(TAG, s);
        BuildLogShare.line(this, logId, s);
    }

    private static String fileLine(File f) {
        if (f == null) return "none";
        if (!f.exists()) return f + " (missing)";
        return f + (f.isFile() ? " (" + BuildLogBundle.size(f.length()) + ", " + BuildLogBundle.time(f.lastModified()) + ")" : " (a folder)");
    }

    /**
     * what an input file holds by the importer's probe (title ID, kind, version, a DLC's name: BuildLogBundle.holds), " holds …" for its log line; ""
     * for a folder, a missing file, no importer or keys, or a probe that fails (the line then names the file only, as before)
     */
    private String holdsLine(File f) {
        if (f == null || !f.isFile()) return "";
        try {
            if (!dev.peanuts.ui.ImporterPort.ensureKeys(this)) return "";
            String h = BuildLogBundle.holds(dev.peanuts.ui.ImporterPort.get().probe(f.getPath()));
            return h == null ? "" : " holds " + h;
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String freeLine(File dir) {
        for (File d = dir; d != null; d = d.getParentFile()) if (d.isDirectory()) return BuildLogBundle.size(d.getUsableSpace()) + " free in " + d;
        return "free space unknown";
    }

    /** The run's first lines: what was asked, from what files, into which folders, with how much memory and space */
    private void logStart(BuildRequest r) {
        runStart = System.currentTimeMillis();
        notCaptured = 0;
        logKey = "";
        logBucket = -1;
        log(BuildLog.START + "build of " + name + " (" + r.titleId + "), " + Upstream.buildTag(this) + ", engine " + dev.peanuts.app.BuildConfig.NX_PACK_ENGINE
                + (buildAnyway ? ", Build anyway" : "") + (r.replaceNup != null ? ", Import again" + (r.deleteOldFirst ? " (the old .nup deleted first)" : "") : ""));
        log("base: " + fileLine(r.base) + holdsLine(r.base));
        log("update: " + fileLine(r.update) + holdsLine(r.update));
        for (File d : r.dlcs) log("dlc: " + fileLine(d) + holdsLine(d));
        if (!r.take.all()) log("takes in: " + (r.take.update == FileChoice.ANY ? "every update" : r.take.update == FileChoice.NONE ? "no update" : "the update v" + r.take.update)
                + (r.take.without.isEmpty() ? "" : ", without the DLC " + String.join(", ", r.take.without)));
        log("game folder: " + (r.gameDir == null ? "not set" : r.gameDir + ", " + freeLine(r.gameDir)));
        File b = destination(r);
        log("build folder: " + (b == null ? "not set" : b + ", " + freeLine(b)));
        log("companion: " + (r.companionPackage == null || r.companionPackage.isEmpty() ? "none chosen" : r.companionPackage));
        if (Kits.isUnsigned(this, r.titleId)) log(Kits.UNSIGNED_LOG + "this build uses an unsigned build kit the player accepted (Settings › App › Build kits)");
        String m = BuildMemory.readMeminfo();
        log("memory: " + BuildMemory.meminfoMb(m, "MemAvailable") + " of " + BuildMemory.meminfoMb(m, "MemTotal") + " MB free, swap " + BuildMemory.meminfoMb(m, "SwapFree")
                + " of " + BuildMemory.meminfoMb(m, "SwapTotal") + " MB free");
    }

    /** The run's last line ({@link BuildLog#END}): ready, stopped or failed, with the card's message and how long it took */
    private void logEnd(boolean ok, String code, String message) {
        long s = (System.currentTimeMillis() - runStart) / 1000;
        log(BuildLog.END + (ok ? "ready" : BuildListener.CANCELLED.equals(code) ? "stopped (" + code + ")" : "failed (" + code + ")") + ": " + String.valueOf(message).replace('\n', ' ')
                + " (after " + s / 60 + " min " + s % 60 + " s)");
    }

    /**
     * What the ready message adds when the shader library was written without some shaders (they did not translate or validate, and the build went on with Try
     * anyway): the count, so a build that ends as ready does not hide them. Final Fantasy Resonance was "ready" with 115 of 73,496 left out, Octopath Traveler 0
     * with 2,142 of 10,324, and only ondevice/logs/shaders.log said so. Empty when all were built.
     * the run-time shaders the capture start did not reach too (notCaptured)
     */
    private String shadersLeftOut(BuildRequest r, File dump) {
        return shadersNotMade(r, dump) + (notCaptured > 0 ? String.format(Locale.ROOT, " %,d of the shaders it makes while it runs were not made in the build, so some effects may not show.", notCaptured) : "");
    }

    private String shadersNotMade(BuildRequest r, File dump) {
        try {
            File work = Upstream.workOf(dump, r.titleId);
            long[] f = RuntimeShaders.failed(Upstream.jobFileOf(work));
            if (f[0] <= 0) return "";
            Log.w(TAG, "shaders: " + f[0] + " of " + f[1] + " of " + name + "'s shaders are not in its library");
            return String.format(java.util.Locale.ROOT, " %,d of its %,d shaders could not be made, so some effects may not show. Its build log lists them.", f[0], f[1]);
        } catch (ReflectiveOperationException e) {
            return "";
        }
    }

    /**
     * Peanuts cracked (dev.peanuts.ui.Cracked): the game version this build made, from its job.json ("version": 0 for the base game, else the update's
     * number), and the shaders this build prepared (its shaders step's total, when this build wrote the job: "Already prepared" and a pack that fitted
     * prepared none). A version counted before adds nothing
     */
    private void cracked(BuildRequest r, File dump, long since) {
        long version = -1, shaders = 0;
        try {
            File jf = Upstream.jobFileOf(Upstream.workOf(dump, r.titleId));
            if (jf.isFile()) {
                org.json.JSONObject o = new org.json.JSONObject(new String(java.nio.file.Files.readAllBytes(jf.toPath()), java.nio.charset.StandardCharsets.UTF_8));
                version = o.optLong("version", -1);
                org.json.JSONObject steps = o.optJSONObject("steps"), sh = steps == null ? null : steps.optJSONObject("shaders");
                if (sh != null && jf.lastModified() >= since) shaders = Math.max(0, sh.optLong("total", 0));
            }
        } catch (ReflectiveOperationException | IOException | org.json.JSONException e) {
            Log.w(TAG, "peanuts cracked: the build's job is not readable: " + e);
        }
        dev.peanuts.ui.Cracked.built(this, r.titleId, version < 0 ? null : "v" + version, shaders);
    }

    /**
     * What the ready message adds when the build took part of its work from earlier builds (issue #120, peanuts-docs/development/INCREMENTAL-BUILD.md): how long it took and what
     * came from them, read from this build's step logs (BuildReuse). Empty for a build that kept nothing, or when the logs cannot be found
     */
    private String reused(BuildRequest r, File dump) {
        try {
            File logs = new File(Upstream.workOf(dump, r.titleId), "ondevice/logs");
            String t = BuildReuse.text(BuildReuse.read(logs, runStart), (System.currentTimeMillis() - runStart) / 1000);
            if (!t.isEmpty()) log("reused:" + t);
            return t;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "";
        }
    }

    /** The full check of the shaders this build kept, when it is due, the phone charges and no game runs (ReuseCheck): in the packer, after the build; else later */
    private void startCheck(BuildRequest r, File dump) {
        try {
            File jobFile = Upstream.jobFileOf(Upstream.workOf(dump, r.titleId));
            ReuseCheck.remember(getNoBackupFilesDir(), r.titleId, jobFile);   // for a start later, from the launcher (ReuseCheck.startAny)
            String why = ReuseCheck.start(this, jobFile, r.titleId);
            if (why == null) log("reuse check: the full check of the kept shaders starts in the background (a game that starts stops it)");
            else if (!why.equals("nothing due")) log("reuse check: later (" + why + ")");
        } catch (ReflectiveOperationException | RuntimeException e) {
            log("reuse check: " + e);
        }
    }

    /** One game's build, its steps in order; returns {the card's message, the failure code ("" when it is ready)} */
    private String[] run(BuildRequest r, String place) {
        final long startedAt = System.currentTimeMillis();
        boolean ok = false;
        String message;
        String code = BuildListener.OTHER;
        logId = r.titleId;
        nupForPrograms = null;
        nupForProgramsBytes = 0;
        directToDrop = null;
        logStart(r);
        if (!place.isEmpty()) log("queue: " + place);
        BuildHistory h = BuildPipeline.history(this);   // this device's own times (BuildTime.measured), the fallback's where it timed none
        percent = new BuildPercent(BuildTime.measured(h == null ? null : h.list()), Upstream.shaderTotal(r.titleId), r.companionPackage != null && !r.companionPackage.isEmpty());
        BuildPipeline.percent(percent);   // Builds › Now: each step's own percent
        try {
            if (r.buildDestination != null && !new File(r.buildDestination).isDirectory())
                throw new IOException("The game's build folder cannot be reached. Connect its storage again, or pick another Build destination, then tap Retry.\n" + r.buildDestination);
            stepKit(r);
            File dump = stepImport(r);
            log("game file: " + fileLine(dump));
            try {
                File work = Upstream.workOf(dump, r.titleId);
                BuildLogShare.remember(this, r.titleId, work);
                log("work folder: " + work);
            } catch (ReflectiveOperationException | RuntimeException e) { log("work folder: unknown (" + e + ")"); }
            if (cancelled) throw new BuildListener.Failure("Build cancelled.", BuildListener.CANCELLED);
            // The storage check before Prepare: no pack is made in less than MIN_PACK_FREE, and a build that ran out of space part way would leave its files
            // for the next game of the queue to run out on as well
            File packHome = destination(r) != null ? destination(r) : getExternalFilesDir(null);   // a build folder's <title ID>/, else the app's own storage (AppStorage)
            long packFree = SpaceEstimate.freeBytes(packHome);
            if (packFree < MIN_PACK_FREE) {
                log("space: " + BuildLogBundle.size(packFree) + " free for the pack in " + packHome + ", below " + BuildLogBundle.size(MIN_PACK_FREE) + ": Prepare not started");
                throw new BuildListener.Failure("Not enough free space to build " + name + ": it needs more than " + SpaceEstimate.words(MIN_PACK_FREE) + ", and "
                        + SpaceEstimate.words(packFree) + " is free. Nothing was written. Free up some space, then tap Retry.\n" + packHome, BuildListener.OUT_OF_SPACE);
            }
            File pack = null;
            IOException prepareFailed = null;
            try {
                pack = stepPrepare(r, dump);
                if (!cancelled) pack = stepRuntimeShaders(r, dump, pack);
            } catch (IOException e) {
                prepareFailed = e;   // the companion is still installed (it goes beside the dump's work folder, which Prepare made): the next Build has only the pack left to do
            }
            if (cancelled) throw new BuildListener.Failure("Build cancelled.", BuildListener.CANCELLED);
            GameEnv.ensureDefaults(this, r.titleId);
            GameEnv.ensureBuildId(this, r.titleId, dump);
            afterFailedPrepare = prepareFailed != null;
            try {
                if (prepareFailed == null || r.companionPackage != null && !r.companionPackage.isEmpty()) stepCompanion(r, pack);   // a failed Prepare with no companion chosen is not recorded as stopped at the companion (#1442)
            } catch (IOException e) {
                if (prepareFailed != null) throw new BuildListener.Failure(prepareFailed.getMessage() + "\n\nCompanion: " + e.getMessage(), category(prepareFailed));
                if (e instanceof BuildListener.Failure || cancelled) throw e;
                // the game is built: only its companion is not there. The installer's own words (a URL, a file, an exception) go to Details
                throw new IOException("Installing the dual-screen companion stopped. " + name + " is ready to play without it. Tap Retry to try the companion again.\n" + e.getMessage(), e);
            } finally {
                afterFailedPrepare = false;
            }
            if (prepareFailed != null) throw prepareFailed;
            if (!Kits.remote()) GenericProfile.forget(pack);
            try { Kits.keep(this, r.titleId, pack); } catch (IOException e) { log("build kit: its play files were not kept in the pack (" + e.getMessage() + ")"); }   // play takes them from the APK then
            String nupNote = nupForPrograms == null ? "" : " It plays from one .nup" + (nupForProgramsBytes > 0 ? " of about " + Reimport.size(nupForProgramsBytes) : "")
                    + " because it holds other games too, which playing its NSP directly leaves out.";   // #2603: why it is not played directly
            ok = true;
            message = name + " is ready to play." + reused(r, dump) + shadersLeftOut(r, dump) + r.leftOutNote() + Kits.builtWith(this, r.titleId) + nupNote;
            progress("done", 100, message);
            dev.peanuts.ui.CrackedCount.never(() -> cracked(r, dump, startedAt), e -> Log.w(TAG, "peanuts cracked: the build is not counted: " + e));   // after done; a failure in it is logged, never the build's
            startCheck(r, dump);
            dev.peanuts.launch.FrontendFolder.changed(this);   // the game is on Home now: its entry in the Frontend folder
            if (directToDrop != null) {   // the .nup build has ended ready: the direct folder it replaces is no longer needed
                NspDirect.deleteDirectDir(directToDrop);
                log("import: the direct NSP/XCI folder the .nup replaces is deleted now that the build is ready: " + directToDrop);
            }
        } catch (IOException e) {
            message = e.getMessage() == null ? e.toString() : e.getMessage();
            code = category(e);
            Log.w(TAG, "build " + name + ": " + message);
        } catch (RuntimeException | Error e) {   // an Error too (OutOfMemoryError, a missing native method): uncaught it ended the app's process, and the queue went on only after Android started the service again
            message = "The build stopped because of a problem in the app. " + Prepare.RETRY_SHARE;
            try {   // an OutOfMemoryError's stack trace as text needs memory too: its name only, and nothing in the log throws again
                boolean oom = e instanceof OutOfMemoryError;
                Log.e(TAG, "build " + name + (oom ? ": " + e : ""), oom ? null : e);
                BuildLogShare.line(this, logId, "crash in the build service:\n" + (oom ? e.toString() : Log.getStackTraceString(e).trim()));
            } catch (Throwable t) { /* the log is lost, the game's end is not */ }
        }
        logEnd(ok, code, message);
        return new String[] {message, ok ? "" : code};
    }

    /** The failure category for the build card's one recovery action (P4): a {@link BuildListener.Failure}'s own code, else a plain-message guess at the ones
     *  this service's own throw sites use (Prepare.java tags its own sites directly) */
    private static String category(IOException e) {
        if (e instanceof BuildListener.Failure) return ((BuildListener.Failure) e).code;
        String m = e.getMessage();
        if (m == null) return BuildListener.OTHER;
        if (m.contains("base file is missing") || m.contains("No space left") || m.contains("ENOSPC")) return m.contains("missing") ? BuildListener.FILE_MISSING : BuildListener.OUT_OF_SPACE;
        return BuildListener.OTHER;
    }

    private File destination(BuildRequest r) {
        return r.buildDestination == null ? PeanutsPrefs.buildGameDir(this, r.titleId) : PeanutsPrefs.buildGameDir(r.buildDestination, r.titleId);
    }

    /** Internal signal that native direct extract encountered compressed (.ncz) content and should fall back to .nup import. */
    private static final class CompressedDumpFallback extends IOException {
        CompressedDumpFallback(String msg) { super(msg); }
    }

    /** The title the import takes from the files: r.titleId, or a collection's game's application (Upstream.collectionApp), whose one .nup holds every game of it */
    static String importId(BuildRequest r) {
        String app = Upstream.collectionApp(r.titleId);
        return app != null ? app : r.titleId;
    }

    /** The imported .nup's file and folder name: BuildRequest.fileName, or a collection's application ID, so its games share one .nup */
    static String nupName(BuildRequest r) {
        String id = importId(r);
        return id.equals(r.titleId) ? r.fileName() : id;
    }

    /** (a) the .nup or direct NSP/XCI ExeFS folder from an NSP/XCI, or the base as it is */
    private File stepImport(BuildRequest r) throws IOException {
        if (r.base == null || !r.base.exists()) throw new BuildListener.Failure("The game's base file is missing." + (r.base == null ? "" : "\n" + r.base), BuildListener.FILE_MISSING);
        if (r.plainNsp && (r.update != null || !r.dlcs.isEmpty()))
            throw new BuildListener.Failure("This plaintext NSP uses its own game version. Open the game's page and start a new build.", BuildListener.INVALID_DUMP);
        if (r.update != null && !r.update.exists()) throw new BuildListener.Failure("The game's update file is missing.\n" + r.update, BuildListener.FILE_MISSING);
        if (NspDirect.isDirect(r.base)) {
            NspDirect.Manifest cur = NspDirect.read(r.base);
            if (!cur.base.isFile()) throw new BuildListener.Failure("The game's base NSP/XCI file is missing.\n" + cur.base, BuildListener.FILE_MISSING);
            List<File> desired = new java.util.ArrayList<>();
            desired.add(cur.base);
            if (r.update != null) desired.add(r.update);
            else if (cur.update != null && cur.update.isFile()) desired.add(cur.update);
            if (!r.dlcs.isEmpty()) {
                for (File d : r.dlcs) if (d != null && d.isFile() && !desired.contains(d)) desired.add(d);
            } else {
                for (NspDirect.Aoc a : cur.aoc.values()) if (a.file.isFile() && !desired.contains(a.file)) desired.add(a.file);
            }
            boolean takeOk = directTakes(r, desired);   // a choice that direct does not give (an older update, DLC left out): a .nup that honours it
            if (takeOk && NspDirect.upToDate(r.base, desired)) {
                log("import: direct NSP/XCI up to date: " + r.base);
                progress("import", percent.skip(BuildPercent.IMPORT, SystemClock.elapsedRealtime()), "Game files ready");
                return r.base;
            }
            if (takeOk && NspDirect.canDirect(desired)) {
                try {
                    return runDirectExtract(r, desired, r.base);
                } catch (CompressedDumpFallback e) {
                    log("import: direct NSP/XCI found compressed content (" + e.getMessage() + "); converting to .nup");
                }
            } else if (takeOk) {
                log("import: direct NSP/XCI received compressed input; converting all files to .nup");
            }
            // Convert existing direct build + new (compressed) update/DLC inputs into a .nup and remove direct/ once complete.
            File buildGameDir = destination(r);
            File dir = buildGameDir != null ? buildGameDir : r.base.getParentFile();
            if (dir == null) throw new IOException("The app cannot tell where to save the imported game. " + Prepare.RETRY_SHARE);
            File out = new File(dir, nupName(r) + ".nup");
            File packVolume = buildGameDir != null ? new File(buildGameDir, "pack") : getExternalFilesDir(null);
            File nup = runNupImport(r, desired, dir, out, false, dir, packVolume);
            directToDrop = r.base;   // it still plays the game as it was built: it goes only once the build of the .nup has ended ready (run)
            log("import: the direct NSP/XCI folder stays until the build of the .nup is ready: " + r.base);
            return nup;
        }
        if (!r.needsImport()) { log("import: not needed, the base is a .nup, a dump or a plaintext NSP, used in place"); for (File f : r.leftOut()) log("import: left out, a dump folder takes in only what it holds: " + f); progress("import", percent.skip(BuildPercent.IMPORT, SystemClock.elapsedRealtime()), "Game files ready"); return r.base; }
        // a build folder (Settings - Library - Build folder), when set, is where this title's .nup and pack both go (<build folder>/<title ID>/),
        // instead of beside the game and in the app's own storage; PeanutsPrefs.buildGameDir validates the title ID and returns null without one set
        File buildGameDir = destination(r);
        File replace = r.replaceNup;   // Import again: the .nup to make anew, where it is
        boolean again = replace != null;
        if (!again && buildGameDir == null && r.gameDir == null) throw new IOException("The app has no game folder to save the imported game in. Add a game folder in Settings › Library, then tap Retry.");
        String dlcError = r.dlcInputError();
        if (dlcError != null) throw new IOException(dlcError);
        List<File> inputs = r.inputs();
        // both volumes move to the build folder when it is set (the .nup and the pack land under the same <title ID> folder there)
        File importDest = again ? replace.getAbsoluteFile().getParentFile() : buildGameDir != null ? buildGameDir : r.gameDir;
        File packVolume = buildGameDir != null ? new File(buildGameDir, "pack") : getExternalFilesDir(null);
        File dir = again ? importDest : buildGameDir != null ? buildGameDir : new File(r.gameDir, nupName(r)), out = again ? replace : new File(dir, nupName(r) + ".nup");
        if (dir == null) throw new IOException("The app cannot tell where to save the imported game. " + Prepare.RETRY_SHARE + "\n" + out);
        // Direct NSP/XCI mode (zero RomFS copy): extracts only ExeFS + control + nsp-direct.tsv into <dir>/direct/. Not for a collection's game: its
        // program's job reads program/<n>/ of a .nup (DumpCheck.checkProgram)
        if (!again && importId(r).equals(r.titleId) && dev.peanuts.PeanutsPrefs.directNsp(this) && NspDirect.canDirect(inputs) && directTakes(r, inputs)) {
            File directDir = new File(dir, "direct");
            if (NspDirect.upToDate(directDir, inputs)) {
                log("import: direct NSP/XCI already up to date: " + directDir);
                progress("import", percent.skip(BuildPercent.IMPORT, SystemClock.elapsedRealtime()), "Game files ready (direct)");
                return directDir;
            }
            try {
                return runDirectExtract(r, inputs, directDir);
            } catch (CompressedDumpFallback e) {
                log("import: direct NSP/XCI found compressed content (" + e.getMessage() + "); falling back to .nup import");
            }
        }
        return runNupImport(r, inputs, dir, out, again, importDest, packVolume);
    }

    /** Runs the standard .nup import under the import watchdog. */
    private File runNupImport(BuildRequest r, List<File> inputs, File dir, File out, boolean again, File importDest, File packVolume) throws IOException {
        long newest = 0;
        for (File f : inputs) newest = Math.max(newest, f.lastModified());
        if (!again && out.isFile() && out.length() > 0 && out.lastModified() >= newest && holds(out, r, inputs)) { log("import: imported already, the .nup is newer than every input: " + out); progress("import", percent.skip(BuildPercent.IMPORT, SystemClock.elapsedRealtime()), "Game files imported earlier"); return out; }
        if (!Importer.available()) throw new IOException("This app version cannot import NSP, NSZ, XCI or XCZ files. Build from a .nup or a dump folder instead.");
        File keys = new File(new File(getFilesDir(), "keys"), "prod.keys");
        if (!keys.isFile()) throw new IOException("Add your keys first in Settings › Console, then build.");
        // The sizes come from the probe (the keys first): the .nup's from the titles' own records, which a compressed file's length is not, and what
        // unpacking a solid .nsz needs beside it while it imports (issue #149); a file the probe cannot size counts with its length, as before
        progress("import", percent.hold(SystemClock.elapsedRealtime()), "Loading keys");
        // the watchdog (BuildWatch.ImportWatch), from the keys on: an import whose progress stands still for the hang time is asked to stop, and one that does
        // not return after that is given up (giveUpImport), so the queue's next game is not held behind it. The native calls run on a thread of the import's
        // name, which a native crash's tombstone names (BuildWatch.stopsAtOnce)
        Importer.cancel(false);   // a Stop meant for an earlier import does not stop this one; a Stop for this one from here on does (then cancelled is true), and so does the watchdog's
        final long hangMs = hangMs(this);
        final BuildWatch.ImportWatch iw = new BuildWatch.ImportWatch(SystemClock::uptimeMillis, hangMs, Math.min(BuildWatch.GIVE_UP_MS, hangMs), () -> Importer.cancel(true),
                () -> giveUpImport(r, hangMs));
        Thread watch = new Thread(iw, "peanuts-import-watch");
        watch.setDaemon(true);
        watch.start();
        Thread self = Thread.currentThread();
        String selfName = self.getName();
        self.setName(BuildWatch.IMPORT_THREAD);
        try {
            return importNup(r, inputs, keys, dir, out, again, importDest, packVolume, iw, hangMs);
        } finally {
            self.setName(selfName);
            iw.done();
            watch.interrupt();   // never left to stop a later import
        }
    }

    /** Whether the .nup that is there has what this build takes in (a choice of the game page changed since, issue #867); true when the files cannot be read */
    private boolean holds(File nup, BuildRequest r, List<File> inputs) {
        if (!Importer.available() || !dev.peanuts.ui.ImporterPort.ensureKeys(this)) return true;
        boolean same = r.take.holds(Upstream.nupParts(nup), Importer.parts(inputs, importId(r)));
        if (!same) log("import: the .nup that is there does not hold what was chosen, so the game is imported again: " + nup);
        return same;
    }

    /**
     * Whether direct NSP/XCI (it takes the newest update and every DLC of the files) gives what this build takes in (FileChoice.asAll); false when the files
     * cannot be read with a choice, so the build imports a .nup that honours it
     */
    private boolean directTakes(BuildRequest r, List<File> inputs) {
        // a game with other programs this app runs (SONIC X SHADOW GENERATIONS' Sonic Generations, #2603): direct reads only program 0's code and RomFS, so the
        // others would never be built or found; a .nup holds every program, and the packer builds each after the game's own (PackService.nextProgram)
        String others = BuildPipeline.otherPrograms(r.titleId);
        if (!others.isEmpty()) {
            log("import: " + r.titleId + " holds other programs this app runs (" + others + "): playing its NSP/XCI directly reads program 0 only, so a .nup holds them all");
            nupForPrograms = others;
            return false;
        }
        if (r.take.all()) return true;
        if (!Importer.available() || !dev.peanuts.ui.ImporterPort.ensureKeys(this)) return false;
        boolean ok = r.take.asAll(Importer.parts(inputs, importId(r)));
        if (!ok) log("import: the update/DLC choice needs a .nup (direct takes the newest update and every DLC)");
        return ok;
    }

    /** Direct NSP/XCI ExeFS-only extraction under the import watchdog (zero RomFS bytes copied). */
    private File runDirectExtract(BuildRequest r, List<File> inputs, File directDir) throws IOException {
        if (!Importer.available()) throw new IOException("This app version cannot read NSP or XCI files directly. Build from a .nup or a dump folder instead.");
        File keys = new File(new File(getFilesDir(), "keys"), "prod.keys");
        if (!keys.isFile()) throw new IOException("Add your keys first in Settings › Console, then build.");
        NspDirect.setKeysPath(keys.getPath());
        progress("import", percent.hold(SystemClock.elapsedRealtime()), "Loading keys");
        Importer.cancel(false);
        final long hangMs = hangMs(this);
        final BuildWatch.ImportWatch iw = new BuildWatch.ImportWatch(SystemClock::uptimeMillis, hangMs, Math.min(BuildWatch.GIVE_UP_MS, hangMs), () -> Importer.cancel(true),
                () -> giveUpImport(r, hangMs));
        Thread watch = new Thread(iw, "peanuts-import-watch");
        watch.setDaemon(true);
        watch.start();
        Thread self = Thread.currentThread();
        String selfName = self.getName();
        self.setName(BuildWatch.IMPORT_THREAD);
        try {
            if (Importer.keys(keys) != 0) throw new IOException("The app could not read your keys. Add them again in Settings › Console, then tap Retry.\n" + Importer.lastError());
            iw.heard();
            boolean existed = NspDirect.isDirect(directDir);
            if (!directDir.isDirectory() && !directDir.mkdirs()) throw new IOException("The app cannot make a folder for the game's code. Check that the folder can be written to, then tap Retry.\n" + directDir);
            long t0 = System.currentTimeMillis();
            log("import: direct NSP/XCI (" + inputs.size() + " input" + (inputs.size() == 1 ? "" : "s") + ") into " + directDir + " (ExeFS only, zero RomFS copy)");
            if (cancelled) throw new BuildListener.Failure("Build cancelled.", BuildListener.CANCELLED);
            final long[] last = {0};
            int rc = Importer.extractExefs(directDir, inputs, r.titleId, (step, done, total) -> {
                iw.heard();
                long now = System.currentTimeMillis();
                if (now - last[0] < 200 && done < total) return;
                last[0] = now;
                double frac = total > 0 ? Math.min(1.0, (double) done / total) : 0.0;
                progress("import", percent.at(BuildPercent.IMPORT, frac, SystemClock.elapsedRealtime()), "Extracting game code (" + step + ")");
            });
            if (cancelled) throw new BuildListener.Failure("Build cancelled.", BuildListener.CANCELLED);
            if (iw.hung() && rc != 0) {
                log("import: direct extract made no progress for " + minutes(hangMs) + ": " + Importer.lastError());
                throw new BuildListener.Failure("Extracting " + name + "'s code made no progress for " + minutes(hangMs) + ". " + Prepare.RETRY_SHARE, BuildListener.OTHER);
            }
            if (rc != 0) {
                String why = Importer.lastError();
                log("import: direct extract returned " + rc + ": " + why);
                if (NspDirect.isCompressedError(why)) {
                    if (!existed && directDir.isDirectory()) { String[] kids = directDir.list(); if (kids == null || kids.length == 0) directDir.delete(); }
                    throw new CompressedDumpFallback(why);
                }
                if (BuildWatch.full(why)) throw new BuildListener.Failure("Not enough free space to extract " + name + "'s code. Free up some space, then tap Retry.\n" + why, BuildListener.OUT_OF_SPACE);
                throw new IOException("Direct NSP/XCI setup failed: " + why);
            }
            if (r.update != null) {
                try {
                    NspDirect.Manifest m = NspDirect.read(directDir);
                    if (m.update == null) log("import: update skipped (does not match title " + r.titleId + "): " + r.update);
                } catch (IOException ignored) { /* manifest already verified */ }
            }
            if (existed) markPacksStale(r, directDir);
            long took = Math.max(1, System.currentTimeMillis() - t0);
            log("import: direct NSP/XCI ready in " + String.format(Locale.ROOT, "%.2f", took / 1000.0) + " s (zero RomFS copied)");
            progress("import", percent.finish(BuildPercent.IMPORT, SystemClock.elapsedRealtime()), "Game code extracted (direct)");
            return directDir;
        } catch (ReflectiveOperationException e) {
            throw new IOException("Direct NSP/XCI setup could not start because of a problem in the app. " + Prepare.RETRY_SHARE + "\n" + e.getMessage());
        } finally {
            self.setName(selfName);
            iw.done();
            watch.interrupt();
        }
    }

    /**
     * An import that hangs and did not return when asked to stop (BuildWatch.ImportWatch, on its thread): a native call that never looks at the stop, or a
     * syscall that never returns, and nothing in the process can end it. What it wrote is deleted, the game is marked as stopped in the queue's file, and the
     * app's process ends: Android starts the service again (sticky), and the queue goes on with the next game
     */
    private void giveUpImport(BuildRequest r, long hangMs) {
        String msg = "The import of " + name + " made no progress for " + minutes(hangMs) + " and did not stop, so the app ended it and the queue went on. " + Prepare.RETRY_SHARE;
        log("import: no progress for " + minutes(hangMs) + ", and no return " + minutes(Math.min(BuildWatch.GIVE_UP_MS, hangMs)) + " after it was asked to stop: " + name
                + " is marked as stopped and the app's process ends, so the queue goes on when Android starts it again");
        File part = importPart(r);
        if (part != null) { part.delete(); deleteUnpacked(part); }
        int gid = id;
        if (gid != 0) BuildPipeline.queue(this).finish(gid, false, BuildListener.OTHER, msg, System.currentTimeMillis());
        logEnd(false, BuildListener.OTHER, msg);
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    /** stepImport's import itself, under its watchdog (iw) */
    private File importNup(BuildRequest r, List<File> inputs, File keys, File dir, File out, boolean again, File importDest, File packVolume, BuildWatch.ImportWatch iw, long hangMs)
            throws IOException {
        long[] sized;
        try {
            if (Importer.keys(keys) != 0) throw new IOException("The app could not read your keys. Add them again in Settings › Console, then tap Retry.\n" + Importer.lastError());
            log("import: keys loaded");
            iw.heard();
            sized = Importer.sizes(inputs, importId(r), r.take);
            iw.heard();
        } catch (ReflectiveOperationException e) {
            throw new IOException("The import could not start because of a problem in the app. " + Prepare.RETRY_SHARE + "\n" + e.getMessage());
        }
        final long nupBytes = sized[0], unpackBytes = sized[1], checkBytes = sized[2];
        percent.importSize(nupBytes + unpackBytes + checkBytes);   // what the importer reads and writes: the import's planned time (BuildPercent)
        long importNeed = nupBytes + unpackBytes;   // on the .nup's volume while it imports
        if (nupForPrograms != null) nupForProgramsBytes = nupBytes;
        final String forAll = nupForPrograms == null ? "" : "One .nup for all of its games, about " + Reimport.size(nupBytes) + ". ";   // #2603: why it is not played directly
        // SpaceEstimate's pre-flight (P4): warn-only (found in review — the multiplier is uncalibrated, so it never blocks Build; a real
        // ENOSPC further down still fails with OUT_OF_SPACE through category()). getExternalFilesDir(null), not getFilesDir(): AppStorage puts the pack there
        // (found in review). Importing: the pack's basis is the merged .nup's own size, the game-folder check's need that and the unpacking
        String spaceWarn = SpaceEstimate.warning(importNeed, nupBytes, true, importDest, packVolume);
        if (spaceWarn != null) log("space: " + spaceWarn);
        if (unpackBytes > 0 || checkBytes > 0)
            log("import: compressed files: " + BuildLogBundle.size(unpackBytes) + " unpacked into a temporary file beside the .nup, " + BuildLogBundle.size(checkBytes) + " checked in place");
        // Import again: the new file is written beside the old one, so both must fit (the sheet checked the same and asked; this is the last look before the
        // work). Unlike the first import's estimate above this one stops the build: the player chose between freeing space and deleting the old file first
        boolean oldThere = again && out.isFile();
        if (oldThere && !r.deleteOldFirst && SpaceEstimate.freeBytes(dir) < importNeed)
            throw new BuildListener.Failure("Not enough free space to import " + name + " again: the new game file needs about " + Reimport.size(importNeed) + " beside the old "
                    + "one" + (unpackBytes > 0 ? " while the compressed files are unpacked" : "") + ", and " + Reimport.size(SpaceEstimate.freeBytes(dir)) + " is free. Nothing was changed.\n" + dir, BuildListener.OUT_OF_SPACE);
        // The first import (the queue's storage check, issue #348): the .nup's size is the probe's, from the titles' own records, not the uncalibrated pack
        // estimate above, so a .nup that cannot fit stops here, before anything is written, and the queue goes on with the next game instead of filling the
        // folder. What a killed import left (the .part, deleted below) counts as free
        if (!again) {
            File part = new File(dir, out.getName() + ".part");
            long free = SpaceEstimate.freeBytes(dir), left = part.isFile() ? part.length() : 0;
            if (free != Long.MAX_VALUE && free + left < importNeed) {
                log("space: " + BuildLogBundle.size(free + left) + " free in " + dir + ", the import needs " + BuildLogBundle.size(importNeed) + ": not started");
                throw new BuildListener.Failure("Not enough free space to import " + name + ": its game file needs about " + Reimport.size(importNeed)
                        + (unpackBytes > 0 ? " while the compressed files are unpacked" : "") + ", and " + Reimport.size(free + left) + " is free"
                        + ". Nothing was written." + (nupForPrograms == null ? "" : " It needs a .nup because it holds other games too, which playing its NSP directly leaves out.")
                        + " Free up some space, then tap Retry.\n" + dir, BuildListener.OUT_OF_SPACE);
            }
        }
        long importStart = System.currentTimeMillis();
        log("import: " + inputs.size() + " input" + (inputs.size() == 1 ? "" : "s") + ", " + BuildLogBundle.size(nupBytes) + ", into " + out + " (" + freeLine(dir) + ")");
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("The app cannot make a folder for the imported game. Check that the game folder can be written to, then tap Retry.\n" + dir);
            File tmp = new File(dir, out.getName() + ".part");
            tmp.delete();
            deleteUnpacked(tmp);   // what an import the app did not live to finish left (the importer's own folder for the temporary files)
            // The old .nup stays where it is until the new one is complete, so a failed or stopped import leaves the game as it was. Only the player's own
            // second choice (not enough room for both, Reimport.lowSpace) deletes it first; the pack made from it is marked before the file goes
            boolean deleted = false;
            if (oldThere && r.deleteOldFirst) {
                markPacksStale(r, out);
                if (!out.delete()) throw new IOException("The app cannot delete the old game file. Nothing was changed.\n" + out);
                deleted = true;
                log("import again: " + out + " deleted first (the player's choice)");
            }
            String kept = !again ? "" : deleted ? " The old game file was deleted first, as you chose. Open the game page and tap Build to make it again."
                    : " Nothing was replaced, the game is as it was.";
            final long[] last = {0};
            final String[] lastStep = {""};
            if (cancelled) throw new BuildListener.Failure("Build cancelled." + kept, BuildListener.CANCELLED);
            int rc = Importer.writeNup(tmp, inputs, importId(r), r.take, (step, done, total) -> {
                iw.heard();
                long now = System.currentTimeMillis();
                boolean newStep = !step.equals(lastStep[0]) && (step.startsWith("unpack/") || step.startsWith("check/"));
                if (newStep) log("import: " + Compressed.stepText(step, 0, 0).toLowerCase(Locale.ROOT));
                lastStep[0] = step;
                if (now - last[0] < 250 && done < total && !newStep) return;
                last[0] = now;
                progress("import", percent.at(BuildPercent.IMPORT, Compressed.percent(step, done, total, unpackBytes + checkBytes, nupBytes, 1001) / 1000.0, SystemClock.elapsedRealtime()),
                        forAll + Compressed.stepText(step, done, total));
            });
            if (cancelled) { tmp.delete(); deleteUnpacked(tmp); throw new BuildListener.Failure("Build cancelled." + kept, BuildListener.CANCELLED); }
            // the watchdog asked it to stop, and it did (an import that finished meanwhile is kept): Retry, since a stopped import starts over and what it
            // wrote is deleted (STALLED's Resume would say it goes on from there)
            if (iw.hung() && rc != 0) {
                tmp.delete();
                deleteUnpacked(tmp);
                log("import: no progress for " + minutes(hangMs) + ": stopped (the importer returned " + rc + ": " + Importer.lastError() + ")");
                throw new BuildListener.Failure("The import of " + name + " made no progress for " + minutes(hangMs) + ", so it was stopped and the queue went on." + (again ? kept : " What it had written was deleted.")
                        + " " + Prepare.RETRY_SHARE, BuildListener.OTHER);
            }
            if (rc != 0) { tmp.delete();
                deleteUnpacked(tmp);
                String why = Importer.lastError(), damaged = Compressed.failure(why, name, !deleted);
                log("import: the importer returned " + rc + ": " + why + " (after " + (System.currentTimeMillis() - importStart) / 1000 + " s)");
                if (BuildWatch.full(why)) throw new BuildListener.Failure("The storage filled up while " + name + " was imported, so the import was stopped." + (again ? kept : " What it had written was deleted.")
                        + " Free up some space, then tap Retry.\n" + why, BuildListener.OUT_OF_SPACE);
                if (damaged != null) throw new BuildListener.Failure(damaged + (deleted ? kept : ""), BuildListener.FILE_DAMAGED);
                String missingKey = Compressed.keys(why, name, !deleted);
                if (missingKey != null) throw new BuildListener.Failure(missingKey + (deleted ? kept : ""), BuildListener.OTHER);
                throw new IOException("The import stopped." + (again ? kept : "") + " " + Prepare.RETRY_SHARE);
            }
            // A pack made from the file this import replaces (Import again, or inputs newer than the .nup) was made from other game files: marked before the
            // new file takes the old one's place, so no moment has the new file with a pack that counts as up to date (PackNote, Prepare.run0)
            if (out.isFile()) markPacksStale(r, out);
            if (!place(tmp, out)) { tmp.delete(); throw new IOException("The app could not save the imported game." + (again ? kept : "") + " " + Prepare.RETRY_SHARE + "\n" + out); }
        } catch (ReflectiveOperationException e) {
            throw new IOException("The import could not start because of a problem in the app. " + Prepare.RETRY_SHARE + "\n" + e.getMessage());
        }
        long took = Math.max(1, System.currentTimeMillis() - importStart);
        log("import: done in " + took / 1000 + " s, " + BuildLogBundle.size(out.length()) + " (" + BuildLogBundle.size(out.length() * 1000 / took) + "/s)");
        progress("import", percent.finish(BuildPercent.IMPORT, SystemClock.elapsedRealtime()), "Game files imported");
        return out;
    }

    /** The importer's folder for the temporary files of solid .nsz files beside a .part (".<name>.unpack", nximport.h): emptied and removed. The importer
     *  clears it itself, and its files are unlinked as soon as they are open; only a killed import can leave the folder, or on a storage that keeps an open
     *  file's name, the file */
    private void deleteUnpacked(File part) {
        File d = new File(part.getParentFile(), "." + part.getName() + ".unpack");
        File[] kids = d.listFiles();
        if (kids != null) for (File k : kids) if (k.getName().endsWith(".body") && !k.delete()) log("import: cannot delete " + k);
        if (d.isDirectory() && !d.delete()) log("import: cannot delete " + d);
    }

    /** The finished import over the file it replaces, in one step where the storage can (the old file is never deleted first here) */
    private static boolean place(File tmp, File out) {
        try {
            java.nio.file.Files.move(tmp.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "import: moving " + tmp.getName() + " into place: " + e);
            return tmp.renameTo(out);
        }
    }

    /** The packs made from this game file get PackNote's stale row: the pack of the job beside it, and the pack the launcher would start it with */
    private void markPacksStale(BuildRequest r, File nup) {
        java.util.Set<File> packs = new java.util.LinkedHashSet<>();
        java.util.List<String> ids = importId(r).equals(r.titleId) ? java.util.Collections.singletonList(r.titleId) : Upstream.collectionGames(nup);   // a collection's .nup: every game's pack
        if (!ids.contains(r.titleId)) { ids = new java.util.ArrayList<>(ids); ids.add(r.titleId); }
        for (String id : ids) {
            try {
                File jf = Upstream.jobFileOf(Upstream.workOf(nup, id));
                if (jf.isFile()) packs.add(Upstream.jobPack(Upstream.jobRead(jf)));
            } catch (ReflectiveOperationException | RuntimeException e) { /* no job, or one of another format: the pack below is enough */ }
            try { packs.add(Upstream.packFor(this, nup, id)); } catch (ReflectiveOperationException | RuntimeException e) { /* no pack found */ }
        }
        for (File p : packs) {
            try { if (p != null && PackNote.markStale(p)) log("import: the pack " + p + " is of the old game file: its shaders are made again"); }
            catch (IOException e) { log("import: cannot mark " + p + ": " + e.getMessage()); }
        }
    }

    /** (b) the pack, by upstream's on-device Prepare */
    private File stepPrepare(BuildRequest r, File dump) throws IOException {
        Prepare p = new Prepare(this).weigh(percent);
        prepare = p;
        try {
            File dir = r.buildDestination == null ? null : destination(r);
            File pack = dir == null ? null : new File(dir, "pack");
            return p.run(dump, r.titleId, pack, buildAnyway, (pct, detail) -> progress("prepare", pct, detail));
        } finally {
            prepare = null;
        }
    }

    /**
     * (b2) the shaders the game compiles at run time ({@link RuntimeShaders}): when the finished job still misses some, the game is started once to capture them
     * and the job is run again from its split; the pack of the second run is returned (the same folder)
     */
    private File stepRuntimeShaders(BuildRequest r, File dump, File pack) throws IOException {
        File work, jobFile;
        try {
            work = Upstream.workOf(dump, r.titleId);
            jobFile = Upstream.jobFileOf(work);
        } catch (ReflectiveOperationException e) {
            log("runtime shaders: " + e);
            return pack;
        }
        int need = RuntimeShaders.missing(jobFile);
        if (!jobFile.isFile()) return pack;
        boolean runtime;
        try { runtime = RuntimeShaders.compilesAtRunTime(this, r.titleId); }
        catch (IOException e) { log("runtime shaders: cannot tell whether " + name + " compiles shaders at run time (" + e.getMessage() + "); no capture"); return pack; }   // an APK without this title's profile: as before the detector, the build goes on
        if (!runtime) { log("runtime shaders: " + need + " missing from the pack of " + name + ", but the title compiles none at run time: nothing to capture"); return pack; }
        need = Math.max(need, RuntimeShaders.missingInPack(this, r.titleId, pack));
        if (need <= 0) return pack;
        log("runtime shaders: " + need + " missing from the pack of " + name + ": capturing");
        int before = RuntimeShaders.captured(RuntimeShaders.captureDir(work));   // captures an earlier build already made
        boolean enough = new RuntimeShaders(this).capture(r.titleId, work, dump, pack, need, (pct, detail) -> progress("prepare", percent.at(BuildPercent.CAPTURE, pct / 100.0, SystemClock.elapsedRealtime()), detail), () -> cancelled);
        if (cancelled) throw new IOException("Build cancelled.");
        if (!enough) {
            int have = RuntimeShaders.captured(RuntimeShaders.captureDir(work));
            if (have == 0) throw new IOException(String.format(Locale.ROOT, "Finishing graphics setup stopped before it got any of the %,d shaders it needs. ", need) + Prepare.RETRY_SHARE);
            log("runtime shaders: only " + have + " of " + need + " captured; re-running the job with those");
        }
        RuntimeShaders.rerun(work, jobFile);
        progress("prepare", percent.finish(BuildPercent.CAPTURE, SystemClock.elapsedRealtime()), "Finishing graphics setup");
        File rebuilt = stepPrepare(r, dump);
        int left = RuntimeShaders.missing(jobFile);
        int runtimeLeft = RuntimeShaders.missingInPack(this, r.titleId, rebuilt);
        // Shaders still missing after the capture: when the capture made a difference (fewer missing), or its captures were already there from an earlier
        // build, no Build again could get further: the pack is kept, with a log line. Only a capture that changed nothing on its first try is an error.
        // run-time shaders too, when a Retry would start no new capture (RuntimeShaderMap.stillMissing, issue #1764): a start of 150 s can miss some
        int stop = RuntimeShaderMap.stillMissing(need, before, RuntimeShaders.captured(RuntimeShaders.captureDir(work)), left, runtimeLeft);
        if (stop > 0) throw new IOException(String.format(Locale.ROOT, "Finishing graphics setup stopped with %,d shaders still missing, so some text or graphics may not show. ", stop) + Prepare.RETRY_SHARE);
        notCaptured = runtimeLeft;
        if (runtimeLeft > 0) log("runtime shaders: " + runtimeLeft + " of " + name + "'s run-time shaders were not compiled in the capture start; the host skips their draws where the game uses them. The pack is kept");
        else if (left > 0) log("runtime shaders: " + left + " of " + name + "'s shaders are still missing after the capture; they are not made at run time, the pack is kept");
        return rebuilt;
    }

    /** (c) the companion beside the pack: <title ID>-work/peanuts/<Name>/ */
    /**
     * Build all and the queue: the build kits of every queued game in one go, before the first build, so the queue does not stop at each game for the
     * network. A kit that is not downloaded now is tried again by that game's own build (stepKit), which says why when it fails too
     */
    private void prefetchKits(BuildQueue q) {
        if (!Kits.remote()) return;
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (BuildQueue.Item it : q.waiting()) ids.add(it.titleId());
        if (ids.size() < 2) return;   // one game: its own build gets its kit
        long[] s = Kits.status(this, ids);
        if (s[0] == s[1]) return;
        if (worker != null && !timedOut) nm.notify(NOTE, note(0, "Getting " + (s[1] - s[0]) + " build kits, " + BuildLogBundle.size(s[3] - s[2])));
        Kits.ahead(this, ids, line -> Log.i(TAG, line));
    }

    /** A remote APK carries no shader tables: the game's build kit comes first (Kits), so a missing one stops the build in seconds, before anything is imported */
    private void stepKit(BuildRequest r) throws IOException {
        if (!Kits.remote()) return;
        progress("import", percent.hold(SystemClock.elapsedRealtime()), "Getting the build kit");
        try {
            Kits.fetch(this, r.titleId, name, (done, total) -> progress("import", percent.hold(SystemClock.elapsedRealtime()), "Getting the build kit, " + BuildLogBundle.size(done) + " of " + BuildLogBundle.size(total)), this::log);
        } catch (IOException e) {   // an installed .pnk kit is the game's build kit when the releases have none (PnkStore.placeForPack, in the packer)
            if (PnkStore.installedMeta(this, r.titleId) == null) throw e;
            log("build kit: none downloaded (" + e.getMessage() + "): the installed .pnk kit of " + r.titleId + " builds the game");
        }
        // the kits of the game's other programs (Kits.programs), now, while downloads are allowed: program n's build runs after this one in the packer's
        // process, which asks no one. One that cannot be had now is logged; that program's build gets it then, or says why it cannot
        for (String id : Kits.programs(this, r.titleId)) {
            if (PnkStore.installedMeta(this, id) != null) { log("build kit: program " + id + ": its installed .pnk kit"); continue; }
            String program = name + " (program " + (Long.parseUnsignedLong(id, 16) & 0xF) + ", " + id + ")";
            try { Kits.fetch(this, id, program, (done, total) -> { }, this::log); }
            catch (IOException e) { log("build kit: " + program + ": not downloaded now: " + e.getMessage()); }
        }
    }

    private void stepCompanion(BuildRequest r, File pack) throws IOException {
        if (r.companionPackage == null || r.companionPackage.isEmpty()) { progress("companion", percent.skip(BuildPercent.COMPANION, SystemClock.elapsedRealtime()), "No dual-screen companion chosen"); return; }
        File root = companionRoot(pack, dumpWork(r, pack));
        log("companion " + r.companionPackage + " for " + r.titleId + " into " + root);
        progress("companion", percent.at(BuildPercent.COMPANION, 0, SystemClock.elapsedRealtime()), "Looking up the dual-screen companion");
        Companions.Item item = Companions.find(Companions.fetch(), r.titleId);
        if (item == null) throw new BuildListener.Failure("No dual-screen companion is available for " + name + " now. The game is ready to play without one.", BuildListener.OTHER);
        String have = Companions.installedVersion(root, item.packageName);
        if (have != null && Companions.compareVersions(have, item.version) >= 0) { log("companion: " + Companions.label(item.packageName, have) + " installed already"); progress("companion", percent.finish(BuildPercent.COMPANION, SystemClock.elapsedRealtime()), name + "'s dual-screen companion is installed already, version " + have); return; }
        Companions.install(item, root, getCacheDir(), (what, done, total) -> progress("companion", percent.at(BuildPercent.COMPANION, BuildPercent.companionFraction(what, done, total), SystemClock.elapsedRealtime()), companionStep(what)));
        log("companion: " + Companions.label(item.packageName, item.version) + " installed");
        progress("companion", percent.finish(BuildPercent.COMPANION, SystemClock.elapsedRealtime()), name + "'s dual-screen companion is installed, version " + item.version);
    }

    /** The installer's step (Installer.Progress: download, verify, extract) in the card's words */
    private static String companionStep(String what) {
        switch (String.valueOf(what)) {
            case "download": return "Downloading the dual-screen companion";
            case "verify": return "Checking the dual-screen companion";
            default: return "Installing the dual-screen companion";
        }
    }

    /** The work folder from the pack when the pack is in it (dump's ../<title ID>-work/android-pack), else beside the dump (DumpCheck.workOf) */
    private static File dumpWork(BuildRequest r, File pack) {
        File parent = pack == null ? null : pack.getParentFile();
        if (parent != null && parent.getName().endsWith("-work")) return parent;
        File dump = r.base == null ? null : r.base.getAbsoluteFile();
        File dp = dump == null ? null : dump.getParentFile();
        return new File(dp != null ? dp : new File("."), r.titleId + "-work");
    }

    /** Where the runtime looks (engine/peanuts/peanuts.c rt_find_package, dev.peanuts.companion.Games.Entry.companionRoot): beside the pack, <pack>/../peanuts (the app's packs/peanuts for a pack
     *  the app owns, <title ID>-work/peanuts for one beside the dump); without a pack, beside the dump */
    static File companionRoot(File pack, File work) {
        File parent = pack == null ? null : pack.getAbsoluteFile().getParentFile();
        return new File(parent != null ? parent : work, "peanuts");
    }

    private void progress(String step, int percent, String detail) {
        // into the build log when the step or the kind of detail changes, or every 5 % of the bar (the counts in a detail change every second)
        // (the import's detail names the part it reads, base and update in turns: only its 5 % steps)
        String key = step + "|" + (step.equals("import") ? "" : String.valueOf(detail).replaceAll("[0-9][0-9.,]*", "#"));
        if (!key.equals(logKey) || percent / 5 != logBucket) {
            logKey = key;
            logBucket = percent / 5;
            BuildLogShare.line(this, logId, "progress " + step + " " + percent + " %: " + detail + " (" + (System.currentTimeMillis() - runStart) / 1000 + " s)");
        }
        if (afterFailedPrepare && "companion".equals(step)) step = "prepare";   // the queue and the Builds page keep the stop in Prepare, not "Ready, without its companion" (#1442)
        BuildPipeline.queue(this).step(id, step);   // kept for the build card of a game that stops in it
        lastPercent = percent;
        lastDetail = detail;
        if (worker != null && !timedOut) {
            BuildQueue.Item it = BuildPipeline.queue(this).get(id);
            nm.notify(NOTE, it == null ? note(percent, detail) : note(it, percent, detail));
        }
        BuildPipeline.progress(id, step, percent, detail);
    }

    private volatile int lastPercent;
    private volatile String lastDetail = "Starting";

    /** The notification the service shows now: the wait, or the game that builds */
    private Notification current() {
        BuildQueue q = BuildPipeline.queue(this);
        BuildQueue.Item it = q.get(id);
        String w = waitReason;
        BuildQueue.Item next = q.next();
        if (it == null && w != null && next != null) return waitNote(next, w);
        return it == null ? note(lastPercent, lastDetail) : note(it, lastPercent, lastDetail);
    }

    private Notification note(int percent, String detail) {
        return builder("Building " + name, detail, "").setProgress(100, Math.max(0, Math.min(100, percent)), false).addAction(action("Cancel", ACTION_CANCEL, 1)).build();
    }

    /** The game that builds: its name, the step, its place in the queue ("2 of 5"); Cancel stops it, Cancel all the queue (while others wait) */
    private Notification note(BuildQueue.Item it, int percent, String detail) {
        BuildQueue q = BuildPipeline.queue(this);
        Notification.Builder b = builder("Building " + it.name(), detail, q.placeText(it)).setProgress(100, Math.max(0, Math.min(100, percent)), false)
                .addAction(action("Cancel", ACTION_CANCEL, 1));
        if (!q.waiting().isEmpty()) b.addAction(action("Cancel all", ACTION_CANCEL_ALL, 2));
        return b.build();
    }

    /** The wait before a game: why, and that it goes on by itself; Go on anyway for a heat wait it can lift */
    private Notification waitNote(BuildQueue.Item next, String reason) {
        BuildQueue q = BuildPipeline.queue(this);
        Notification.Builder b = builder("Waiting to build " + next.name(), BuildQueue.waitText(reason), q.placeText(next));
        if (BuildQueue.WAIT_HEAT.equals(reason) && canGoOn()) b.addAction(action("Go on anyway", ACTION_GO_ON, 3));
        b.addAction(action("Cancel all", ACTION_CANCEL_ALL, 2));
        return b.build();
    }

    private Notification.Builder builder(String title, String text, String sub) {
        Notification.Builder b = new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title)
                .setContentText(text).setOnlyAlertOnce(true).setOngoing(true);
        if (!sub.isEmpty()) b.setSubText(sub);
        b.setContentIntent(openBuilds("now"));
        return b;
    }

    private Notification.Action action(String label, String what, int request) {
        Intent i = new Intent(this, BuildService.class).setAction(what);
        return new Notification.Action.Builder(null, label, PendingIntent.getService(this, request, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build();
    }

    /** The queue paused (silent): which game goes on first, and where Resume is */
    private Notification pausedNote(BuildQueue q) {
        BuildQueue.Item next = q.next();
        int n = q.waiting().size();
        String text = (next == null ? "" : next.name() + (n > 1 ? " and " + (n - 1) + " more " + (n == 2 ? "game wait." : "games wait.") : " waits.")) + " Open the app and tap Resume to go on.";
        Notification.Builder b = new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("The build queue is paused")
                .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true);
        b.setContentIntent(openBuilds("now"));
        return b.build();
    }

    /** One game's end (a queue of one, as before the queue) */
    private Notification done(boolean ok, String message, boolean stoppedByUser) {
        Notification.Builder b = new Notification.Builder(this, BuildPipeline.endChannel(nm, CHANNEL, stoppedByUser)).setSmallIcon(ok ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
                .setContentTitle(ok ? name + " is ready to play" : "Building " + name + " stopped").setContentText(firstLine(message)).setStyle(new Notification.BigTextStyle().bigText(firstLine(message))).setAutoCancel(true);
        b.setContentIntent(openBuilds("history"));
        return b.build();
    }

    /**
     * The tap on a build's notification: the app's launch intent, opening the Builds page at a tab ("now", "history"; dev.peanuts.ui.BuildsPage). Each tab
     * has its own request code: extras do not tell PendingIntents apart, so with one code (and ModBuildService's 0) the newest notification's tab opened from all
     */
    private PendingIntent openBuilds(String tab) {
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (open == null) return null;
        open.putExtra(BuildPipeline.OPEN_BUILDS, tab);
        return PendingIntent.getActivity(this, tab.equals("history") ? OPEN_HISTORY : OPEN_NOW, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static final int OPEN_NOW = 10, OPEN_HISTORY = 11;   // the request codes of openBuilds

    /** A message's main text: its first line (the lines after it are the card's Details: paths, the tools' own words) */
    private static String firstLine(String m) { return m == null ? "" : m.split("\n")[0].trim(); }

    /** The queue's end, once for all its games: what is ready, which stopped and why. Silent after Cancel all (the player asked for it) */
    private Notification queueDone(boolean allReady, String summary, boolean stoppedByUser) {
        Notification.Builder b = new Notification.Builder(this, BuildPipeline.endChannel(nm, CHANNEL, stoppedByUser))
                .setSmallIcon(allReady ? android.R.drawable.stat_sys_download_done : android.R.drawable.stat_notify_error)
                .setContentTitle(allReady ? "Your games are ready to play" : stoppedByUser ? "The build queue was stopped" : "The build queue has finished")
                .setContentText(summary).setStyle(new Notification.BigTextStyle().bigText(summary)).setAutoCancel(true);
        b.setContentIntent(openBuilds("history"));
        return b.build();
    }
}
