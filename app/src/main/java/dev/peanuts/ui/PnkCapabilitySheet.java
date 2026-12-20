package dev.peanuts.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.util.Map;

import dev.peanuts.app.R;
import dev.peanuts.build.PnkImporter;

/**
 * Capability and trust sheet shown before installing a `.pnk` v1 kit.
 * Displays the 3-tier trust badge, signature keys, requested capabilities, baseline epoch/holds,
 * granular update impact, and requires explicit confirmation for Tier-2 (local/unsigned) kits.
 */
public final class PnkCapabilitySheet {
    private PnkCapabilitySheet() {}

    public interface Callback {
        void onInstalled(dev.peanuts.build.PnkStore.InstalledKit kit);
        void onFailed(String code, String message);
        default void onCancelled() {}
    }

    /**
     * Shows the capability sheet for a probed `.pnk` file and installs it on confirmation.
     */
    public static AlertDialog show(
            Activity activity,
            PnkImporter importer,
            File pnkFile,
            File destDir,
            PnkImporter.ProbeResult probe,
            PnkImporter.DiffResult diff,
            Callback callback) {
        Sheet.Body body = new Sheet.Body(activity);

        // Header summary card: kit title, version, trust tier badge, signature/key IDs.
        LinearLayout trustCard = PUi.inner(activity, R.color.pn_tint);
        TextView kitTitle = PUi.heading(activity, probe.name);
        trustCard.addView(kitTitle, PUi.fill());
        PUi.add(trustCard, PUi.small(activity, PUi.joined(
                "Version " + probe.version,
                "Title " + probe.titleId)), 4);
        if (!probe.authors.isEmpty()) {
            PUi.add(trustCard, PUi.small(activity, "By " + String.join(", ", probe.authors)), 4);
        }

        LinearLayout badges = PUi.row(activity);
        badges.setGravity(Gravity.CENTER_VERTICAL);
        TextView badge = tierBadge(activity, probe.tier);
        badges.addView(badge, PUi.wrap());
        if (probe.compatStatus != null && !probe.compatStatus.isEmpty()) {
            TextView compatChip = PUi.chip(activity, compatBadgeText(probe.compatStatus, probe.compatConfidence));
            compatChip.setBackground(ThemeParts.surface(
                    activity,
                    ThemeParts.Part.PILL,
                    PUi.col(activity, R.color.pn_card),
                    PUi.dp(activity, 999),
                    0,
                    0));
            LinearLayout.LayoutParams cl = PUi.wrap();
            cl.setMarginStart(PUi.dp(activity, 8));
            badges.addView(compatChip, cl);
        }
        PUi.add(trustCard, badges, 10);
        PUi.add(trustCard, PUi.small(activity, signatureLine(probe)), 8);
        if (probe.summary != null) {
            PUi.add(trustCard, PUi.body(activity, probe.summary), 8);
        }
        body.group(trustCard);

        // Engine baseline window and explicit holds.
        body.group(Sheet.heading(activity, "Baseline and holds"));
        body.under(PUi.body(activity, baselineSummary(probe)));
        if (probe.baselineStatus == PnkImporter.BaselineStatus.BELOW_FLOOR) {
            body.note("Baseline mismatch: this kit targets an older engine baseline than this app requires. Some tuning options may be ignored.");
        } else if (probe.baselineStatus == PnkImporter.BaselineStatus.ABOVE_CURRENT) {
            body.note("Baseline mismatch: this kit targets a newer engine baseline than this app version supports. Update the app for full support.");
        }
        if (probe.hasHolds()) {
            for (PnkImporter.EngineHold hold : probe.engineHolds) {
                body.note("Hold on " + hold.gate + ": " + hold.reason);
            }
        } else {
            body.note("No active holds declared.");
        }

        // What the kit asks to do, and whether this app does it (USED_CAPABILITY)
        body.group(Sheet.heading(activity, "What the kit asks to do"));
        Map<String, PnkImporter.CapabilityState> caps = probe.capabilities.requestedCapabilities();
        if (caps.isEmpty()) {
            body.under(PUi.body(activity, "Nothing beyond its tables and settings."));
        } else {
            LinearLayout capCard = PUi.inner(activity, R.color.pn_tint);
            boolean first = true;
            for (Map.Entry<String, PnkImporter.CapabilityState> entry : caps.entrySet()) {
                LinearLayout row = PUi.row(activity);
                boolean used = USED_CAPABILITY.equals(entry.getKey());
                TextView nameView = PUi.text(activity, capabilityLabel(entry.getKey()), 14, R.color.pn_text, 600);
                TextView stateView = PUi.text(
                        activity,
                        used ? "Used" : "Not used by this app",
                        13,
                        used ? R.color.pn_leaf : R.color.pn_text_2,
                        600);
                stateView.setGravity(Gravity.END);
                row.addView(nameView, PUi.weight());
                row.addView(stateView, PUi.wrap());
                if (first) {
                    capCard.addView(row, PUi.fill());
                    first = false;
                } else {
                    PUi.add(capCard, row, 8);
                }
            }
            body.under(capCard);
        }

        // Update impact summary (play_only, rebuild_shaders, rebuild_code, fresh_install).
        if (diff != null) {
            body.group(Sheet.heading(activity, "Install impact"));
            body.under(PUi.body(activity, impactSummary(diff)));
            if (diff.installedVersion != null) {
                body.note("Installed version " + diff.installedVersion + " updating to " + diff.candidateVersion + ".");
            }
        }

        // Explicit Tier-2 opt-in switch when installing local/unsigned kits.
        final boolean requiresTier2 = probe.requiresTier2OptIn();
        final boolean[] tier2Confirmed = { !requiresTier2 };
        final Switch tier2Switch;
        final LinearLayout optInRow;
        if (requiresTier2) {
            body.group(Sheet.heading(activity, "Local or unsigned confirmation"));
            optInRow = PUi.row(activity);
            optInRow.setPadding(PUi.dp(activity, 14), PUi.dp(activity, 10), PUi.dp(activity, 14), PUi.dp(activity, 10));
            optInRow.setMinimumHeight(PUi.dp(activity, 56));
            optInRow.setBackground(ThemeParts.pressable(
                    activity,
                    ThemeParts.Part.INNER,
                    PUi.col(activity, R.color.pn_warn_tint),
                    PUi.dp(activity, 14),
                    0,
                    0));

            LinearLayout labelCol = new LinearLayout(activity);
            labelCol.setOrientation(LinearLayout.VERTICAL);
            labelCol.setPadding(0, 0, PUi.dp(activity, 12), 0);
            labelCol.addView(PUi.text(activity, "Allow this local or unsigned kit", 15, R.color.pn_text, 600));
            labelCol.addView(PUi.small(activity, "This file has no trusted signature. Turn this on to install it anyway."));
            optInRow.addView(labelCol, PUi.weight());

            tier2Switch = new Switch(activity);
            tier2Switch.setChecked(false);
            tier2Switch.setFocusable(false);
            tier2Switch.setClickable(false);
            tier2Switch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            optInRow.addView(tier2Switch, PUi.wrap());
            optInRow.setClickable(true);
            optInRow.setFocusable(true);
            optInRow.setContentDescription("Allow this local or unsigned kit, off");
            optInRow.setOnClickListener(v -> tier2Switch.toggle());
            body.under(optInRow);
        } else {
            tier2Switch = null;
            optInRow = null;
        }

        final boolean[] acted = { false };
        String positiveLabel = diff != null && diff.installedVersion != null ? "Update kit" : "Install kit";
        AlertDialog dialog = new Sheet(activity)
                .setTitle("Kit details")
                .setView(body)
                .setPositiveButton(positiveLabel, null)
                .setNegativeButton("Cancel", (d, w) -> {
                    acted[0] = true;
                    if (callback != null) callback.onCancelled();
                })
                .create();

        dialog.setOnDismissListener(d -> {
            if (!acted[0] && callback != null) {
                acted[0] = true;
                callback.onCancelled();
            }
        });

        dialog.setOnShowListener(d -> {
            Button installBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button cancelBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (installBtn == null) return;
            enable(installBtn, tier2Confirmed[0]);
            if (tier2Switch != null) {
                tier2Switch.setOnCheckedChangeListener((btn, checked) -> {
                    tier2Confirmed[0] = checked;
                    enable(installBtn, checked);
                    if (optInRow != null) {
                        optInRow.setContentDescription("Allow this local or unsigned kit, " + (checked ? "on" : "off"));
                    }
                });
            }
            installBtn.setOnClickListener(Haptics.on(Haptics.Word.CLICK, v -> {
                if (requiresTier2 && !tier2Confirmed[0]) return;
                acted[0] = true;
                enable(installBtn, false);
                if (cancelBtn != null) enable(cancelBtn, false);
                if (tier2Switch != null) tier2Switch.setEnabled(false);

                boolean allowTier2 = tier2Confirmed[0];
                new Thread(() -> {
                    try {
                        dev.peanuts.build.PnkStore.InstalledKit res = dev.peanuts.build.PnkStore.install(importer, probe, pnkFile, destDir.getParentFile(), allowTier2);
                        activity.runOnUiThread(() -> {
                            boolean alive = !activity.isFinishing() && !activity.isDestroyed();
                            if (alive && dialog.isShowing()) {
                                dialog.dismiss();
                            }
                            if (callback != null) callback.onInstalled(res);
                        });
                    } catch (PnkImporter.PnkException e) {
                        failed(activity, dialog, callback, e.code, e.getMessage());
                    } catch (java.io.IOException e) {   // the kit could not be put in place: the one before (or none) stays
                        failed(activity, dialog, callback, "io", e.getMessage());
                    } catch (RuntimeException | LinkageError e) {   // the sheet never stays stuck with its buttons off
                        failed(activity, dialog, callback, "native_error", e.toString());
                    }
                }, "pnk-install").start();
            }));
        });

        dialog.show();
        dev.peanuts.app.PadFocus.watch(dialog.getWindow());   // as Sheet.show: the controller's focus frame
        return dialog;
    }

    private static void failed(Activity activity, android.app.Dialog dialog, Callback callback, String code, String message) {
        activity.runOnUiThread(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                if (dialog.isShowing()) dialog.dismiss();
                Feel.refused(activity);
            }
            if (callback != null) callback.onFailed(code, message);
        });
    }

    private static TextView tierBadge(Context c, PnkImporter.Tier tier) {
        int bgRes;
        int fgRes;
        switch (tier) {
            case OFFICIAL:
                bgRes = R.color.pn_leaf;
                fgRes = R.color.pn_on_leaf;
                break;
            case TRUSTED_CREATOR:
                bgRes = R.color.pn_primary;
                fgRes = R.color.pn_on_primary;
                break;
            default:
                bgRes = R.color.pn_warn_tint;
                fgRes = R.color.pn_text;
                break;
        }
        TextView t = PUi.text(c, "Tier " + tier.level + ", " + tier.label, 12, fgRes, 700);
        t.setBackground(ThemeParts.surface(c, ThemeParts.Part.PILL, PUi.col(c, bgRes), PUi.dp(c, 999), 0, 0));
        t.setPadding(PUi.dp(c, 10), PUi.dp(c, 5), PUi.dp(c, 10), PUi.dp(c, 5));
        return t;
    }

    private static String compatBadgeText(String status, String confidence) {
        String s;
        switch (status) {
            case "perfect": s = "Perfect"; break;
            case "playable": s = "Playable"; break;
            case "ingame": s = "In game"; break;
            case "menus": s = "Menus"; break;
            case "boots": s = "Boots"; break;
            case "broken": s = "Broken"; break;
            default: s = status; break;
        }
        if (confidence == null || confidence.isEmpty()) return s;
        String c = confidence.replace('-', ' ');
        return s + ", " + c;
    }

    private static String signatureLine(PnkImporter.ProbeResult probe) {
        if (probe.delegatedByRoot) {
            String role = probe.delegationRole != null && !probe.delegationRole.isEmpty()
                    ? ", role " + probe.delegationRole : "";
            String keys = !probe.verifiedKeyIds.isEmpty()
                    ? ", keys " + String.join(", ", probe.verifiedKeyIds) : "";
            return "Verified via official root delegation" + role + keys;
        }
        if ("verified".equals(probe.signatureState) && !probe.verifiedKeyIds.isEmpty()) {
            return "Verified signature, keys " + String.join(", ", probe.verifiedKeyIds);
        }
        if ("unsigned".equals(probe.signatureState)) {
            return "Unsigned kit file";
        }
        if ("unknown_key".equals(probe.signatureState)) {
            return "Signed with an unrecognized key";
        }
        if ("revoked".equals(probe.signatureState)) {
            return "Signature key has been revoked";
        }
        return "Signature state: " + probe.signatureState;
    }

    private static String baselineSummary(PnkImporter.ProbeResult probe) {
        String base = "Engine baseline " + probe.engineBaseline + ". ";
        switch (probe.baselineStatus) {
            case IN_WINDOW:
                return base + "Matches this app version.";
            case IN_WINDOW_WITH_HOLDS:
                return base + "Matches this app version with explicit holds.";
            case BELOW_FLOOR:
                return base + "Older than this app supports. Update the kit when available.";
            case ABOVE_CURRENT:
                return base + "Built for a newer app version.";
            default:
                return base + "Baseline compatibility could not be determined.";
        }
    }

    private static String impactSummary(PnkImporter.DiffResult diff) {
        switch (diff.action) {
            case NONE:
                return "No changes detected.";
            case META_ONLY:
                return "Only the kit's name, version or notes change.";
            case PLAY_ONLY:
                return "Changes the game's settings. Build the game again to use them.";
            case REBUILD_CONTENT:
            case REBUILD_SHADERS:
                return "Changes the game's tables. Build the game again to use them.";
            case REBUILD_CODE:
                return "Changes how the game's code is rewritten. Build the game again to use it.";
            case FRESH_INSTALL:
                return "A new kit for this game. Build the game to use it.";
            default:
                return diff.impact;
        }
    }

    /** The one capability this app applies: runtime tuning, the kit's game.tsv, from which the build makes the game's profile. The others (code patches,
     * anchors, readers and the rest) nothing in the app or the host reads yet, so they do nothing, whatever the kit asks */
    static final String USED_CAPABILITY = "runtime_tuning";

    private static String capabilityLabel(String key) {
        switch (key) {
            case "runtime_tuning":
                return "Game settings";
            case "typed_patches":
                return "Code patches";
            case "raw_code_cuts":
                return "Code cuts";
            case "content_recipes":
                return "Game file changes";
            case "native_screen_fill":
                return "Screen fill";
            case "custom_readers":
                return "Companion readers";
            case "anchors":
                return "Code addresses";
            default:
                return key;
        }
    }

    /** A dialog button on or off. It fades when off, as the app's own buttons do (Ui.button), because the dialog's own style shows a disabled button as on */
    private static void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.42f);
    }
}
