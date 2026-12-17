# Build kits

A game's build kit is what the app needs to build that one game: its profile's tables (`games/<title ID>/`: `shader_map.tsv`,
`shader_pairs.tsv`, `game.tsv` and the rest) and its play files (`profiles/<title ID>.profile.bin`, `.seed`, `.programs`). Most of the APK
used to be these tables, for every game, whether the player had the game or not. A kit is data only: code (a profile's `patches.py`) stays in
the APK, its patch tables as data rows (`patches.tsv`) come with the kit, and the app fetches nothing before the player allows it ([Trust](#trust)).
A `.pnk` file is a build kit in another form: one file that a player imports, with its own manifest and signature ([pnk-kits.md](pnk-kits.md)).

Build kits are developed by [@davdxpx](https://github.com/davdxpx), and every kit says so in its zip comment.

## Two kinds of APK

| | `-PnxKits=bundled` | `-PnxKits=remote` |
|---|---|---|
| When | the default, for every build: dev, test, CI, `-PnxGames` bring-up apps, the fake engine, and a release until its kits are published | `-PnxKits=remote`, for a release whose kits are on its line's kits release ([One release a line](#one-release-a-line)) |
| `tools.zip` | every game's `games/<title ID>/` | each game's `game.tsv` only (`PackCheck`), and every `patches.py` (`patch_nso.py` loads only the game's own and `sdk_patches.py`; the others are no longer needed there). No `patches.tsv`, nor the files its rows name (`variant_rows`, `variant_pin`, `step_reloc_block`): a game's come with its kit |
| A build | reads the tables from `tools.zip` | gets the game's kit first, then reads it |
| Settings › App | as before | **Build kits** under Updates |

A remote APK is about 59 MB smaller for 95 games, and a game added later costs about 6 KB in it. A bundled one also carries the [mod kits](#mod-kits), a remote one gets a mod's when the mod is added.

## The kit and the manifest

`./gradlew nxKits` (in `app`, with the release's `-PnxGames` and `-PnxVersion`) writes into `build/nxkits`:

- `kit-<title ID>-<first 12 hex digits of its SHA-256>.zip`: the game's files at the paths a bundled APK has them, its `patches.tsv` too, but its `patches.py`, and `kit.tsv`
  (format, title ID, the profile's schema, the build and play digests, the shader inputs digest as the game index names it, each file's SHA-256). Fixed entry times and no app version or commit
  in it: the same files make the same bytes, so a kit that did not change between two releases keeps its name and is not downloaded again.
  Its zip comment is `Developed by @davdxpx`, which the app does not read.
- `kits-<version>.tsv`, the manifest: a first line `# build kits`, `format 1`, `app <version>`, `commit <commit>`, then one row a game:
  title ID, version, file, size, SHA-256, the build digest and the play digest, and from 0.2.0 on the [baseline](#baselines) and the
  [minimum app version](#minimum-app-version). A remote APK carries it as
  `assets/kits/manifest.tsv`. An app before 0.2.0 reads the first seven columns of a row and leaves the others out; the `kits.py` of 0.1.x takes seven only.
- A game's version is the newest of its notes ([The versions](#the-versions)), so the manifest in an APK and the one published agree.
- `kits-index-<version>.tsv`, the game index: a first line `# build kit index`, `format 1`, `app <version>`, then each game's `NX_PROFILES`
  row as `Profile.parse` reads it, made from the same rows. A fix on the kits release can so change what the app knows of a game, a new
  build row for one, without an app update. A fetched index replaces the rows of games the APK has, and only a row with as
  many columns as the APK's row of the game: a cut row never loses a game's keys. When `Profile.parse` cannot take the result, the app
  starts with the APK's own rows.
- A row of a game the APK does not list adds that game, after the APK's own ([Games a kit adds](#games-a-kit-adds)).
- The app uses a manifest only when every row is well formed: a row's file must be `kit-<its title ID>-<the first 12 of its SHA-256>.zip`
  and its size at most 64 MB, so a row never points at another game's kit or a download without end.

A remote APK carries the manifest, the index and the history as `assets/kits/manifest.tsv`, `index.tsv` and `history.tsv`. The history is
the one at the APK's build; later versions come with the fetched `kits-history.tsv`.

The app uses a manifest only when it is well formed and for its own version. A fetched one (a fix) comes before the APK's, and the app takes
a fetched manifest, history or index only when the releases' key signed it.

## Games a kit adds

A signed index of the app's version may add games the APK does not list. Trust is the kits' own: the same release key signs the index, the manifest
and the history, and a community kit is signed by the maintainer. The only other way in is an [unsigned kit](#unsigned-kits) the player accepted, with its
own index row, while **Allow unsigned build kits** is on. A kit is data only, so only a game whose profile has
no `patches.py` can come this way; a game with profile code needs an app release. A profile whose patch tables are data rows (`patches.tsv`) is data only:
its kit carries them.

- **The row.** Each game's `NX_PROFILES` row has two columns for this: column 47 is `handheld` when the profile says `op_mode handheld`, column 48
  is `1` when the profile has a `patches.py` (`build.gradle` `opModeOf`, `codeOf`); a `patches.tsv` leaves it empty. `Kits.overlay` adds a game the APK lacks only from a row with
  as many columns as the APK's rows and an empty column 48. Any other row is skipped, and the build log names it and says why
  (`build kits: the index does not add <title ID>: ...`). The APK's own rows come first, in its order, then the added games in the index's order.
  With no added rows the table is the one the app had before, byte for byte.
- **Every reader** of the game table reads the merged one: `Profile.all` (and so `Profile.of`, `Profile.missing` and the packer's check),
  `Upstream.profiles` (the library and `LibraryScanner`) and `FrontendFolder`. Only `Profile.kitAdded` reads the APK's own table, to tell the
  added games apart.
- **What the APK compiles per game.** `ScreenMode` keeps `BuildConfig.NX_PEANUTS_HANDHELD` for the APK's games and reads column 47 for an
  added game. The Console mode facts and the firmware-font check (`screen_mode_*`, `needs_firmware_fonts`: `Profile` columns 50-53) are columns of the
  row too, so they apply to an added game as to the APK's.
- **The build.** The game's kit comes through the manifest as for any game (`Kits.fetch`). `Kits.place` makes the game's folder in the unpacked
  tools, which a remote `tools.zip` lacks for it. The packer's steps take the kit's `profile.bin`, seed and programs (`GenericProfile`), and the
  pack's code check reads the kit's `game.tsv` and `patches.tsv` (`PackCheck`, `Kits.keyFiles`). After the build, play uses what the pack keeps (`<pack>/kit/`).
- **Making them.** `kits.py build --add <title ID>` builds the release's games and these. `nxKits` computes every column of the row as it does
  for the APK. `kits.py build`, `verify` and `--only` refuse a game the release does not list when its profile has a `patches.py` or no
  `game.tsv`. `verify` refuses an index whose rows differ in shape, or whose added row does not say the profile is data only.
  `release-kits.sh <version> --only <title ID>` publishes such a game into a published version.

## Baselines

A game's `baseline` in its `game.tsv` (0 without one) is the default-gate epoch it was checked at
([peanuts-docs/development/development.md, Default gates](development.md#default-gates)). The runtime profile (`profile.bin`) carries it, so it travels in the kit,
and from 0.2.0 on the manifest names it in its eighth column: the manifest is what an app reads before it downloads a kit, so it knows a kit's baseline
without the download.

A release plays baselines from F, the newest retired epoch, to E, the newest epoch (`packer/env_switches.py`, `window()` and `--epoch`). `game.py` refuses
a baseline above E, and one below F other than 0, when it makes the game's profile. `kits.py verify` fails a kit whose baseline is below F, 0 included: a game
without a baseline row would keep the old defaults of a retired default gate, which the app no longer has, and a gate that retires changes no `game.tsv`, so no
profile is made again.

Only a default gate moves a baseline. Raising a game's baseline takes the newer default of each default gate in between, and is a new version of its kit,
published without an app release: `kits.py next` drafts its `changed` row. `env_switches.py` prints the gate lag, the games still below E; each one's raise is
such a version. A proven core fix of the replay becomes every game's default without a gate, so it comes with the app release and moves no baseline.

## Minimum app version

A kit fix may hold what an older app of its line cannot read: a `patches.tsv` row kind, binding key, rule or table format its rewriter does not take, or
a `profile.bin` of another schema, which its host refuses (`profile_rt.c` reads one schema only). From 0.2.0 on the manifest's ninth column, `min_app`,
names the oldest app version that reads all of a kit: the highest of its line's first version (X.Y.0) and the first app versions of what it holds, which
`kits/first-versions.tsv` lists (`patch_format`, `patch_row`, `binding_key`, `patch_rule`, `profile_schema`). The line's first version, not the
building tree's: a kit fix built on a 0.2.3 tree that holds nothing new still says 0.2.0, so every app of the line keeps taking it.

- **The app** (`Kits.parse`) leaves a row whose `min_app` is above its own version out of the fetched manifest, and keeps the APK's own row of that game: it
  never takes a kit its tools may not read. The build log says so (`build kit: the releases' newer kit of this game needs app ...`). A row without the column
  has no limit.
- **The tools.** `nxKits` writes the column from `kits.py min-app`, which stops at a kit that holds something the table lacks. `kits.py verify` works it out
  again for each kit, and fails a kit that holds something the table lacks, a table that lacks something this tree's reader takes
  (`nso_match.read_patch_table`: its format, row kinds, binding keys and rules), or names something it does not. A new row kind, binding key, rule or table
  format, or a new profile schema, so gets its row with the first app version that reads it before the line's kits are next built and published
  (`kits.py build`, a remote APK's build, `release-kits.sh`); the pull request that adds it is not held to that. Until a line's first release, a new profile
  schema replaces the line's row, as no app of the line reads the old one. `kits.py merge` refuses rows with and without the column.
- **0.1.x** is not touched: its manifests keep seven columns on the `kits` release, which no 0.2 file reaches ([One release a line](#one-release-a-line)).
- `release-kits.sh` already refuses a fix whose tree differs from the release's outside `games` and `kits`; with `--allow`, `min_app` is what keeps
  such a kit from an app that cannot read it.
- A `profile.bin` of another schema for a game the APK has is played with the APK's own instead (`GenericProfile.plays`); for a game a kit adds, the APK has
  none, which `min_app` covers.

## The versions

Each game has its kit's versions in `kits/games/<title ID>.tsv`, newest first, and each mod kit in `kits/mods/`, in the same shape
(`kits.py kit_notes`, `dev.peanuts.build.KitNotes`). A first line `# kit notes`, `format 1`, then tab-separated:

| Row | Columns |
|---|---|
| `version` | the number, the date (`YYYY-MM-DD`), the app version it came with and the kit's digest (a mod kit: its port level instead) |
| a kind | one or a few sentences for players, the GitHub names of who made it (commas), the pull requests (commas). The last two may be empty |

A change is a row. The kinds, and what What's new shows for them:

| Kind | Heading | For |
|---|---|---|
| `about` | none, first | where it comes from: another project's profile, another person's data or mod |
| `new` | New | a first version, a feature, a frame rate |
| `game` | Game version | a game version it builds now |
| `fixed` | Fixed | a fix |
| `changed` | Changed | another default |
| `shaders` | Shaders | its shader tables or the shaders prepared before play |
| `not` | No longer in it (a mod kit: Not in it) | something taken away |

**Known issues.** A build kit's notes may start with `known` rows, above the first version: a problem players meet with the game as it is now, in the same
columns (a text, who found it, pull requests). The game's page in Settings › About › Games lists them under Known issues; they come with the history, so a
kits release changes them without an app update, and an app before them leaves them out (their history rows have no version). When it is fixed, the row
goes and the fixing version gets a `fixed` row.

**The numbers.** 1.0.0 is the first time Peanuts Native offered the game. `new`, `game` and `not` raise the middle number, the other kinds the last. The first
number rises only where builds made before no longer work or a game version is no longer built. The commits of one pull request are one version. Notes,
tests and tools are none. `kits.py verify` checks the numbers.

**Who made it** is who did the work, also where someone else landed the commit. A project or person whose data a version uses, without a pull request here, goes
into an `about` row. Say only what the commits, the pull request or the release notes say. Plain sentences, no dashes, no separator glyphs.

**The digest** is the SHA-256 of the kit's `kit.tsv` (without its `shader_inputs` row, which the files decide), which names every file's SHA-256, with the release's seed for a game in `release/prewarm-sha256.tsv`. So
it does not depend on a JDK's deflate, and a kit built without the release's seeds has the same. It says which kit a version stands for: `kits.py verify`
fails for a kit that changed and kept its version.

A later app may add kinds and columns: an earlier one shows a sentence of a kind it does not know without a heading, and leaves further columns out.

**The next version** of a game that changed:

1. `kits.py next [--only <title ID>]` writes a draft on top: the kind and the sentence from what changed since the newest version (a raised baseline: a
   `changed` row), the authors and pull requests from the commits. A game changed when its kit did: the kit this tree makes, its folder as `nxKits` takes
   it and its play files, made without a Gradle run, is not the one the newest version's digest stands for. A version without a digest yet is compared by
   what its commit gave the kit. The content counts, never a path: a folder that moved is no change, and the commit that moved it made no version.
   `kits.py next --check` (or `--dry-run`) prints the same lines and writes nothing, with exit code 1 when a game needs a version and 0 when none does.
2. Put the sentence in better words, and check the names. A break needs its number by hand.
3. `kits.py build`, then `kits.py stamp` writes the digest. Commit `kits/games/`.

## One release a line

Each line of app versions has its own kits release: `kits` for 0.1.x, `kits-<major>.<minor>` from 0.2.0 on (`kits-0.2` for every 0.2.x). The app takes the
tag from its own version (`Kits.tag`), and `kits.py tag [<version>]` says the same for the scripts. So a line's manifests, history, index and mod kit list
change nothing for the apps of another line: a list that a later line needs a new row kind for never reaches an earlier line's app. The 0.1.x apps keep
reading `kits`, which takes no other line's files.

Within a line, a patch version still reads lists made for a later one of the same line (0.2.0 reads what 0.2.3 needs), so the rules below for rows an
app does not know still hold.

## Publishing

`scripts/release-kits.sh <version>` puts the kits, the manifest, the index and the history on the kits pre-release of the version's line ([One release a line](#one-release-a-line)) in this repository. It
uploads only kits that are not there yet. A fix of a game's tables is a new `kits.py build` from the release's tree with the fixed profile,
then the script again: the new manifest replaces the old one, and phones use it at their next build. A fix must not change the tools, since
the app version's own tools and host read the kit, nor a `patches.py`, which no kit carries: both need an app release, and the script refuses a
fix with either. A fix may change a game's `patches.tsv`, which its kit carries. Its rows are in the game's rewrite key, so for players that game's pack
rewrites its game code once, when they rebuild it with the fix (**Rebuild now**; the shaders are kept), and the script names such games. `kits.py verify`
reads each kit's `patches.tsv` with the rewriter's own reader first. It signs the manifest, the index and the history with `PN_KITS_KEY` before it uploads anything.

## Shader updates

An app version that changes the shader translator (`DMSH_VK_CHAIN`, [peanuts-docs/development/android/SHADERS.md](android/SHADERS.md)) makes every game built before it
prepare its shaders again. A game's kit may carry the game's shader delta manifest, `games/<title ID>/vk_delta.tsv`: the hash of each shader's library
entry for one translator version, hashes only, from a full build of the game on a computer ([Delta updates](android/SHADERS.md#delta-updates)). With
a manifest of its own version, a phone keeps every shader of the game's older library whose entry is unchanged and translates only the others. Every entry
of the library is then the full build's (the shaders step checks each against the manifest); a kept entry keeps the older library's compressed bytes. The
older library plays meanwhile. Without a manifest, the phone translates every shader.

- **In the kit.** The manifest is one of the game's files: the kit carries it, `Kits.place` puts it where the shaders step reads it, and a bundled APK has
  it in `tools.zip`. The game index carries its `from` and `stamp` rows (`Profile.delta`, `Profile.stamp`) while it is of the tree's version and holds exactly the
  shaders Prepare builds. It is in
  neither the build nor the play digest, since it changes no library: a kit that only gains one asks no phone to rebuild. `Kits.fix` takes such a kit as
  a play fix, so it is downloaded ahead and the next shader update uses it. A game a signed index adds (a data-only profile the APK does not list) takes
  its manifest the same way.
- **Checked.** `kits.py verify` refuses a kit whose manifest has a line that is not one of the manifest's fixed hex forms (`vk_android_delta.py
  manifest_problems`), or that names another game. A manifest of another translator version or other shader inputs than the tree's is named and not
  refused: phones then translate every shader of that game, as without one.
- **A version of its own.** A new manifest is a kit version of kind `shaders`, which `kits.py next` drafts with the sentence "After an app update, only
  the shaders that changed are prepared again." `kits.py diff` shows a game whose kit changed in its manifest alone as `delta only`.

At a translator change:

1. **The pull request that moves `DMSH_VK_CHAIN`** gives, for each game its author has, how many shaders change (its shader impact report,
   [CONTRIBUTING.md](../../CONTRIBUTING.md), "The shader chain"), and names the games whose `vk_delta.tsv` it makes stale. It changes no profile, so it
   carries no manifest.
2. **Once it is on `dev`, the maintainer or each game's owner** (one of the named authors in its kit notes who has the game) builds its library with `dev`'s tools on a
   computer (`scripts/pack_android.py`, or `scripts/peanuts_build.py`). `vk_android_build.py --publish-delta <its v-<V> folder> [<an older v-<V>
   folder>] [--package=<the split's package folder>]` writes `games/<title ID>/vk_delta.tsv`; an older library named adds its `from` row, Prepare's estimate of what its update translates. A profile with a selected set (`shader_seen.tsv`) and no `pso_pairs.tsv` of its own needs `--package`: the set's paired pixel shaders come from the split's pairs, as in the build.
   Commit it, then [the next version](#the-versions) with `kits.py next --only <title ID>`: one pull request with the game's folder and notes alone.
3. **The release** builds every kit from its tree, so a game whose manifest is of the release's translator gets the shorter shader update from the first
   day. `kits.py verify` names the manifests that are not. A manifest made on `dev` is of `dev`'s translator: when `dev` changes it again before the
   release, step 2 runs again.
4. **After the release**, a manifest of the release's translator comes as a fix, for a release whose `nxKits` leaves it out of the build digest (a release
   before that would ask every player of the game to rebuild): on a branch from the release's tag that changes only the game's folder
   and its notes, `kits.py build --version <version> --only <title ID>`, then `release-kits.sh <version> --only <title ID>`. Phones whose shaders are
   updated already keep them; the others take the delta at their next shader update.

## Trust

A kit comes in one of three kinds, and the app treats each as follows:

| Kind | What it is | What it may change | Who decides |
|---|---|---|---|
| Signed | a kit whose SHA-256 a signed manifest (or the APK's own) names | everything a kit carries; a signed index row may add a data-only game | the release key |
| Not checked | a kit file no manifest names, with **Allow unsigned build kits** off: only the app's own `game.tsv`, `patches.tsv` and play files byte for byte | the other tables (shaders and the like) | the byte for byte rule |
| Unsigned | a kit file no manifest names, with **Allow unsigned build kits** on, used after the player's yes to that file; only the app's own `patches.tsv` byte for byte | its game's `game.tsv`, tables and play files; its own index row may add a data-only game | the player, per kit file ([Unsigned kits](#unsigned-kits)) |

No kind carries code. A kit release must not become a second way to ship code to every player, outside the APK's signature. So:

- **No code in a kit.** `nxKits` leaves every `.py` out, a remote `tools.zip` carries every profile's `patches.py`, and `Kits.place` keeps the
  APK's while it puts the kit's tables in place. A kit that holds a `.py` is refused, even one a manifest names. A change to a `patches.py` (frame-step
  code) ships with an app release.
- **Patch tables are data, but only signed.** A game's `patches.tsv` (cuts, gates, matched rules) rides in its kit, and the phone's packer reads it with
  the rewriter's strict reader, which refuses any row it does not know (`nso_match.read_patch_table`). Its rows say which bytes the rewriter writes into
  the game's code, so only a kit a signed manifest (or the APK's) names may change them: a kit file no manifest names must have the app's own
  `patches.tsv` byte for byte, which a remote APK knows by its SHA-256 (`assets/kits/patches-sha256.tsv`, as its `tools.zip` has none), or none when
  the app's profile has none (`Kits.tablesProblem`). An [unsigned kit](#unsigned-kits) is no exception: the player's yes is for data, never for the
  bytes written into a game's code. The rows pin the SHA-256 of each file they name, so the app's own `patches.tsv` takes only the app's own files.
- **The pack's key follows the kit.** The packer hashes the game's folder as `Kits.place` left it (`pack_android.py` `rewrite_keys`), so the launcher's
  check (`PackCheck`, `RewriteKey.placed`) reads `game.tsv` and `patches.tsv` from the same kit: the kit file not checked, else the one the build took
  (pinned), else the manifest's. Without the game's kit on the phone it cannot tell, and says nothing, rather than call a pack stale.
- **Signed files.** The release's `kits-<version>.tsv`, `kits-index-<version>.tsv` and `kits-history.tsv` each have a `.sig` beside them, ECDSA
  P-256 over SHA-256. A remote APK carries the public key (`kits/signing-key.pub`, `BuildConfig.NX_KITS_KEY`) and takes a fetched file
  only when its signature checks out (`Kits.signed`); otherwise it keeps the one in hand. A kit is used only when its SHA-256 is the one a
  signed manifest, or the APK's own, names. `-PnxKits=remote` refuses to build without the key; `-PnxKitsKey=<file>` takes a test key.
- **The key.** `kits.py keygen <private key file>` makes a pair: the private half goes to that file, which must be outside the repository and
  stays with whoever publishes the kits, the public half to `kits/signing-key.pub`, to commit. `release-kits.sh` signs with
  `PN_KITS_KEY=<private key file>` (`kits.py sign`) and checks each signature with the public key first, so a key that is not its pair stops
  the publish before anything is uploaded. A new key needs an app release: phones keep checking with the key their APK carries.
- **Who changes it.** Only igawa6 and davdxpx change `signing-key.pub`: it is one of the protected files in `.github/CODEOWNERS`, and
  `.github/workflows/protected-files.yml` fails and closes any other account's pull request that touches one.
- **The player decides.** A remote APK fetches nothing, no manifest, no kit, no check in the background, until the player allows it: the build
  card's or the Builds page's **Allow build kit downloads** when a kit is missing, or **Download build kits** in Settings › App › Build kits. Kits on the phone and kit files
  the player picks need no network and no yes. The answer is `files/peanuts/kits/allowed` (`Kits.allowed`).

## Unsigned kits

Owner decision D4 (iii): a player may use a kit no release names, at their own risk, without the project checking it. The design keeps it to the player,
one kit file at a time, and data only.

- **Off by default.** Settings › App › Build kits › **Allow unsigned build kits** (`Kits.allowUnsigned`, the file `files/peanuts/kits/unsigned-allowed`).
  Its text says what it means: the project has not checked the kit; it can make that game build or play wrongly; it cannot bring code or code patches, but
  it can change where the app's own hooks sit in that game's code (its `profile.bin`), for that game only.
  Turning it on asks once more with the same words. Only a remote APK has it. While it is off nothing differs from before: **Use a kit file…** takes a
  file no manifest names only under the byte for byte rule ("Not checked"), and an unsigned kit on the phone is not used.
- **Per kit.** With the switch on, **Use a kit file…** of a file no manifest names checks it (below), keeps it aside (`pending-<SHA-256>.zip`) and asks:
  the file's name, `kit.tsv`'s `version` and `source` rows when it has them, the game's name and title ID, the first digits of its SHA-256, and whether the
  kit adds the game. **Use this kit** remembers the yes for that exact file by its SHA-256 (`unsigned-yes.tsv`), never for every kit, and puts it in place
  as `unsigned-<title ID>.zip`; **Cancel** deletes it. The same file picked again is used without the question, any other file asks again. A signed kit
  file of the game picked later ends the unsigned one. **Remove unsigned kits** deletes them on the player's tap.
- **Data only, still.** `Kits.unsignedInfo` refuses, with the reason, a kit that holds any `.py` or `.pyc`, a file of another game or outside its folder,
  a play file other than `profile.bin`, `seed` and `programs`, a `game.tsv` that is missing, not UTF-8, has a row that is not a key and its values, or whose
  `title_id` or `program_id` is another game's, a `patches.tsv` that is not the app's own byte for byte (or any, for a game the app has none of, a game the
  kit adds among them), and anything above the zip bomb limits of a kit file. At build time the
  packer reads `game.tsv` with `game.py` and `patches.tsv` with the rewriter's strict reader (`nso_match.read_patch_table`), as for any kit: a bad row
  stops that game's build, and `Kits.place` only ever replaces that game's folder, so nothing else is touched. The APK's own `patches.py` stays.
- **Adding a game.** A game the app does not list (neither manifest nor the game table with the signed index has it) needs the kit's own index row:
  `kit.tsv`'s `index` row is the game's `NX_PROFILES` row, as a signed index has it. It must be of that game, have the APK rows' shape and an empty code
  column (`Kits.addProblem`, the signed index's rule), fill none of the columns the host writes into the game's code (`fpslocker_plan`, `fps_plan_120`,
  `aspect_plan`, `ue_malloc`, `drs_floor`) and have no option with code words (`option_patch`; `Kits.unsignedRowProblem`, the rule of a `patches.tsv`), and parse
  with `Profile.parse`. `Kits.index` adds it after the APK's and the signed index's games,
  from the next start, and checks it again there. For a game the app lists, the row is not used: an unsigned kit changes only the game's files. Should the
  merged table not parse, `Profile.all` takes the table without the unsigned rows, so one never costs the signed ones.
- **Labelled.** A game that builds with an unsigned kit, or whose pack was built with one (`<pack>/kit/kit.tsv` has `unsigned 1` and the kit's SHA-256),
  shows **Unsigned kit** on its cover, its bottom-screen card, its game page and the game sheet's Build kit row. The build log's start lines and the kit
  line say `build kit: UNSIGNED kit file, accepted by the player, not checked by the project` with its SHA-256, version and source; the run log's start
  lines say `[nxlaunch] build kit: UNSIGNED`; a shared build log's `summary.txt` has a `build kits` line with the switch and the game's kit. The build card
  adds "Built with an unsigned build kit."
- **Turned off again.** Nothing is deleted. A game the app lists builds with its signed kit again; a pack built with an unsigned kit shows **Needs a signed
  kit**, Play offers **Rebuild** instead, and the cover offers the signed kit as a fix. A game only an unsigned kit adds is not listed from the next start,
  and "does not include" says why.
- **Not over the control interface.** `set` refuses the switch and the yes by name (`refused`), and no command answers the question. `status` reports
  them: `app.unsigned_kits` (`allowed`, `games`) and each library row's `build_kit` (`signed`, `unsigned`, `needs_signed`). See
  [CONTROL.md](CONTROL.md).

### An unsigned kit for a test

1. `kits.py build --unsigned --only <title ID>` runs `nxKits` for that game and writes `app/build/nxkits-unsigned/kit-<title ID>-unsigned.zip`:
   nxKits' files, and `kit.tsv` with `version` (the notes' newest, then "unsigned"), `source` (`--source` changes it) and the game's `index` row.
   It is refused for a profile with code. The release kits in `build/nxkits` and `kits.py verify` are untouched.
2. `kits.py install --unsigned --serial <serial> [--only <title ID>]` puts it into the phone's Download folder (shared storage, never an app's own files)
   and tells the media scanner, so the file picker shows it.
3. In the app: Settings › App › Build kits › **Allow unsigned build kits** on, then **Use a kit file…**, pick the kit and answer the question. A game the
   kit adds shows after the app is closed and opened again.

## Making and checking kits

`scripts/kits.py` needs Python 3 and nothing else, and every command exits non-zero on any problem. A game's large tables that
`kits/tables/<title ID>.tsv` names come from the store, at the same paths in the kit and in a bundled `tools.zip` and with the same bytes: run
`python3 scripts/tables.py get` first, or the command stops ([tables.md](tables.md)).

| Command | What it does, and what it proves |
|---|---|
| `kits.py build [--only <title ID>...] [--add <title ID>...] [--version V]` | `./gradlew nxKits` for the release's games (`nxGames` in `app/gradle.properties`, as the release APK) or these, with the fake pack engine, so no stage is needed. `--version` defaults to `VERSION`. For a release, set `PN_PREWARM_SEEDS` as for the APK (CONTRIBUTING.md): the games in `release/prewarm-sha256.tsv` carry the release's seeds. |
| `kits.py verify [<dir>] [--complete]` | Each kit in `<dir>` (`app/build/nxkits`) is a zip whose `kit.tsv` is format 1, of its game, lists every file with its SHA-256 and is what `nxKits` writes. Its `games/<title ID>/` holds exactly what a bundled `tools.zip` takes of the game, and its `patches.tsv`, when it has one, is one the rewriter's reader takes beside the kit's other files, each file its rows name there with the SHA-256 the row pins. Its play files are there, the APK's own when the build folder has them, and a seed in `release/prewarm-sha256.tsv` is the release's. Its version is the newest of its notes and stands for this kit. Each manifest row matches its file: the name's 12 hex digits, size, SHA-256, build and play digests, and from 0.2.0 on the baseline of its `game.tsv` and its [minimum app version](#minimum-app-version). No kit's baseline is below the release's [floor](#baselines). No kit without a row, no row without a kit. The index has a well formed row for each game of the manifest and no other. `--complete`: a kit for every release game. `--twice` runs `nxKits` twice first and wants the same bytes. `--allow-dev-seeds` takes generated seeds, for a phone test. |
| `kits.py equivalence` | From the tree alone, for every release game: a remote `tools.zip` with the kit placed over it, as `Kits.place` does, holds what a bundled `tools.zip` holds. A remote APK builds exactly what a bundled one builds, and each file a game's `patches.tsv` names is in both. Both rules come from `build.gradle` itself (every include and exclude line of `nxPackTools`: a line in a form `kits.py` does not read stops it), and `test_kits_tools.py` runs this for every profile. |
| `kits.py diff <old manifest> <new manifest> [--kits <dir>...]` | Each game: unchanged, delta only ([its shader delta manifest](#shader-updates) alone), play only, build, new or gone, with its versions. With the kits at hand, which files changed. |
| `kits.py next [--only <title ID>...] [<dir>] [--date D] [--check]`, `kits.py stamp [<dir>] [--only <title ID>...] [--again]` | A draft of the next version of each game whose kit changed, by content, and the digest of its kit into it ([The versions](#the-versions)). `next --check` writes nothing and exits 1 when a game needs a version. `stamp` leaves a version that stands for another kit; `--again` replaces it, for before the first publish. |
| `kits.py history [<file>]`, `kits.py published <new manifest> [<published manifest>...] [--history <file>]` | The history the app reads, from the notes, and that no published version changes. |
| `kits.py install --serial <serial> [--only <title ID>...] [--app <package>]` | Below. |
| `kits.py build --unsigned (--only <title ID>... \| --add <title ID>...) [--source TEXT]`, `kits.py install --unsigned --serial <serial> [--only <title ID>...]` | An unsigned kit for a test, and onto the phone's Download folder ([An unsigned kit for a test](#an-unsigned-kit-for-a-test)). |
| `kits.py tag [<version>]` | The kits release of a version's line, `VERSION`'s without one ([One release a line](#one-release-a-line)). |
| `kits.py min-app <version> <dir>` | Each kit's [minimum app version](#minimum-app-version) in `<dir>`, for a release of `<version>`; `nxKits` writes it into the manifest from 0.2.0 on. |
| `kits.py keygen <private key file>`, `kits.py sign <private key file> <file>...` | The signing key, and `<file>.sig` for each file ([Trust](#trust)). Both need `openssl`. |

`release-kits.sh <version> [--only <title ID>]... [--allow] [--dry-run]` checks before it uploads anything: `PN_KITS_KEY` is set, `kits.py
verify` (every release game, or each `--only` game), `games` and `kits/games` as committed (a published kit must come back from the tag byte for byte), for a
fix nothing changed outside `games/<title ID>/` and `kits/` and no `patches.py` against the release's newest tag `v<version>-N` (the highest N; a hotfix's `v<version>` when it has none), and no published
version changed or gone. Then it signs. `--only` publishes those games' kits and index rows into the published manifest and index of the version; the
first publish of a version takes every game. Afterwards it deletes the kits no manifest of the last three versions names (a hotfix X.Y.Z.W is one). `--dry-run` checks and downloads, but uploads,
deletes and writes nothing.

### Kits on a phone without GitHub

1. Build the test app as a remote APK (`-PnxKits=remote`, which needs a stage) with `-PnxVersion=<V>`, and `-PnxKitsKey=<file>` for a test key.
2. `kits.py build --version <V>`: the app takes a manifest of its own version only.
3. `kits.py install --serial <serial>` puts each kit into `files/peanuts/kits/<SHA-256>.zip` of the test app,
   `dev.nxnative.android.test.peanuts` (or another test app: `--app dev.nxnative.android.<suffix>`), the manifest into
   `files/peanuts/kits/manifest.tsv` and the game index into `files/peanuts/kits/index.tsv`, where the app keeps the ones it fetched. It goes
   through `/data/local/tmp` and `run-as`, checks the test app's version first and each file's SHA-256 after. It never touches the Peanuts
   Native app. The app reads the index at its start, so stop it once.
4. Leave **Download build kits** off: the app builds with these kits and fetches nothing. Turned on, it asks the release for a newer
   manifest of its version, which would replace yours, so then use a version the kits release has none of.

## In the app (`dev.peanuts.build.Kits`)

- **Build**: before anything is imported, `Kits.fetch` gets this version's newest manifest (four seconds at most, the one in hand
  otherwise), then the game's kit when the cache lacks it, from
  `https://github.com/igawa6/peanuts-native/releases/download/<the line's release>/<file>`. The SHA-256 must match the manifest's, or the file is not used.
  A failure stops the build before anything is written (`BuildListener.NO_KIT`): the card and the Builds page offer **Try again** and **Use a kit file…**.
  Before the player allowed downloads, a kit on the phone still builds, and a missing one stops the build with **Allow build kit downloads** in place of
  **Try again**.
- **A game of several programs** (title ID + n, n 1 to 15: `NUP.md`, Programs) has a kit per program. The build gets the kits of the
  other programs the manifest names right after the game's own (`Kits.programs`, `BuildService.stepKit`), while downloads are allowed: program n's
  build runs later in the packer's process. One that cannot be had then is logged (`not downloaded now`), and program n's job fetches it before
  `Kits.place`; if it still cannot, that job fails with the reason and **Try again**, never with no kit. Before this, a remote APK fetched the picked
  title's kit only: program 1 of SONIC X SHADOW GENERATIONS (`01005EA01C0FC001`) failed its build while the card said ready, and the game's
  program switch found no program 1.
- **The kit a build took stays pinned** (`pin-<title ID>.tsv` in the cache, a manifest of one row): the packer, the table readers and the pack's
  record use it even when a background check brings a newer manifest during the build, and pruning keeps it. Without internet a build stops at
  once, before any download timeout. When a newer kit (a fix) cannot be downloaded, a build of a game that was built before takes its previous kit
  and says so on the card; its cover still offers the fix.
- **The packer**: `Kits.place` puts the kit's `games/<title ID>/` over the game's folder of the unpacked tools before the first step, so
  every tool finds the profile where it looks.
- **The launcher's readers** (`RuntimeShaders`, `Prepare`) read `Kits.tables`: the kit, or `tools.zip` in a bundled APK.
- **Play** needs no kit: the build keeps the game's pairs, the kit's `profile.bin`, seed and programs, and which kit it was (`kit.tsv`) in
  `<pack>/kit/` (`Kits.keep`), and `GenericProfile` plays with them while their profile has the form this app's host reads; a mod build's own `<pack>/profile.bin` still comes first.
- **Fixes**: each manifest row has two digests, one over what a build reads (`games/`) and one over what play reads (`profiles/`).
  Once a start, when a game is built, the app fetches this version's newest manifest (`KitsAhead`). A newer kit that changes only the
  play files is applied at once (`<pack>/kit/` replaced). One that changes what a build reads is asked by the keys of a build's two steps
  (`Kits.fix`), with the newer kit on the phone (`KitsAhead` downloads it when it may): the code's key (the part a kit decides: `patches.tsv`
  and `game.tsv`'s `build`, `fps_decouple`, `variant` and `variant_romfs` rows) against the one the pack's record names, and the kit's shader inputs digest
  (`kit.tsv`'s `shader_inputs`) against the stamp of the pack's library (`inputs.tsv`). Neither changed (a route in `smoke.tsv`, a `game.tsv`
  row only the host reads): applied at once, like a play fix. One changed: the cover says "A fix is ready", and a tap asks for that step only
  (**Update shaders**, the code kept, or **Rebuild code**, the shaders kept) or **Play now**, which asks again the next day. Both, or either
  not known (a pack or kit from before these keys, a library without a stamp): **Rebuild now**, both steps, which keep what did not change.
  While only the newer kit is missing (`KitsAhead.judged`), the fix waits and the cover does not ask: the app brings the kit when a check may
  download (on Wi-Fi, or with mobile data allowed). With downloads not allowed, or with Only when I build, the app brings no kit by itself,
  so such a fix asks for both steps as before and is never hidden.
- **The library check**: a pack whose record names the kit's shader inputs (`Kits.keep`) checks its library against them, not the game
  index's: a kit fix with new shader tables counts from the build that takes it, and **Play now** plays the library the pack has.
- **Which record does what**: a pack keeps two records of what made it, for two jobs.
  - `pack.tsv`'s contract rows (`Pack.contract`; [The pack contract](../reference/packing.md)) say what the pack is: `rewrite_key <module> <key>`,
    each module's whole key (its bytes, the rewriter, the app's `sdk_patches.tsv` rows and the kit's part), and `chain <id>`, its library's shader chain.
    Whether the pack is current for this app is decided there and by the key files (`PackCheck`, `RewriteKey`), never by a kit.
  - `<pack>/kit/kit.tsv` says which kit the pack was built with. Its `code` and `shader_inputs` rows hold only the kit's part of each step's key.
    `Kits.fix` reads these two to ask a newer kit which step it changes, which a whole key cannot do without the game's modules. The library check reads
    `shader_inputs` too.

  A kit fix makes no pack current: the step it asks for runs the full key check. The code's key names exactly the `game.tsv` rows the packer's code step
  reads (`Kits.KEYED_ROWS`): `build` and `fps_decouple` (`build_rows`, which the rewrite key hashes) and `variant` and `variant_romfs` (`variants`,
  `variant_overlays`), each cell stripped as `build_rows` strips it, so a row only the host reads asks for no step. `test_kits_tools.py` (`CodeKey`) holds
  the list to the packer's.
- **More versions without an app update**: with the manifest the app fetches this version's game index (`kits-index-<version>.tsv`: the
  `NX_PROFILES` rows). Its rows replace the APK's rows of the same games (`Kits.index`, read by `Profile.all` in every process from the next
  start), so a fix that adds a build row to a game's `game.tsv` makes that game version buildable and playable at once. A row of a game the APK
  does not list adds that game when its profile has no code ([Games a kit adds](#games-a-kit-adds)).
- **What's new**: the app fetches `kits-history.tsv` too (the APK carries one). The game sheet's Build kit row and the fix question show a game's versions, newest
  first, with what each changed, who made it and the one its pack was built with. Three show, the older ones on a tap. The fix question shows the newest one's.
- **Build all** fetches the kits of every queued game in one go before the first build.
- **Builds with mods** get the game's kit first too.
- **Ready ahead** (`KitsAhead`, Settings › App › Build kits), once downloads are allowed: **For my games** (the default) keeps the library's
  games' kits on the phone, **For all games** every game's, **Only when I build** none. A daily check on Wi-Fi, or on any network with **Use
  mobile data**, and one check when a scan finds a new game. A choice there that downloads (turning on **Download build kits**, **For my
  games**, **For all games**, turning on **Use mobile data**, **Check now**), and **Download for my games** in the question after an update
  from a bundled app ("Your games stay as they are"), starts the download at once and shows it in a dialog: kits on the
  phone of the kits wanted, their megabytes of the total (the manifest's sizes), and the game whose kit downloads now. **Hide** leaves it
  running and Build kits shows it again while it runs; **Cancel** drops the kit downloading now (its part file goes) and stops. It ends with
  all kits on the phone, or what stopped it: no Wi-Fi with **Use mobile data** off (**Use mobile data this time**, or **Wait for Wi-Fi**),
  GitHub not reachable (**Try again**), or kits that failed (**Retry**). The job and the dialog share one run (`KitsAhead.go`): a check that
  comes while one runs waits for its end, and keeps the app up meanwhile. Each kit asks the Wi-Fi rule again before it downloads.
- **Use a kit file…**: a kit downloaded on another device. It is checked when the APK's manifest or the last one fetched names its
  SHA-256. A file no manifest names is taken only when it holds no Python at all and has the app's own `game.tsv`, `patches.tsv` and play files byte for
  byte, so only the other tables differ: `game.tsv`'s rows become the game's environment, and no kit brings code. It is
  "Not checked": builds of the game use it and say so, no fix is asked about meanwhile, and Settings › App › Build kits stops using it.
  With **Allow unsigned build kits** on, such a file is an [unsigned kit](#unsigned-kits) instead: checked as one, and used only after the player's yes.
  Such a file is read with limits (a zip bomb): at most 256 MB unpacked, and at most 16 MB for each file it compares (`kit.tsv`, `game.tsv`,
  play files). The largest kit unpacks to 26 MB today. A `.pnk` file goes to the `.pnk` import instead ([pnk-kits.md, In the app](pnk-kits.md#in-the-app)).
- Placing a kit replaces the game's folder of the unpacked tools only when the kit has the game's `game.tsv`, and keeps its `patches.py`.
- The cache is `files/peanuts/kits/<sha256>.zip`. After an app update, kits no manifest of the new version names are removed.
- **A pack made on a computer** (`scripts/peanuts_build.py`) gets `<pack>/kit/pairs.bin` from the checkout's tables, with the same rule, so
  a remote app plays it with the whole preparing list and no kit.

## Mod kits

A mod kit is the conversion of one whole mod that was made for another version of a game, CTGP Deluxe's for Mario Kart 8 Deluxe the first. There
are few of them, and none is a mod: the player adds the mod as they download it, and the kit says how its files go into the game's version the app
plays. A kit is data only. It holds no code, nothing of the game and nothing of the mod.

| | Build kit | Mod kit |
|---|---|---|
| File | `kit-<title ID>-<sha12>.zip` | `modkit-<title ID>-<port>-<sha12>.zip` |
| Holds | the game's tables and play files | one recipe, `games/<title ID>/mod_ports/<port>.tsv`, and `kit.tsv` |
| List | `kits-<app version>.tsv`, for one app version | `modkits.tsv`, one for all app versions of a line |
| Versions and their notes | `kits/games/` | `kits/mods/`, the same shape |
| Which app | the manifest's app version | any that has the port level the kit needs |
| In the APK | a bundled APK has every game's tables | every APK has the list (`assets/kits/mods/modkits.tsv`), a bundled one each port's newest kit too |
| It comes | when the game is built | when the mod is added |

Signing, downloading, the player's yes, the cache and **Use a kit file…** are the build kits' (`dev.peanuts.build.Kits`), and `kits.py` and
`release-kits.sh` make and publish both kinds; there is no second system.

### When a mod is added

The list names each port's mod and the files it is known by (`mod` and `match` rows, from the recipe), so the app knows CTGP Deluxe before its kit is
there: in a zip by its entries, before anything is extracted, in a folder by its files (`ModKits.of`). Then it gets the kit (`dev.peanuts.ui.ModKitGet`):

1. Downloads allowed: the newest list and the port's newest kit this app can run, from the line's kits release. 64 KB for CTGP Deluxe.
2. Not allowed yet: it asks. Without a kit on the phone, **Allow downloads**, **Use a kit file…** or **Cancel**; a bundled APK, which has one, offers
   **Allow downloads** for the newest or **Use 1.0.0**. Nothing is fetched before the yes.
3. The download fails: **Try again**, **Use a kit file…** or **Cancel**, with the reason. A kit that is on the phone is used instead.

Without a kit the mod is not installed, and nothing is left of the try.

### A mod that was added before

- **As it is**, by an app without ports (every release up to 0.1.9 put CTGP Deluxe into the list as a code mod, whose build fails). Its row says so and
  offers **Convert**, Mods & Cheats offers it once when it opens, and Play asks before it starts such a mod. The kit is got as above, and the mod is
  converted where it lies (`PortInstall.convert`): its files go to the port's places, its code goes, and what the mod then holds is what an install of it
  holds, record and kept files too. Nothing is added again, and about 330 MB of space is needed meanwhile.
- **By a port before mod kits.** It works, but has no record, and without the mod's own archives (`.port/src/`) a later version could not make its texts
  and pictures. Its row offers **Add again**, and the mod that is added takes its place, with its switch and its place in the order (`ModStore.takePlace`).
- **A converted folder added by hand.** A folder some app already converted is not the mod's download, so no kit knows it. With its record and archives
  (`.port/`) it is taken over as it is, record and all, and its kit updates it (`PortInstall.carried`). Without them it is refused, with the way to the
  download, since a mod added so could never be updated.

A mod is never there twice. Every copy of a port's mod (its record names the port; or it has none and has the port's name, as `Name (2)` too, or the
mod's own files) gives way to the one whose record was written last: at an install of the mod, and once a run when its game's Mods section opens, which
merges copies an earlier app left beside each other (`PortInstall.merge`). The one that stays has the switch and the place of the first copy in the order.
Copies without any record stay as they are: their row says what they need.

### The version and its text

`kits/mods/<title ID>-<port>.tsv` has a port's versions in the shape of [The versions](#the-versions), its `version` rows with the port level. `about` says
what the mod is here, whose it is and who converted it, `not` what of the mod is not there. Say only what the version does in an app of its level.

A published version never changes. A change of a recipe is a new version with its own text, and `kits.py mods merge` refuses the old number. A port is
published from 1.0.0 on: an earlier version, which a branch carries until its 1.0.0 is ready, stays out of the
published list, and a port without any other with it.

### The port level

`ModPort.LEVEL` says what an app's ports can do: the rows a recipe may have (`ModPort.ROWS`, a string for each level) and what the game does with
their result. A kit names the level it needs, and `kits.py mods verify` refuses a recipe with a row of a higher one. Raise it, with the new rows, when a
recipe needs something of the app that an older app has not. An older app keeps the newest version it can run and says which one needs a newer
Peanuts Native.

### A kit's change of an installed mod

The install (`ModImporter`) keeps in the mod's folder, `.port/`, which version it is and where each file came from (`port.tsv`), and the mod's files
the port does not install, such as its archives with texts and pictures and the music no place plays (`src/`, 228 MB of 5 GB for CTGP
Deluxe, never code). So **Update** and **Go back** (`PortInstall`) need no download of the mod:

1. Everything new is made beside the mod (`.port/next/`). An error or a stop here leaves the version before.
2. A journal with every move is written. From here the new version is what the mod becomes.
3. Files are moved, not copied. A stop here is finished at the next look (`ModRuntime.mods`, in the launcher and at a game's start), so a mod is
   never between two versions.

It never runs while a game runs, and nothing changes a mod but a tap on **Update** or **Go back**. The version a mod had stays in the cache, also
when an app update no longer brings it.

### What is refused

- A list that is not well formed as a whole, or not signed with the releases' key (`Kits.fetchSigned`). A later app's rows do not stop an
  earlier one: a row of a kind it does not know is passed over, a note of a kind it does not know shows without a heading, and further columns of a note
  are left out.
- A list that lacks a version the app has in hand. The releases only ever add, so such a list is an older one, however well it is signed.
- A kit whose bytes are not the ones its list names, or that holds anything but its `kit.tsv` and its recipe.
- A recipe that writes anywhere but into the game's RomFS, or any code (`ModPort.data`: `exefs`, Skyline's folder, `.nro` and the like, a path
  with `..`). The same rule keeps a mod's own code out, whatever the recipe says.
- A version that needs a higher level, also by hand.

### In the app

- **Mods & Cheats**: a row under the mod, **Mod kit**, with its version, or the one that is ready and what it brings. A tap shows What's new with
  **Update to 1.1.0** or **Go back to 1.0.0**.
- **Settings › App › Updates**: **Mod kits** in a bundled APK, with **Download mod kits**, **Check now** and **Use a kit file…**. In a remote APK
  they come with **Build kits**, with the same yes.
- Once allowed, newer kits are looked for daily, when Mods & Cheats opens for a game with such a mod (once a run of the app), and when a mod is added
  or converted.

`-PnxModKits=true`, the default, lets a bundled APK take newer mod kits. `false` leaves it with the ones it came with: no key, no row in Settings.

### Making and publishing

| Command | What it does |
|---|---|
| `kits.py mods build [<dir>] [--list-only]` | each port's kit and the list into `app/build/nxmodkits`. The same recipe makes the same bytes. The APK build runs it (`nxModKitsAssets`), for a remote APK with `--list-only`. |
| `kits.py mods verify [<dir>]` | the kits are what this tree makes, one recipe each, no code, the level fits, the texts are words for players |
| `kits.py mods merge <published list> <new list>` | the published list with this tree's versions |
| `kits.py mods install --serial <serial> [<dir>]` | list and kits into the test app's cache, for a test without GitHub |
| `PN_KITS_KEY=<private key file> release-kits.sh --mods [--dry-run]` | checks all of it, signs the list and uploads to the kits release of the tree's line (`VERSION`). It deletes nothing: a player can go back to every version. A version's publish without `--only` does the same: its APK names the kits. |

A fix of a conversion: change the recipe, add its version on top of the port's text, open a pull request, and after its merge run
`release-kits.sh --mods`. It needs no app release unless it needs a higher port level.

## The catalogue

**Get mods** in a game's Mods section offers the mods tried in Peanuts Native for that game. Each one comes from its makers' own site, never from
this repository or its releases: an entry names where the mod is, what its makers allow, the mod kit that converts it when it needs one, and how each
version of the mod played on a version of the game.

### An entry

`kits/catalog/<title ID>/<entry>.tsv`, the entry of a-z, 0-9 and `-`. A first line `# catalog entry`, `format 1`, then a field a row, tab-separated:

| Field | Values |
|---|---|
| `name` | the mod's name |
| `by` | who made it, as they name themselves, and who ported it when a mod kit converts it |
| `site` | its page, https |
| `license` | what its makers allow: `download-install` (a player downloads and installs it) or `ask-ok` (more, asked and answered) |
| `source` | where the file is: `page <link>`, the download page, which the player's browser opens. The app downloads no mod itself |
| `kit` | the mod kit that converts it, a port of `games/<title ID>/mod_ports/` |
| `status` | mod version, game version, `works`, `broken`, `port` (through its kit), `build` (a build with mods) or `untested`, the date, the device as model and Android version, one sentence, and optionally who tried it. A row each pair of versions |

`name`, `by`, `license`, `source` and `status` are needed, `port` needs `kit`, and a `works` names its device. The words are for players: no dashes and
no separator glyphs.

```
# catalog entry	format 1
name	CTGP Deluxe
by	CTGP Deluxe Team | Port by davdxpx
site	https://www.ctgpdx.com/
license	download-install
source	page	https://www.ctgpdx.com/download
kit	ctgpdx
status	1.1.1	4.0.1	port	2026-11-29	AYN Thor (Android 13)	Its cups and tracks race in the game	davdxpx
```

### In the list

`kits.py mods build` puts every entry into the mod kit list as `entry` rows: `entry`, title ID, entry, field, the values. So the catalogue is signed with the
list, comes with every APK and changes without an app release (`release-kits.sh --mods`). An app of 0.1.10 or later passes the `entry` kind over, as it reads
every row of the shape kind, title ID, a key of a-z, 0-9 and `-`, a value; `kits.py` refuses an entry whose rows would not have it. A published list's
entries are replaced by the tree's, so an entry taken out of the tree is gone at the next publish: an app that fetched a list shows its entries only, not
the ones its APK carries. In the app (`dev.peanuts.mods.ModCatalog`) a field or a
kind of source it does not know is passed over, and an entry that is not well formed is left out alone. Entries and mod kits come only from the signed list:
no kit file brings an entry, and **Use a kit file…** takes a mod kit only when the list names its SHA-256.

### Get

- A `page` source opens the download page. The player downloads the mod there and opens the download with **Add mod** (or shares it with Peanuts Native),
  and its mod kit converts it as when it is added any other way.
- When **Add mod** installs a mod that an entry's mod kit converted, `source.tsv` beside it says which entry it came from, its source and the day; the
  app's other readers of a mod's folder never read it.

## From a bundled app

A remote APK installs over one that carried every game's tables, skipped versions included:

- Games, builds, saves, mods and settings stay. A game that is built plays as before and needs no kit and no network: every APK carries each game's profile, seed and
  programs, and the preparing list is the one the game made under the old app (`files/peanuts/profiles/<title ID>.pairs`). A game never started there has none until its
  kit comes; it starts the same.
- The first start asks once (`SmallerApp`), when there are built games and no answer yet: download the kits of the library's games, or ask at each build.
- A build without its kit stops before anything is written. **Use a kit file…** names the file and opens the kits release.
- A later release whose host reads another form of the profile plays a built game with its own profile until the pack has the newer kit's (`GenericProfile.plays`).
- A later bundled release always plays with its own files, and a build there removes what a remote app kept (`<pack>/kit/`).
- Android installs no older version over a newer one. The app says so and never offers to uninstall, which can delete saves.

For a release: the kits of the exact version are published before the APK, or every build stops until they are. A hotfix X.Y.Z.W is a version of its own
with its own manifest and index ([RELEASING.md](../project/RELEASING.md#build-kits-of-a-hotfix)); the app never falls back to another version's.

## Privacy

Nothing is downloaded before the player allows it. After that, GitHub sees the phone's address and which kits it downloads. The manifest is
the same file for everyone. Nothing is uploaded.
