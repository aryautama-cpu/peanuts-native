#!/usr/bin/env python3
"""Is a branch ready to open as a pull request on dev: the mechanical rules of CONTRIBUTING.md ("Before opening a pull request"), checked
before a reviewer has to send the PR back for them. Run it from a checkout of the branch:

    python3 scripts/pr_ready.py

The base is the remote's dev (upstream/dev, else origin/dev, else dev); --base picks another, such as the head of the PR this one stacks on.
--body <file> (or --body-file, - for stdin) checks a stacked PR's description for "Depends on: #<n>".
--labels <a,b> names the PR's labels (the Game rules check passes them): with the maintainer's label migration and an "Identical output:" line in the body,
the split rule and the kit notes' next version are migration notes, not must fix. A migration moves a game's special case out of shared code into its
profile in one change, and its body says how the output was shown identical; only a maintainer can label a pull request. The release then writes one
combined kit version per game (kits.py next).
--kit-index <file> names a signed game index (kits-index-<version>.tsv): the games its rows add count as kit games, as do games with kit notes.
--impact prints only the non-blocking impact analysis for shared-code changes (scripts/pr_impact.py: the profiles it reaches, how many have a
smoke route, 1 game to check and a shortlist of up to 4 to run; pr_impact.py --json gives it as JSON; always exits 0 unless git fails).
--vk-work <dir> adds to it, for a change that can change a shader library, the translator entries of the games scripts/vk_impact.py measured into <dir>.
--logs <file | folder | zip> (repeatable) reads the device runs' logs (Settings > Help > Share log) and vk_pipelines.keys through packer/log_digest.py and checks
the runs (run, below); --fetch downloads the GitHub attachments the --body links to and checks them the same way (nothing is downloaded without it).

Must fix (exit 1):
  base        behind <base> and conflicting with it (behind without a conflict is a warning), carrying another branch's unmerged commits (a PR head)
              or stacked on another PR without "Depends on: #<n>" in the body
  binary      a binary file, or a .bin / .so / .apk / .dll / shader library / prewarm seed / pack added or changed; anything under third_party/ but a .cs diff,
              third_party/README.md (a warning) and the vendored folders (VENDORED_FOLDERS), whose files must match their <NAME>.sha256 manifest where they have one
  size        a file over about 10 MB or 200,000 rows that was under it at the merge-base (already over it there: a warning)
  owned       a hand edit to a generated or maintainer-owned file: the games table in games/README.md (scripts/games_table.py: changed only with that
              script, or alone as the script writes it, games_table.pr_rule), the Supported games page, the contributors page, the credits in README.md, the game
              catalog (release/games.json, release/games.tsv, peanuts_games.json), the release list, the version, .github/ISSUE_TEMPLATE/*, the shader chain
              lock and headers, a game added to nxGames or a profile's readiness.tsv (both put the game in the default APK); an issue form changed together
              with scripts/issue_forms.py, which writes it, is a warning
  split       a new env switch or [auto] rule together with a game profile; any engine change together with a game profile (engine: every file that is
              not a game's own, game_lane.py, not docs (.md, so the generated peanuts-docs/agents/game-patches.md neither) and not a test; a shared per-game list
              such as release/game-ids-allowlist.tsv counts as the game's own when every changed row names only the pull request's games, and
              packer/docs_patches.py when the change is only OPTION_LEDGER / PATCH_LEDGER entries, and constants only they read, for those games).
              Migration notes instead, with the label migration (above)
  profile     the rules a game profile is held to (CONTRIBUTING.md, "The profile rules"). A new profile meets all of them, a changed one those of what it
              changes. A recommend row without a comment above it citing README.md or peanuts-docs/reference, a build row with an empty or '?' display version,
              iOS-only or unknown game.tsv keys (pad_layout, pso_mtl4, pso_gpu, present_snap, enc_thread, zip_store .metallib), a package that is not the
              highest build, frame-rate rows with no frame times in the note, a 0-byte or headerless profile table, a missing game note (README.md), or a
              note whose Status says it plays while Open still lists device checks; a smoke route (smoke.tsv) that device_smoke.py cannot read, or without save
              and reach (a phone-only route: android_save and android_reach); a change to what a release game's build kit carries without its next version in kits/games/<title ID>.tsv (who made it, and
              the pull request's number when known), or kit notes kits.py cannot read. A new profile also needs a Switch 1 title ID, name, build, package
              and shader_note rows, shader_files.tsv (unless every shader is captured at run time), a smoke route, a note with Status, Tested on, Builds and
              Open, and the "games table row" line in its note with its SDK version (scripts/games_table.py writes its row in the games table), and it
              comes alone: no other game's files in the same pull request. A note the pull request changes, or whose game.tsv it changes, keeps a good
              "games table row" line
  text        an em dash, en dash, middle dot or bullet added to code (in tests and data files: a warning; a library under third_party/
              keeps its upstream text); CRLF line endings added under games/
  docs        packer/docs_patches.py --check fails (peanuts-docs/agents/game-patches.md out of date; run when <head> is the checkout's HEAD); an em dash,
              en dash or bullet added under peanuts-docs/ (scripts/docs_style.py, peanuts-docs/STYLE.md)
  publish     scripts/check-publish.sh fails (run when <head> is the checkout's HEAD)
  run         with --logs or --fetch: a new game with no run log of it, a run on Turnip 27.0.0-R3 (by the driver's name in the log)
Warnings (exit 0): merge commits on the branch (a landing squashes them, and a maintainer may merge <base> in since force-pushes are not used),
every-game scope (the title and body say so), size over about 1,000 lines, a game.tsv the pull request adds or changes with a memory row (mem_reserve,
mem_alias, mem_stack, app_pool; of an existing profile, one the pull request adds or changes) left under a "# guess" line (the NSP script's provisional profile marks the
memory rows it sizes by rule), the same characters in data files, C logic without a test, a runtime change without a docs entry, a shader_split.py change beside a
profile, a commit author or committer not on a users.noreply.github.com address (GitHub's web-flow committer, GitHub <noreply@github.com>, is fine), a switch row of
peanuts-docs/reference/env_switches.tsv whose meaning or default changes without an epoch (a default gate, or a proven core fix: peanuts-docs/development/development.md, "Default gates"), a changed game.tsv
without a baseline row while a default gate has an epoch above 0 (the gate lag, target 0), a name the pull request adds that
peanuts-docs/development/naming.md does not take for new code (a historical prefix such as dm_ on a new family, a function prefix or file prefix new to a folder
that has a convention, a Python file name that is not snake_case, a class outside dev.peanuts, a new switch that is not DM_* nor in an existing family); with --logs, a run built from a commit other than the head (docs aside) or from
an unnamed one, a game build not in the profile's build rows, and for a new game: no run on a Turnip build, or a longest Turnip run under 10 minutes in the frame loop
(Tier B, the release list: CONTRIBUTING.md, Device evidence; menus and scenes count: the log cannot tell them from play), fewer .keys files than drivers run (the Qualcomm
system driver is a bonus, never required). Then a list of what no script can check (device runs, drivers, gameplay), to say in the PR.

Usage:  pr_ready.py [--base <ref>] [--body <file>] [--labels <a,b>] [--kit-index <file>] [--impact] [--vk-work <dir>] [--logs <path>]... [--fetch] [<head>]
Exit 0 when nothing must be fixed, 1 when something must, 2 on a usage or git error.
"""
import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys

BINARY = re.compile(r'\.(bin|so|a|apk|aab|dll|dylib|exe|lib|nup|seed|metallib|spv|zip|jar|keys|nsp|xci|nca)$', re.I)
OWNED = re.compile(r'^(peanuts-docs/players/supported-games\.md|peanuts-docs/project/CONTRIBUTORS\.md|release/games\.(json|tsv)|app/src/main/res/raw/peanuts_games\.json|release/release-titles\.txt|'
                   r'VERSION|\.github/ISSUE_TEMPLATE/.*|packer/dmsh_chain\.lock|engine/gfx/nvn/dmsh_chain(_vk)?\.h|games/[0-9A-Fa-f]{16}/readiness\.tsv)$')
# host, hle_*, vka_*, the shader chain and translator, the rewriter (in every pack's rewrite key), the user's scripts, the launcher
EVERY_GAME = re.compile(r'^((?:engine/(?:host|gfx|peanuts)|third_party)/|app/host/|packer/(?!(?:tests|fuzz|rewriter_equiv)/|(?:advanced_|check_|docs_|env_switches|errors\.tsv|log_|scene_res)\b)|scripts/(peanuts-packer\.\w+|packer_env\.py|bench\.py|bug_report\.py|build_ipa_from_nsp\.py|cheat_anchor\.py|cheat_log_check\.py|dump_layout\.py|log_digest\.py|nsp_extract\.py|nup_meta\.py|optimize_android_shader\.py|pack_android\.py|pack_dump\.py|pack_gui\.py|push_romfs\.sh|regress\.py|wiki_games_table\.py|wiki_sync\.sh)$|app/.*\.(java|kt|gradle|kts)$)')
FORMS_SCRIPT = 'scripts/issue_forms.py'   # writes .github/ISSUE_TEMPLATE/*.yml: a form changed together with it is its output, not a hand edit
FORMS_MARK = f'# Written by {FORMS_SCRIPT}'
# a new reader keyed on its own file magic lands beside its profile (#368, #580): a warning. Its own packer/formats/ssr_<name>.py (or packer/ssr_<name>.py, the
# readers' place before they moved) and a line in shader_readers.py, or (before
# the registry) an edit of shader_split.py
SPLIT_READERS = re.compile(r'^packer/(shader_split|shader_readers|(?:formats/)?ssr_[a-z0-9_]+)\.py$')
CAP_BYTES, CAP_ROWS = 10_000_000, 200_000
STORED_TABLE = re.compile(r'^games/([0-9A-F]{16})/(shader_map|shader_pairs|pso_manifest)\.tsv$')   # games/game.py LARGE_TABLES: a tree may keep them in kits/tables
TABLE_ROWS = re.compile(r'^kits/tables/([0-9A-F]{16})\.tsv$')   # the manifest that names them (scripts/tables.py)
LARGE_TABLES = ('shader_map.tsv', 'shader_pairs.tsv', 'pso_manifest.tsv')
WEB_FLOW = 'GitHub <noreply@github.com>'   # the committer of every commit made in GitHub's web editor
TESTS = re.compile(r'(^|/)tests?/|(^|/)test_[^/]*\.py$|Test\.(java|kt)$|_test\.(c|cc|cpp)$')
PROFILE = re.compile(r'^games/([0-9A-Fa-f]{16})/')
PROFILE_GAME_TSV = re.compile(r'^games/[0-9A-Fa-f]{16}/game\.tsv$')
PATCHES_FORMAT = re.compile(rb'format\t[0-9]+\r?\n')   # patches.tsv's header is its first row, format<TAB><n> (nso_match.py read_patch_table); its bytes are in the rewrite key
PROFILE_TABLE = re.compile(r'^games/[0-9A-Fa-f]{16}/(?!game\.tsv$|readiness\.tsv$)[^/]+\.tsv$')
PROFILE_NOTE = re.compile(r'^games/[0-9A-Fa-f]{16}/README\.md$')
NOTES = re.compile(r'^(peanuts-docs/reference/[^/]+\.md|games/[0-9A-Fa-f]{16}/README\.md)$')
SWITCHES = 'peanuts-docs/reference/env_switches.tsv'
GAMES_TABLE = 'games/README.md'
NOTE_SECTIONS = ('Status', 'Tested on', 'Builds', 'Open')   # a new game's note (CONTRIBUTING.md, "The profile")
NEW_GAME_KEYS = ('name', 'build', 'package', 'shader_note')
FPS_KEYS = re.compile(r'^(fps_limit|fps_target|fps_modes|fps_limit_present|fps_steps|fpslocker)\b')   # frame-rate rows: their caps need measured frame times
FRAME_TIMES = re.compile(r'\d ?(ms|fps)\b')
# the keys of a smoke route (games/<id>/smoke.tsv), which scripts/device_smoke.py read_route takes: how each value is written, and an example
SECS = (r'\d+(\.\d+)?', 'seconds, such as 90')
ROUTE_KEYS = {'save': (r'\S.*', 'new, run or a folder beside the game'), 'keys': (r'.*', 'DM_KEYS steps, such as f1000:A,f1300:A'), 'secs': SECS, 'quick': SECS,
              'hang': SECS, 'reach': (r'\d+@\d+(\.\d+)?', '2400@60, the frame the game must have presented by that second'),
              'window': (r'\d+(\.\d+)?\t\d+(\.\d+)?', '60<TAB>40, the start and length of the measured window in seconds'),
              'shots': (r'\d+(\.\d+)?(,\d+(\.\d+)?)*', '70,95, the seconds of the screenshots'), 'prebuild': (r'on|off', 'on or off'),
              'capture': (r'\d+', 'a frame number')}
ANDROID_ROUTE = ('save', 'keys', 'secs', 'reach', 'window', 'shots', 'hang')   # android_<key>: the value scripts/device_smoke.py plays on a phone instead
ROUTE_KEYS |= {f'android_{k}': ROUTE_KEYS[k] for k in ANDROID_ROUTE}           # (Android loads later than the Mac did)
ROUTE_NEEDS = ('save', 'reach')   # where the run starts, and the frame it must have presented by when: without them a route checks nothing
RUNTIME = re.compile(EVERY_GAME.pattern + r'|^app/src/main/|^games/[0-9A-Fa-f]{16}/')
CODE = re.compile(r'\.(c|h|cc|cpp|hpp|m|mm|java|kt|py|sh|cs|glsl|comp|js|ps1|bat|cmd|command|cmake|gradle)$|(^|/)CMakeLists\.txt$')
DOC = re.compile(r'\.(md|txt|html|rst)$|(^|/)LICEN[CS]E')
AUTO_RULES = 'engine/gfx/vk_android/vka_auto.h'
LEDGER_FILE = 'packer/docs_patches.py'   # its P2 ledgers have an entry per profile option row and BINDING entry: a profile that changes those edits them
LEDGERS = ('OPTION_LEDGER', 'PATCH_LEDGER')
CHARS = {chr(0x2014): 'an em dash', chr(0x2013): 'an en dash', chr(0xB7): 'a middle dot', chr(0x2022): 'a bullet'}   # spelled out: this file stays clean
VENDORED = re.compile(r'^third_party/')   # libraries imported as their upstream release: their text stays byte for byte, so the text rule skips them
# the folders of third_party/ a pull request may add or change files in: each holds a library vendored as released, and one with a <NAME>.sha256 manifest
# (mistel/MISTEL.sha256, zerofg/ZEROFG.sha256) only as its manifest lists it (vendored_mismatch). Anything else under third_party/ is a version bump the maintainer makes
VENDORED_FOLDERS = ('third_party/mbedtls/', 'third_party/mistel/', 'third_party/rust-vendor/', 'third_party/zerofg/')
THIRD_PARTY_INDEX = 'third_party/README.md'   # our own index of third_party/, one row per folder (tests/test_third_party_notices.py): a change is a warning
BIG = 1000
GENERATED_TABLE = re.compile(r'^games/[^/]+/(?!game\.tsv$)[^/]+\.tsv$')   # shader tables the tools write: not counted in the size
DEPENDS_ON = re.compile(r'(?i)\bdepends\s+on\s*:\s*#\d+')
MIGRATION_LABEL = 'migration'   # set only by a maintainer: GitHub lets no one else label a pull request
IDENTICAL = re.compile(r'(?im)^[\s>*-]*identical output\s*:\s*\S')   # the migration's proof, in its body
KIT_NEXT = 'add its next version on top'   # the kit notes finding a migration turns into a note
# iOS/Mac-only game.tsv keys unused on Android (CONTRIBUTING.md, "The profile")
IOS_ONLY_KEYS = {'pad_layout', 'pso_mtl4', 'pso_gpu', 'present_snap', 'enc_thread'}
# fallback keys for synthetic repos without games/README.md or games/game.py; live runs also read both at <head>
KNOWN_GAME_KEYS = {
    'alloc_big_align', 'android_builds', 'android_window', 'app_category', 'app_pool', 'aspect', 'aspect_plan',
    'avc_low_latency', 'build', 'capture_keys', 'centroid_input', 'cheats', 'core_preempt', 'd16_pass_end', 'depth_mode', 'devtools',
    'dlss_standin', 'drs_ctl', 'fastboot_env', 'fps_decouple', 'fps_hold', 'fps_limit', 'fps_limit_max',
    'fps_limit_min', 'fps_limit_present', 'fps_memory', 'fps_modes', 'fps_owned_default', 'fps_plan', 'fps_plan_120', 'fps_step_elapsed',
    'fps_steps', 'fps_target', 'fpslocker', 'fpslocker_plan', 'game_args', 'game_env', 'gpu_timestamps', 'graphics_scale', 'ipa',
    'link_play', 'mem_alias', 'mem_map_limit', 'mem_reserve',
    'mem_stack', 'mem_used', 'mesh_prepass_cut', 'mesh_vegetation_cut', 'modules', 'name', 'nro_build', 'op_mode',
    'option', 'option_group', 'option_patch', 'package', 'perf_mode', 'present_interval', 'program_id',
    'push_desc_qcom_old', 'recommend', 'render_base', 'render_cond', 'res_preset',
    'res_preset_from', 'romfs_check', 'romfs_marker', 'romfs_substitute', 'sb_gw', 'scene_arg', 'scene_output', 'scene_scale',
    'scene_scale_palette', 'shader_groups', 'shader_key_skip', 'shader_note', 'shader_versions', 'skip_layers',
    'stdalloc_cap', 'subgroup_one_lane', 'sys_resource', 'tex_dirty_upload', 'tex_flush_upload',
    'tex_soft', 'thermal_cap', 'title_id', 'ue_fps_cvar', 'ue_texture_pool', 'variant', 'variant_romfs', 'vconv_range',
    'window_fn', 'zip_store',
}
NOTE_NEG_PLAY = re.compile(r"\b(not\s+(yet\s+)?(playable|played|running|run|tested)|does\s+not\s+play|doesn't\s+play|cannot\s+play|can't\s+play|never\s+played)\b", re.I)
NOTE_PLAYS = re.compile(r'\b(plays|playable|runs\s+on|reaches\s+(gameplay|play)|into\s+play)\b', re.I)
NOTE_OPEN_DEVICE = re.compile(
    r'\b(not\s+(yet\s+)?(run|tested|checked|verified)\s+on\s+(a\s+)?(device|hardware)'
    r'|untested\s+on\s+(a\s+)?(device|hardware)'
    r'|no\s+(device|hardware)\s+(run|test|check|testing|verification)s?'
    r'|(device|hardware)\s+(check|test|run|testing|verification)s?\s+(are\s+|is\s+)?(still\s+)?(to\s+do|pending|remaining|needed|required|open|not\s+(yet\s+)?done)'
    r'|(needs?|pending|awaiting|requires?)\s+(a\s+)?(device|hardware)\s+(run|test|check|testing|verification)s?)\b',
    re.I,
)
REMINDERS = [
    'device run on the current release runtime with a pack prepared from the current chain, at the evidence tier the PR asks for (CONTRIBUTING.md,'
    ' Device evidence): a named Turnip build (never 27.0.0-R3); the Qualcomm system driver is a bonus; say which did not run',
    'real gameplay past the level load (a new game: player control), fps from SurfaceFlinger, memory at the heavy spot',
    'device, chip, RAM, Android version, driver versions and the build ID from the log',
    'the Python suite compared with its merge-base (no new failures), host tests for changed C (engine/host/tests), JVM tests if Java changed',
    'generated docs current: env_switches.py --check, docs_symptoms.py --check, check-profiles.sh',
    'a chain or translator change: the shader impact report (vk_delta.tsv entries changed, by stage) and spirv-val on every module',
    'profile tables exactly as the tools wrote them, memory rows measured',
    'the body follows the PR template, says what was not checked, and every claim matches the code',
]


def git(*a, stdin=None):
    """git's output as text, line endings kept (a CRLF line must stay visible)"""
    r = subprocess.run(['git', *a], capture_output=True, input=stdin and stdin.encode())
    if r.returncode: raise RuntimeError(r.stderr.decode('utf-8', 'replace').strip() or f'git {a[0]} failed')
    return r.stdout.decode('utf-8', 'replace')


def vendored_mismatch(head, p, manifests):
    """None when p, a file of one of VENDORED_FOLDERS, may be added or changed: the folder has no manifest (mbedtls/), p is the manifest, PEANUTS.md or
    README.md, or p's blob at head has the SHA-256 of its row in the folder's <NAME>.sha256 (first line '# <name> <40-hex commit> <tag or note>'). Else
    the must-fix text, naming the manifest. manifests caches each folder's rows (None: no manifest, a str: the manifest is malformed)"""
    folder = next(f for f in VENDORED_FOLDERS if p.startswith(f))
    name = folder.rstrip('/').rsplit('/', 1)[1]
    man = f'{folder}{name.upper()}.sha256'
    if folder not in manifests:
        r = subprocess.run(['git', 'show', f'{head}:{man}'], capture_output=True)
        rows = None
        if not r.returncode:
            lines = r.stdout.decode('utf-8', 'replace').splitlines()
            if not lines or not re.match(rf'^# {re.escape(name)} [0-9a-f]{{40}}( |$)', lines[0]):
                rows = f'{man}: its first line is not "# {name} <40-hex commit> <tag>"'
            else:
                rows = {}
                for l in lines[1:]:
                    m = re.fullmatch(r'([0-9a-f]{64})  (\S+)', l)
                    if not m: rows = f'{man}: a row is not "<sha256>  <path>": {l[:80]}'; break
                    rows[m.group(2)] = m.group(1)
        manifests[folder] = rows
    rows, rel = manifests[folder], p[len(folder):]
    if rows is None or rel in (man[len(folder):], 'PEANUTS.md', 'README.md'): return None
    if isinstance(rows, str): return rows
    if rel not in rows: return f'{p}: not in {man} (vendored code changes as a version bump: the manifest names every file)'
    r = subprocess.run(['git', 'show', f'{head}:{p}'], capture_output=True)
    if r.returncode or hashlib.sha256(r.stdout).hexdigest() != rows[rel]:
        return f'{p}: its SHA-256 is not the one {man} lists (vendored code changes as a version bump)'
    return None


def git_grep(*a):
    """git grep's output, or nothing when nothing matches (exit 1 is not an error here)"""
    r = subprocess.run(['git', 'grep', *a], capture_output=True)
    if r.returncode > 1: raise RuntimeError(r.stderr.decode('utf-8', 'replace').strip() or 'git grep failed')
    return r.stdout.decode('utf-8', 'replace')


def blob_exists(rev, p):
    return subprocess.run(['git', 'cat-file', '-e', f'{rev}:{p}'], capture_output=True).returncode == 0


def find_dev():
    for ref in ('upstream/dev', 'origin/dev', 'dev'):
        if subprocess.run(['git', 'rev-parse', '-q', '--verify', f'{ref}^{{commit}}'], capture_output=True).returncode == 0: return ref
    return None


def default_base():
    ref = find_dev()
    if ref: return ref
    raise RuntimeError('no upstream/dev, origin/dev or dev: fetch dev, or name the base with --base')


def is_dev_line(ref):
    return re.search(r'(^|/)dev(-\d[^/]*)?$', ref) is not None


def parse(diff):
    """{path: ([(new start, new count)], [(new line, added text)], [removed text])} of a -U0 diff"""
    out, cur, n = {}, None, 0
    for l in diff.split('\n'):   # not splitlines(): a CR stays on its line
        if l.startswith('diff --git '):
            m = re.match(r'diff --git a/(.*) b/(.*)$', l)
            cur = m.group(2) if m else None
            if cur: out[cur] = ([], [], [])
        elif cur is None or l.startswith(('+++ ', '--- ')): continue
        elif l.startswith('@@'):
            m = re.match(r'@@ -\S+ \+(\d+)(?:,(\d+))?', l)
            n = int(m.group(1)); out[cur][0].append((n, int(m.group(2) or 1)))
        elif l.startswith('+'): out[cur][1].append((n, l[1:])); n += 1
        elif l.startswith('-'): out[cur][2].append(l[1:])
    return out


def games_table():
    """scripts/games_table.py, which writes the games table of games/README.md from each game's note and game.tsv"""
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import games_table
    return games_table


def games_table_findings(base, head, mb, status):
    """scripts/games_table.py's rules, each problem once: the games table (owned; games_table.pr_rule, the rule --check-pr applies) and the row line
    of each note this pull request adds or changes, or whose game.tsv it changes (profile). The other notes are games_table.py --check's on dev.
    status: {path: git's status letter} of the pull request"""
    gt, fix, warn = games_table(), [], []
    show = lambda rev, p: git('show', f'{rev}:{p}') if blob_exists(rev, p) else None
    if GAMES_TABLE in status:
        before, after = show(mb, GAMES_TABLE), show(head, GAMES_TABLE)
        why = gt.pr_rule(set(status), before, after, lambda: gt.rows(files=gt.files_at(os.getcwd(), head))[0], show(base, GAMES_TABLE))
        if why:
            fix.append(('owned', why))
        elif before is not None and gt.SCRIPT in status and gt.table_lines(after or '') != gt.table_lines(before):
            warn.append(('owned', f'{GAMES_TABLE}: the games table changes with {gt.SCRIPT}, which this PR changes: it is its output (python3 {gt.SCRIPT} --check)'))
    for gid in sorted({m[1] for p in status if (m := gt.NOTE.match(p))}):
        d = f'games/{gid}'
        if not blob_exists(head, f'{d}/game.tsv') or not blob_exists(head, f'{d}/README.md'): continue   # taken out, or no note (profile_findings)
        for why in gt.pr_game_problems(gid, lambda p: show(head, p), lambda p: show(mb, p), {p for p, s in status.items() if s == 'A'}):
            if why.startswith(f'{d}/README.md:'):
                fix.append(('profile', f'{why}; it gives the game\'s row in the games table, which {gt.SCRIPT} writes (games/README.md, "Games")'))
            elif blob_exists(mb, f'{d}/game.tsv'):   # a new game's missing name and build rows are game_findings'
                fix.append(('profile', why))
    return fix, warn


def readme_regions(text):
    """[(first, last)] line ranges of README.md that are the maintainer's: the credits"""
    lines, regions = text.splitlines(), []
    for i, l in enumerate(lines, 1):
        if l.startswith('## ') and 'Credits' in l:
            end = next((j - 1 for j in range(i + 1, len(lines) + 1) if lines[j - 1].startswith('## ')), len(lines))
            regions.append((i, end))
    return regions


def base_findings(base, head, body=None):
    fix, warn, mb, tip = [], [], git('merge-base', base, head).strip(), git('rev-parse', base).strip()
    if mb != tip:
        behind = f'{git("rev-list", "--count", f"{head}..{base}").strip()} commits behind {base} (merge-base {mb[:8]})'
        if subprocess.run(['git', 'merge-tree', '--write-tree', '--quiet', base, head], capture_output=True).returncode:
            fix.append(('base', f'{behind} and it conflicts with {base}: rebase onto {base}'))
        else: warn.append(('base', f'{behind}, no conflict: rebase onto {base} before opening'))
    head_c = git('rev-parse', head).strip()
    stacked = {}
    for l in git('for-each-ref', '--merged', head, '--no-merged', base, '--format=%(objectname) %(refname:short)', 'refs/heads', 'refs/remotes', 'refs/pull').splitlines():
        sha, name = l.split(' ', 1)
        if sha != head_c and not is_dev_line(name): stacked.setdefault(sha, []).append(name)   # the dev line is the base, not another PR
    has_dep = body is not None and DEPENDS_ON.search(body) is not None
    for sha, names in stacked.items():
        if has_dep:
            warn.append(('base', f'stacked on {", ".join(names)} ({sha[:8]}, not in {base}); PR body declares Depends on: #, keep draft until it lands and check with --base {names[-1]}'))
        elif body is not None:
            fix.append(('base', f'built on {", ".join(names)} ({sha[:8]}, not in {base}) without "Depends on: #<n>" in the PR body: base it on {base}, or declare "Depends on: #<n>" and check with --base {names[-1]}'))
        else:
            fix.append(('base', f'built on {", ".join(names)} ({sha[:8]}, not in {base}): base it on {base}, or stack it on that PR, write "Depends on: #<n>" in the PR body, and check with --base {names[-1]}'))
    if not stacked and not is_dev_line(base):
        dev = find_dev()
        if dev and git('rev-list', '--count', f'{dev}..{base}').strip() != '0':
            if body is not None and not has_dep:
                fix.append(('base', f'stacked on {base} (not in {dev}) without "Depends on: #<n>" in the PR body'))
            elif body is None:
                warn.append(('base', f'stacked on {base} (not in {dev}): write "Depends on: #<n>" in the PR body (pass --body <file> to check it)'))
    merges = git('rev-list', '--merges', f'{base}..{head}').split()
    # a warning, not a must-fix: pull requests land squashed, so a merge commit never reaches the base, and a maintainer updates a contributor's branch by merging the base in
    # (no force-push); a rebase still reads easier in review
    if merges: warn.append(('base', f'{len(merges)} merge commit(s) ({", ".join(m[:8] for m in merges[:3])}): the landing squashes them, so they need no rebase (a maintainer may merge {base} into the branch); a rebase onto {base} still reads easier in review'))
    return fix, warn, mb


def known_game_keys(rev):
    """game.tsv keys read by the tools at <rev>, starting from KNOWN_GAME_KEYS plus any added in games/README.md or game.py"""
    keys = set(KNOWN_GAME_KEYS)
    if blob_exists(rev, 'games/README.md'):
        text = git('show', f'{rev}:games/README.md')
        if '## Keys' in text:
            sec = text.split('## Keys', 1)[1].split('\n### ', 1)[0]
            for l in sec.splitlines():
                if l.startswith('| `'):
                    keys.update(re.findall(r'`([a-z][a-z0-9_]+)\b', l.split('|')[1]))
    if blob_exists(rev, 'games/game.py'):
        src = git('show', f'{rev}:games/game.py')
        keys.update(re.findall(r"""g\.(?:get|values|words|int|pairs)\(\s*['"]([a-z][a-z0-9_]+)['"]""", src))
    return keys


def note_section(text, heading):
    m = re.search(rf'(?ims)^##\s+{re.escape(heading)}\b[^\n]*\n(.*?)(?=^##\s|\Z)', text)
    return m.group(1).strip() if m else ''


def route_problems(text):
    """What scripts/device_smoke.py read_route refuses in a smoke route, and the keys a route needs (ROUTE_NEEDS), as fix messages; [] for a good one"""
    out, seen = [], set()
    for n, line in enumerate(text.splitlines(), 1):
        if not line.strip() or line.startswith('#'): continue
        c = line.split('\t')
        k, v = c[0].strip(), '\t'.join(x.strip() for x in c[1:])
        if k not in ROUTE_KEYS:
            out.append(f'line {n}: unknown key {k!r} (a route has {", ".join(ROUTE_KEYS)}; peanuts-docs/development/development.md, "The regression harness")')
        elif len(c) < 2 or not re.fullmatch(ROUTE_KEYS[k][0], v):
            out.append(f'line {n}: {k} <TAB> {ROUTE_KEYS[k][1]}')
        seen.add(k)
    phone = bool(seen) and all(k.startswith('android_') for k in seen)   # a phone-only route: the Mac skips it, so a phone needs its own save and reach
    need = tuple(f'android_{k}' for k in ROUTE_NEEDS) if phone else ROUTE_NEEDS
    return out + [f'no {k} row ({k} <TAB> {ROUTE_KEYS[k][1]})' for k in need if k not in seen]


def release_games(head):
    """The release's games at <head> (app/gradle.properties nxGames, what kits.py builds kits for)"""
    if not blob_exists(head, 'app/gradle.properties'): return set()
    row = next((l for l in git('show', f'{head}:app/gradle.properties').splitlines() if l.startswith('nxGames=')), '')
    return {g.strip().upper() for g in row[len('nxGames='):].split(',') if g.strip()}


def kit_games(head, index=None):
    """The games with a build kit at <head>: the release's (nxGames), every game whose kit notes have a version (a game a signed index adds has its versions
    there too), and the rows of a signed game index (--kit-index, kits-index-<version>.tsv) when one is given"""
    r = subprocess.run(['git', 'grep', '-l', '-E', '^version\t', head, '--', 'kits/games/'], capture_output=True, text=True)
    noted = {m.group(1).upper() for l in r.stdout.splitlines() if (m := re.search(r'kits/games/([0-9A-Fa-f]{16})\.tsv$', l))}
    return release_games(head) | noted | sibling('game_lane').index_games(index)


RULES = {}


def kit_rules(head):
    """build.gradle's kit rule (kits.rules) as <head> has it: the tree under test, not the checkout this runs from"""
    import pathlib, tempfile
    kits = sibling('kits')
    if head not in RULES:
        if not blob_exists(head, 'app/build.gradle'): raise kits.Problem(f'no app/build.gradle at {head}')
        with tempfile.TemporaryDirectory() as t:
            p = pathlib.Path(t) / 'app/build.gradle'
            p.parent.mkdir(parents=True)
            p.write_bytes(subprocess.run(['git', 'cat-file', 'blob', f'{head}:app/build.gradle'], capture_output=True).stdout)
            RULES[head] = kits.rules(pathlib.Path(t))
    return RULES[head]


def migration(labels, body, fix, warn):
    """A maintainer's migration (the label migration and an "Identical output:" line in the body): the split rule and the kit notes' next version become
    notes. Without the label, nothing changes. (fix, warn, notes)"""
    if MIGRATION_LABEL not in labels: return fix, warn, []
    if not (body and IDENTICAL.search(body)):
        return fix, warn + [('migration', f'labeled {MIGRATION_LABEL}, but the body has no "Identical output: <how the output was compared>" line: the split'
                                          ' rule and the kit notes stay must fix')], []
    keep, notes = [], []
    for k, t in fix:
        if k == 'split': notes.append((k, t))
        elif k == 'profile' and KIT_NEXT in t:
            notes.append(('kit notes', t.split(f': {KIT_NEXT}', 1)[0] + ': no version in a migration; at release, kits.py next writes one combined version per game'))
        else: keep.append((k, t))
    return keep, warn, notes


def pr_number():
    """The pull request's number in a GitHub Actions run of it (GITHUB_REF refs/pull/<n>/merge), else None"""
    import os
    m = re.fullmatch(r'refs/pull/(\d+)/(merge|head)', os.environ.get('GITHUB_REF', ''))
    return m and m.group(1)


def sibling(name):
    """A script beside this one as a module (kits.py, game_lane.py), loaded only when a change needs it"""
    import importlib, os
    here = os.path.dirname(os.path.abspath(__file__))
    if here not in sys.path: sys.path.insert(0, here)
    return importlib.import_module(name)


def kit_notes_findings(mb, head, gid, carried):
    """The game's kit notes (kits/games/<title ID>.tsv) against the merge-base: readable by kits.py, the version rule, and, when the change alters what
    the build kit carries (carried: those paths), one new version on top that names who made it and the pull request. (fix, warn)"""
    import pathlib, tempfile
    kits = sibling('kits')
    notes = f'{kits.GAME_NOTES}/{gid}.tsv'
    fix, warn, what = [], [], f'{", ".join(carried[:3])}{", ..." if len(carried) > 3 else ""} change{"s" if len(carried) == 1 else ""} what its build kit carries'
    add = (f'{notes}: {what}: {KIT_NEXT} (commit the profile change, then python3 scripts/kits.py next --only {gid}, and put the'
           ' sentence in words for players; BUILD-KITS.md, "The versions")')

    def read(rev):
        if not blob_exists(rev, notes): return []
        with tempfile.TemporaryDirectory() as t:
            p = pathlib.Path(t) / f'{gid}.tsv'
            p.write_bytes(subprocess.run(['git', 'cat-file', 'blob', f'{rev}:{notes}'], capture_output=True).stdout)
            return kits.kit_notes(p)
    try:
        now = read(head)
    except kits.Problem as e:
        return [('profile', f'{notes}: {e}')], []
    # the merge-base's version numbers as written, so notes it could not read still count as there
    was = set(re.findall(r'(?m)^version\t(\d+\.\d+\.\d+)', git('show', f'{mb}:{notes}'))) if blob_exists(mb, notes) else set()
    fix += [('profile', f'{notes}: {x}') for x in kits.check_steps(now)] if now else []
    new = [v for v in now if v['version'] not in was]
    if carried and not new: fix.append(('profile', add))
    if len(new) > 1: fix.append(('profile', f'{notes}: {len(new)} new versions ({", ".join(v["version"] for v in new)}): the commits of one pull request are one version'))
    pr = pr_number()
    for v in new:
        if v['digest']: fix.append(('profile', f'{notes}: {v["version"]} has a digest already: kits.py stamp writes it when the kit is published, leave column 5 empty'))
        for kind, text, who, prs in (n for n in v['notes'] if n[0] != 'about'):   # an about row says where it comes from: no author, no pull request
            if not who: fix.append(('profile', f'{notes}: {v["version"]} {kind} "{text[:60]}": name who made it, GitHub logins with commas, in column 3'))
            if pr and pr not in prs.split(','): fix.append(('profile', f'{notes}: {v["version"]} {kind} "{text[:60]}": add this pull request, {pr}, to column 4'))
            elif not pr and not prs: warn.append(('profile', f'{notes}: {v["version"]} {kind}: add the pull request\'s number to column 4 once it is open'))
    return fix, warn


GUESS_KEYS = ('mem_reserve', 'mem_alias', 'mem_stack', 'app_pool')   # scripts/build_ipa_from_nsp.py GUESSED


def guessed_keys(tsv):
    """The memory keys (GUESS_KEYS) whose row a "# guess" comment line stands right over (scripts/build_ipa_from_nsp.py GUESSED: the memory rows of its
    provisional profile). A blank line or a "# ----" section line ends the mark. What it cannot see: a deleted marker over an unchanged row of a new profile"""
    out, mark = [], False
    for l in tsv.splitlines():
        t = l.strip()
        if re.match(r'#\s*guess\b', t): mark = True
        elif not t or t.startswith('# ----'): mark = False
        elif not t.startswith('#'):
            if mark and (k := l.split('\t', 1)[0].strip()) in GUESS_KEYS: out.append(k)
            mark = False
    return out


def stored_rows(rev, gid):
    """{table name: git blob id} of kits/tables/<gid>.tsv at rev (scripts/tables.py), {} without it"""
    r = subprocess.run(['git', 'show', f'{rev}:kits/tables/{gid}.tsv'], capture_output=True, text=True)
    return {c[0]: c[1] for c in (l.split('\t') for l in r.stdout.splitlines()) if len(c) == 3} if r.returncode == 0 else {}


def blob_at(rev, p):
    """git's id of <rev>:<p>, '' when it is not there"""
    info = git('cat-file', '--batch-check', stdin=f'{rev}:{p}\n').split()
    return info[0] if len(info) >= 3 and info[1] == 'blob' else ''


def table_read(rev, gid, name):
    """git's blob id of the large table <rev> reads for a game: its folder's file, else its kits/tables row (games/game.py table_path); '' for neither"""
    return blob_at(rev, f'games/{gid}/{name}') or stored_rows(rev, gid).get(name, '')


def table_changes(mb, head, gid, paths, files):
    """{name: (merge-base's blob, head's blob)} of the game's large tables this change touches (its folder's file or its kits/tables row) and whose bytes
    differ as each tree reads them: a sweep (file to a row of the same blob) and a restore (the inverse) change nothing, a changed or removed row does"""
    if not any(p == f'kits/tables/{gid}.tsv' or ((m := STORED_TABLE.match(p)) and m[1] == gid) for p in list(paths) + list(files)): return {}
    return {n: (was, now) for n in LARGE_TABLES if (was := table_read(mb, gid, n)) != (now := table_read(head, gid, n))}


def game_findings(mb, head, gid, paths, files, release):
    """The profile rules for one game (CONTRIBUTING.md, "The profile rules"): every rule for a new profile (no game.tsv at the merge-base), the rules of the
    files a change touches for one that exists. paths: the changed paths of the pull request; files: parse() of its diff. (fix, warn)"""
    d = f'games/{gid}'
    own = [p for p in paths if p.startswith(d + '/')]
    gone = [p for p in files if p.startswith(d + '/') and p not in own]   # deleted: they change the kit too
    # the large tables by what each tree reads (its folder's file or its kits/tables row): a sweep or a restore is no change, a changed row is one
    tables = table_changes(mb, head, gid, paths, files)
    kit_paths = [p for p in own + gone if not STORED_TABLE.match(p)] + [f'{d}/{n}' for n in tables]
    new = not blob_exists(mb, f'{d}/game.tsv')
    fix, warn = [], []
    show = lambda p: git('show', f'{head}:{p}') if blob_exists(head, p) else ''
    note, tsv = show(f'{d}/README.md'), show(f'{d}/game.tsv')
    rows = [l.split('\t') for l in tsv.splitlines() if l.strip() and not l.lstrip().startswith('#')]
    if new:
        if not gid.upper().startswith('01'):
            fix.append(('profile', f'{d}: {gid} is not a Switch 1 title ID (01...); Peanuts Native supports Switch 1 games only'))
        if tsv:
            fix += [('profile', f'{d}/game.tsv: no {k} row (CONTRIBUTING.md, "The profile")') for k in NEW_GAME_KEYS if not any(c[0].strip() == k for c in rows)]
        if blob_exists(head, f'{d}/shader_map.tsv') and not blob_exists(head, f'{d}/shader_files.tsv'):
            sources = [l.split('\t') for l in show(f'{d}/shader_map.tsv').splitlines() if l and not l.startswith('#')]
            if not sources or any(c[0] != 'package' and not (len(c) > 4 and c[4].startswith('/glslc_capture/')) for c in sources):
                fix.append(('profile', f'{d}: no shader_files.tsv, so a phone\'s Prepare scans every game file: run one full split with'
                                       f' DM_SPLIT_FILES={d}/shader_files.tsv (CONTRIBUTING.md, "Fast Prepare")'))
        if not blob_exists(head, f'{d}/smoke.tsv'):
            fix.append(('profile', f'{d}/smoke.tsv: a new game needs its boot smoke route: save, keys, reach <frame>@<seconds> from your run'
                                   ' (CONTRIBUTING.md, "The smoke route")'))
        others = sorted({PROFILE.match(p).group(1) for p in paths if PROFILE.match(p)} - {gid})
        if others:
            fix.append(('profile', f'{d} is a new game together with {", ".join(others)}: a new game comes alone, one game per pull request'))
    if note:
        missing = [h for h in NOTE_SECTIONS if not note_section(note, h)]
        if missing and new:
            fix.append(('profile', f'{d}/README.md: no {", ".join(missing)} (a new game\'s note has Status, Tested on, Builds and Open, each with what was run)'))
        elif missing and f'{d}/README.md' in own:
            warn.append(('profile', f'{d}/README.md: no {", ".join(missing)} section; a game\'s note has Status, Tested on, Builds and Open'))
    fps = [c[0].strip() for c in rows if FPS_KEYS.match(c[0].strip())] if new else \
          [t.split('\t', 1)[0].strip() for _, t in files.get(f'{d}/game.tsv', ([], [], []))[1] if FPS_KEYS.match(t.strip())]
    if fps and not FRAME_TIMES.search(note):
        fix.append(('profile', f'{d}/README.md: {", ".join(sorted(set(fps)))} in game.tsv but no frame times in the note: measure every cap it offers (median and'
                               ' slowest frame times, game speed) and put them in Status (CONTRIBUTING.md, "Frame rate")'))
    if tsv and (new or f'{d}/game.tsv' in own):
        pkg = next((c[1].strip().lstrip('vV') for c in rows if c[0] == 'package' and len(c) > 1), '')
        vers = [c[1].strip().lstrip('vV') for c in rows if c[0] == 'build' and len(c) > 1]
        top = max(vers, key=lambda x: int(x) if x.isdigit() else -1) if vers else ''
        if vers and pkg and pkg != top:
            fix.append(('profile', f'{d}/game.tsv: package v{pkg} is not the highest build v{top}: split the shader tables from v{top} and set package to it'
                                   ' (check-profiles.sh)'))
        guessed = guessed_keys(tsv)
        if not new:   # an existing profile: only the rows this pull request adds or changes
            added = {t.split('\t', 1)[0].strip() for _, t in files.get(f'{d}/game.tsv', ([], [], []))[1]}
            guessed = [k for k in guessed if k in added]
        if guessed:
            warn.append(('profile', f'{d}/game.tsv: {", ".join(guessed)} still under a "# guess" line (a rule\'s value, not measured): measure it (heap check or'
                                    ' a device run) and drop the marker, or say in the PR why the guess holds'))
    if (new or f'{d}/smoke.tsv' in own) and blob_exists(head, f'{d}/smoke.tsv'):
        fix += [('profile', f'{d}/smoke.tsv: {x}') for x in route_problems(show(f'{d}/smoke.tsv'))]
    for n, (was, now) in sorted(tables.items()):
        if was and not now and not new and stored_rows(mb, gid).get(n):
            fix.append(('profile', f'kits/tables/{gid}.tsv: the row of {n} is gone and {d}/{n} is not there: the table disappears (a conflict resolved'
                                   f' the wrong way?); put the row back, or bring the file into the folder with python3 scripts/tables.py restore {gid}'))
    if gid.upper() in release and not new:   # a new game gets its first version when it joins the release
        kits = sibling('kits')
        try:
            carried = sorted(kits.kit_files(kits.REPO, gid, kit_rules(head), {p[len(d) + 1:]: None for p in kit_paths}))
        except kits.Problem as e:   # build.gradle's kit rule is not where kits.py reads it
            return fix + [('profile', f'{d}: what its build kit carries is not known: {e}')], warn
        if carried or f'{kits.GAME_NOTES}/{gid}.tsv' in paths:
            f2, w2 = kit_notes_findings(mb, head, gid, carried)
            fix += f2; warn += w2
    return fix, warn


def ledger_parts(text):
    """docs_patches.py's ledgers as data: (rest, spans, consts, refs, entries) or None when the file has no OPTION_LEDGER and PATCH_LEDGER it can read.
    rest: the module's other statements by name (None for one that is not a single-name assignment); spans: {name: (first, last line)} of each top-level
    single-name assignment; consts: {name: value node}; refs: {name: set of the top-level names whose statements read it (None: another statement)};
    entries: [(ledger, value node)]"""
    import ast
    try: tree = ast.parse(text)
    except SyntaxError: return None
    named = lambda s: s.targets[0].id if isinstance(s, ast.Assign) and len(s.targets) == 1 and isinstance(s.targets[0], ast.Name) else None
    count = {}
    for s in tree.body:
        if named(s): count[named(s)] = count.get(named(s), 0) + 1
    owner = lambda s: named(s) if named(s) and count[named(s)] == 1 else None   # a name assigned twice is no constant
    spans, consts, refs = {}, {}, {}
    for s in tree.body:
        o = owner(s)
        if o: spans[o] = (s.lineno, s.end_lineno); consts[o] = s.value
        for n in ast.walk(s):
            if isinstance(n, ast.Name) and isinstance(n.ctx, ast.Load): refs.setdefault(n.id, set()).add(o)
    if not all(isinstance(consts.get(k), ast.List) for k in LEDGERS): return None
    entries = [(k, e) for k in LEDGERS for e in consts[k].elts]
    return tree, spans, consts, refs, entries


def ledger_only(names, refs):
    """The constants among names that only the ledgers read, directly or through other such constants"""
    keep = {n for n in names if n not in LEDGERS}
    while True:
        drop = {n for n in keep if not refs.get(n, set()) <= set(LEDGERS) | keep}
        if not drop: return keep
        keep -= drop


def ledger_value(node, consts, seen=()):
    """A ledger entry's value with its constants put in: strings, tuples and dicts (sorted), the + of strings. ValueError for anything else"""
    import ast
    if isinstance(node, ast.Constant): return node.value
    if isinstance(node, ast.Name) and node.id in consts and node.id not in seen: return ledger_value(consts[node.id], consts, seen + (node.id,))
    if isinstance(node, (ast.Tuple, ast.List)): return tuple(ledger_value(e, consts, seen) for e in node.elts)
    if isinstance(node, ast.Dict) and None not in node.keys:
        return tuple(sorted((ledger_value(k, consts, seen), ledger_value(v, consts, seen)) for k, v in zip(node.keys, node.values)))
    if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Add): return ledger_value(node.left, consts, seen) + ledger_value(node.right, consts, seen)
    raise ValueError(ast.dump(node))


def ledger_change_is_profile(mb, head, profiles):
    """Whether the change to packer/docs_patches.py is only its ledgers' entries for these games, the edit a profile that adds or takes out an option row or
    a BINDING entry must make (ledger_errors() fails without it): every line the diff adds or takes out lies in OPTION_LEDGER, PATCH_LEDGER or a constant only
    they read, the rest of the module is the same statement for statement, and every entry added, taken out or changed names one of these games"""
    import ast
    from collections import Counter
    if not profiles or not blob_exists(mb, LEDGER_FILE) or not blob_exists(head, LEDGER_FILE): return False
    sides = [ledger_parts(git('show', f'{rev}:{LEDGER_FILE}')) for rev in (mb, head)]
    if None in sides: return False
    (t0, sp0, c0, r0, e0), (t1, sp1, c1, r1, e1) = sides
    l0, l1 = ledger_only(set(c0), r0), ledger_only(set(c1), r1)
    # a constant is the ledgers' when only they read it on each side that has it, and something reads it on one side (a constant left unread is code)
    strip = {n for n in set(c0) | set(c1) if (n not in c0 or n in l0) and (n not in c1 or n in l1) and (r0.get(n) or r1.get(n))} | set(LEDGERS)
    rest = lambda t: ast.dump(ast.Module(body=[s for s in t.body if not (isinstance(s, ast.Assign) and len(s.targets) == 1
                                                                          and isinstance(s.targets[0], ast.Name) and s.targets[0].id in strip)], type_ignores=[]))
    if rest(t0) != rest(t1): return False
    inside = lambda spans, a, n: all(any(spans[k][0] <= i <= spans[k][1] for k in strip if k in spans) for i in range(a, a + n))
    hunks = re.findall(r'(?m)^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@', git('diff', '-U0', '--no-color', '--no-ext-diff', mb, head, '--', f':(top){LEDGER_FILE}'))
    if not hunks: return False
    for a, b, c, d in hunks:
        if not (inside(sp0, int(a), int(b or 1) if b != '0' else 0) and inside(sp1, int(c), int(d or 1) if d != '0' else 0)): return False
    try:
        was = Counter((k, ledger_value(e, c0)) for k, e in e0)
        now = Counter((k, ledger_value(e, c1)) for k, e in e1)
    except (ValueError, TypeError, RecursionError): return False
    changed = list((was - now) + (now - was))
    games = {g.upper() for g in profiles}
    return bool(changed) and all(isinstance(v, tuple) and v and isinstance(v[0], str) and v[0].upper() in games for _, v in changed)


def engine_paths(paths, files, switches, profiles=(), own=()):
    """The engine files a change touches, deleted ones too: every file that is not a game's own (game_lane.py), not docs and not a test. shader_split.py has its
    own warning, and the switch table and the [auto] rules their own finding when they add a switch. A shared per-game list (game_lane.GAME_LISTS) is the
    games' own when every row the change adds or takes out names only games of this pull request (profiles); own: other files the caller found to be the
    games' own (docs_patches.py when only its ledger entries for these games change, ledger_change_is_profile)"""
    game_lane = sibling('game_lane')
    skip = {p for p in list(paths) + list(files) if SPLIT_READERS.match(p)} | set(own) | ({SWITCHES, AUTO_RULES} if switches else set())
    own_rows = lambda p: p in game_lane.GAME_LISTS and p in files and game_lane.rows_of(set(profiles), [t for _, t in files[p][1]] + files[p][2])
    return [p for p in dict.fromkeys(list(paths) + list(files)) if not game_lane.game_of(p) and not DOC.search(p) and not TESTS.search(p) and p not in skip
            and not own_rows(p)]


def profile_findings(head, paths, files, profiles, mb, index=None):
    """profile checks on touched games/<id>/ files: recommend citations, display versions, keys, tables, notes, and each game's rules (game_findings);
    kit notes changed on their own"""
    fix, warn, missing_notes = [], [], set()
    known = known_game_keys(head) if any(PROFILE_GAME_TSV.match(p) for p in paths) else KNOWN_GAME_KEYS
    release = kit_games(head, index)
    for gid in profiles:
        note_path = f'games/{gid}/README.md'
        if not blob_exists(head, note_path):
            missing_notes.add(gid)
            fix.append(('profile', f'{note_path}: missing game note (Status, Tested on, Builds, Open)'))
    stored = {m[1] for p in files if (m := TABLE_ROWS.match(p))}   # a game whose kits/tables rows change (scripts/tables.py): its large tables
    for gid in sorted(set(profiles) | {PROFILE.match(p).group(1) for p in files if PROFILE.match(p)} | stored):   # a game whose change only deletes files too
        if blob_exists(head, f'games/{gid}/game.tsv'):
            f2, w2 = game_findings(mb, head, gid, paths, files, release)
            fix += f2; warn += w2
    for p in paths:
        m = re.fullmatch(r'kits/games/([0-9A-F]{16})\.tsv', p)
        if m and m.group(1) not in profiles:
            f2, w2 = kit_notes_findings(mb, head, m.group(1), [])
            fix += f2; warn += w2
    for p in paths:
        if PROFILE_NOTE.match(p):
            text = git('show', f'{head}:{p}')
            st, op = note_section(text, 'Status'), note_section(text, 'Open')
            if st and op and NOTE_PLAYS.search(NOTE_NEG_PLAY.sub('', st)) and NOTE_OPEN_DEVICE.search(op):
                fix.append(('profile', f'{p}: Status says the game plays while Open still lists device checks; update Open to match what was run'))
        elif PROFILE_TABLE.match(p):
            raw = subprocess.run(['git', 'cat-file', 'blob', f'{head}:{p}'], capture_output=True).stdout
            if not raw.strip():
                fix.append(('profile', f'{p}: empty (0-byte) table; regenerate it with the tool that writes it'))
            elif not raw.startswith(b'#') and not (p.endswith('/patches.tsv') and PATCHES_FORMAT.match(raw)):
                fix.append(('profile', f'{p}: table has no "#" header line; keep the header written by the tool'))
        elif PROFILE_GAME_TSV.match(p):
            full = git('show', f'{head}:{p}').splitlines()
            for i, l in enumerate(full):
                if l.startswith('recommend\t'):
                    above = full[i - 1] if i else ''
                    j = i - 1
                    while j >= 0 and full[j].startswith('#'): j -= 1
                    block = ' '.join(full[j + 1:i])
                    if not (above.startswith('#') and ('README.md' in block or 'peanuts-docs/reference' in block)):
                        fix.append(('profile', f'{p}:{i + 1}: recommend row without a comment above it citing README.md or peanuts-docs/reference (test_android_recommend)'))
            for n, t in files[p][1]:
                s = t.rstrip('\r')
                if not s.strip() or s.lstrip().startswith('#'): continue
                cols = s.split('\t')
                k = cols[0].strip()
                if k in IOS_ONLY_KEYS:
                    fix.append(('profile', f'{p}:{n}: {k} is iOS/Mac-only and unused on Android; drop it'))
                elif k == 'zip_store' and any('.metallib' in c.lower() for c in cols[1:]):
                    fix.append(('profile', f'{p}:{n}: zip_store lists .metallib (iOS Metal library, unused on Android); drop .metallib'))
                elif k == 'aspect_plan_untested':
                    fix.append(('profile', f'{p}:{n}: aspect_plan_untested is a test result, not a profile key: drop it (a game not in release/aspect-tested.tsv is untested)'))
                elif k not in known:
                    fix.append(('profile', f'{p}:{n}: unknown game.tsv key {k!r} (nothing reads it)'))
                if k == 'build':
                    disp = cols[2].strip() if len(cols) >= 3 else ''
                    if not disp or disp == '?' or '=' in disp:
                        fix.append(('profile', f'{p}:{n}: build row has no display version (fill column 3 with the game\'s display version, e.g. 1.0.0)'))
    return fix, warn, missing_notes


def diff_findings(base, head, index=None):
    fix, warn = [], []
    status = dict(reversed(l.split('\t', 1)) for l in git('diff', '--no-renames', '--name-status', f'{base}...{head}').splitlines())
    size, manifests = 0, {}
    for l in git('diff', '--no-renames', '--numstat', f'{base}...{head}').splitlines():
        a, d, p = l.split('\t', 2)
        if status.get(p) == 'D': continue
        if a == '-' or BINARY.search(p): fix.append(('binary', f'{p}: a binary or built file; the maintainer builds every binary from source'))
        elif not GENERATED_TABLE.match(p): size += int(a) + int(d)
        if p.startswith('third_party/') and (status.get(p) == 'A' or not p.endswith('.cs')):
            if p == THIRD_PARTY_INDEX: warn.append(('vendored', f'{p}: the third_party index changed: its row says the version, the commit and the licence of the folder it names'))
            elif not p.startswith(VENDORED_FOLDERS): fix.append(('binary', f'{p}: nothing under third_party/ but a marked .cs diff (vendored code changes as a version bump)'))
            else:
                why = vendored_mismatch(head, p, manifests)
                if why: fix.append(('binary', why))
    files = parse(git('diff', '-U0', '--no-renames', '--no-color', '--no-ext-diff', f'{base}...{head}'))
    paths = [p for p in files if status.get(p) != 'D']

    mb = git('merge-base', base, head).strip()
    for p in paths:
        big, was = over_cap(head, p), over_cap(mb, p)
        if big: (warn if was else fix).append(('size', f'{p}: {big}' + (', as it was at the merge-base' if was else
                                                                    f': keep a file under about {CAP_BYTES // 10**6} MB and {CAP_ROWS:,} rows')))
        if p.startswith('games/') and any(t.endswith('\r') for _, t in files[p][1]):
            fix.append(('text', f'{p}: CRLF line endings; the profile tools and check-profiles.sh read LF only'))

    forms_changed = FORMS_SCRIPT in paths
    for p in paths:
        if not OWNED.match(p): continue
        if forms_changed and p.startswith('.github/ISSUE_TEMPLATE/') and git('show', f'{head}:{p}').startswith(FORMS_MARK):
            warn.append(('owned', f'{p}: written by {FORMS_SCRIPT}, which this PR changes: the form is its output (python3 {FORMS_SCRIPT} --check)'))
        else: fix.append(('owned', f'{p}: generated or maintainer-owned, leave it to the maintainer\'s tools'))
    if 'README.md' in paths:
        regions = readme_regions(git('show', f'{head}:README.md'))
        for s, c in files['README.md'][0]:
            if any(s <= e and s + max(c, 1) - 1 >= b for b, e in regions):
                fix.append(('owned', f'README.md:{s}: the credits are the maintainer\'s to write')); break
    f2, w2 = games_table_findings(base, head, mb, status)
    fix += f2; warn += w2
    if any(t.startswith('nxGames=') for _, t in files.get('app/gradle.properties', ([], [], []))[1]):
        fix.append(('owned', 'app/gradle.properties: nxGames changed; a game joins the default APK when the maintainer ships it'))

    every = [p for p in paths if EVERY_GAME.match(p) and not TESTS.search(p) and not SPLIT_READERS.match(p)]
    profiles = sorted({PROFILE.match(p).group(1) for p in paths if PROFILE.match(p)})
    pfix, pwarn, missing_notes = profile_findings(head, paths, files, profiles, mb, index)
    fix += pfix; warn += pwarn
    if (readers := [p for p in paths if SPLIT_READERS.match(p)]) and profiles:
        warn.append(('split', f'{", ".join(readers)} with the profile of {", ".join(profiles)}: fine beside it when the new reader runs only on its own file'
                              ' magic; a change to other games\' splits is its own PR first'))
    old = {t.split('\t', 1)[0] for t in files.get('peanuts-docs/reference/env_switches.tsv', ([], [], []))[2]}
    switches = [t.split('\t', 1)[0] for _, t in files.get('peanuts-docs/reference/env_switches.tsv', ([], [], []))[1] if t.split('\t', 1)[0] not in old]
    if AUTO_RULES in paths: switches.append('[auto] rules in ' + AUTO_RULES)
    if switches and profiles:
        fix.append(('split', f'new switch {", ".join(switches)} with the profile of {", ".join(profiles)}: the switch is its own PR (off by default, its docs rows'
                             ' and tests); the profile that sets it stacks on it'))
    own = [LEDGER_FILE] if LEDGER_FILE in files and ledger_change_is_profile(mb, head, profiles) else []
    own += [p for p in files if (m := TABLE_ROWS.match(p)) and m[1] in profiles]   # a game's kits/tables rows are its own (scripts/tables.py restore)
    engine = engine_paths(paths, files, switches, profiles, own)
    if engine and profiles:
        fix.append(('split', f'engine change ({", ".join(engine[:3])}{", ..." if len(engine) > 3 else ""}) with the profile of {", ".join(profiles)}: the engine'
                             ' change goes in its own PR first, off by default or behind a switch, and the profile that takes it stacks on it ("Depends on: #<n>")'))
    if every:
        warn.append(('scope', f'touches every game ({", ".join(every[:5])}{", ..." if len(every) > 5 else ""}): the title and the body say so and list the release'
                              ' games it touches, and it is its own PR'))
    if size > BIG: warn.append(('size', f'about {size} lines changed (shader tables not counted): over about {BIG}, open an issue first or split'))

    for p in paths:
        if DOC.search(p) or BINARY.search(p) or GENERATED_TABLE.match(p) or VENDORED.match(p): continue
        kind = 'test' if TESTS.search(p) else 'code' if CODE.search(p) else 'data'   # a test may quote the character it rejects
        for n, t in files[p][1]:
            bad = [w for ch, w in CHARS.items() if ch in t]
            if bad: (fix if kind == 'code' else warn).append(('text', f'{p}:{n}: {", ".join(bad)} in {kind}: {t.strip()[:120]}'))

    logic = [p for p in paths if p.endswith(('.c', '.h')) and not TESTS.search(p)
             and any(t.strip() and not t.strip().startswith(('//', '/*', '*')) for _, t in files[p][1])]
    if logic and not any(TESTS.search(p) for p in paths):
        warn.append(('test', f'C logic changed ({", ".join(logic[:3])}) and no test touched: new logic needs a new test (engine/host/tests, engine/gfx/tests)'))
    rt_paths = [p for p in paths if RUNTIME.match(p)]
    only_missing_profile_notes = profiles and rt_paths and all(PROFILE.match(p) for p in rt_paths) and all(gid in missing_notes for gid in profiles)
    if rt_paths and not any(NOTES.match(p) for p in paths) and not only_missing_profile_notes:
        warn.append(('docs', 'docs entry missing: the game note (games/<id>/README.md) or a peanuts-docs/reference/*.md entry (Symptom, Cause, Fix, Found on),'
                             ' then packer/docs_symptoms.py'))
    warn += naming_findings(mb, paths, files, status)
    return fix, warn, len(paths)


def over_cap(rev, p):
    """'<n> bytes' or '<n> rows' when <rev>:<p> is over the cap, else ''"""
    obj = f'{rev}:{p}'
    info = git('cat-file', '--batch-check', stdin=f'{obj}\n').split()
    if (len(info) < 3 or info[1] != 'blob') and (m := STORED_TABLE.match(p)):   # a large table <rev> keeps outside the folder: its manifest row (scripts/tables.py)
        row = [l.split('\t') for l in subprocess.run(['git', 'show', f'{rev}:kits/tables/{m[1]}.tsv'], capture_output=True, text=True).stdout.splitlines()
               if l.startswith(m[2] + '\t')]
        if row and len(row[0]) == 3: obj, info = row[0][1], [row[0][1], 'blob', row[0][2]]
    if len(info) < 3 or info[1] != 'blob': return ''   # not at <rev>
    n = int(info[2])
    if n > CAP_BYTES: return f'{n:,} bytes'
    if n > CAP_ROWS:   # 200,000 rows take at least that many bytes
        rows = subprocess.run(['git', 'cat-file', 'blob', obj], capture_output=True).stdout.count(b'\n')
        if rows > CAP_ROWS: return f'{rows:,} rows'
    return ''


NAMING = 'peanuts-docs/development/naming.md'
NAMING_C = re.compile(r'^(engine|app/host|app/src/main/cpp|packer/android)/.*\.[ch]$')
NAMING_SKIP = re.compile(r'^engine/peanuts/rt/(mods|shim)/|(^|/)third_party/')   # lifted and vendored code keeps its upstream names
# a prefix the standard calls historical: (what new code takes, the folders where it is still the prefix of new code)
HISTORICAL = {'dm': ('pn_', ()), 'nx': ('pn_', ('engine/peanuts/import',)), 'mtl': ('gpb_', ())}
# a function definition's first line: m[1] its storage words (static, inline), m[2] the name, m[3] its prefix, m[4] its second word
C_DEF = re.compile(r'^(?!(?:typedef|return|extern|else|case|goto)\b)((?:(?:static|inline)\s+)*)[A-Za-z_][\w \*]*?\b(([a-z][a-z0-9]*)_([a-z0-9]+)\w*)\s*\((?![^{]*\)\s*;)')
GETENV = re.compile(r'\b(?:getenv|secure_getenv|env_int)\(\s*"([A-Z][A-Z0-9_]*)"')
SWITCH_PREFIX = ('DM_', 'DMSH_VK_')
PROJECT_SWITCH = re.compile(r'(DM|DMSH|PN|NX[A-Z]*)_[A-Z0-9_]*$')   # the project's own switch prefixes; other names are the system's
TEST_DIR = re.compile(r'(^|/)tests?/')


def naming_base(mb):
    """At the merge-base: {folder: Counter of file prefixes}, {folder: Counter of shared function prefixes}, {file: function prefixes}, the
    (prefix, word) families of every C function, the names of every C function and code file, and every switch name the table lists or C code reads"""
    from collections import Counter, defaultdict
    fpre, dpre, own, fams, defs = defaultdict(Counter), defaultdict(Counter), defaultdict(set), set(), set()
    for p in git('ls-tree', '-r', '--name-only', mb).splitlines():
        d, b = p.rpartition('/')[::2]
        if b.endswith(('.c', '.h', '.py')): fpre[d][b.split('_', 1)[0] if '_' in b else ''] += 1; defs.add(b)   # a file name the base has is a move
    for l in git_grep('-nE', r'^[A-Za-z_].*\b[a-z][a-z0-9]*_[a-z0-9]+\w*\s*\(', mb, '--', '*.c', '*.h').splitlines():
        path, _, text = l[len(mb) + 1:].split(':', 2)
        if (m := C_DEF.match(text)) and not NAMING_SKIP.search(path):
            fams.add((m[3], m[4])); defs.add(m[2]); own[path].add(m[3])
            if path.endswith('.h') or 'static' not in m[1]: dpre[path.rpartition('/')[0]][m[3]] += 1
    names = {l.split('\t', 1)[0] for l in (git('show', f'{mb}:{SWITCHES}') if blob_exists(mb, SWITCHES) else '').splitlines()}
    names |= set(GETENV.findall(git_grep('-hE', r'getenv|env_int', mb, '--', '*.c', '*.h')))
    return fpre, dpre, own, fams, defs, names


def naming_findings(mb, paths, files, status):
    """warnings, never must fix: a name the PR adds that the naming standard (NAMING) does not take for new code there. Only added files and lines are read,
    so code that is already in the tree never warns"""
    added_c = [p for p in paths if NAMING_C.match(p) and not NAMING_SKIP.search(p)]
    new_py = [p for p in paths if status.get(p) == 'A' and p.endswith('.py') and not VENDORED.match(p)]
    new_java = [p for p in paths if status.get(p) == 'A' and p.startswith('app/') and p.endswith('.java')]
    new_rows = [t.split('\t', 1)[0] for _, t in files.get(SWITCHES, ([], [], []))[1]]
    if not (added_c or new_py or new_java or new_rows): return []
    fpre, dpre, own, fams, defs, names = naming_base(mb)
    warn, funcs = [], {}
    def dominant(counter):   # the prefix at least half of a folder's names share, when the folder has 3 or more
        top = counter.most_common(1)
        return top[0][0] if top and top[0][0] and sum(counter.values()) >= 3 and top[0][1] * 2 >= sum(counter.values()) else None
    def old(prefix, folder):
        return prefix in HISTORICAL and not any(folder == h or folder.startswith(h + '/') for h in HISTORICAL[prefix][1])
    for p in paths:
        d, b = p.rpartition('/')[::2]
        if status.get(p) == 'A' and (p in added_c or p in new_py) and b not in defs:
            pre = b.split('_', 1)[0] if '_' in b else ''
            if p.endswith('.py') and not re.fullmatch(r'[a-z0-9_]+\.py', b):
                warn.append(('naming', f'{p}: a Python file name is snake_case, so it can be imported and tested ({NAMING})'))
            elif TEST_DIR.search(p):   # a tests folder keeps helpers beside its tests; only a test file discover would miss is named
                if p.endswith('.py') and not b.startswith('test_') and re.search(r'\bTestCase\b|^\s*def test_', '\n'.join(t for _, t in files[p][1]), re.M):
                    warn.append(('naming', f'{p}: holds tests, and unittest discover runs only test_*.py: name it test_<area>.py ({NAMING})'))
            elif old(pre, d):
                warn.append(('naming', f'{p}: {pre}_ is a historical prefix, kept where it is; a new file here takes its subsystem\'s prefix ({NAMING})'))
            elif (top := dominant(fpre[d])) and pre not in fpre[d]:
                warn.append(('naming', f'{p}: the files of {d}/ are named {top}_*; a new prefix there is a new subsystem: say so in the PR and add it to {NAMING}'))
        if p in new_java and (not re.search(r'/java/dev/peanuts/', p) or not re.fullmatch(r'[A-Z][A-Za-z0-9]*\.java', b)):
            warn.append(('naming', f'{p}: a new class goes under dev/peanuts/<feature>/ in UpperCamelCase ({NAMING})'))
        if p not in added_c or TESTS.search(p): continue   # a test's stubs and its own environment are not the code's names
        filepre = b.split('_', 1)[0]
        for n, t in files[p][1]:
            for s in GETENV.findall(t):
                if s not in names: new_rows.append(s)
            m = C_DEF.match(t)
            # a static function in a .c file is the file's own; a name the base defines anywhere is moved code, not a new name
            if not m or (p.endswith('.c') and 'static' in m[1]) or m[2] in defs: continue
            name, pre = m[2], m[3]
            if old(pre, d) and (pre, m[4]) not in fams:
                funcs.setdefault((p, pre), [n, [], f'{pre}_ is a historical prefix, kept on the names that have it; a new family takes {HISTORICAL[pre][0]}'
                                                   ' or its subsystem\'s prefix'])[1].append(name)
            elif pre != filepre and pre not in own[p] and pre not in dpre[d] and (top := dominant(dpre[d])):
                funcs.setdefault((p, pre), [n, [], f'a function other files call takes {top}_ in {d}/ (a file\'s own helper is static, a header\'s helper'
                                                   f' takes the header\'s prefix); {pre}_ is new there'])[1].append(name)
    for (p, _), (n, got, why) in funcs.items():   # one warning per file and prefix
        warn.append(('naming', f'{p}:{n}: {", ".join(got[:3])}{f" and {len(got) - 3} more" if len(got) > 3 else ""}: {why} ({NAMING})'))
    for s in dict.fromkeys(new_rows):
        if s in names or s.startswith(SWITCH_PREFIX) or not PROJECT_SWITCH.match(s): continue   # XDG_CACHE_HOME, EXTERNAL_STORAGE: the system's
        if any(n.split('_')[:2] == s.split('_')[:2] for n in names if n.count('_') >= 1 and s.count('_') >= 1): continue   # a member of an existing family (PN_NEXTENDO_*)
        warn.append(('naming', f'new switch {s}: a new switch is DM_<AREA>_<NAME>; the Advanced table, the capture and Readiness read only DM_* ({NAMING})'))
    return warn


def author_findings(base, head):
    """warnings: an address that is not GitHub's noreply one puts a personal e-mail in the public history"""
    bad = {}
    for l in git('log', '--format=%h\t%an <%ae>\t%cn <%ce>', f'{base}..{head}').splitlines():
        h, a, c = l.split('\t')
        for who, v in (('author', a), ('committer', c)):
            if not v.rstrip('>').endswith('@users.noreply.github.com') and not (who == 'committer' and v == WEB_FLOW):
                bad.setdefault(f'{who} {v}', []).append(h)
    return [('author', f'{k} on {len(hs)} commit(s) ({", ".join(hs[:4])}{", ..." if len(hs) > 4 else ""}): use your GitHub noreply address'
                       ' (git config user.email, then git rebase --exec "git commit --amend --no-edit --reset-author")') for k, hs in bad.items()]


def new_publish_lines(out, mb):
    """check-publish.sh's output less the private-data lines their file already had at the merge-base, as CI's
    pr_checks.sh drops them; [] when no finding is left, only the headings"""
    keep = []
    for l in out:
        path, _, rest = l.partition(':'); n, _, text = rest.partition(':')
        if n.isdigit() and text and blob_exists(mb, path) and text in git('show', f'{mb}:{path}'): continue
        keep.append(l)
    return keep if any(not l.endswith(':') for l in keep) else []


def docs_findings(mb, head):
    """the docs style on what <head> adds over the merge-base (scripts/docs_style.py, peanuts-docs/STYLE.md)"""
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import docs_style
    try: return [('docs', f) for f in docs_style.faults(mb, head)]
    except subprocess.CalledProcessError as e: raise RuntimeError(f'docs_style.py: git diff {mb}..{head} failed: {e.stderr.decode(errors="replace").strip()}') from None


def script_findings(base, head, mb):
    """the repository's own gates, run on the checkout when <head> is its HEAD"""
    fix, warn = [], []
    top = git('rev-parse', '--show-toplevel').strip()
    runs = [
        ('publish', 'sh', 'scripts/check-publish.sh', [mb]),
        ('docs', sys.executable, 'packer/docs_patches.py', ['--check']),
    ]
    runs = [r for r in runs if blob_exists(head, r[2])]
    if not runs: return fix, warn
    checked_out = git('rev-parse', head).strip() == git('rev-parse', 'HEAD').strip()
    if not checked_out:
        warn.append(('publish', f'not run: {", ".join(r[2] for r in runs)} (check out {head} and run this again)')); return fix, warn
    skipped_sh = []
    for kind, runner, s, a in runs:
        if runner == 'sh' and not shutil.which('sh'):
            skipped_sh.append(s); continue
        r = subprocess.run([runner, s, *a], cwd=top, capture_output=True, text=True, encoding='utf-8', errors='replace')
        out = (r.stdout + r.stderr).strip().splitlines()
        if r.returncode and kind == 'publish': out = new_publish_lines(out, mb)
        if r.returncode and (kind != 'publish' or out):   # a gate that fails without a word still fails
            fix.append((kind, f'{s} {" ".join(a)} failed:\n' + '\n'.join('        ' + l[:200] for l in out[-12:])))
    if skipped_sh:
        warn.append(('publish', f'not run (no sh): {", ".join(skipped_sh)}'))
    return fix, warn


# The modular guardrails (peanuts-docs/project/ARCHITECTURE.md, "Guardrails"): warnings for one release, then must-fix
CHAIN_FALLBACK = re.compile(r'^packer/(dmsh_[^/]+(/.*)?|vk_android_(build|spv|delta|spvn)\.py|vk_android_spv_native/spvn\.c)$'
                            r'|^engine/gfx/nvn/dmsh_abi(_vk)?\.h$|^third_party/ryujinx/src/Ryujinx\.Graphics\.Shader/')
CHAIN_LISTS = (('packer/dmsh_chain.py', 'FILES'), ('packer/vk_android_build.py', 'VK_FILES'))
# the translator's vendored source, the three projects it is compiled from (packer/xlate_tree.py DIRS): the file lists name only
# Ryujinx.Graphics.Shader, so an edit of Spv.Generator or Ryujinx.Common was not counted as a chain change (#2029). CONTRIBUTING.md asks a change
# under third_party/ryujinx for the shader impact report, and vk_impact.py's CHAIN already counts it
CHAIN_TRANSLATOR = 'third_party/ryujinx/src/'
REWRITER_LIST = ('scripts/pack_android.py', 'REWRITER')
SHARED_RUNTIME = re.compile(r'^engine/(host|gfx/vk_android|gfx/nvn)/')
TESTED_LINE = re.compile(r'(?im)^\W*(tested on|regress(ion)?( check| run)?)\b')
IMPACT_TABLE = re.compile(r'(?ism)\bimpact\b.*^\s*\|.*\|')
REWRITE_CHANGES = re.compile(r'(?im)^\W*rewrite output\W*\s*(changes|changed|differs)\b')   # "Rewrite output: changes (...)": every pack rewrites its code once
NOT_SWITCHES_RE = re.compile(r'NOT_SWITCHES\s*=\s*\{([^}]*)\}')


def listed_files(rev, path, name, base_dir):
    """Paths named by a Python list constant (and its += lines) in <rev>:<path>, resolved from base_dir; entries ending in / are prefixes"""
    if not blob_exists(rev, path): return None
    out = []
    for l in git('show', f'{rev}:{path}').splitlines():
        if l.lstrip().startswith('#'): continue
        if re.match(rf'\s*{name}\s*(\+?=)', l) or (out and l.startswith(' ' * 4) and "'" in l and not l.strip().startswith('#')):
            for q in re.findall(r"'([^']+)'", l.split('#', 1)[0]):
                if '/' in q or q.endswith(('.py', '.h', '.c', '.cs')):
                    out.append(os.path.normpath(os.path.join(base_dir, q)).replace(os.sep, '/') + ('/' if q.endswith('/') else ''))
        elif out and not l.startswith((' ', name)): break
    return out


def in_list(p, entries):
    return any(p == e or (e.endswith('/') and p.startswith(e)) for e in entries)


def switch_keys(rev):
    """game.tsv keys that docs_patches.py must classify: the ones game.py header() reads with a default, less NOT_SWITCHES"""
    if not blob_exists(rev, 'games/game.py'): return set()
    src = git('show', f'{rev}:games/game.py')
    src = src[src.find('def header('):]
    src = re.split(r'\n(?=\S)', src)[0]
    keys = set(re.findall(r'g\.(?:get|words)\(\s*[\'"](\w+)[\'"]\s*,\s*[\'"][^\'"]*[\'"]\s*\)', src))
    if blob_exists(rev, 'packer/docs_patches.py'):
        m = NOT_SWITCHES_RE.search(git('show', f'{rev}:packer/docs_patches.py'))
        if m: keys -= set(re.findall(r"'(\w+)'", m.group(1)))
    return keys


def ledger_keys(rev):
    if not blob_exists(rev, 'packer/docs_patches.py'): return set()
    text = git('show', f'{rev}:packer/docs_patches.py')
    i = text.find('SWITCH_BINDING')
    return set(re.findall(r"^\s*\(\s*'(\w+)'\s*,", text[i:], re.M)) if i >= 0 else set()


def code_form(text):
    """The Python AST of a file without its docstrings, or None when it does not parse: equal forms mean an edit of comments or docstrings only"""
    import ast
    try: tree = ast.parse(text)
    except (SyntaxError, ValueError, RecursionError): return None
    for n in ast.walk(tree):
        body = getattr(n, 'body', None)
        if isinstance(body, list) and body and isinstance(body[0], ast.Expr) and isinstance(getattr(body[0], 'value', None), ast.Constant) \
                and isinstance(body[0].value.value, str):
            n.body = body[1:] or [ast.Pass()]
    return ast.dump(tree)


def chain_test(rev):
    """The chain guardrail's test of a path: named by a file list of CHAIN_LISTS at <rev>, or CHAIN_FALLBACK when <rev> has none; with either, the
    translator's vendored source (CHAIN_TRANSLATOR)"""
    entries = []
    for path, name in CHAIN_LISTS:
        got = listed_files(rev, path, name, os.path.dirname(os.path.dirname(path)))
        if got: entries += got
    named = (lambda p: in_list(p, entries)) if entries else (lambda p: bool(CHAIN_FALLBACK.match(p)))
    return lambda p: p.startswith(CHAIN_TRANSLATOR) or named(p)


def guard_findings(base, head, body=None):
    """Warnings for the modular contract: game IDs added to shared code, switch keys without a user or a ledger row, shared runtime
    changes that need the maintainer's multi-game check, shader chain changes without a per-game impact table"""
    warn = []
    status = dict(reversed(l.split('\t', 1)) for l in git('diff', '--no-renames', '--name-status', f'{base}...{head}').splitlines())
    files = parse(git('diff', '-U0', '--no-renames', '--no-color', '--no-ext-diff', f'{base}...{head}'))
    paths = [p for p in files if status.get(p) != 'D']
    mb = git('merge-base', base, head).strip()
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import check_game_ids as ids
    shared = [p for p in paths if ids.is_shared(p)]
    if shared:
        builds = {}
        for l in git_grep('-I', '-e', '^build', head, '--', ':(top)games/*/game.tsv').splitlines():
            m = re.match(r'[^:]+:games/([0-9A-Fa-f]{16})/game\.tsv:(.*)$', l)
            if m:
                for b in ids.BUILD_ROW.findall(m.group(2)): builds[b] = m.group(1).upper()
        keep, src = set(), mb if blob_exists(mb, ids.ALLOWLIST) else head   # the merge-base's list: a pull request cannot allow itself
        if blob_exists(src, ids.ALLOWLIST):
            for l in git('show', f'{src}:{ids.ALLOWLIST}').splitlines():
                if l.strip() and not l.startswith('#'): keep.add(tuple(l.split('\t')[:2]))
        for p in shared:
            for _, n, ident, kind, code in ids.ids_in(p, files[p][1], builds):
                if (p, ident) not in keep:
                    warn.append(('gameid', f'{p}:{n}: {kind} {ident} in shared code: put it in the game\'s profile as a key or row instead;'
                                           f' shared code never names a game ({ids.ALLOWLIST} lists the ones still to move): {code[:80]}'))
    new_keys = sorted(known_game_keys(head) - known_game_keys(mb))
    if new_keys:
        users = {k: False for k in new_keys}
        for l in git_grep('-I', '-h', '-o', '-E', '^[a-z][a-z0-9_]*', head, '--', ':(top)games/*/game.tsv').splitlines():
            if l in users: users[l] = True
        need_row, rows = switch_keys(head), ledger_keys(head)
        for k in new_keys:
            if not users[k]:
                warn.append(('key', f'new key {k}: no profile sets it; a key lands with the first profile that uses it'))
            if k in need_row and k not in rows:
                warn.append(('key', f'new key {k}: no ledger row in packer/docs_patches.py SWITCH_BINDING (what, now, goal, purpose, why);'
                                    ' goal host needs the condition that removes it and the owner\'s OK, goal game needs the game to boot'
                                    ' without it; or ask for a core fix with the "Core fix request" issue form'))
    rewriter = listed_files(head, REWRITER_LIST[0], REWRITER_LIST[1], 'packer') or []
    is_chain = chain_test(head)
    profiles = any(PROFILE.match(p) for p in paths)   # with a profile the split rule already sends the PR back
    def real_change(p):
        return any(t.strip() and not t.strip().startswith(('//', '/*', '*', '#')) for _, t in files[p][1]) or bool(files[p][2])
    runtime = [p for p in paths if (SHARED_RUNTIME.match(p) or is_chain(p) or in_list(p, rewriter)) and not TESTS.search(p) and real_change(p)]
    if runtime and not profiles and not (body and TESTED_LINE.search(body)):
        warn.append(('regress', f'shared runtime change ({", ".join(runtime[:3])}{", ..." if len(runtime) > 3 else ""}): list in the PR body the'
                                ' games you ran it on and what you saw ("Tested on: ..."); the maintainer adds the multi-game check (the standard'
                                ' set) before it lands. A fix made for one game ships on for every game; if it cannot, it needs a ledger row'
                                ' with the condition that removes it and the owner\'s OK, or it does not land'))
    equiv_added = [p for p in paths if p.startswith('packer/rewriter_equiv/') and status.get(p) == 'A']
    kept_equiv = []
    def equiv_kept():   # the copies' names at the head
        if not kept_equiv: kept_equiv.append([os.path.basename(e) for e in (git('ls-tree', '--name-only', head, 'packer/rewriter_equiv/') or '').split()])
        return kept_equiv[0]
    says_changes = bool(body and REWRITE_CHANGES.search(body))
    for p in paths:
        if not in_list(p, rewriter) or not p.endswith('.py') or not blob_exists(mb, p): continue
        old, new = code_form(git('show', f'{mb}:{p}')), code_form(git('show', f'{head}:{p}'))
        old_bytes = git('show', f'{mb}:{p}')
        copied = any(re.fullmatch(re.escape(os.path.basename(p)) + r'\.[0-9a-f]{12}', os.path.basename(e)) and git('show', f'{head}:{e}') == old_bytes
                     for e in equiv_added)   # the copy must hold the merge-base bytes, named <file>.<12 hex>
        name = os.path.basename(p)
        if copied and says_changes:
            warn.append(('rewriter', f'{p}: the body says the rewrite output changes, yet the merge-base file joins packer/rewriter_equiv: a pack made'
                                     ' with it would count as current with the other output; drop the copy or the "Rewrite output: changes" line'))
        elif copied: continue
        elif old is not None and old == new:
            warn.append(('rewriter', f'{p}: only comments, docstrings or formatting changed, yet the rewrite key hashes its bytes, so every pack rewrites'
                                     f' again: add the old bytes as packer/rewriter_equiv/{name}.<12 hex of the commit they come from> in this'
                                     ' PR after checking that the rewrite output stays the same, or leave the edit for the next real change to this file'))
        elif not says_changes:
            warn.append(('rewriter', f'{p}: a rewriter file changed, so every pack\'s code key moves. If the rewrite output changes, say so in the body'
                                     ' ("Rewrite output: changes (<what>)"; every pack rewrites its code once). If it stays the same, add the merge-base'
                                     f' bytes as packer/rewriter_equiv/{name}.<12 hex of the commit they come from> (packer/tests/test_rewriter_equiv.py'
                                     ' rewrites its synthetic modules with both and fails when they differ) and name in the body the game modules you'
                                     ' compared byte for byte'))
        else:   # the output changes: a copy of the file from before stays an equivalent, so packs made with it count as current and never get the change
            stale = [e for e in equiv_kept() if re.fullmatch(re.escape(name) + r'\.[0-9a-f]{12}', e)]
            if stale:
                warn.append(('rewriter', f'{p}: the body says the rewrite output changes, yet {", ".join(stale[:3])}{", ..." if len(stale) > 3 else ""} stays in'
                                         ' packer/rewriter_equiv: a pack made with that file counts as current and never gets the change; delete the'
                                         ' copies (with a sdk_patches.tsv companion of the same commit) in this PR (packer/tests/test_rewriter_equiv.py'
                                         ' Proof fails on one once its synthetic modules cover the change)'))
    # sdk_patches.tsv.<commit> is the data companion of sdk_patches.py.<commit> (pack_android.py sdk_legacy): one copy, added and deleted together. A code copy
    # left without it would count as a plain equivalent, with every SDK row; a companion alone is read by nothing
    touched = {p for p, st in status.items() if p.startswith('packer/rewriter_equiv/') and st in ('A', 'D')}
    if touched:
        kept = set(git('ls-tree', '--name-only', head, 'packer/rewriter_equiv/').split())
        for p in sorted(touched):
            d, _, c = p.rpartition('.')
            if d.endswith('/sdk_patches.tsv'): other = d[:-len('tsv')] + 'py.' + c
            elif d.endswith('/sdk_patches.py'): other = d[:-len('py')] + 'tsv.' + c
            else: continue
            if other in kept and p not in kept or p in kept and other not in kept and '/sdk_patches.tsv.' in p:   # a half deleted, or a companion alone
                warn.append(('rewriter', f'{p}: {os.path.basename(other)} is its other half (the SDK rows of the time they were in sdk_patches.py, and the'
                                         ' tool sets their keys were made with): add or delete the two together (packer/tests/test_rewriter_equiv.py, Companion)'))
    chain = [p for p in paths if is_chain(p)]
    if chain and not (body and IMPACT_TABLE.search(body)):
        warn.append(('chain', f'shader chain change ({", ".join(chain[:3])}): the PR body needs a per-game impact table (which games\''
                              ' shader entries change and how many: scripts/vk_impact.py counts them in each game you have, then'
                              ' pr_ready.py --impact --vk-work <its --work folder> prints the table to paste; the impact analysis names the command)'))
    return warn


def impact_lines(base, head, vk_work=None):
    """The non-blocking impact analysis (scripts/pr_impact.py), imported on use: it reads this module's git helpers and path rules as pr_ready"""
    sys.modules.setdefault('pr_ready', sys.modules[__name__])
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    import pr_impact
    return pr_impact.impact_lines(base, head, vk_work)


SWITCH_TABLE = 'peanuts-docs/reference/env_switches.tsv'


def switch_rows(text):
    """{name: {column: value}} of peanuts-docs/reference/env_switches.tsv, its columns found by the header's names (name class meaning epoch old_default retire_by); a row that is no
    default gate ends after its meaning"""
    lines = text.split('\n')
    head = lines[0].split('\t') if lines else []
    if 'name' not in head: return {}
    rows = {}
    for l in lines[1:]:
        f = l.split('\t')
        if f[0].strip(): rows[f[0].strip()] = {c: (f[i].strip() if i < len(f) else '') for i, c in enumerate(head)}
    return rows


def default_gate_findings(base, head):
    """Warnings for the default gates (peanuts-docs/development/development.md, "Default gates"): a switch whose meaning or default text changes and that has no epoch, and a changed
    game.tsv without a baseline row while the newest epoch (packer/env_switches.py window) is above 0"""
    warn = []
    status = dict(reversed(l.split('\t', 1)) for l in git('diff', '--no-renames', '--name-status', f'{base}...{head}').splitlines())
    paths = [p for p, st in status.items() if st != 'D']
    mb = git('merge-base', base, head).strip()
    if SWITCH_TABLE in paths and blob_exists(mb, SWITCH_TABLE):
        old, new = switch_rows(git('show', f'{mb}:{SWITCH_TABLE}')), switch_rows(git('show', f'{head}:{SWITCH_TABLE}'))
        for n, r in new.items():
            o = old.get(n)
            if not o or r.get('class') != 'switch' or r.get('epoch') or o.get('epoch'): continue   # a new row, or a default gate (one retiring among them)
            texts = (o.get('meaning', ''), r.get('meaning', ''), o.get('old_default', ''), r.get('old_default', ''))
            if (texts[0] != texts[1] or texts[2] != texts[3]) and 'default' in ' '.join(texts).lower():
                warn.append(('gate', f'{SWITCH_TABLE}: {n}: its meaning or default changes and it has no epoch: a default gate, or a proven core fix? Name the'
                                     ' games and the A/B runs in the PR (peanuts-docs/development/development.md, "Default gates")'))
    profiles = [p for p in paths if PROFILE_GAME_TSV.match(p)]
    if profiles:
        sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'packer'))
        import env_switches
        newest = env_switches.window(git('rev-parse', '--show-toplevel').strip())[1]   # the checkout's tables, as env_switches.py --epoch reads them
        if newest > 0:
            for p in profiles:
                if not re.search(r'(?m)^baseline\t', git('show', f'{head}:{p}')):
                    warn.append(('gate', f'{p}: no baseline row while the newest default-gate epoch is {newest}: the game keeps every old default (the gate lag,'
                                         f' target 0); check it with the new defaults and add "baseline<TAB>{newest}"'))
    return warn


ATTACHMENT = re.compile(r'https://github\.com/(?:user-attachments/files|[\w.-]+/[\w.-]+/files)/\d+/[^\s)<>"\']+')
TURNIP_R3 = re.compile(r'(?i)turnip[\s_v-]*27\.0\.0[\s_-]*r3\b')
DRIVER_KINDS = {8: 'system', 18: 'Turnip'}   # VkDriverId of the log's driver line: Qualcomm's own, Mesa Turnip (PurpleVK and Gen8 builds too)
PLAY_MIN = 10
FETCH_CAP = 512 << 20


def log_digest():
    import importlib.util
    spec = importlib.util.spec_from_file_location('log_digest', os.path.join(os.path.dirname(os.path.abspath(__file__)), '../packer/log_digest.py'))
    m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
    return m


def log_items(path):
    """(name, opener) of every file a --logs argument names: a file, the files of a folder, the members of a zip and of a zip in it (read in place),
    each opener used before the next item is asked for"""
    import io, zipfile
    def members(src, label, depth):
        with zipfile.ZipFile(src) as z:
            for i in (i for i in z.infolist() if not i.is_dir()):
                name = f'{label}:{i.filename}'
                if i.filename.lower().endswith('.zip') and depth < 2: yield from members(io.BytesIO(z.read(i)), name, depth + 1)
                else: yield name, lambda i=i: io.TextIOWrapper(z.open(i), encoding='utf-8', errors='replace', newline='')
    for p in sorted(os.path.join(d, f) for d, _, fs in os.walk(path) for f in fs) if os.path.isdir(path) else [path]:
        if zipfile.is_zipfile(p): yield from members(p, os.path.basename(p), 1)
        else: yield os.path.basename(p), (lambda p=p: open(p, encoding='utf-8', errors='replace', newline=''))


def run_of(ld, opener):
    """A run log's facts through packer/log_digest.py (None: not a game log): title ID, driver, host commit, game build, minutes in the frame loop"""
    dg, first, last = ld.Digest(ld.load_rules(), [], 0), None, None
    with opener() as f:
        for line in f:
            dg.feed(line)
            if line.startswith('[dm] [longframe] frame '):
                m = ld.LONG_RX.match(line)
                if m: last = float(m.group(2)); first = last if first is None else first
    h, env = dg.hdr, dg.env
    if 'host_build' not in h and 'vk_driver' not in h: return None
    vk = h.get('vk_driver', '')
    did = ld.DRIVER_ID_RX.search(vk) or ld.DRIVER_ID_RX.search(h.get('readiness', ''))   # Qualcomm's driver line breaks before its driver ID
    did = int(did.group(1)) if did else 8 if 'Qualcomm' in vk else 18 if re.search(r'(?i)turnip|mesa', vk) else -1
    custom = os.path.basename(env.get('DM_VK_DRIVER', '').rstrip('/'))
    custom = '' if custom == 'system' else custom
    kind = DRIVER_KINDS.get(did, 'other')
    if kind == 'system' and custom: kind = 'other'   # a custom build of Qualcomm's driver is not the system one
    gid = re.search(r'\b(01[0-9A-F]{14})\b', h.get('host_build', '') + ' ' + h.get('game', ''))
    commit = re.match(r'commit (\w+)', h.get('host_build', '')) or re.match(r'(\w+)$', env.get('DM_BUILD_COMMIT', ''))
    # the frame loop's seconds: the longframe clock's span, or the timing windows' median frame times (300 frames each), whichever is longer
    secs = max(last - first if first is not None else 0, sum(dg.perf.p50) * 300 / 1000)
    return {'gid': gid and gid.group(1), 'kind': kind, 'driver': custom or h.get('gpu_driver_picked') or (h.get('vk_driver') or '?').split(' (')[0],
            'r3': any(TURNIP_R3.search(t or '') for t in (custom, h.get('gpu_driver_picked'), h.get('readiness'), h.get('vk_driver'))),
            'commit': commit and commit.group(1), 'build_id': env.get('PN_BUILD_ID', ''), 'minutes': secs / 60}


def fetch(urls, folder):
    """The body's attachment links, downloaded into folder (only with --fetch): their paths"""
    import urllib.request
    out = []
    for i, u in enumerate(dict.fromkeys(urls)):
        p = os.path.join(folder, f'{i}-' + re.sub(r'[^\w.-]', '_', u.rsplit('/', 1)[-1]))
        try:
            with urllib.request.urlopen(u, timeout=60) as r, open(p, 'wb') as f: f.write(r.read(FETCH_CAP))
        except OSError as e: raise RuntimeError(f'cannot fetch {u}: {e}') from None
        out.append(p)
    return out


def run_findings(base, head, mb, logs, body=None, fetched=()):
    """--logs (and --fetch): the device runs of the logs given, against the PR (fix, warn, the runs' lines)"""
    import zipfile
    ld, fix, warn, lines, runs, keys = log_digest(), [], [], [], [], 0
    for src in list(logs) + list(fetched):
        try:
            for name, opener in log_items(src):
                if '.keys' in name.lower(): keys += 1; continue
                r = run_of(ld, opener)
                if r: r['name'] = name; runs.append(r)
        except (OSError, zipfile.BadZipFile) as e: raise RuntimeError(f'cannot read --logs {src}: {e}') from None
    if body and not fetched and ATTACHMENT.search(body):
        warn.append(('run', f'{len(set(ATTACHMENT.findall(body)))} attachment(s) linked in the body were not read: --fetch downloads them'))
    paths = git('diff', '--no-renames', '--name-only', f'{base}...{head}').splitlines()
    gids = sorted({m.group(1) for p in paths if (m := PROFILE.match(p))})
    new = [g for g in gids if not blob_exists(mb, f'games/{g}/game.tsv') and blob_exists(head, f'games/{g}/game.tsv')]
    head_sha = git('rev-parse', head).strip()
    for r in runs:
        lines.append(f"{r['name']}: {r['gid'] or 'no title ID'}, {r['driver']} ({r['kind']}), commit {r['commit'] or '?'}, "
                     f"{r['minutes']:.1f} min in the frame loop")
        if r['r3']: fix.append(('run', f"{r['name']}: Turnip 27.0.0-R3 ({r['driver']}); run on another Turnip build, never R3"))
        c = r['commit']
        if not c or c == 'unknown':
            warn.append(('run', f"{r['name']}: the log does not say which commit it was built from (attach the whole log, Settings > Help > Share log)"))
        elif subprocess.run(['git', 'rev-parse', '-q', '--verify', f'{c}^{{commit}}'], capture_output=True).returncode:
            warn.append(('run', f"{r['name']}: built from {c}, not a commit of this checkout: rerun on the PR head"))
        else:
            changed = [p for p in git('diff', '--name-only', c, head_sha).splitlines() if not DOC.search(p)]
            if changed:
                warn.append(('run', f"{r['name']}: built from {c[:12]}, {len(changed)} files (docs not counted) differ at the head: the run was on an"
                                    " older build, rerun on the head"))
        g = r['gid']
        if g and r['build_id'] and blob_exists(head, f'games/{g}/game.tsv'):
            mains = re.findall(r'\bmain=([0-9A-Fa-f]{16,})', git('show', f'{head}:games/{g}/game.tsv'))
            if mains and not any(r['build_id'].lower().startswith(m.lower()) for m in mains):
                warn.append(('run', f"{r['name']}: the game build {r['build_id'][:16]} is not a build row of games/{g}/game.tsv"))
    for g in new:
        mine = [r for r in runs if r['gid'] == g]
        if not mine:
            fix.append(('run', f'{g}: a new game, and no run log of it among the logs given: attach the log of each run (Settings > Help > Share log)')); continue
        kinds = {r['kind'] for r in mine}
        # the evidence tiers (CONTRIBUTING.md, Device evidence): Tier A lands with any named phone's log; Tier B (the release list) needs PLAY_MIN minutes on a
        # named Turnip build that is not 27.0.0-R3 (an R3 run is a must-fix above); the Qualcomm system driver is a bonus, so its absence is never flagged
        turnip = [r['minutes'] for r in mine if r['kind'] == 'Turnip' and not r['r3']]
        if not turnip:
            warn.append(('run', f'{g}: no run on a Turnip build (not 27.0.0-R3): fine for Tier A (lands source only); Tier B, the release list, needs one'))
        elif max(turnip) < PLAY_MIN:
            warn.append(('run', f'{g}: the longest Turnip run is {max(turnip):.1f} min in the frame loop; Tier B, the release list, needs {PLAY_MIN} minutes of play'))
        if keys < len(kinds):
            warn.append(('run', f'{g}: {keys} .keys file(s) for runs on {len(kinds)} driver(s): attach each driver\'s vk_pipelines.keys'))
    return fix, warn, lines


def report(base, head, mb, nfiles, fix, warn, impact, notes=(), runs=()):
    lines = [f'pr_ready: {head} against {base} (merge-base {mb[:8]}, {git("rev-list", "--count", f"{base}..{head}").strip()} commits, {nfiles} files)']
    for title, fs in ((f'must fix ({len(fix)}):', fix), (f'warnings ({len(warn)}):', warn)):
        if fs: lines.append(title); lines += [f'  {k}: {t}' for k, t in fs]
    if notes:
        lines.append(f'migration notes ({len(notes)}): a maintainer\'s migration (label {MIGRATION_LABEL}, "Identical output:" in the body), not must fix:')
        lines += [f'  {k}: {t}' for k, t in notes]
    if runs:
        lines.append(f'runs ({len(runs)}, from the logs given):'); lines += ['  ' + l for l in runs]
    if not fix: lines.append('nothing to fix that a script can see')
    if impact:
        lines.append('impact analysis (non-blocking):')
        lines += ['  ' + l for l in impact]
    lines.append('not checked by a script (say each in the PR):')
    lines += ['  - ' + r for r in REMINDERS]
    return '\n'.join(lines)


def main(argv):
    ap = argparse.ArgumentParser(prog='pr_ready.py', description='the mechanical rules a pull request is sent back for')
    ap.add_argument('--base', help='the branch the PR targets (default: upstream/dev, else origin/dev, else dev)')
    ap.add_argument('--body', '--body-file', dest='body', help='PR description file (or - for stdin), checked for "Depends on: #<n>" when the branch is'
                    ' stacked, and for "Identical output:" in a migration')
    ap.add_argument('--labels', default='', help='the PR\'s labels, comma-separated (the Game rules check passes them): migration, set by a maintainer,'
                    ' with "Identical output:" in the body makes the split rule and the kit notes\' next version notes')
    ap.add_argument('--kit-index', help='a signed game index (kits-index-<version>.tsv): the games its rows add count as kit games')
    ap.add_argument('--impact', action='store_true', help='run only the non-blocking impact analysis for shared-code changes (always exits 0)')
    ap.add_argument('--vk-work', help='the --work folder of scripts/vk_impact.py: its translator entries go into the impact analysis')
    ap.add_argument('--logs', action='append', default=[], help='a device run\'s log or vk_pipelines.keys, or a folder or zip of them (repeat it for'
                    ' more): checked against the PR')
    ap.add_argument('--fetch', action='store_true', help='download the attachments the --body links to and check them as --logs')
    ap.add_argument('head', nargs='?', default='HEAD')
    try: args = ap.parse_args(argv[1:])
    except SystemExit as e: return 2 if e.code else 0
    head = args.head
    sys.stdout.reconfigure(encoding='utf-8', errors='replace')   # the findings quote the characters they flag
    try:
        base = args.base or default_base()
        if args.impact:
            impact = impact_lines(base, head, args.vk_work)
            if impact:
                print('impact analysis (non-blocking):')
                for l in impact: print('  ' + l)
            else:
                print(f'impact analysis: no shared code touched ({head} against {base})')
            return 0
        body = None
        if args.body is not None:
            if args.body == '-': body = sys.stdin.read()
            else:
                try:
                    with open(args.body, encoding='utf-8', errors='replace') as f: body = f.read()
                except OSError as e: raise RuntimeError(f'cannot read --body {args.body}: {e}') from None
        index = None
        if args.kit_index:
            try:
                with open(args.kit_index, encoding='utf-8') as f: index = f.read()
            except OSError as e: raise RuntimeError(f'cannot read --kit-index {args.kit_index}: {e}') from None
        fix, w1, mb = base_findings(base, head, body)
        f2, warn, nfiles = diff_findings(base, head, index)
        w3 = author_findings(base, head)
        f4, w4 = script_findings(base, head, mb)
        f6 = docs_findings(mb, head)
        impact = impact_lines(base, head, args.vk_work)
        w5 = guard_findings(base, head, body) + default_gate_findings(base, head)
        fix += f2 + f4 + f6; warn = w1 + warn + w3 + w4 + w5
        fix, warn, notes = migration({l.strip() for l in args.labels.split(',') if l.strip()}, body, fix, warn)
        runs = []
        if args.fetch and body is None: raise RuntimeError('--fetch reads the attachments the --body links to: name the body file')
        if args.logs or args.fetch:
            import tempfile
            with tempfile.TemporaryDirectory() as tmp:
                got = fetch(ATTACHMENT.findall(body or ''), tmp) if args.fetch else []
                f6, w6, runs = run_findings(base, head, mb, args.logs, body, got)
            fix += f6; warn += w6
    except RuntimeError as e:
        print(f'pr_ready: {e}', file=sys.stderr); return 2
    print(report(base, head, mb, nfiles, fix, warn, impact, notes, runs))
    return 1 if fix else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
