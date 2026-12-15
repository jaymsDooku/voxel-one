#!/usr/bin/env python3
"""Run from any directory with Python 3.10+."""
import argparse
from pathlib import Path
import sys

HOME = Path(__file__).resolve().parent
sys.path.insert(0, str(HOME / "tools"))
from analyse import collect
from database import rebuild, snapshot
from report import compare, reports


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["refresh", "database", "compare"])
    parser.add_argument("--source", type=Path, default=HOME.parent)
    parser.add_argument("--out", type=Path, default=HOME)
    parser.add_argument("--base", type=Path)
    args = parser.parse_args()
    if args.command == "compare":
        if not args.base:
            parser.error("compare requires --base <snapshot directory>")
        compare(args.base, args.out)
        return
    if args.command == "refresh":
        revision, date, tables = collect(args.source.resolve())
        snapshot(args.out, revision, date, tables)
    rebuild(args.out)
    if args.command == "refresh":
        reports(args.out, revision)
        print((args.out / "reports/overview.md").read_text(encoding="utf-8"))
    print(args.out / "code-health.db")


if __name__ == "__main__":
    main()
