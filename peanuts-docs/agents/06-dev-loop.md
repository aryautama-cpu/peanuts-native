# 06 — The developer loop: which tool when, and before a pull request

One page for people and agents: the tools this repository has for building, running, debugging, measuring and checking a change, when to use which, and what a pull request needs. It links to where each tool is described instead of repeating it. Game files, builds and runs stay outside the repository ([AGENTS.md](../../AGENTS.md)).

Banana Native's target is Android: a change is checked with the unit tests, the Python tests and short runs on a phone ([Checking a change for Android](#checking-a-change-for-android)). The Mac tools in sections 1-5 are nxnative's upstream toolchain, used for bring-up, shader builds and debugging; they are not a required check.

## Checking a change for Android

1. **Unit tests**: `make -C engine/host/tests GAME=<id> run` for the host; `make -C engine/gfx/tests GAME=<id> run` when the change reaches graphics or the shader chain.
2. **Python tests**: `python3 -m unittest discover -s packer/tests` (with `DM_GAME=<id>`). They include the launcher's plain-Java parts, checked on the JVM by the `test_android_*.py` and `test_launcher_settings.py` tests (front ends, shader libraries, saves, pack finding, driver zips, the readiness check), and the pack script (`test_pack_android.py`).
3. **A phone run** ([peanuts-docs/development/android/TESTING.md](../development/android/TESTING.md)): install and run the test app `dev.nxnative.android`, never the play app `dev.nxnative.android.play` or the release. Never delete or overwrite a save folder: test runs use a copied save ([Saves](../development/android/TESTING.md#saves)). About 20 s of roaming play after the level loads is enough ([Fast test runs](../development/android/TESTING.md#fast-test-runs)); read the log for new `[RED]` lines, crashes and frame times. Every round includes one run on the system driver and one on a Turnip driver through `DM_VK_DRIVER` ([Custom GPU drivers](../../app/README.md#custom-gpu-drivers)). Force-stop the test app afterwards (`adb shell am force-stop dev.nxnative.android`).
4. **The pull request** names the tests that ran, the games and versions played on the phone, the phone and both drivers, measurements before and after where the change is about speed, memory, power or heat, and what was not checked.

## 1. Build and run on the Mac (upstream toolchain)

| Step | Tool | Details |
|---|---|---|
| A new game's survey and provisional profile | `scripts/build_ipa_from_nsp.py <dump folder>` | The survey and the provisional profile; the Mac-only build and the Mac host are gone. [NEW-GAME.md](../development/NEW-GAME.md) |
| Rebuild only the shaders | `DM_GAME=<id> packer/dmsh_build.py` (after a chain change: `dmsh_chain.py --header` first) | the chain procedure in [AGENTS.md](../../AGENTS.md); [04](04-graphics.md) |
| Run with scripted input | `DM_KEYS` (button presses at fixed seconds or frames), `DM_CTL` (presses, screenshots and dumps while it runs), `DM_REC` (records what the player does as `DM_KEYS` steps, to replay a bug report's path or make a route) | [05, Scripted input](05-debugging.md#scripted-input-and-thread-scheduling) |

A new title starts from the [checklist](README.md#checklist-for-a-new-title) and [03](03-bringup.md).

## 2. When something is wrong

1. Search the [symptom index](symptoms.md) for the `[RED]` line, abort text or what you see; it leads to the reference entry and the games it was found on.
2. Crashes: the host's `CRASH sig=…` report, the macOS crash report, lldb scripts, Ghidra / objdump on the rewritten modules: [05](05-debugging.md#reading-a-crash-report).
3. Hangs and threads: `DM_WATCH=<s>` / `DM_WATCH_STALL=<s>` dump every thread ([03, Reading the log](03-bringup.md#reading-the-log)); `DM_THR=1`, `DM_SVC=1`, `DM_FS=1` log thread SVCs, memory SVCs and file opens; `sample` / `xctrace` name the guest threads during a hitch ([05](05-debugging.md#scripted-input-and-thread-scheduling)); `DM_HLECOUNT=<file>` counts every HLE function and SVC the game called.
4. Guest state without a debugger: `DM_PROBE` and its watch and heap variants ([05](05-debugging.md#probes-without-a-debugger-dm_probe)).
5. Wrong picture: `screenshot` lines in the `DM_CTL` file, `DM_NVN_PASSDUMP` (every pass, its attachments, bindings and draw state), `DM_NVN_TEXDUMP` / `DM_NVN_TEXSNAP` (render targets as PNG), `DM_NVN_CBDUMP` (uniform buffers, vertex streams), `DM_NVN_HILITE` / `DM_NVN_DEPTHOVR` / `DM_NVN_SKIP_FS` (isolate a draw), `DM_NVN_KEYDUMP` and `DM_NVN_MAGSCAN` on the phone: [04, Diagnostic switches](04-graphics.md#7-diagnostic-switches-host) and [05, Intermittent rendering glitches](05-debugging.md#intermittent-rendering-glitches).
6. Slow frames: the `[longframe]` lines and the hitch dump (`DM_HITCH_DUMP`), pipeline compile waits ([05](05-debugging.md#pipeline-compile-waits)), GPU time per pass (`DM_NVN_GPUPROF`, `DM_AB` A/B phases, `DM_GPU_CAPTURE` for Xcode; read with `tools/gpuprof.py`): [05, GPU time on the device](05-debugging.md#gpu-time-on-the-device). Attachment traffic: `packer/tbdr_*.py` over a pass dump.
7. Memory: the host's memory line, `footprint`, `vmmap`, `DM_NVN_ALLOCPROF=1`: [05, Memory growth](05-debugging.md#memory-growth).
8. Shaders: `tools/shader_regressions.py` (shaders that built in the previous chain and fail now), `DM_NVN_SHDUMP` (programs missing from the map), the offline link check ([05](05-debugging.md#offline-pipeline-link-check)).
9. On the phone: switches in the app's `env.txt`, results in its `files/logs/` ([Diagnostic switches](../development/android/TESTING.md#diagnostic-switches)); on an iPhone, `Documents/env.txt` and `Documents/log.txt` ([05, On-device diagnostics](05-debugging.md#on-device-diagnostics-ios)).
10. Game updates and fixed addresses: `tools/nso_fnmap.py`, `tools/insn_census.py`, `tools/sdis.py`, `packer/nso_syms.py`, `packer/nso2elf.py` ([Tools](../development/development.md#tools-packer)).

## 3. Measuring

Frame times on the phone: [device_smoke.py](#4-a-multi-game-check-on-the-phone-scriptsdevice_smokepy) reports them per route. Power and energy per frame: [Power](../development/development.md#power).

## 4. A multi-game check on the phone: `scripts/device_smoke.py`

`scripts/device_smoke.py` runs two builds of the app on one phone along each game's `smoke.tsv` route and compares them: the multi-game check a change to shared runtime code asks for. The Mac harness `scripts/regress.py` and the Mac benchmark `scripts/bench.py` were removed with the Mac host.

## 5. Which games a change can reach

`python3 scripts/pr_impact.py` (also `pr_ready.py --impact`) lists the shared code a branch touches, how many profiles that reaches, and a shortlist of games to play on the phone. It needs no game files.

## 6. Continuous integration

`.github/workflows/peanuts.yml` runs on every pull request: `tests`, the importer tests, the profile checks and `scripts/pr_checks.sh` (the Python tool tests of `packer/tests` on the head against the merge-base) ([Continuous integration](../development/development.md#continuous-integration)). `.github/workflows/fuzz.yml` fuzzes the file parsers nightly from synthetic seeds; a change to a parser in `romfs.py`, `nacp.py`, `shader_split.py` or `uepak.py` can run its harness locally (`packer/fuzz/fuzz_<parser>.py --time 300`). The phone runs, `profile_guess.py --check` and the translator tests with `DMSH_TEST_METAL=1` / `DMSH_TEST_GPU=1` stay local.

## 7. Before you open a pull request

By what the change touches (the largest that applies):

- **Docs only:** `python3 -m unittest packer/tests/test_docs.py`; after a change to `peanuts-docs/reference`, `python3 packer/docs_symptoms.py`; after editing `peanuts-docs/images/gallery.tsv`, `python3 tools/docs_gallery.py` (also resolves conflicts inside the generated gallery of `peanuts-docs/reference/nxnative.md`).
- **A Python tool or script** (`scripts/`, `packer/`, `tools/`): the ratchet `lint-python.yml` runs, ruff and pyright with no new finding: `<venv>/bin/python3 tools/lint_python.py`, from a venv with `.github/requirements/lint.txt` installed, kept on the drive of the NSP folders, not in the home folder ([Continuous integration](../development/development.md#continuous-integration)). The system Python has neither tool, and the check stops at a `[RED]` line there: that is not a pass. A generated page (`docs_*.py`) is compared in CI on a clean checkout, so it must not read untracked or git-ignored files such as `engine/host/gen`.
- **One game's profile or note** (`games/<id>/`): the Python tool tests; a full shader build of that game (and its Android library) after a change to its shader inputs; the game on the phone ([Checking a change for Android](#checking-a-change-for-android)), with numbers when the change is about speed; the finding in the game's note ([AGENTS.md](../../AGENTS.md)).
- **The `.pnk` kit code** (`PnkNative`, `PnkImporter`, `PnkStore`, `PnkCapabilitySheet`, `KitLayouts`, `crates/android-pack-jni`): `python3 -m unittest tests/test_pnk_importer.py tests/test_touch_controls.py` with a JDK and cargo (without them the JVM test is skipped, which is not a pass), and the Rust checks in [rust.md](../development/rust.md#checking-a-change). Every kit is tier 2 on the phone today ([pnk-kits.md, Trust](../development/pnk-kits.md#trust)), so a test of the import turns on **Allow this local or unsigned kit**.
- **The host, the chain, the tools or the launcher** (`engine/host`, `engine/gfx`, `packer`, `tools`, `android`, `scripts`): everything above, the unit tests (`make -C engine/host/tests GAME=<id> run`, `make -C engine/gfx/tests GAME=<id> run`), `dmsh_chain.py --header` and `vk_android_build.py --header` after a chain change, and phone runs on the games the change most likely reaches, on the system driver and on Turnip ([Checking a change for Android](#checking-a-change-for-android)); name the games and why you chose them: the others are unchecked.
