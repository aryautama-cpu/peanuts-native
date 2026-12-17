"""Mod kits (peanuts-docs/development/BUILD-KITS.md, "Mod kits"): the versioned conversion of a whole mod. kits.py mods (the same recipe makes the same bytes, a kit holds no code, a
published version never changes), ModKits on the JVM (the list, a kit's bytes, levels, the key), PortInstall on the JVM (an installed mod changed to another
version and back, stopped at every step). Skipped parts need a JDK."""
import importlib.util
import io
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
APP = REPO / 'app'
JAVA = APP / 'src/main/java/dev/peanuts'
TEST = APP / 'src/jvmtest/java/dev/peanuts'
sys.path.insert(0, str(REPO / 'scripts'))
sys.path.insert(0, str(REPO / 'tests'))
import kits  # noqa: E402
from test_mod_importer import msbt, sarc  # noqa: E402

TITLE, PORT = '0100152000022000', 'ctgpdx'

STUBS = {
    'android/content/Context.java': '''package android.content;
import java.io.*;
public class Context {
    public File files, assets;
    public File getFilesDir() { return files; }
    public File getCacheDir() { return files; }
    public Context getAssets() { return this; }
    public Context getApplicationContext() { return this; }
    public InputStream open(String path) throws IOException { return new FileInputStream(new File(assets, path)); }
}''',
    'dev/peanuts/app/BuildConfig.java': '''package dev.peanuts.app;
public final class BuildConfig { public static final String NX_KITS = "bundled", VERSION_NAME = "0.1.11", NX_KITS_KEY = "key", NX_PROFILES = "", NX_DMSH_VK_CHAIN = ""; public static final boolean NX_MOD_KITS = true; }''',
    'org/json/JSONException.java': '''package org.json;
public class JSONException extends Exception { public JSONException(String m) { super(m); } }''',
    'org/json/JSONArray.java': '''package org.json;
public class JSONArray { public int length() { return 0; } public String getString(int i) throws JSONException { return ""; } public JSONObject getJSONObject(int i) throws JSONException { return new JSONObject(); } }''',
    'org/json/JSONObject.java': '''package org.json;
import java.util.*;
public class JSONObject {
    public static final Object NULL = new Object();
    public JSONObject() {}
    public JSONObject(String s) throws JSONException {}
    public JSONObject put(String k, Object v) throws JSONException { return this; }
    public boolean has(String k) { return false; }
    public boolean isNull(String k) { return true; }
    public Iterator<String> keys() { return Collections.emptyIterator(); }
    public String getString(String k) throws JSONException { return ""; }
    public String optString(String k, String d) { return d; }
    public int getInt(String k) throws JSONException { return 0; }
    public int optInt(String k, int d) { return d; }
    public long optLong(String k, long d) { return d; }
    public boolean optBoolean(String k, boolean d) { return d; }
    public JSONObject getJSONObject(String k) throws JSONException { return this; }
    public JSONObject optJSONObject(String k) { return null; }
    public JSONArray optJSONArray(String k) { return null; }
}''',
}


def read(p):
    return Path(p).read_text(encoding='utf-8')


def compile_and_run(test, d, srcs, main, *args, lint=('-Xlint:all', '-Werror')):
    for name, code in STUBS.items():
        (d / 'src' / name).parent.mkdir(parents=True, exist_ok=True)
        (d / 'src' / name).write_text(code)
    c = subprocess.run(['javac', *lint, '-encoding', 'UTF-8', '-d', str(d / 'classes')] + [str(s) for s in srcs], capture_output=True, text=True)
    test.assertEqual(c.returncode, 0, c.stderr)
    r = subprocess.run(['java', '-cp', str(d / 'classes'), main] + [str(a) for a in args], capture_output=True, text=True, timeout=300, cwd=d)
    test.assertEqual(r.returncode, 0, r.stderr)
    test.assertEqual(r.stdout.strip(), 'ok')


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'no JDK')
class Jvm(unittest.TestCase):
    def test_kits(self):
        with tempfile.TemporaryDirectory() as t:
            d = Path(t)
            kits.mod_build(REPO, d / 'assets/kits/mods')
            (d / 'files').mkdir()
            srcs = [d / 'src' / n for n in STUBS] + [JAVA / 'build' / f'{n}.java' for n in ('Kits', 'ModKits', 'KitNotes', 'BuildListener', 'BuildLogBundle', 'BuildLog', 'ProfilePairs', 'PnkStore', 'PnkImporter', 'PnkNative')]
            srcs += [JAVA / 'mods' / f'{n}.java' for n in ('ModPort', 'PortInstall', 'ModStore', 'Bflan', 'Bflyt', 'Bntx', 'Msbt', 'Sarc')] + [TEST / 'build/ModKitsJvmTest.java']
            compile_and_run(self, d, srcs, 'dev.peanuts.build.ModKitsJvmTest', d / 'assets', d / 'files', lint=())

    def test_install_update_go_back(self):
        """Two versions of a recipe that differ in every way one can: places swapped, a file dropped and one taken in, one source in two places, a file of the game's over one of the mod's"""
        with tempfile.TemporaryDirectory() as t:
            d = Path(t)

            def put(p, b):
                (d / p).parent.mkdir(parents=True, exist_ok=True)
                (d / p).write_bytes(b)
            for n in 'abcd':
                put(f'mod/romfs/Course/{n.upper()}/a.bin', n.encode() * 40)
            put('mod/romfs/Course/E/e.bin', b'only in 2')
            put('mod/romfs/Audio/m.bfstm', b'music')
            put('mod/romfs/Audio/n.bfstm', b'more music')
            put('mod/exefs/main.npdm', b'META')
            put('mod/romfs/skyline/plugins/Pack.nro', b'code')
            put('mod/romfs/UI/EUen/message.sarc', sarc({'Pack.msbt': msbt({'1': 'Cow Hill'})}))
            put('mod/romfs/UI/cmn/menu.sarc', sarc({'x': b'theirs'}))
            put('game/UI/EUen/message.sarc', sarc({'Common.msbt': msbt({'1401': 'Track', '1301': 'Cup'})}))
            put('game/Audio/own.bfstm', b'the game\'s')
            head = 'name\tPack\nmatch\tromfs/skyline/plugins/Pack.nro\nmatch\tromfs/Course/A\ndrop\texefs/**\ndrop\tromfs/skyline/**\ndrop\tromfs/UI/**\n'
            put('v1.tsv', (head + 'move\tromfs/Course/A/\tromfs/Course/B/\nmove\tromfs/Course/B/\tromfs/Course/A/\nmove\tromfs/Course/C/\tromfs/Course/C/\nmove\tromfs/Course/C/\tromfs/Course/C2/\n'
                           'drop\tromfs/Course/E/**\nmove\tromfs/Audio/m.bfstm\tromfs/Audio/x.bfstm\ngamefile\tAudio/own.bfstm\tromfs/Audio/only1.bfstm\n'
                           'text\tromfs/UI/*/message.sarc\tCommon.msbt\t1401\t{mod Pack.msbt 1}\n').encode())
            put('v2.tsv', (head + 'move\tromfs/Course/B/\tromfs/Course/C/\nmove\tromfs/Course/C/\tromfs/Course/B/\nmove\tromfs/Course/D/\tromfs/Course/D/\nmove\tromfs/Course/D/\tromfs/Course/D2/\n'
                           'move\tromfs/Course/D/\tromfs/Course/D3/\ndrop\tromfs/Audio/m.bfstm\ngamefile\tAudio/own.bfstm\tromfs/Audio/n.bfstm\n'
                           'text\tromfs/UI/*/message.sarc\tCommon.msbt\t1301\t{mod Pack.msbt 1} Cup\n').encode())
            srcs = [JAVA / 'mods' / f'{n}.java' for n in ('ModStore', 'ModImporter', 'ModPort', 'PortInstall', 'Bflan', 'Bflyt', 'Bntx', 'Msbt', 'Sarc')] + [TEST / 'mods/PortInstallJvmTest.java']
            compile_and_run(self, d, srcs, 'dev.peanuts.mods.PortInstallJvmTest', d)


class Tools(unittest.TestCase):
    def tree(self, d, recipe='name\tPack\nmatch\tromfs/x\n', notes='version\t1.0.0\t2026-12-01\t1\nabout\tA pack.\n'):
        d = Path(d)
        (d / f'games/{TITLE}/mod_ports').mkdir(parents=True)
        (d / 'kits/mods').mkdir(parents=True)
        (d / kits.MOD_PORT_JAVA).parent.mkdir(parents=True)
        shutil.copy(REPO / kits.MOD_PORT_JAVA, d / kits.MOD_PORT_JAVA)
        self.recipe, self.notes = d / f'games/{TITLE}/mod_ports/pack.tsv', d / f'kits/mods/{TITLE}-pack.tsv'
        self.recipe.write_bytes(recipe.encode())
        self.notes.write_text(kits.NOTES_HEAD + '\n' + notes, encoding='utf-8', newline='\n')
        return d

    def refused(self, *a, **k):
        with tempfile.TemporaryDirectory() as t:
            d = self.tree(t, *a, **k)
            with self.assertRaises(kits.Problem) as e:
                kits.mod_make(d)
            return str(e.exception)

    def test_this_tree(self):
        """Every recipe of the tree has its versions and notes and makes a kit; the same bytes every time, checked out with any line ends; nothing but one recipe in it"""
        ports = kits.mod_recipes(REPO)
        self.assertIn((TITLE, PORT), [(t, p) for t, p, _ in ports])
        a, text = kits.mod_make(REPO)
        b, again = kits.mod_make(REPO)
        self.assertEqual((a, text), (b, again))
        self.assertEqual(len(a), len(ports))
        for data in a.values():
            with zipfile.ZipFile(io.BytesIO(data)) as z:
                self.assertEqual(len(z.namelist()), 2)
                self.assertTrue(all(n == 'kit.tsv' or re.fullmatch(re.escape(kits.KIT_GAMES) + r'[0-9A-F]{16}/mod_ports/[a-z0-9-]+\.tsv', n) for n in z.namelist()), z.namelist())
                self.assertEqual({i.compress_type for i in z.infolist()}, {zipfile.ZIP_STORED}, 'stored: no computer\'s own compression in the bytes')
        with tempfile.TemporaryDirectory() as t:
            d = self.tree(t)
            one = kits.mod_make(d)
            self.recipe.write_bytes(self.recipe.read_bytes().replace(b'\n', b'\r\n'))
            self.assertEqual(kits.mod_make(d), one)

    def test_verify(self):
        with tempfile.TemporaryDirectory() as t:
            d = Path(t)
            kits.mod_build(REPO, d)
            self.assertEqual(kits.mod_verify(REPO, d), [])
            z = next(d.glob('modkit-*.zip'))
            z.write_bytes(z.read_bytes()[:-1])
            self.assertIn('not the bytes this tree makes', ' '.join(kits.mod_verify(REPO, d)))
            z.rename(d / 'modkit-0000000000000000-x-000000000000.zip')
            self.assertEqual(len(kits.mod_verify(REPO, d)), 2)

    def test_refused(self):
        self.assertIn('never code', self.refused('name\tP\nmatch\tx\nmove\ta\texefs/main\n'))
        self.assertIn('never code', self.refused('name\tP\nmatch\tx\nmove\ta\tromfs/skyline/plugins/x.nro\n'))
        self.assertIn('outside romfs/', self.refused('name\tP\nmatch\tx\ngamefile\ta\tromfs/../../x\n'))
        self.assertIn('no port level has the row kind laser', self.refused('name\tP\nmatch\tx\nlaser\tx\n'))
        self.assertIn('every port needs its versions', self.refused(notes='') if False else self.no_notes())
        for notes, why in (('about\tA pack.\n', 'not a row'), ('version\t1.0\t2026-12-01\t1\nabout\tA.\n', 'not a row'), ('version\t1.0.0\t2026-12-01\t1\n', 'one without a note'),
                           ('version\t1.0.0\t2026-12-01\t1\nabout\tA.\nversion\t1.1.0\t2026-12-01\t1\nabout\tB.\n', 'newest first'),
                           ('version\t1.0.0\t2026-12-01\t1\nabout\tA pack - nice.\n', 'a dash'), ('version\t1.0.0\t2026-12-01\t1\nnew\tNew!\n', 'full stop'),
                           ('version\t1.0.0\t2026-12-01\t1\nmaybe\tA.\n', 'not a row')):
            self.assertIn(why, self.refused(notes=notes), notes)

    def no_notes(self):
        with tempfile.TemporaryDirectory() as t:
            d = self.tree(t)
            self.notes.unlink()
            with self.assertRaises(kits.Problem) as e:
                kits.mod_make(d)
            return str(e.exception)

    def test_level(self):
        """A recipe's rows say which port level it needs at least; a version that says less is refused"""
        kinds = kits.mod_levels(REPO)
        self.assertEqual(kits.mod_level_of(REPO, 'name\tP\nmatch\tx\nmove\ta\tb\n'), 1)
        with tempfile.TemporaryDirectory() as t:
            d = self.tree(t, 'name\tP\nmatch\tromfs/x\nlaser\tx\n')
            java = d / kits.MOD_PORT_JAVA
            text = java.read_text(encoding='utf-8')
            rows = re.search(r'ROWS = \{([^}]*)\};', text)[1]
            java.write_text(text.replace(rows, rows + ', "laser"'), encoding='utf-8')
            with self.assertRaises(kits.Problem) as e:
                kits.mod_make(d)
            self.assertIn(f'the recipe\'s rows need {len(kinds) + 1}', str(e.exception))
            self.notes.write_text(read(self.notes).replace('\t1\nabout', f'\t{len(kinds) + 1}\nabout'), encoding='utf-8', newline='\n')
            self.assertEqual(len(kits.mod_make(d)[0]), 1)

    def test_merge(self):
        """The published list keeps its versions; a published version whose recipe changed is refused"""
        with tempfile.TemporaryDirectory() as t:
            d = self.tree(t)
            old = d / 'old.tsv'
            old.write_text(kits.mod_make(d)[1], encoding='utf-8', newline='\n')
            self.assertEqual(kits.mod_merge(None, old), read(old))
            self.recipe.write_bytes(b'name\tPack\nmatch\tromfs/x\ndrop\ty\n')
            new = d / 'new.tsv'
            new.write_text(kits.mod_make(d)[1], encoding='utf-8', newline='\n')
            with self.assertRaises(kits.Problem) as e:
                kits.mod_merge(old, new)
            self.assertIn('a change is a new version', str(e.exception))
            self.notes.write_text(kits.NOTES_HEAD + '\nversion\t1.1.0\t2026-12-24\t1\nfixed\tA fix.\nversion\t1.0.0\t2026-12-01\t1\nabout\tA pack.\n', encoding='utf-8', newline='\n')
            new.write_text(kits.mod_make(d)[1], encoding='utf-8', newline='\n')
            both = d / 'both.tsv'
            both.write_text(kits.mod_merge(old, new), encoding='utf-8', newline='\n')
            rows, mods, notes = kits.mod_read_list(both)
            self.assertEqual([r['version'] for r in rows], ['1.1.0', '1.0.0'])
            self.assertEqual([n[2:4] for n in notes], [('1.1.0', 'fixed'), ('1.0.0', 'about')])
            self.assertEqual([m[0::3] for m in mods], [('mod', 'Pack'), ('match', 'romfs/x')], 'the mod is known by its list')

    def test_level_one_is_what_this_app_reads(self):
        self.assertEqual(' '.join(sorted(set().union(*kits.mod_levels(REPO)))), ' '.join(sorted(set(re.findall(r'\{@code ([a-z]+) <', read(JAVA / 'mods/ModPort.java'))))),
                         'every row kind is in ROWS, and the class comment explains each')


    def test_published_from_one(self):
        """A port is published from 1.0.0 on; a later app's rows in a published list stay"""
        with tempfile.TemporaryDirectory() as t:
            d = self.tree(t, notes='version\t0.9.0\t2026-12-01\t1\nabout\tA pack.\n')
            new = d / 'new.tsv'
            new.write_text(kits.mod_make(d)[1], encoding='utf-8', newline='\n')
            self.assertEqual(kits.mod_merge(None, new), kits.MOD_HEAD + '\n', 'nothing to publish yet')
            self.notes.write_text(kits.NOTES_HEAD + '\nversion\t1.0.0\t2026-12-24\t1\nnew\tAll of it.\nversion\t0.9.0\t2026-12-01\t1\nabout\tA pack.\n', encoding='utf-8', newline='\n')
            new.write_text(kits.mod_make(d)[1], encoding='utf-8', newline='\n')
            text = kits.mod_merge(None, new)
            self.assertNotIn('0.9.0', text)
            later = f'note\t{TITLE}\tpack\t1.0.0\tgame\tRuns on 4.0.2.\tdavdxpx\t1256\ncolour\t{TITLE}\tpack\tblue\n'
            both = d / 'both.tsv'
            both.write_text(text + later, encoding='utf-8', newline='\n')
            self.assertEqual(kits.mod_list_text(*kits.mod_read_list(both)), text + later, 'kept as they are')

    def test_list_only(self):
        with tempfile.TemporaryDirectory() as t:
            kits.mod_build(REPO, t, list_only=True)
            self.assertEqual([f.name for f in Path(t).iterdir()], [kits.MOD_LIST], 'what a remote APK carries')
            k, mods, _ = kits.mod_read_list(Path(t) / kits.MOD_LIST)
            self.assertEqual([m[3] for m in mods if m[0] == 'mod'], ['CTGP Deluxe'])
            self.assertEqual([(m[1], m[2]) for m in mods if m[0] == 'match'], [(TITLE, PORT)] * 3, 'a mod is known before its kit is there')

    def test_one_tool(self):
        """kits.py and release-kits.sh are the one place for both kinds of kit"""
        self.assertFalse((REPO / 'scripts/modkits.py').exists())
        r = read(REPO / 'scripts/release-kits.sh')
        self.assertIn('--mods) mods=1', r)
        self.assertLess(r.index('if [ -z "$only" ] && [ -d kits/mods ]; then mod_check; fi'), r.index('# publish\n'), 'checked before anything is uploaded')


class Wiring(unittest.TestCase):
    def test_gradle(self):
        g = read(APP / 'build.gradle')
        self.assertIn("exclude 'games/*/mod_ports/**'", g, 'a recipe comes only as its mod kit')
        self.assertIn("rel.startsWith('mod_ports/') || rel in", g, 'and is in no build kit: a fix of it asks for no rebuild')
        self.assertIn("tasks.register('nxModKitsAssets')", g)
        self.assertIn("(nxKits == 'remote' ? ['--list-only'] : [])", g, 'a remote APK gets a kit when the mod is added')
        self.assertIn("def nxModKits = providers.gradleProperty('nxModKits').getOrElse('true').toBoolean()", g, 'one switch')

    def test_nothing_before_the_player_allows_it(self):
        k = read(JAVA / 'build/ModKits.java')
        for m in ('refresh', 'download'):
            body = k[k.index(f' {m}(Context c, '):]
            self.assertIn('Kits.allowed(c)', body[:400], m)
        self.assertNotIn('openConnection', k, 'only Kits opens a connection: the kits release, https, its hosts')

    def test_install_gets_the_kit(self):
        """A mod that has a kit gets it before its files are copied, or a zip extracted; nothing is fetched before the player's yes"""
        u = read(JAVA / 'mods/ModImportUi.java')
        self.assertLess(u.index('ModKitGet.port(a, kitMod'), u.index('ModImporter.extractZip('), 'a zip: before the minutes the extraction takes')
        body = u[u.index('private static void doImport('):]
        self.assertLess(body.index('ModKitGet.port('), body.index('ModImporter.importFrom('))
        g = read(JAVA / 'ui/ModKitGet.java')
        self.assertIn('boolean may = ModKits.fetches() && Kits.allowed(app);', g)
        for call in ('ModKits.refresh(', 'ModKits.download('):
            self.assertEqual(g.count(call), 1)
            self.assertLess(g.index('if (may) {'), g.index(call))
        self.assertEqual(g.count('Kits.allow(app, true)'), 1, 'allowed only by the answer')
        self.assertIn('case ALLOW: Kits.allow(app, true);', g)

    def test_every_reader_settles_first(self):
        self.assertIn('PortInstall.settle(m.dir)', read(JAVA / 'mods/ModRuntime.java'), 'a port between two versions is finished before anything reads it')

    def test_player_words(self):
        for f in (JAVA / 'build/ModKits.java', JAVA / 'mods/PortInstall.java', JAVA / 'ui/ModKitUi.java', JAVA / 'ui/ModKitGet.java', JAVA / 'ui/KitsUi.java'):
            for text in re.findall(r'"([^"\\]*(?:\\.[^"\\]*)*)"', read(f)):
                self.assertNotRegex(text, '[\u00b7\u2022\u2013\u2014!]', f.name + ': ' + text)

    def test_screens(self):
        s = read(JAVA / 'settings/ModsSection.java')
        body = s[s.index('private void work('):s.index('// ---- Code mods: the build with mods')]
        self.assertLess(body.index('ReuseCheck.gameRunning(app)'), body.index('change.run('), 'never while a game runs')
        for call in ('ModKits.apply(', 'PortInstall.convert('):
            self.assertIn('() -> dev.peanuts.build.ReuseCheck.gameRunning(app)', s[s.index(call):][:200], 'and asked again before the mod itself changes')
        self.assertIn('The mod stays as it was.', body)
        ui = read(JAVA / 'ui/ModKitUi.java')
        self.assertEqual(ui.count('change.accept('), 2, 'Update and Go back, nothing else changes a mod')
        self.assertNotRegex(s[s.index('private void checkKits()'):s.index('private void changeKit(')], r'changeKit|ModKits\.apply', 'a check never applies')
        self.assertEqual(s.count('PortInstall.convert('), 1)
        self.assertIn('confirm((x, w) -> convert(m, of))', s, 'a conversion only after its question')
        self.assertIn('ModsSection.convertAsk(', read(APP / 'src/main/java/dev/peanuts/app/MainActivity.java'), 'Play asks before it starts such a mod')
        self.assertIn('else if (dev.peanuts.build.ModKits.fetches()) card.addView(KitsUi.modRow(a));', read(JAVA / 'ui/LibrarySettings.java'))
        self.assertIn('r("Mod kits", "kit")', read(JAVA / 'ui/SettingsSections.java'))


if __name__ == '__main__':
    unittest.main()
