# Contributing to Peanuts Native

Peanuts Native is built on [Banana Native](https://git.eden-emu.dev/moceure/BananaNative) and adds a second-screen
companion for dual-screen Android handhelds. It is no longer synced from Banana Native: it was detached on 2026-12-02
and is developed on its own from there, so no `PEANUTS` markers or upstream edit rows are needed, and the old ones were
taken out of the comments on 2026-12-18. Read `PEANUTS.md` at the repository root first. Where
Peanuts code hooked into the files that came from Banana Native is recorded in [hooks.md](peanuts-docs/development/hooks.md), and the
day-by-day status log of what's been built and verified on the Thor is [status-log.md](peanuts-docs/project/status-log.md).

Setting up: clone the repository and run `sh scripts/install-hooks.sh` once. The three large generated tables of the games that have
landed are not in the working tree; `python3 scripts/tables.py get` fetches them when a build, a kit or a test needs them
([tables.md](peanuts-docs/development/tables.md)). A clone of one commit is 220 MB on disk: [light-clone.md](peanuts-docs/development/light-clone.md).

## Reporting a problem

Open an issue with the form that fits the problem: it asks for what a problem is traced with, the log of the run among
it.

- **The log.** Where the app shares it: [Where is the game log?](peanuts-docs/players/troubleshooting/README.md#where-the-logs-are). With `adb`, the logs
  are in `/sdcard/Android/data/<app>/files/logs/`; for a crash, add `adb logcat -d -b crash`
  ([peanuts-docs/development/android/TESTING.md](peanuts-docs/development/android/TESTING.md#7-send-the-log-back)).
- **A summary.** `python3 scripts/log_digest.py <log, folder of logs or zip>` prints about 50-80 lines: the device and
  driver, the stage the run reached, the crash, the `[RED]` lines and the frame rate. It leaves out key-like lines.
- Look at what you attach before you attach it.

Questions, ideas and device reports go in the **Question, device report or development topic** form.

## Where code goes

New code goes in Peanuts-only places where that fits:

- `app/src/main/java/dev/peanuts/` — launcher side: the `Presentation` on the second display, its view, the
  JNI bridge, the library/build UI, the companion catalog.
- `app/src/peanuts/` — the Peanuts app's clean launcher badge, and the rebrand's notes; every other resource is in
  `app/src/main/res/`.
- `engine/peanuts/` — host side, plain C: the companion package loader, guest readers, the per-frame tick, input
  injection, the on-device NSP/XCI importer, the `.nup` RomFS provider, the companion runtime port (`engine/peanuts/rt/`).
- `kits/`, `scripts/`, `tests/`, `release/` — build kits, dev/CI scripts, tests, and release data.

A change to a file that came from Banana Native is fine when that is where it belongs. Keep it to what the change
needs: don't reformat or restyle code you didn't otherwise need to touch.

Settings go through the app's own mechanisms: `env.txt` switches named `DM_<AREA>_<NAME>`, lines
over `DM_CTL`. Don't add a new settings UI inside an upstream class. What new files, functions and switches are named:
[naming.md](peanuts-docs/development/naming.md).

## The shader chain is one thing, not two

`packer/dmsh_*.py` (the translator half of the chain) and `packer/vk_android_*.py` (the Vulkan half)
are not independent: `DMSH_VK_CHAIN` covers `DMSH_CHAIN`, so a change to *either* moves `DMSH_VK_CHAIN` and forces
re-translation on every device. **Never change `vk_android_build.py`, `vk_android_spv.py`, `vk_android_delta.py`,
`vk_android_win.py`, `dmsh_abi_vk.h`, or any `dmsh_*` file without following the full procedure** in
[shader-chain.md](peanuts-docs/development/shader-chain.md). A pull request never changes `packer/dmsh_chain.lock` or the chain headers, and a
change to the translator or to a shader chain tool needs a **shader impact report** in the PR text: the same page says
how to make it.

## A new-game pull request

A new-game pull request adds one game's profile and nothing else. Read NEW-GAME.md for the steps, and ARCHITECTURE.md for what a
profile may hold: if your game only works with a key that hides a core problem (most ledger `goal: host` keys, such as
`core_preempt`), keep it for now, open a "Core fix request" issue if none exists yet, and link it in the pull request.

Before you open it
- Base it on the `dev` branch, never on `main`. Rebase on it; do not merge it in.
- One game per pull request. Any engine change (a host, renderer, rewriter, shader-tool, launcher, tool or table change: every file that is not the game's own, docs or a test) goes in its own pull request first. If your profile needs it, write "Depends on: #<n>" and keep the profile a draft until that one lands.
- Touch only `games/<title ID>/`. Do not edit the games table in `games/README.md`: it is generated (`scripts/games_table.py`) from your profile and the line
  `<!-- games table row: sdk=<SDK> | engine=<engine> -->` under the title of your note, and a maintainer writes it after the landing.
  An older pull request that added its row by hand: rebase on `dev`, keep dev's games table (`git checkout origin/dev -- games/README.md`), and add
  the note's line (or run `python3 scripts/games_table.py --adopt`, which writes it from your row, then restore dev's table).
- Switch 1 games only. A game that needs a network sign-in to reach play cannot be supported, since Peanuts is always offline.

Never in the pull request
- Binaries of any kind, `vk_prewarm.bin` included. Attach your runs' `.keys` files instead; we build the seed.
- `release/release-titles.txt`, `release/games.tsv`, `nxGames`, `readiness.tsv`, the Supported games tables, `games.json` or the issue forms. We add the game after our own device runs and credit you as its contributor.
- A file over 10 MB. If your shader tables are larger, open an issue first.
- Game files, keys, or anything extracted from a game.

What the pull request brings, each under its own heading in [new-game-pr.md](peanuts-docs/development/new-game-pr.md):

- [The profile](peanuts-docs/development/new-game-pr.md#the-profile): the rows of `game.tsv`, the shader tables as `shader_split.py` wrote them, and the note from the template.
- [Frame rate](peanuts-docs/development/new-game-pr.md#frame-rate): the frame rates the game can hold, each cap measured.
- [Prewarm seed](peanuts-docs/development/new-game-pr.md#prewarm-seed-first-launch-without-stutter): the `.keys` file of each driver's run, attached; never a `vk_prewarm.bin`.
- [Fast Prepare](peanuts-docs/development/new-game-pr.md#fast-prepare-targeted-shader-split): `shader_files.tsv`, with a full and a targeted split whose tables match.
- [Checks](peanuts-docs/development/new-game-pr.md#checks-paste-the-result-lines): `pr_ready.py`, `docs_patches.py`, the Python tests and the profile checks, with their result lines.
- [Device evidence](peanuts-docs/development/new-game-pr.md#device-evidence-in-two-tiers): Tier A to land as a profile, Tier B to be considered for the release list.

The three large tables (`shader_map.tsv`, `shader_pairs.tsv`, `pso_manifest.tsv`) go into `games/<title ID>/` with the profile, as the
split writes them. The tables of games already in the project are not in the working tree: `kits/tables/<title ID>.tsv` names them, and
`python3 scripts/tables.py get` fetches them. A maintainer sweeps landed tables out of the tree ([tables.md](peanuts-docs/development/tables.md)).
To change a table of such a game, put its current bytes into the folder and change them there:
`python3 scripts/tables.py get`, then `cp "$(python3 scripts/tables.py path <title ID> <name>)" games/<title ID>/ && chmod u+w games/<title ID>/<name>`
(or run the split again). Commit the file in `games/<title ID>/`; a maintainer sweeps it out after it lands. A branch from before the
sweep gets a modify/delete conflict on that file (`CONFLICT (modify/delete): ... deleted in ...`): keep the file with `git add games/<title ID>/<name>`, and never
accept the deletion, or the change is lost ([tables.md](peanuts-docs/development/tables.md#changing-a-table-of-a-game-already-in-the-project)).

## The profile rules

`python3 scripts/pr_ready.py` checks each rule a game profile is held to and says how to fix what it finds. The Game rules check
(`.github/workflows/game-lane.yml`) runs it on every pull request that touches a game. A new profile (no `game.tsv` at the merge-base)
meets every rule; a changed profile meets the rules of what the change touches. The rules, one row each: [profile-rules.md](peanuts-docs/development/profile-rules.md).
The first of them, no engine change in the same pull request as a profile change, has one exception: [Migrations](#migrations).

### The smoke route

`games/<title ID>/smoke.tsv` is the game's boot smoke test, the route the regression harness runs. Its rows, a phone's own
values, and what to attach when you have no route of your own: [profile-rules.md, The smoke route](peanuts-docs/development/profile-rules.md#the-smoke-route).

### The standard set on a phone

`scripts/device_smoke.py` runs the routes on an Android device over adb with two APKs of the app, the base of a pull request and its
head: [profile-rules.md, The standard set on a phone](peanuts-docs/development/profile-rules.md#the-standard-set-on-a-phone).

### The kit notes of a change

A pull request that changes a file a release game's build kit carries adds the kit's next version on top of
`kits/games/<title ID>.tsv`: [profile-rules.md, The kit notes of a change](peanuts-docs/development/profile-rules.md#the-kit-notes-of-a-change).

### Migrations

A maintainer's migration is the one exception. A migration moves a game's special case out of shared code into its profile in one change, so the engine side and the profile side cannot land apart, and it needs proof that the output is identical. With the label `migration` (only a maintainer can add a label) and an `Identical output:` line in the body saying how the output was compared, `pr_ready.py` (`--labels migration --body <file>` on your machine; the Game rules check passes both) reports the split rule and the kit notes' next version as notes, not as must fix. The release then writes one combined kit version per game (`kits.py next`). Without the label nothing changes, and a contributor's game pull request stays profile-only.

## The game lane

A pull request that changes one game's files and nothing else (its folder, its kit notes, and the patches index
`docs_patches.py` writes) is in the game lane, `scripts/game_lane.py`. It gets the label `game-lane`, a review request to the accounts named in
the game's kit notes and the Game rules check ([the profile rules](#the-profile-rules)), and the maintainer lands the green ones once a day:
[game-lane.md](peanuts-docs/development/game-lane.md).

## Adding a supported game

For a game that has no profile yet, [NEW-GAME.md](peanuts-docs/development/NEW-GAME.md) has the steps, commands and pitfalls end to end.
What a supported game means here, and the jobs it takes (getting the game running, its profile, its companion, and shaders that come
from no game file): [adding-a-game.md](peanuts-docs/development/adding-a-game.md).

## Fixing a bug

1. **Reproduce** on the device, with the system driver and a Turnip driver both, if the symptom could be
   driver-dependent. Note the title, its build ID, the driver, and exactly what's wrong (a picture, a crash address,
   a frame rate number) — not a vague description.
2. **Log.** Pull the run's log (`/sdcard/Android/data/<app>/files/logs/`, or `adb logcat -d -b crash` for a crash).
   `[RED]` lines mark something unimplemented or wrong on purpose — read them before anything else. The
   `scripts/log_digest.py` summarizes a long log to ~50-80 lines if you need the shape of a run fast. Search the
   [symptom index](peanuts-docs/agents/symptoms.md) for the text in the log: it leads to the reference entry and the games
   it was found on.
3. **Symbolicate a native crash** with `llvm-addr2line` against the unstripped library that actually crashed. Note
   that Peanuts' companion runtime and `engine/peanuts/` are linked **into the host**, not into `libnxlaunch.so` alone —
   a companion-side crash, like a game/host-side one, is almost always `libnxhost_<title ID>.so`:
   ```
   llvm-addr2line -f -C -e <path to the unstripped libnxhost_<id>.so> <pc offset from the crash log>
   ```
   Use the **unstripped** build output, not what's packaged in a release APK; match debug symbols to the exact build
   that produced the crash log, not a newer rebuild.
4. **Find the cause before changing code.** As `AGENTS.md` puts it: find the faulting
   instruction, the value that went wrong and who wrote it, the Horizon/NVN/Vulkan semantics being violated — then
   fix it there. A stub, a skipped call, a clamp, a retry, or a longer timeout is a workaround, not a fix, and gets
   flagged as one in the comment and the commit message if you use it anyway because the real cause is out of reach
   (the game's own code, or a platform/driver limit).
5. **Decide where the fix goes.** A fix that holds for every title belongs in the core (`engine/peanuts/`, or the shared host
   code if it's not Peanuts-specific at all). A fix that's genuinely true of only one title's own code goes
   in that title's profile (`patches.tsv` rows, or `patches.py` for code, gated by build ID). Never a per-title `if` branch
   inside shared code.
6. **Verify on a real device.** Not "it builds" — actually boot the title on the Thor (or another dual-screen
   handheld), confirm the companion still loads and its pages still read correctly, and say what you checked and on
   what driver.

## Testing

CI runs the Peanuts checks on every pull request (`.github/workflows/peanuts.yml`); still run the checks yourself and
say in the PR which ran ([Checking a change for Android](peanuts-docs/agents/06-dev-loop.md#checking-a-change-for-android);
by what the change touches: [Before you open a pull request](peanuts-docs/agents/06-dev-loop.md#7-before-you-open-a-pull-request)).

1. **Unit tests**: `make -C engine/gfx/tests GAME=<id> run` when the change reaches graphics or the shader chain. For the host,
   `make -C engine/host/tests GAME=<id> run` (on Linux it skips the tests that build on no machine today and says so), or the tests of the code you
   changed by name (`make -C engine/host/tests GAME=<id> build/t_android_<name>`, then run that file). No `-no-pie`, no AddressSanitizer leak detection, no Linux-only flags such as
   `MAP_FIXED_NOREPLACE`.
2. **Python tests**: `DM_GAME=<id> python3 -m unittest discover -s packer/tests`. They include the launcher's JVM
   tests (`test_android_*.py`) and the docs check (`test_docs.py`).
3. **Device runs** with a test app ([peanuts-docs/development/android/TESTING.md](peanuts-docs/development/android/TESTING.md)): about 20 s of play past the level
   load, on the system driver **and** on a Turnip driver
   ([Custom GPU drivers](app/README.md#custom-gpu-drivers)). Name the games, their versions, the device and
   both drivers, and the numbers before and after when the change is about speed, memory, power or heat. Use a copied
   save, never your only one ([Saves](peanuts-docs/development/android/TESTING.md#saves)).

Say what was not checked too.

- **Host unit tests** live in `engine/host/tests/` (e.g. `t_nup_dump.c`, `t_android_gmem.c`, `t_android_pwlist.c`): build and
  run them by name, as in step 1.
- **Importer tests** live in `engine/peanuts/import/tests/` (`comp_test.c` + `comp_check.py`, checking the compression
  layer against the reference LZ4). Build the importer standalone for these:
  `cmake -S engine/peanuts/import -B .build && cmake --build .build`, then run `./.build/comp_test` and
  `python3 engine/peanuts/import/tests/comp_check.py`.
- **Importer under AddressSanitizer**: there is no built-in CMake ASan option in
  `engine/peanuts/import/CMakeLists.txt` today — add it yourself for the check
  (`cmake -S engine/peanuts/import -B build-asan -DCMAKE_C_FLAGS="-fsanitize=address -fno-omit-frame-pointer"`, then
  build and run `comp_test`/`nximport_cli` against a representative NSP/XCI). If you add a real ASan build target,
  that's a small addition worth keeping.
- **Companion runtime test**: `engine/peanuts/rt/test/rt_test.cpp` — a Linux-host test that loads a real package against
  fake guest memory and renders PNGs; build with `PEANUTS_RT_TEST` on (see `engine/peanuts/rt/CMakeLists.txt`).

## Coding conventions

- **Keep diffs minimal.** Never reformat or restyle a file you didn't otherwise need to touch.
- **English everywhere** — code, comments, log messages, UI text — matching the repository's convention, including
  `[RED] ` as the prefix for anything unimplemented or wrong.
- **Per-game values stay in profiles**, never hardcoded with a title-ID branch in shared code.
- **Match the surrounding code's density and style** rather than introducing a new one.

## Commit and PR rules

- **Never commit game files, keys, `.nup`s, packs, shader libraries, or anything extracted from a game.** These stay
  with the game's own dump/work folder on the device or build machine, never in the repository, never attached to an
  issue or PR. Logs, screenshots, title IDs, build IDs, and offsets are fine. If you set up a pre-commit hook, have
  it refuse a commit touching a `.nup`, `.so`, `.lib`, an APK, `prod.keys`, or `title.keys` — belt-and-suspenders on
  top of the rule above, not a replacement for actually checking what you're staging.
- **Keep your game dump/work folder outside the repository and git-ignored**, and delete a title's folder once
  you're done with it rather than letting it accumulate — this is a disk-budget practice, not a licensing one, but it
  also makes "did I accidentally stage game data" much easier to answer by inspection (there's nothing there to
  stage).
- **One change per branch**, based on the stable `dev` branch and rebased on it, never merged in. `dev` carries the
  next release; `main` moves only at a release, so a pull request never targets `main`.
- **Commit messages** say what changed and why: the symptom, the cause, the fix, what was measured or checked on the
  device. No secrets, no local paths, no device serials, no personal identifiers in a committed file.
- **No binaries.** No `.so`, no APK, no GPU driver, no shader library, no prewarm seed, no pack. Everything is built
  from source.
- **Nothing under `third_party/`.** Vendored code is pinned at a version
  ([third_party/README.md](third_party/README.md)); describe the change you need and the maintainer applies
  it as a documented version bump.
- **Switches.** A new environment switch gets its row in `peanuts-docs/reference/env_switches.tsv`. A new default for a `DM_VK_*` switch
  that can change a game's look or timing ships as a default gate in that row, so every game keeps the default it was
  checked with until its profile's `baseline` takes the new one. A proven core fix of the replay, one that replaces the
  per-game rows that worked around it, with A/B runs on a phone across games, becomes the default for every game
  without a gate ([peanuts-docs/development/development.md, Default gates](peanuts-docs/development/development.md#default-gates)).
- **Where findings go.** A fact about one game goes in its note (`games/<id>/README.md`). A general mechanism gets
  an entry in `peanuts-docs/reference/<subsystem>.md` (Symptom, Cause, Fix, Found on), followed by
  `python3 packer/docs_symptoms.py`. A new game takes its profile and its note, whose games table row line gives its row in the games table
  ([games/README.md](games/README.md), which `scripts/games_table.py` writes: do not edit it).
- **The PR text.** Fill in the template: what and why, what was checked (tests, games, device, drivers), and which
  docs changed.
- **Say what you did not check.** If you only tested on the system driver, or only reached the title screen, say so.
- **Before opening a pull request**, run `python3 scripts/pr_ready.py` from a checkout of the branch (the base is the remote's `dev`;
  `--base <ref>` names another, `--body <file>` checks a stacked PR's description for `"Depends on: #<n>"`). It exits 1 on what gets a PR sent back:
  a base that is behind `dev` and conflicts with it, or is built on another PR's head without `"Depends on: #<n>"`, binaries and
  prewarm seeds, a file over about 10 MB or 200,000 rows, hand edits to generated or maintainer-owned files (the Supported games page, the contributors page, the credits in `README.md`,
  the game catalog, the release list, the issue forms, the chain lock and headers, `nxGames`, a profile's
  `readiness.tsv`), a new switch or an every-game change together with a game profile, profile faults (`recommend` rows without a comment citing
  `README.md` or `peanuts-docs/reference`, `build` rows with an empty or `?` display version, iOS-only or unknown `game.tsv` keys such as `pad_layout` and
  `zip_store .metallib`, 0-byte or headerless tables, a missing game note, or a note whose Status says it plays while Open still lists device checks),
  em or en dashes, middle dots and bullets in code, and CRLF line endings in `games/`. It also runs `check-publish.sh`
  and `packer/docs_patches.py --check`, warns about merge commits (a landing squashes them), every-game scope, size, C logic without a test, a missing docs entry
  and commit authors not on a `users.noreply.github.com` address, and ends with the checks no script can make (device runs on both drivers, gameplay,
  fps). When a branch touches shared code, it also prints a separate non-blocking impact analysis (also runnable on its own with `--impact`) that
  counts affected release and source-built profiles, suggests 1 game to regression-check, and asks you to post the regression findings in the PR after
  following through the changes; for a shader chain change, the per-game impact table of the games `scripts/vk_impact.py` measured
  (`--vk-work <its --work folder>`), or the command that measures them. A PR stacked on another runs it with `--base` set to that PR's head (and
  `--body` for its description). `--logs <log, folder or zip>` (repeatable; `--fetch` with `--body` also reads the attachments the body links to) checks the
  device runs against the evidence tiers (Device evidence, above): a new game's run log, no Turnip 27.0.0-R3, the build against the head, for Tier B a Turnip
  run of 10 minutes, and a `.keys` per driver.
- **Answer the `pr_ready.py` warnings too**, not only what it exits 1 on: a missing docs entry, C logic with no test
  touched and an every-game change without its regression run are what review sends back. Independent changes go in
  separate pull requests even when they share a game or a file, each with its own docs entry and evidence.

### Publishing rules (strict, checked before every push)

`scripts/check-publish.sh` must pass before anything is pushed to GitHub or any other shared remote;
`scripts/install-hooks.sh` installs a `commit-msg` and a `pre-push` hook that enforce it.

- **No AI attribution, ever.** The person who submits a change is its author and committer. No AI tool or vendor
  appears as an author, a committer, a `Co-Authored-By` / `Signed-off-by` / `Assisted-by` trailer, or a "Generated
  with …" line (Claude, Anthropic, Codex, OpenAI, ChatGPT, Copilot, Gemini, Cursor, Devin, …). A commit that has one
  is rewritten before it is pushed.
- **No private data in a committed file.** No LAN addresses, no adb-over-network addresses, no home or mount paths
  (your home folder, your mount points, Windows user folders), no assistant work folders, no personal e-mail addresses, no hostnames
  of your own machines. Use placeholders: `<work dir>`, `<your dump folder>`, `<device ip>`.
- **The public history starts at the import.** Banana Native's history before the fork point stays upstream; the
  public repository begins with one commit that imports Banana Native at that point (crediting it, its license and
  its authors in the message and in the README), followed by Peanuts' own commits.

### Release prewarm inputs

A signed generic-host build takes its prewarm seeds from the directory `PN_PREWARM_SEEDS` names and checks them against
`release/prewarm-sha256.tsv`: [release-and-kits.md, Release prewarm inputs](peanuts-docs/development/release-and-kits.md#release-prewarm-inputs).

### Checks of a release APK

Version numbers, tags, version codes, hotfix branches and the beta channel: [RELEASING.md](peanuts-docs/project/RELEASING.md).

The checks to run on the APK that is to be published, after it is built and signed (`check-min-api.py`, `test_android_api31.py`,
`check-apk-holes.py`): [release-and-kits.md, Checks of a release APK](peanuts-docs/development/release-and-kits.md#checks-of-a-release-apk).

### Build kits

Build kits are developed by [@davdxpx](https://github.com/davdxpx). A remote release APK (`-PnxKits=remote`) carries no game's tables: each game's build kit comes from this repository's kits release of the app's line (`kits` for 0.1.x, `kits-<major>.<minor>` from 0.2.0 on)
([BUILD-KITS.md](peanuts-docs/development/BUILD-KITS.md)). Every other build bundles the tables as before. A kit is data only: a profile's `patches.py` stays in the APK,
so a change to it needs an app release.

`scripts/kits.py`'s commands: [BUILD-KITS.md, Making and checking kits](peanuts-docs/development/BUILD-KITS.md#making-and-checking-kits). The commands of a
release, in order, and a fix of a game's tables: [release-and-kits.md, Build kits](peanuts-docs/development/release-and-kits.md#build-kits).

A `.pnk` build kit is one file a player imports for one game, checked by the app's Rust library: [pnk-kits.md](peanuts-docs/development/pnk-kits.md).
A pull request never brings a `.pnk` file; a change to the kit code runs `tests/test_pnk_importer.py` with a JDK and cargo.

### The catalogue

A mod for **Get mods** is a file in `kits/catalog/<title ID>/` ([BUILD-KITS.md](peanuts-docs/development/BUILD-KITS.md#the-catalogue)), checked by `kits.py mods verify`.
What a mod needs to be listed: [release-and-kits.md, The catalogue](peanuts-docs/development/release-and-kits.md#the-catalogue).

## Using AI agents

You may use coding tools, AI ones included, to prepare a change — but you are its author, you answer for it, and
nothing in the repository or its history attributes it to a tool (see "Publishing rules" above). The checklist below
applies to every change however it was produced. See `AGENTS.md` for the compact, machine-facing version.

- **Verify on a real device before reporting something done.** A build succeeding, or code compiling, is not
  evidence a title boots, a companion loads, or a fix works. Every claim in a status note or commit message should
  trace back to something actually run on the Thor (or another dual-screen handheld) and watched.
- **No game data, keys, or anything extracted from a game in a commit** — ever, regardless of how the commit was
  produced. Print key *names*, never values; describe a crash by address and symbol, never by pasting the game's own
  decompiled code or assets into a commit, issue, or chat log.
- **No shader libraries, packs, or `.nup` files get published**, anywhere, by anyone, agent or human — they're
  derived directly from someone's own game files (see [Your keys and games](README.md#your-keys-and-games) and the [FAQ](README.md#faq) in the README).
- **Keep diffs small and reviewable.** A large, speculative, multi-concern change is hard to verify and hard to
  review. Prefer several small, verified commits to one large unverified one.
- **Cite the evidence.** A log excerpt, a crash address with its symbolication, a frame-rate measurement, a
  screenshot filename — something a reviewer (human or otherwise) can check independently, not just a claim that it
  works.
- **Respect each upstream's own policy.** The Eden Duo companion runtime is maintained separately, as its own
  project with its own contribution policy; nothing from this repository is sent to it or to Eden. Changes meant for
  Banana Native go through its own repository and rules.

## Large changes

- **Agree on the scope first.** Open an issue before writing a change that adds a device class or a GPU vendor, adds a
  second implementation of an existing path, or runs to more than about 1,000 lines. A large PR built on an older
  `dev` can rarely be reviewed or merged, however well it was tested.
- **One concern per PR.** A launcher feature, a host change and one game's fixes are separate PRs, each on the current
  `dev`.
- **Supported devices** are the ones the [README](README.md) names. 12 GB of RAM is recommended, not required: a
  device with less is fine when the game runs fine on it, so name its RAM and give the memory peak. Supporting other
  GPUs is the maintainer's decision, so ask in an issue first: it adds code paths that every later change has to keep
  working and that few contributors can test.

## How changes get in

The maintainer reviews every PR against [the review checklist](peanuts-docs/agents/07-pr-review.md), builds and tests it
on the current tree, runs it on a device, and merges it into `dev`, so the PR shows as merged and its author as a
contributor. A merged pull request lands with the contributor as the commit author and the maintainer as the
committer, with a `Co-authored-by` line for the maintainer. No AI tool is ever named as an author or co-author. The
maintainer may ask for a split, or rebase a PR that conflicts with `dev`. A merged change reaches players with the
next release.

CI runs on every pull request (`.github/workflows/peanuts.yml`): the Peanuts tests, the catalog and issue-form checks,
the profile checks, the docs checks and the publishing rules, reporting what your change makes fail. A pull request that touches a game also gets
the Game rules check (`.github/workflows/game-lane.yml`, [The game lane](#the-game-lane)). Still run the checks yourself and say in the PR description what ran, on what device and driver, and what was not checked.
