#!/usr/bin/env python3
"""App version names, taken from the release tags (vMAJOR.MINOR.PATCH).

The tags are the source of truth for the version name the stores show (Android versionName, iOS
and macOS CFBundleShortVersionString). The build numbers stay the stores' own (highest + 1).
Library tags (chess-core-v*, on-device-ai-v*, chess-three-renderer-v*) are ignored.

Reads tag names on stdin, one per line, either bare (v1.2.0) or as `git ls-remote` prints them
("<sha>\\trefs/tags/v1.2.0"; peeled "^{}" lines are skipped):

    git ls-remote --tags --refs origin 'refs/tags/v*' | tools/release/app_version.py current
    git ls-remote --tags --refs origin 'refs/tags/v*' | tools/release/app_version.py next --bump minor

`current` prints the newest release version, `next` the one after it. With no release tag yet,
both start from --default (the version name the stores had before tagging began). `previous`
prints the newest release version, or nothing when there is no release tag yet.
"""
import argparse
import re
import sys

TAG = re.compile(r"^(?:refs/tags/)?v(\d+)\.(\d+)\.(\d+)$")
PARTS = ("major", "minor", "patch")


def parse(lines):
    """Release versions found in `lines`, as (major, minor, patch) tuples."""
    versions = []
    for line in lines:
        fields = line.split()
        if not fields:
            continue
        m = TAG.match(fields[-1])
        if m:
            versions.append(tuple(int(g) for g in m.groups()))
    return versions


def parse_version(text):
    m = TAG.match("v" + text.strip())
    if not m:
        raise ValueError(f"not a MAJOR.MINOR.PATCH version: {text!r}")
    return tuple(int(g) for g in m.groups())


def latest(lines, default):
    versions = parse(lines)
    return max(versions) if versions else parse_version(default)


def bump(version, part):
    major, minor, patch = version
    if part == "major":
        return (major + 1, 0, 0)
    if part == "minor":
        return (major, minor + 1, 0)
    if part == "patch":
        return (major, minor, patch + 1)
    raise ValueError(f"unknown part: {part!r}")


def fmt(version):
    return ".".join(str(n) for n in version)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=("current", "next", "previous"))
    parser.add_argument("--bump", choices=PARTS, default="minor")
    parser.add_argument("--default", default="1.0.0", help="version before the first release tag")
    args = parser.parse_args(argv)
    lines = sys.stdin.read().splitlines()
    if args.command == "previous":
        versions = parse(lines)
        print(fmt(max(versions)) if versions else "")
        return
    version = latest(lines, args.default)
    if args.command == "next":
        version = bump(version, args.bump)
    print(fmt(version))


if __name__ == "__main__":
    main()
