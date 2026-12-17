package dev.peanuts.build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Typed Java facade over {@link PnkNative} for probing, diffing, installing, and compiling `.pnk` v1 kits.
 * All container, signature, digest, capability, and `profile.bin` logic executes in Rust (`pnk::ops`);
 * this class strictly parses the returned JSON contracts and enforces Tier-2 opt-in checks before install.
 */
public final class PnkImporter {

    /** Transport interface for the four Phase-2 `.pnk` native contracts. */
    public interface Backend {
        String probeKit(String pnkPath);
        String installKit(String pnkPath, String destDir, boolean allowTier2);
        String compileProfile(String runtimeTomlPath, String outProfileBinPath);
        String diffKitImpact(String pnkPath, String currentPackDir);
    }

    public static final Backend NATIVE_BACKEND = new Backend() {
        @Override public String probeKit(String pnkPath) {
            return PnkNative.probeKit(pnkPath);
        }

        @Override public String installKit(String pnkPath, String destDir, boolean allowTier2) {
            return PnkNative.installKit(pnkPath, destDir, allowTier2);
        }

        @Override public String compileProfile(String runtimeTomlPath, String outProfileBinPath) {
            return PnkNative.compileProfile(runtimeTomlPath, outProfileBinPath);
        }

        @Override public String diffKitImpact(String pnkPath, String currentPackDir) {
            return PnkNative.diffKitImpact(pnkPath, currentPackDir);
        }
    };

    /** 3-tier trust classification matching `pnk_format::TrustTier`. */
    public enum Tier {
        OFFICIAL(0, "official", "Official"),
        TRUSTED_CREATOR(1, "trusted_creator", "Trusted creator"),
        LOCAL_UNSIGNED(2, "local_unsigned", "Local or unsigned");

        public final int level;
        public final String wireName;
        public final String label;

        Tier(int level, String wireName, String label) {
            this.level = level;
            this.wireName = wireName;
            this.label = label;
        }

        public boolean requiresExplicitOptIn() {
            return this == LOCAL_UNSIGNED;
        }

        public static Tier parse(String wireName, int level) {
            if ("official".equals(wireName) || level == 0) return OFFICIAL;
            if ("trusted_creator".equals(wireName) || level == 1) return TRUSTED_CREATOR;
            if ("local_unsigned".equals(wireName) || level == 2) return LOCAL_UNSIGNED;
            throw new IllegalArgumentException("Unknown tier: " + wireName + " (" + level + ")");
        }
    }

    /** Capability gate decision matching `pnk_format::CapabilityGateState`. */
    public enum CapabilityState {
        AUTO_ALLOWED("auto_allowed"),
        NOTICE_REQUIRED("notice_required"),
        OPT_IN_OFF_BY_DEFAULT("opt_in_off_by_default"),
        NOT_REQUESTED("not_requested");

        public final String wireName;

        CapabilityState(String wireName) {
            this.wireName = wireName;
        }

        public boolean isRequested() {
            return this != NOT_REQUESTED;
        }

        public static CapabilityState parse(String wireName) {
            if (wireName == null || wireName.isEmpty()) return NOT_REQUESTED;
            for (CapabilityState s : values()) {
                if (s.wireName.equals(wireName)) return s;
            }
            return NOT_REQUESTED;
        }
    }

    /** Baseline window compatibility matching `pnk::ops::baseline_status_str`. */
    public enum BaselineStatus {
        IN_WINDOW,
        IN_WINDOW_WITH_HOLDS,
        BELOW_FLOOR,
        ABOVE_CURRENT,
        UNKNOWN;

        public static BaselineStatus parse(String raw) {
            if (raw == null || raw.isEmpty()) return UNKNOWN;
            if ("in_window".equals(raw)) return IN_WINDOW;
            if (raw.startsWith("in_window_with_holds")) return IN_WINDOW_WITH_HOLDS;
            if ("below_floor".equals(raw)) return BELOW_FLOOR;
            if ("above_current".equals(raw)) return ABOVE_CURRENT;
            return UNKNOWN;
        }
    }

    /** Granular update action matching `pnk::ops::DiffKitImpactResult.action`. */
    public enum DiffAction {
        NONE("none"),
        META_ONLY("meta_only"),
        PLAY_ONLY("play_only"),
        REBUILD_CONTENT("rebuild_content"),
        REBUILD_SHADERS("rebuild_shaders"),
        REBUILD_CODE("rebuild_code"),
        FRESH_INSTALL("fresh_install");

        public final String wireName;

        DiffAction(String wireName) {
            this.wireName = wireName;
        }

        public boolean requiresRebuild() {
            return this == REBUILD_CONTENT || this == REBUILD_SHADERS || this == REBUILD_CODE || this == FRESH_INSTALL;
        }

        public static DiffAction parse(String wireName) {
            for (DiffAction a : values()) {
                if (a.wireName.equals(wireName)) return a;
            }
            throw new IllegalArgumentException("Unknown diff action: " + wireName);
        }
    }

    public static final class EngineHold {
        public final String gate;
        public final String reason;

        public EngineHold(String gate, String reason) {
            this.gate = gate;
            this.reason = reason;
        }
    }

    public static final class Capabilities {
        public final CapabilityState runtimeTuning;
        public final CapabilityState typedPatches;
        public final CapabilityState rawCodeCuts;
        public final CapabilityState contentRecipes;
        public final CapabilityState nativeScreenFill;
        public final CapabilityState customReaders;
        public final CapabilityState anchors;
        public final boolean allowRawCodeCuts;
        public final boolean rawCodeCutsRequireOptIn;
        public final boolean allowWasmReaders;

        public Capabilities(
                CapabilityState runtimeTuning,
                CapabilityState typedPatches,
                CapabilityState rawCodeCuts,
                CapabilityState contentRecipes,
                CapabilityState nativeScreenFill,
                CapabilityState customReaders,
                CapabilityState anchors,
                boolean allowRawCodeCuts,
                boolean rawCodeCutsRequireOptIn,
                boolean allowWasmReaders) {
            this.runtimeTuning = runtimeTuning;
            this.typedPatches = typedPatches;
            this.rawCodeCuts = rawCodeCuts;
            this.contentRecipes = contentRecipes;
            this.nativeScreenFill = nativeScreenFill;
            this.customReaders = customReaders;
            this.anchors = anchors;
            this.allowRawCodeCuts = allowRawCodeCuts;
            this.rawCodeCutsRequireOptIn = rawCodeCutsRequireOptIn;
            this.allowWasmReaders = allowWasmReaders;
        }

        public Map<String, CapabilityState> requestedCapabilities() {
            Map<String, CapabilityState> map = new LinkedHashMap<>();
            addIfRequested(map, "runtime_tuning", runtimeTuning);
            addIfRequested(map, "typed_patches", typedPatches);
            addIfRequested(map, "raw_code_cuts", rawCodeCuts);
            addIfRequested(map, "content_recipes", contentRecipes);
            addIfRequested(map, "native_screen_fill", nativeScreenFill);
            addIfRequested(map, "custom_readers", customReaders);
            addIfRequested(map, "anchors", anchors);
            return Collections.unmodifiableMap(map);
        }

        private static void addIfRequested(Map<String, CapabilityState> map, String key, CapabilityState state) {
            if (state.isRequested()) map.put(key, state);
        }
    }

    public static final class ModuleDigest {
        public final String sha256;
        public final String codeSha256;
        public final String impact;

        public ModuleDigest(String sha256, String codeSha256, String impact) {
            this.sha256 = sha256;
            this.codeSha256 = codeSha256;
            this.impact = impact;
        }
    }

    public static final class ProbeResult {
        public final String id;
        public final String titleId;
        public final String name;
        public final String version;
        public final String summary;
        public final List<String> authors;
        public final String license;
        public final int engineBaseline;
        public final List<EngineHold> engineHolds;
        public final String baselineStatusRaw;
        public final BaselineStatus baselineStatus;
        public final String signatureState;
        public final Tier tier;
        public final List<String> verifiedKeyIds;
        public final Capabilities capabilities;
        public final Map<String, ModuleDigest> modules;
        public final String compatStatus;
        public final String compatConfidence;
        public final boolean hasRuntimeProfile;
        public final boolean hasPatches;
        public final boolean hasAnchors;
        public final boolean delegatedByRoot;
        public final String delegationRole;

        public ProbeResult(
                String id,
                String titleId,
                String name,
                String version,
                String summary,
                List<String> authors,
                String license,
                int engineBaseline,
                List<EngineHold> engineHolds,
                String baselineStatusRaw,
                BaselineStatus baselineStatus,
                String signatureState,
                Tier tier,
                List<String> verifiedKeyIds,
                Capabilities capabilities,
                Map<String, ModuleDigest> modules,
                String compatStatus,
                String compatConfidence,
                boolean hasRuntimeProfile,
                boolean hasPatches,
                boolean hasAnchors) {
            this(id, titleId, name, version, summary, authors, license, engineBaseline, engineHolds,
                    baselineStatusRaw, baselineStatus, signatureState, tier, verifiedKeyIds,
                    capabilities, modules, compatStatus, compatConfidence,
                    hasRuntimeProfile, hasPatches, hasAnchors, false, null);
        }

        public ProbeResult(
                String id,
                String titleId,
                String name,
                String version,
                String summary,
                List<String> authors,
                String license,
                int engineBaseline,
                List<EngineHold> engineHolds,
                String baselineStatusRaw,
                BaselineStatus baselineStatus,
                String signatureState,
                Tier tier,
                List<String> verifiedKeyIds,
                Capabilities capabilities,
                Map<String, ModuleDigest> modules,
                String compatStatus,
                String compatConfidence,
                boolean hasRuntimeProfile,
                boolean hasPatches,
                boolean hasAnchors,
                boolean delegatedByRoot,
                String delegationRole) {
            this.id = id;
            this.titleId = titleId;
            this.name = name;
            this.version = version;
            this.summary = summary;
            this.authors = authors;
            this.license = license;
            this.engineBaseline = engineBaseline;
            this.engineHolds = engineHolds;
            this.baselineStatusRaw = baselineStatusRaw;
            this.baselineStatus = baselineStatus;
            this.signatureState = signatureState;
            this.tier = tier;
            this.verifiedKeyIds = verifiedKeyIds;
            this.capabilities = capabilities;
            this.modules = modules;
            this.compatStatus = compatStatus;
            this.compatConfidence = compatConfidence;
            this.hasRuntimeProfile = hasRuntimeProfile;
            this.hasPatches = hasPatches;
            this.hasAnchors = hasAnchors;
            this.delegatedByRoot = delegatedByRoot;
            this.delegationRole = delegationRole;
        }

        public boolean requiresTier2OptIn() {
            return tier.requiresExplicitOptIn();
        }

        public boolean hasHolds() {
            return !engineHolds.isEmpty();
        }

        public boolean isWithinBaselineWindow(int floor, int current) {
            return engineBaseline >= floor && engineBaseline <= current;
        }

        public boolean isBelowFloor(int floor) {
            return engineBaseline < floor;
        }

        public boolean isAboveCurrent(int current) {
            return engineBaseline > current;
        }
    }

    public static final class InstallResult {
        public final String id;
        public final String titleId;
        public final String version;
        public final Tier tier;
        public final int extractedFiles;
        public final String profileBinPath;
        public final int profileBinBytes;
        public final int engineBaseline;

        public InstallResult(
                String id,
                String titleId,
                String version,
                Tier tier,
                int extractedFiles,
                String profileBinPath,
                int profileBinBytes,
                int engineBaseline) {
            this.id = id;
            this.titleId = titleId;
            this.version = version;
            this.tier = tier;
            this.extractedFiles = extractedFiles;
            this.profileBinPath = profileBinPath;
            this.profileBinBytes = profileBinBytes;
            this.engineBaseline = engineBaseline;
        }
    }

    public static final class CompileResult {
        public final String titleId;
        public final String enginePreset;
        public final int engineBaseline;
        public final int bytesWritten;
        public final int ruleCount;
        public final int optionCount;

        public CompileResult(
                String titleId,
                String enginePreset,
                int engineBaseline,
                int bytesWritten,
                int ruleCount,
                int optionCount) {
            this.titleId = titleId;
            this.enginePreset = enginePreset;
            this.engineBaseline = engineBaseline;
            this.bytesWritten = bytesWritten;
            this.ruleCount = ruleCount;
            this.optionCount = optionCount;
        }
    }

    public static final class ModuleChange {
        public final String module;
        public final String kind;
        public final String impact;

        public ModuleChange(String module, String kind, String impact) {
            this.module = module;
            this.kind = kind;
            this.impact = impact;
        }
    }

    public static final class DiffResult {
        public final String id;
        public final String titleId;
        public final String installedVersion;
        public final String candidateVersion;
        public final DiffAction action;
        public final String impact;
        public final boolean metadataChanged;
        public final List<ModuleChange> changes;

        public DiffResult(
                String id,
                String titleId,
                String installedVersion,
                String candidateVersion,
                DiffAction action,
                String impact,
                boolean metadataChanged,
                List<ModuleChange> changes) {
            this.id = id;
            this.titleId = titleId;
            this.installedVersion = installedVersion;
            this.candidateVersion = candidateVersion;
            this.action = action;
            this.impact = impact;
            this.metadataChanged = metadataChanged;
            this.changes = changes;
        }
    }

    public static final class PnkException extends Exception {
        private static final long serialVersionUID = 1L;
        public final String code;

        public PnkException(String code, String message) {
            super(message);
            this.code = code == null || code.isEmpty() ? "unknown" : code;
        }
    }

    private final Backend backend;

    public PnkImporter() {
        this(NATIVE_BACKEND);
    }

    public PnkImporter(Backend backend) {
        this.backend = Objects.requireNonNull(backend, "backend");
    }

    public ProbeResult probeKit(File pnkFile) throws PnkException {
        Objects.requireNonNull(pnkFile, "pnkFile");
        return parseProbeJson(backend.probeKit(pnkFile.getPath()));
    }

    public DiffResult diffKitImpact(File pnkFile, File currentPackDir) throws PnkException {
        Objects.requireNonNull(pnkFile, "pnkFile");
        Objects.requireNonNull(currentPackDir, "currentPackDir");
        return parseDiffJson(backend.diffKitImpact(pnkFile.getPath(), currentPackDir.getPath()));
    }

    /**
     * Installs a `.pnk` archive after enforcing the Tier-2 explicit opt-in check against a prior probe result.
     */
    public InstallResult installKit(ProbeResult probed, File pnkFile, File destDir, boolean allowTier2)
            throws PnkException {
        Objects.requireNonNull(probed, "probed");
        Objects.requireNonNull(pnkFile, "pnkFile");
        Objects.requireNonNull(destDir, "destDir");
        if (probed.requiresTier2OptIn() && !allowTier2) {
            throw new PnkException(
                    "tier_gate",
                    "Local or unsigned kit requires explicit user confirmation before installation.");
        }
        return parseInstallJson(backend.installKit(pnkFile.getPath(), destDir.getPath(), allowTier2));
    }

    /**
     * Installs a `.pnk` archive. When {@code allowTier2} is false, probes first so Tier-2 kits fail cleanly
     * without extracting any files.
     */
    public InstallResult installKit(File pnkFile, File destDir, boolean allowTier2) throws PnkException {
        Objects.requireNonNull(pnkFile, "pnkFile");
        Objects.requireNonNull(destDir, "destDir");
        if (!allowTier2) {
            ProbeResult probed = probeKit(pnkFile);
            return installKit(probed, pnkFile, destDir, false);
        }
        return parseInstallJson(backend.installKit(pnkFile.getPath(), destDir.getPath(), true));
    }

    public CompileResult compileProfile(File runtimeTomlFile, File outProfileBinFile) throws PnkException {
        Objects.requireNonNull(runtimeTomlFile, "runtimeTomlFile");
        Objects.requireNonNull(outProfileBinFile, "outProfileBinFile");
        return parseCompileJson(backend.compileProfile(runtimeTomlFile.getPath(), outProfileBinFile.getPath()));
    }

    public static ProbeResult parseProbeJson(String json) throws PnkException {
        JSONObject obj = requireOkObject(json);
        try {
            String id = obj.getString("id");
            String titleId = obj.getString("title_id");
            String name = obj.getString("name");
            String version = obj.getString("version");
            String summary = optNullableString(obj, "summary");
            List<String> authors = readStringList(obj.optJSONArray("authors"));
            String license = optNullableString(obj, "license");
            int engineBaseline = obj.getInt("engine_baseline");

            List<EngineHold> holds = new ArrayList<>();
            JSONArray holdsArr = obj.optJSONArray("engine_holds");
            if (holdsArr != null) {
                for (int i = 0; i < holdsArr.length(); i++) {
                    JSONObject h = holdsArr.getJSONObject(i);
                    holds.add(new EngineHold(h.getString("gate"), h.getString("reason")));
                }
            }

            String baselineStatusRaw = optNullableString(obj, "baseline_status");
            BaselineStatus baselineStatus = BaselineStatus.parse(baselineStatusRaw);
            String signatureState = obj.getString("signature_state");
            Tier tier = Tier.parse(obj.optString("tier", ""), obj.optInt("tier_level", -1));
            List<String> verifiedKeyIds = readStringList(obj.optJSONArray("verified_key_ids"));

            JSONObject capObj = obj.getJSONObject("capabilities");
            Capabilities capabilities = new Capabilities(
                    CapabilityState.parse(capObj.optString("runtime_tuning", "not_requested")),
                    CapabilityState.parse(capObj.optString("typed_patches", "not_requested")),
                    CapabilityState.parse(capObj.optString("raw_code_cuts", "not_requested")),
                    CapabilityState.parse(capObj.optString("content_recipes", "not_requested")),
                    CapabilityState.parse(capObj.optString("native_screen_fill", "not_requested")),
                    CapabilityState.parse(capObj.optString("custom_readers", "not_requested")),
                    CapabilityState.parse(capObj.optString("anchors", "not_requested")),
                    capObj.optBoolean("allow_raw_code_cuts", false),
                    capObj.optBoolean("raw_code_cuts_require_opt_in", false),
                    capObj.optBoolean("allow_wasm_readers", false));

            Map<String, ModuleDigest> modules = new LinkedHashMap<>();
            JSONObject modsObj = obj.optJSONObject("modules");
            if (modsObj != null) {
                Iterator<String> keys = modsObj.keys();
                while (keys.hasNext()) {
                    String modName = keys.next();
                    JSONObject m = modsObj.getJSONObject(modName);
                    modules.put(modName, new ModuleDigest(
                            m.getString("sha256"),
                            optNullableString(m, "code_sha256"),
                            m.getString("impact")));
                }
            }

            String compatStatus = optNullableString(obj, "compat_status");
            String compatConfidence = optNullableString(obj, "compat_confidence");
            boolean hasRuntimeProfile = obj.optBoolean("has_runtime_profile", false);
            boolean hasPatches = obj.optBoolean("has_patches", false);
            boolean hasAnchors = obj.optBoolean("has_anchors", false);
            String delegatedRaw = optNullableString(obj, "delegated_by_root");
            boolean delegatedByRoot = false;
            if (delegatedRaw != null) {
                String norm = delegatedRaw.trim();
                delegatedByRoot = !norm.isEmpty()
                        && !"false".equalsIgnoreCase(norm)
                        && !"0".equals(norm)
                        && !"null".equalsIgnoreCase(norm);
            } else {
                delegatedByRoot = obj.optBoolean("delegated_by_root", false);
            }
            String delegationRole = delegatedByRoot ? optNullableString(obj, "delegation_role") : null;

            return new ProbeResult(
                    id,
                    titleId,
                    name,
                    version,
                    summary,
                    Collections.unmodifiableList(authors),
                    license,
                    engineBaseline,
                    Collections.unmodifiableList(holds),
                    baselineStatusRaw,
                    baselineStatus,
                    signatureState,
                    tier,
                    Collections.unmodifiableList(verifiedKeyIds),
                    capabilities,
                    Collections.unmodifiableMap(modules),
                    compatStatus,
                    compatConfidence,
                    hasRuntimeProfile,
                    hasPatches,
                    hasAnchors,
                    delegatedByRoot,
                    delegationRole);
        } catch (JSONException | IllegalArgumentException e) {
            throw new PnkException("json", "Invalid probe payload: " + e.getMessage());
        }
    }

    public static InstallResult parseInstallJson(String json) throws PnkException {
        JSONObject obj = requireOkObject(json);
        try {
            return new InstallResult(
                    obj.getString("id"),
                    obj.getString("title_id"),
                    obj.getString("version"),
                    Tier.parse(obj.optString("tier", ""), obj.optInt("tier_level", -1)),
                    obj.getInt("extracted_files"),
                    optNullableString(obj, "profile_bin_path"),
                    obj.optInt("profile_bin_bytes", 0),
                    obj.getInt("engine_baseline"));
        } catch (JSONException | IllegalArgumentException e) {
            throw new PnkException("json", "Invalid install payload: " + e.getMessage());
        }
    }

    public static CompileResult parseCompileJson(String json) throws PnkException {
        JSONObject obj = requireOkObject(json);
        try {
            return new CompileResult(
                    obj.getString("title_id"),
                    obj.getString("engine_preset"),
                    obj.getInt("engine_baseline"),
                    obj.getInt("bytes_written"),
                    obj.getInt("rule_count"),
                    obj.getInt("option_count"));
        } catch (JSONException e) {
            throw new PnkException("json", "Invalid compile payload: " + e.getMessage());
        }
    }

    public static DiffResult parseDiffJson(String json) throws PnkException {
        JSONObject obj = requireOkObject(json);
        try {
            List<ModuleChange> changes = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("changes");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject c = arr.getJSONObject(i);
                    changes.add(new ModuleChange(
                            c.getString("module"),
                            c.getString("kind"),
                            c.getString("impact")));
                }
            }
            return new DiffResult(
                    obj.getString("id"),
                    obj.getString("title_id"),
                    optNullableString(obj, "installed_version"),
                    obj.getString("candidate_version"),
                    DiffAction.parse(obj.getString("action")),
                    obj.getString("impact"),
                    obj.optBoolean("metadata_changed", false),
                    Collections.unmodifiableList(changes));
        } catch (JSONException | IllegalArgumentException e) {
            throw new PnkException("json", "Invalid diff payload: " + e.getMessage());
        }
    }

    private static JSONObject requireOkObject(String json) throws PnkException {
        if (json == null || json.trim().isEmpty()) {
            throw new PnkException("empty", "Empty response from native kit engine");
        }
        final JSONObject obj;
        try {
            obj = new JSONObject(json);
        } catch (JSONException e) {
            throw new PnkException("json", "Malformed JSON from native kit engine: " + e.getMessage());
        }
        if (obj.has("ok") && !obj.optBoolean("ok", false)) {
            throw new PnkException(
                    obj.optString("code", "native_error"),
                    obj.optString("error", "Native kit operation failed"));
        }
        return obj;
    }

    private static String optNullableString(JSONObject obj, String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        String value = obj.optString(key, null);
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed) ? null : trimmed;
    }

    private static List<String> readStringList(JSONArray arr) throws JSONException {
        if (arr == null) return Collections.emptyList();
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(arr.getString(i));
        }
        return out;
    }
}
