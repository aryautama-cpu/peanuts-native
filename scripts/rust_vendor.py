#!/usr/bin/env python3
"""The Rust crates' dependencies in third_party/rust-vendor (peanuts-docs/development/rust.md): cargo vendor copies them there from crates.io at the
versions crates/Cargo.lock names, and this script then writes the folder's README.md, one row per crate with its version and licence.
    python3 scripts/rust_vendor.py            vendor again and write the list (cargo downloads what its cache lacks)
    python3 scripts/rust_vendor.py --check    exit 1 when the list is not the folder's, or a crate has no licence file"""
import json
import os
import re
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
VENDOR = REPO / 'third_party/rust-vendor'
HEAD = """# third_party/rust-vendor: the Rust crates' dependencies

`cargo vendor` writes this folder from `crates/Cargo.lock`, and `scripts/rust_vendor.py` writes this list. Each crate is its crates.io release,
unmodified, with its licence files in its own folder, but its binary test data and documentation images (a file with a NUL byte under its
`tests/`, `benches/` or `docs/`), which no build reads, are left out, and out of its `.cargo-checksum.json`. Never edited by hand: [rust.md](../../peanuts-docs/development/rust.md#dependencies) says how
to change it.

| Crate | Version | Licence |
|---|---|---|
"""


def package(crate):
    """name, version, licence and repository from a vendored crate's Cargo.toml (cargo writes the [package] table normalized)"""
    toml = (crate / 'Cargo.toml').read_text(encoding='utf-8').split('\n[package]\n', 1)[1].split('\n[', 1)[0]
    get = lambda key: (re.search(rf'(?m)^{key} = "([^"]*)"$', toml) or [None, None])[1]
    return get('name'), get('version'), get('license') or f"see {get('license-file')}", get('repository')


def has_licence(crate):
    return any(re.match(r'(LICEN[CS]E|COPYING|UNLICENSE)', f.name, re.I) for f in crate.iterdir())


def licence_files(crate, all_crates):
    """the folder with the crate's licence files: its own, or for a crate that ships none, a crate of the same repository's (None: neither)"""
    if has_licence(crate): return crate
    repo = package(crate)[3]
    return next((c for c in all_crates if c != crate and repo and package(c)[3] == repo and has_licence(c)), None)


def crates():
    return sorted(p for p in VENDOR.iterdir() if p.is_dir())


def listing():
    cs, rows = crates(), []
    for c in cs:
        name, version, lic, _ = package(c)
        where = licence_files(c, cs)
        rows.append(f'| {name} | {version} | {lic}' + ('' if where in (c, None) else f' (it ships no licence file: those of {where.name}, the same repository)') + ' |\n')
    return HEAD + ''.join(rows)


def faults():
    out = []
    readme = VENDOR / 'README.md'
    if not readme.is_file() or readme.read_text(encoding='utf-8') != listing():   # exactly the list: the same from any run
        out.append('third_party/rust-vendor/README.md does not list the folder as it is: run python3 scripts/rust_vendor.py')
    for c in crates():
        if licence_files(c, crates()) is None:
            out.append(f'third_party/rust-vendor/{c.name} has no licence file, nor has a crate of its repository')
    return out


def drop_binary_test_data():
    """The repository holds no binaries: a crate's binary test data or documentation images (a file with a NUL byte under tests/, benches/ or docs/) is left out, and out of the
    crate's .cargo-checksum.json, so cargo still checks every file that is kept. No build reads these files"""
    dropped = []
    for c in crates():
        sums = json.loads((c / '.cargo-checksum.json').read_text(encoding='utf-8'))
        for rel in sorted(sums['files']):
            f = c / rel
            if rel.split('/', 1)[0] in ('tests', 'benches', 'docs') and b'\0' in f.read_bytes()[:8192]:
                f.unlink()
                del sums['files'][rel]
                dropped.append(f'{c.name}/{rel}')
        if any(d.startswith(c.name + '/') for d in dropped):
            (c / '.cargo-checksum.json').write_text(json.dumps(sums, separators=(',', ':')), encoding='utf-8')
    return dropped


def git_licences():
    """cargo vendor copies a git dependency's crate folder only, and a repository of several crates keeps its licence files at its root: each such
    crate takes them from the checkout cargo vendor read (the same commit), so its folder carries the licence it is under"""
    home = Path(os.environ.get('CARGO_HOME') or Path.home() / '.cargo')
    lock = (REPO / 'crates/Cargo.lock').read_text(encoding='utf-8')
    for name, version, sha in re.findall(r'(?m)^name = "([^"]+)"\nversion = "([^"]+)"\nsource = "git\+[^#"]+#([0-9a-f]{40})"$', lock):
        crate = VENDOR / f'{name}-{version}'
        if not crate.is_dir() or has_licence(crate): continue
        root = next(iter(sorted(home.glob(f'git/checkouts/*/{sha[:7]}'))), None)
        if root is None: print(f'{name} {version}: no cargo checkout of {sha[:7]} to take its licence files from', file=sys.stderr)
        for f in sorted(root.iterdir()) if root else []:
            if f.is_file() and re.match(r'(LICEN[CS]E|COPYING|NOTICE)', f.name, re.I): (crate / f.name).write_bytes(f.read_bytes())


def main(argv):
    if argv[1:] == ['--check']:
        found = faults()
        for f in found:
            print(f)
        return 1 if found else 0
    if argv[1:]:
        print(__doc__)
        return 2
    # crates/.cargo/config.toml reads the dependencies from the vendor folder offline; cargo vendor ignores the first and must fetch
    subprocess.run(['cargo', 'vendor', '--locked', '--versioned-dirs', str(VENDOR)], cwd=REPO / 'crates', check=True, stdout=subprocess.DEVNULL,
                   env={**os.environ, 'CARGO_NET_OFFLINE': 'false'})
    git_licences()
    drop_binary_test_data()   # what it leaves out depends on what cargo vendor copied this run, so the list does not name it
    with open(VENDOR / 'README.md', 'w', encoding='utf-8', newline='\n') as f:
        f.write(listing())
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
