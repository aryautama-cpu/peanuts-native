package dev.peanuts.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.peanuts.build.Kits;
import dev.peanuts.build.PnkImporter;
import dev.peanuts.build.PnkStore;

/**
 * Use a kit file… (peanuts-docs/development/BUILD-KITS.md): the system's file picker for a `.pnk` kit archive or legacy build/mod kit `.zip`,
 * for a phone without internet. `.pnk` archives are verified natively and shown in {@link PnkCapabilitySheet}; legacy `.zip` kits continue
 * through `Kits.importFile`. The pick comes back through MainActivity.onActivityResult → LibrarySettings.result → {@link #result}.
 */
public final class KitImportUi {
    private KitImportUi() {}

    static final int REQ_KIT = 91;
    static final int REQ_PNK = 96;
    private static final String PREFS = "pnk_import_ui";
    private static final String KEY_PENDING_TITLE_ID = "pending_title_id";
    private static Runnable after;   // what a kit that was taken goes on with (the build card's: build the game)
    private static Runnable ended;   // the end of the pick, taken or not (an install that waits for it: ModKitGet)
    private static PendingPnk pendingPnk;

    private static final class PendingPnk {
        final String expectedTitleId;
        final Runnable afterInstalled;

        PendingPnk(String expectedTitleId, Runnable afterInstalled) {
            this.expectedTitleId = expectedTitleId;
            this.afterInstalled = afterInstalled;
        }
    }

    public static void pick(Activity a, Runnable afterTaken) { pick(a, afterTaken, null); }

    static void pick(Activity a, Runnable afterTaken, Runnable atEnd) {
        pendingPnk = null;
        clearPendingTitleId(a);
        ended = atEnd;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        try { after = afterTaken; a.startActivityForResult(i, REQ_KIT); }
        catch (android.content.ActivityNotFoundException e) { after = null; Toasts.makeText(a, "This device has no file picker.", Toast.LENGTH_LONG).show(); end(); }
    }

    /** Opens the document picker for a `.pnk` kit file, optionally requiring a specific 16-hex {@code expectedTitleId}. */
    public static void pickPnk(Activity a, String expectedTitleId, Runnable afterInstalled) {
        after = null;
        ended = null;
        pendingPnk = new PendingPnk(expectedTitleId, afterInstalled);
        savePendingTitleId(a, expectedTitleId);
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"application/octet-stream", "application/zip", "*/*"});
        try {
            a.startActivityForResult(i, REQ_PNK);
        } catch (android.content.ActivityNotFoundException e) {
            pendingPnk = null;
            clearPendingTitleId(a);
            Toasts.makeText(a, "This device has no file picker.", Toast.LENGTH_LONG).show();
        }
    }

    private static void end() { Runnable r = ended; ended = null; if (r != null) r.run(); }

    /** LibrarySettings.result: true when the request was this picker's */
    static boolean result(Activity a, int request, int result, Intent data) {
        if (request != REQ_KIT && request != REQ_PNK) return false;
        if (request == REQ_PNK) {
            PendingPnk req = pendingPnk;
            pendingPnk = null;
            String persistedTitleId = takePendingTitleId(a);
            String expectedTitleId = req != null && req.expectedTitleId != null ? req.expectedTitleId : persistedTitleId;
            if (result != Activity.RESULT_OK || data == null || data.getData() == null) return true;
            Uri u = data.getData();
            String fileName = displayName(a, u);
            if (PnkStore.isRejectedRawProfileName(fileName)) {
                showRawProfileRejected(a, null);
                return true;
            }
            handlePnkImport(
                    a,
                    u,
                    fileName,
                    expectedTitleId,
                    req != null ? req.afterInstalled : null,
                    null);
            return true;
        }
        Runnable then = after;
        after = null;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) { end(); return true; }
        Uri u = data.getData();
        String file = displayName(a, u);
        if (PnkStore.isRejectedRawProfileName(file)) {
            showRawProfileRejected(a, KitImportUi::end);
            return true;
        }
        if (PnkStore.isPnkFileName(file)) {
            handlePnkImport(a, u, file, null, then, KitImportUi::end);
            return true;
        }
        boolean explicitZip = file != null && file.toLowerCase(Locale.ROOT).endsWith(".zip");
        new Thread(() -> {
            String error = null;
            Kits.Taken taken = null;
            if (!explicitZip) {
                Context app = a.getApplicationContext();
                File staged = new File(PnkStore.stagingDir(app), "import-" + System.nanoTime() + ".tmp");
                boolean handedOff = false;
                try {
                    try (InputStream in = a.getContentResolver().openInputStream(u)) {
                        if (in == null) throw new IOException("This file could not be opened.");
                        PnkStore.stageStream(in, staged, PnkStore.MAX_PNK_BYTES);
                    }
                    if (PnkStore.isRawProfileMagic(staged)) {
                        PnkStore.deleteQuietly(staged);
                        a.runOnUiThread(() -> {
                            if (a.isFinishing() || a.isDestroyed()) { end(); return; }
                            showRawProfileRejected(a, KitImportUi::end);
                        });
                        return;
                    }
                    if (PnkStore.isPnkArchive(staged)) {
                        handedOff = true;
                        probeAndShowStagedPnk(a, app, staged, file, null, then, KitImportUi::end);
                        return;
                    }
                    try (InputStream in = new FileInputStream(staged)) {
                        taken = Kits.importFile(a, in);
                    }
                } catch (IOException | SecurityException e) {
                    android.util.Log.w("peanuts", "kit import failed: " + e);
                    error = e.getMessage() == null ? "This file could not be read." : e.getMessage();
                } catch (RuntimeException e) {   // a provider's or a broken file's own failure: said, never the end of the app
                    android.util.Log.w("peanuts", "kit import failed: " + e);
                    error = "This file could not be read.";
                } finally {
                    if (!handedOff) PnkStore.deleteQuietly(staged);
                }
            } else {
                try (InputStream in = a.getContentResolver().openInputStream(u)) {
                    if (in == null) throw new IOException("This file could not be opened.");
                    taken = Kits.importFile(a, in);
                } catch (IOException | SecurityException e) {
                    error = e.getMessage() == null ? "This file could not be read." : e.getMessage();
                } catch (RuntimeException e) {   // a provider's or a broken file's own failure: said, never the end of the app
                    error = "This file could not be read.";
                }
            }
            String why = error;
            boolean checked = taken != null && taken.checked;
            Kits.Taken got = taken;
            dev.peanuts.build.ModKits.Kit mod = taken == null ? null : taken.mod;
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) { end(); return; }
                if (why != null) { Feel.refused(a); new Sheet(a).setTitle("Kit file not used").setMessage(why).setPositiveButton("OK", null).setOnDismissListener(d -> end()).show(); return; }
                if (got != null && got.ask != null) { ask(a, got.ask, file, then); return; }   // an unsigned kit: the player's yes first, then (end) the rest
                if (got != null && mod == null) Library.kitsChanged();   // an unsigned kit used, or a checked one that ended it: the cover's mark at once
                if (mod != null) Toasts.makeText(a, "Mod kit " + mod.version + " checked. The game's Mods & Cheats offers it for the mod.", Toast.LENGTH_LONG).show();
                else if (got != null && got.unsigned) Toasts.makeText(a, "Unsigned build kit used. You said yes to this file before.", Toast.LENGTH_LONG).show();
                else if (checked) Toasts.makeText(a, "Build kit checked. Builds of this game use it.", Toast.LENGTH_LONG).show();
                else new Sheet(a).setTitle("Not checked")
                        .setMessage("No release names this build kit, so the app could not check where it comes from. It holds no code and only changes the game's "
                                + "tables, so builds of the game use it, and their card and log say so. Settings › App › Build kits stops using it.")
                        .setPositiveButton("OK", null).show();
                if (then != null) then.run();
                end();
            });
        }, "kit-import").start();
        return true;
    }

    private static void showRawProfileRejected(Activity a, Runnable onDone) {
        Feel.refused(a);
        Sheet s = new Sheet(a).setTitle("Kit file not used")
                .setMessage("Pick a .pnk kit archive. Raw profile.bin files are compiled automatically inside the app.")
                .setPositiveButton("OK", null);
        if (onDone != null) s.setOnDismissListener(d -> onDone.run());
        s.show();
    }

    private static void handlePnkImport(
            Activity a,
            Uri u,
            String fileName,
            String expectedTitleId,
            Runnable afterInstalled,
            Runnable onDone) {
        Context app = a.getApplicationContext();
        AtomicBoolean doneOnce = new AtomicBoolean(false);
        Runnable finishOnce = () -> {
            if (doneOnce.compareAndSet(false, true) && onDone != null) {
                onDone.run();
            }
        };
        new Thread(() -> {
            File staged = new File(PnkStore.stagingDir(app), "import-" + System.nanoTime() + ".pnk");
            try {
                try (InputStream in = a.getContentResolver().openInputStream(u)) {
                    if (in == null) throw new IOException("This file could not be opened.");
                    PnkStore.stageStream(in, staged, PnkStore.MAX_PNK_BYTES);
                }
            } catch (IOException | RuntimeException e) {
                PnkStore.deleteQuietly(staged);
                android.util.Log.w("peanuts", "pnk stage failed: " + e);
                String msg = userErrorMessage(null, e);
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || a.isDestroyed()) {
                        finishOnce.run();
                        return;
                    }
                    Feel.refused(a);
                    new Sheet(a).setTitle("Kit file not used")
                            .setMessage(msg)
                            .setPositiveButton("OK", null)
                            .setOnDismissListener(d -> finishOnce.run())
                            .show();
                });
                return;
            }
            probeAndShowStagedPnk(a, app, staged, fileName, expectedTitleId, afterInstalled, finishOnce);
        }, "pnk-probe").start();
    }

    private static void probeAndShowStagedPnk(
            Activity a,
            Context app,
            File staged,
            String fileName,
            String expectedTitleId,
            Runnable afterInstalled,
            Runnable onDone) {
        AtomicBoolean doneOnce = new AtomicBoolean(false);
        Runnable finishOnce = () -> {
            if (doneOnce.compareAndSet(false, true) && onDone != null) {
                onDone.run();
            }
        };
        try {
            if (PnkStore.isRawProfileMagic(staged)) {
                PnkStore.deleteQuietly(staged);
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || a.isDestroyed()) {
                        finishOnce.run();
                        return;
                    }
                    showRawProfileRejected(a, finishOnce);
                });
                return;
            }
            PnkImporter importer = new PnkImporter();
            PnkImporter.ProbeResult probe = importer.probeKit(staged);
            if (expectedTitleId != null && !expectedTitleId.isEmpty()
                    && !expectedTitleId.equalsIgnoreCase(probe.titleId)) {
                PnkStore.deleteQuietly(staged);
                String expectedUpper = expectedTitleId.toUpperCase(Locale.ROOT);
                String expectedName = Upstream.profiles().get(expectedUpper);
                if (expectedName == null) {
                    String[] sg = Library.scannedGame(expectedUpper);
                    if (sg != null && sg.length > 0 && !sg[0].isEmpty()) expectedName = sg[0];
                }
                String expectedLabel = expectedName != null && !expectedName.isEmpty()
                        ? expectedName + " (" + expectedUpper + ")" : expectedUpper;
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || a.isDestroyed()) {
                        finishOnce.run();
                        return;
                    }
                    Feel.refused(a);
                    new Sheet(a).setTitle("Wrong game kit")
                            .setMessage("This kit is for " + probe.name + " (" + probe.titleId
                                    + "), not " + expectedLabel + ".")
                            .setPositiveButton("OK", null)
                            .setOnDismissListener(d -> finishOnce.run())
                            .show();
                });
                return;
            }
            File destDir = PnkStore.kitDir(app, probe.titleId);
            PnkImporter.DiffResult diff = null;
            try {
                diff = importer.diffKitImpact(staged, destDir);
            } catch (PnkImporter.PnkException ignored) {
                // Diff is advisory; allow install sheet even if prior metadata was unreadable.
            }
            final PnkImporter.DiffResult finalDiff = diff;
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) {
                    PnkStore.deleteQuietly(staged);
                    finishOnce.run();
                    return;
                }
                PnkCapabilitySheet.show(a, importer, staged, destDir, probe, finalDiff, new PnkCapabilitySheet.Callback() {
                    @Override public void onInstalled(PnkImporter.InstallResult res) {
                        new Thread(() -> {
                            try {
                                PnkStore.recordInstall(app, probe, res);
                            } catch (IOException | RuntimeException e) {
                                android.util.Log.w("peanuts", "PnkStore.recordInstall failed: " + e);
                            } finally {
                                PnkStore.deleteQuietly(staged);
                            }
                            try { Upstream.reloadProfiles(); }
                            catch (RuntimeException | LinkageError e) { android.util.Log.w("peanuts", "pnk " + probe.titleId + ": the game table was not read again: " + e); }
                            String kitControls;
                            try {
                                kitControls = dev.peanuts.app.TouchPage.keepKitControls(app, destDir, probe.titleId, probe.name);   // its ux/*.pnc: layouts the game's page offers
                            } catch (Throwable t) {   // never in the way of the install's end
                                android.util.Log.w("peanuts", "pnk " + probe.titleId + ": controller layout failed: " + t);
                                kitControls = null;
                            }
                            String controls = kitControls;
                            if (controls != null) android.util.Log.i("peanuts", "pnk " + probe.titleId + ": " + controls);
                            a.runOnUiThread(() -> {
                                if (a.isFinishing() || a.isDestroyed()) {
                                    finishOnce.run();
                                    return;
                                }
                                Library.kitsChanged();
                                Toasts.makeText(a, "Kit installed for " + probe.name + (controls != null ? ": " + controls : ""), Toast.LENGTH_LONG).show();
                                Library.rescan(a, () -> {
                                    if (!a.isFinishing() && !a.isDestroyed() && afterInstalled != null) {
                                        afterInstalled.run();
                                    }
                                    finishOnce.run();
                                });
                            });
                        }, "pnk-finish").start();
                    }

                    @Override public void onFailed(String code, String message) {
                        PnkStore.deleteQuietly(staged);
                        android.util.Log.w("peanuts", "pnk install failed [" + code + "]: " + message);
                        if (a.isFinishing() || a.isDestroyed()) {
                            finishOnce.run();
                            return;
                        }
                        String msg = userErrorMessage(code != null ? code : "native_error", null);
                        new Sheet(a).setTitle("Kit file not used")
                                .setMessage(msg)
                                .setPositiveButton("OK", null)
                                .setOnDismissListener(d -> finishOnce.run())
                                .show();
                    }

                    @Override public void onCancelled() {
                        PnkStore.deleteQuietly(staged);
                        finishOnce.run();
                    }
                });
            });
        } catch (PnkImporter.PnkException e) {
            PnkStore.deleteQuietly(staged);
            android.util.Log.w("peanuts", "pnk probe failed [" + e.code + "]: " + e.getMessage());
            String msg = userErrorMessage(e.code, e);
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) {
                    finishOnce.run();
                    return;
                }
                Feel.refused(a);
                new Sheet(a).setTitle("Kit file not used")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .setOnDismissListener(d -> finishOnce.run())
                        .show();
            });
        } catch (RuntimeException e) {
            PnkStore.deleteQuietly(staged);
            android.util.Log.w("peanuts", "pnk probe failed (" + fileName + "): " + e);
            String msg = userErrorMessage(null, e);
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) {
                    finishOnce.run();
                    return;
                }
                Feel.refused(a);
                new Sheet(a).setTitle("Kit file not used")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .setOnDismissListener(d -> finishOnce.run())
                        .show();
            });
        }
    }

    private static String userErrorMessage(String code, Throwable error) {
        if (code != null) {
            switch (code) {
                case "native_unavailable":
                    return "Kit verification is unavailable in this app build.";
                case "tier_gate":
                    return "Turn on the local or unsigned confirmation before installing this kit.";
                case "size":
                    return "This kit file is too large to import.";
                case "io":
                    return "This kit file could not be read.";
                case "zip":
                    return "This file is not a valid .pnk kit archive.";
                case "manifest":
                    return "This kit file is missing required details or has invalid entries.";
                case "sig":
                    return "This kit file's signature does not match its contents.";
                case "revoked":
                    return "The signing key for this kit has been revoked.";
                case "expired":
                    return "This kit's signature has expired.";
                case "unknown_key":
                    return "This kit was signed by an unrecognized key.";
                case "baseline":
                    return "This kit targets a different app baseline.";
                case "json":
                case "empty":
                case "native_error":
                    return "This kit file could not be verified.";
                default:
                    return "This kit file could not be used.";
            }
        }
        if (error instanceof SecurityException) {
            return "The app could not read the selected file.";
        }
        if (error instanceof IOException) {
            return "This file could not be read or opened.";
        }
        return "This kit file could not be used.";
    }

    private static void savePendingTitleId(Context c, String titleId) {
        if (c == null) return;
        SharedPreferences.Editor ed = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (titleId != null && !titleId.trim().isEmpty()) {
            ed.putString(KEY_PENDING_TITLE_ID, titleId.trim().toUpperCase(Locale.ROOT));
        } else {
            ed.remove(KEY_PENDING_TITLE_ID);
        }
        ed.apply();
    }

    private static void clearPendingTitleId(Context c) {
        if (c == null) return;
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PENDING_TITLE_ID).apply();
    }

    private static String takePendingTitleId(Context c) {
        if (c == null) return null;
        SharedPreferences prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String id = prefs.getString(KEY_PENDING_TITLE_ID, null);
        if (id != null) {
            prefs.edit().remove(KEY_PENDING_TITLE_ID).apply();
        }
        return id;
    }

    /**
     * Allow unsigned build kits is on and no release names this kit file: the question, naming the file, kit.tsv's version and source, and the game. Yes is
     * remembered for this exact file (its SHA-256, Kits.acceptUnsigned), never for every kit; No drops the file and changes nothing
     */
    private static void ask(Activity a, Kits.Unsigned u, String file, Runnable then) {
        String game = u.adds ? u.name : Upstream.profiles().getOrDefault(u.titleId, u.name);
        StringBuilder m = new StringBuilder();
        m.append("File: ").append(file == null ? "a kit file" : file).append('\n');
        if (!u.version.isEmpty()) m.append("Version: ").append(u.version).append('\n');
        if (!u.source.isEmpty()) m.append("Source: ").append(u.source).append('\n');
        m.append("Game: ").append(game).append(" (").append(u.titleId).append(")\n");
        m.append("SHA-256: ").append(u.sha256, 0, 12).append("…\n\n");
        m.append(u.adds ? "This app version does not include this game. The kit adds it, listed from the next start of the app. "
                : "Builds of this game use this kit instead of the signed one, and may change how it plays. ");
        m.append(KitsUi.UNSIGNED_WARNING);
        android.content.Context app = a.getApplicationContext();
        new Sheet(a).setTitle("Use an unsigned build kit?").setMessage(m)
                .setPositiveButton("Use this kit", (d, w) -> new Thread(() -> {
                    String err = null;
                    try { Kits.acceptUnsigned(app, u.sha256); } catch (IOException e) { err = e.getMessage(); }
                    String said = err;
                    a.runOnUiThread(() -> {
                        if (a.isFinishing() || a.isDestroyed()) { end(); return; }
                        if (said != null) { Feel.refused(a); new Sheet(a).setTitle("Kit file not used").setMessage(said).setPositiveButton("OK", null).setOnDismissListener(x -> end()).show(); return; }
                        Library.kitsChanged();   // the game's cover says Unsigned kit at once
                        Toasts.makeText(a, u.adds ? "Unsigned build kit used. Close and open the app to see " + game + "." : "Unsigned build kit used. Builds of " + game + " use it.", Toast.LENGTH_LONG).show();
                        if (then != null) then.run();
                        end();
                    });
                }, "kit-yes").start())
                .setNegativeButton("Cancel", (d, w) -> { Kits.declineUnsigned(app, u.sha256); end(); })
                .setOnCancelListener(d -> { Kits.declineUnsigned(app, u.sha256); end(); })
                .show();
    }

    /** The picked file's name as the picker shows it, null when the provider gives none */
    private static String displayName(Activity a, Uri u) {
        try (android.database.Cursor c = a.getContentResolver().query(u, new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            return c != null && c.moveToFirst() ? c.getString(0) : null;
        } catch (RuntimeException e) { return null; }
    }
}
