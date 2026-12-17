"""The Rust crates' dependencies come from third_party/rust-vendor, never from the network (scripts/rust_vendor.py, peanuts-docs/development/rust.md): the cargo
configuration points crates.io there and stays offline, every crate of crates/Cargo.lock is in the folder, and its README.md lists the folder as it is."""
import re
import subprocess
import sys
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
VENDOR = REPO / 'third_party/rust-vendor'


class RustVendor(unittest.TestCase):
    def test_cargo_reads_the_vendor_folder_offline(self):
        cfg = (REPO / 'crates/.cargo/config.toml').read_text(encoding='utf-8')
        self.assertIn('[source.crates-io]\nreplace-with = "vendored-sources"', cfg)
        self.assertIn('directory = "../third_party/rust-vendor"', cfg)   # relative to crates/, the folder holding .cargo
        self.assertIn('[net]\noffline = true', cfg)

    def test_every_locked_crate_is_vendored(self):
        lock = (REPO / 'crates/Cargo.lock').read_text(encoding='utf-8')
        pkgs = re.findall(r'\[\[package\]\]\nname = "([^"]+)"\nversion = "([^"]+)"\nsource = "(?:registry|git)\+', lock)
        self.assertTrue(pkgs)
        for name, version in pkgs:
            self.assertTrue((VENDOR / f'{name}-{version}/.cargo-checksum.json').is_file(), f'{name} {version} is not in third_party/rust-vendor')
        self.assertEqual(len(pkgs), len([p for p in VENDOR.iterdir() if p.is_dir()]), 'a vendored crate Cargo.lock does not name')

    def test_git_dependencies_read_the_vendor_folder(self):
        """a git dependency (pnk-crates) is a source of its own: the configuration replaces each with the folder, else cargo would fetch it"""
        lock = (REPO / 'crates/Cargo.lock').read_text(encoding='utf-8')
        cfg = (REPO / 'crates/.cargo/config.toml').read_text(encoding='utf-8')
        for src in sorted(set(re.findall(r'(?m)^source = "(git\+[^#"]+)#', lock))):
            self.assertRegex(cfg, rf'\[source\."{re.escape(src)}"\]\n(?:[^\[].*\n)*?replace-with = "vendored-sources"', src)

    def test_list_matches_the_folder(self):
        r = subprocess.run([sys.executable, str(REPO / 'scripts/rust_vendor.py'), '--check'], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


if __name__ == '__main__':
    unittest.main()
