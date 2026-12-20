"""Every folder of third_party/ is credited: it has its row in third_party/README.md's table, and app/NOTICE.md links it unless the APK carries none of it.
A library added to third_party/ without its notice fails here. The folders are the ones git tracks, so a local build folder does not count."""
import re
import subprocess
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
TP = REPO / 'third_party'

# folders the APK carries nothing of: the README's row says so
NOT_IN_APK = {'flip': 'nothing builds or runs it'}


def folders(root=REPO):
    out = subprocess.run(['git', 'ls-files', '--', 'third_party'], cwd=root, capture_output=True, text=True, check=True).stdout
    return {p.split('/')[1] for p in out.splitlines() if p.count('/') >= 2}


def readme_rows(text):
    return set(re.findall(r'^\| `([\w.-]+)/` \|', text, re.M))


def notice_links(text):
    return set(re.findall(r'\]\(\.\./third_party/([\w.-]+)/', text))


def unlisted(names, notice):
    return names - set(NOT_IN_APK) - notice_links(notice)


class Notices(unittest.TestCase):
    def test_every_folder_has_its_readme_row(self):
        self.assertEqual(folders(), readme_rows((TP / 'README.md').read_text(encoding='utf-8')), 'third_party/README.md has one row per folder')

    def test_every_shipped_folder_is_in_the_notice(self):
        notice = (REPO / 'app/NOTICE.md').read_text(encoding='utf-8')
        self.assertEqual(set(), unlisted(folders(), notice), 'app/NOTICE.md names each library the APK carries, with a link to its folder')

    def test_a_new_folder_without_a_notice_fails(self):
        notice = (REPO / 'app/NOTICE.md').read_text(encoding='utf-8')
        self.assertEqual({'newlib'}, unlisted(folders() | {'newlib'}, notice))
        self.assertNotIn('newlib', readme_rows((TP / 'README.md').read_text(encoding='utf-8')))

    def test_every_rust_crate_is_in_the_notice(self):
        """app/NOTICE.md's table of the Rust crates (third_party/rust-vendor, scripts/rust_vendor.py) names each vendored crate and version, with its licence"""
        listed = re.findall(r'^\| ([\w.-]+) \| ([\w.+-]+) \| ([^|]+?)(?: \(it ships no licence file.*\))? \|$', (TP / 'rust-vendor/README.md').read_text(encoding='utf-8'), re.M)
        table = {}
        for lic, crates in re.findall(r'^\| ([^|]+?) \| ((?:[\w.-]+ [\w.+-]+(?:, )?)+) \|$', (REPO / 'app/NOTICE.md').read_text(encoding='utf-8'), re.M):
            for c in crates.split(', '): table[c] = lic
        crates = [(n, v, l) for n, v, l in listed if n != 'Crate']
        self.assertTrue(crates)
        for name, version, lic in crates:
            self.assertEqual(lic.replace('MIT/Apache-2.0', 'MIT OR Apache-2.0'), table.get(f'{name} {version}'), f'{name} {version}: its row in app/NOTICE.md')

    def test_the_exceptions_are_folders(self):
        for name in NOT_IN_APK:
            self.assertIn(name, folders(), name + ': no such folder, drop it from the list')


if __name__ == '__main__':
    unittest.main()
