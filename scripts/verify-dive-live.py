#!/usr/bin/env python3
"""Build and run Dive's Swift state model against localhost:8080 with Swift 6 on macOS.
Check out losergrid-ios-demo and losergrid-swift alongside this repository.
--seed creates fixtures in the specified development org; the check itself writes test activity/favorites.
"""
import argparse
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--org', required=True, help='Dedicated development organization, never an existing client org')
    parser.add_argument('--seed', action='store_true', help='Create dedicated demo fixtures first')
    args = parser.parse_args()
    if os.environ.get('LG_URL', 'http://localhost:8080').rstrip('/') != 'http://localhost:8080':
        parser.error('This harness only targets http://localhost:8080')
    root = Path(__file__).resolve().parents[1]
    demo = root.parent / 'losergrid-ios-demo'
    sdk = root.parent / 'losergrid-swift'
    env = dict(os.environ, LG_ORG=args.org, LG_APP='demo', LG_URL='http://localhost:8080')
    if args.seed:
        subprocess.run(['python3', str(demo / 'scripts/seed.py')], env=env, check=True)
    with tempfile.TemporaryDirectory(prefix='dive-live-check-') as folder:
        work = Path(folder)
        source = work / 'Sources/Check'
        source.mkdir(parents=True)
        for name in ('Models.swift', 'DiveStore.swift'):
            shutil.copy2(demo / 'Dive' / name, source / name)
        shutil.copy2(root / 'scripts/verification/DiveLiveCheck.swift', source / 'Check.swift')
        (work / 'Package.swift').write_text('// swift-tools-version: 6.0\nimport PackageDescription\n'
            'let package = Package(name: "DiveLiveCheck", platforms: [.macOS(.v14)], dependencies: [.package(path: '
            + json.dumps(str(sdk)) + ')], targets: [.executableTarget(name: "Check", dependencies: '
            '[.product(name: "LosergridKit", package: "losergrid-swift")])])\n')
        subprocess.run(['swift', 'run', '--package-path', str(work), 'Check'], env=env, check=True)


if __name__ == '__main__':
    main()
