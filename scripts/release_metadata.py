"""Prepare public metadata for an already validated component tag."""
from __future__ import annotations

import argparse
import hashlib
import re
import subprocess
from pathlib import Path

VERSION = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+")
FRAGMENT = re.compile(r".+\.(feat|fix|change|remove)\.md")
ANDROID = "{http://schemas.android.com/apk/res/android}"
TYPES = (
    ("feat", "新增", "Added"),
    ("fix", "修复", "Fixed"),
    ("change", "变更", "Changed"),
    ("remove", "移除", "Removed"),
)


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], encoding="utf-8")


def fragments_at(ref: str) -> set[str]:
    return {
        name for name in git("ls-tree", "-r", "--name-only", ref, "--", "changelog.d/").splitlines()
        if FRAGMENT.fullmatch(Path(name).name)
    }


def release_notes(previous: str | None) -> str:
    earlier = fragments_at(previous) if previous else set()
    grouped = {kind: ([], []) for kind, _, _ in TYPES}
    for path in sorted(fragments_at("HEAD") - earlier):
        match = FRAGMENT.fullmatch(Path(path).name)
        assert match is not None
        lines = git("show", f"HEAD:{path}").splitlines()
        if len(lines) != 2 or not all(line.strip() for line in lines):
            raise ValueError(f"更新说明必须为中英两行 / expected two bilingual lines: {path}")
        for entries, line in zip(grouped[match[1]], lines):
            entries.append(line.strip())

    if not any(grouped[kind][0] for kind, _, _ in TYPES):
        return "无用户可见改动 / No user-visible changes\n"

    lines = []
    for index, language in enumerate(("简体中文", "English")):
        lines.extend([f"## {language}", ""])
        for kind, chinese, english in TYPES:
            entries = grouped[kind][index]
            if entries:
                lines.extend([f"### {(chinese, english)[index]}", ""])
                lines.extend(f"- {entry}" for entry in entries)
                lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def checksums(assets: list[Path]) -> str:
    return "".join(
        f"{hashlib.sha256(asset.read_bytes()).hexdigest()}  {asset.name}\n"
        for asset in sorted(assets, key=lambda path: path.name.encode("utf-8"))
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    metadata = modes.add_parser("metadata")
    metadata.add_argument("--asset", type=Path, action="append", required=True)
    metadata.add_argument("--output", type=Path, required=True)
    metadata.add_argument("--previous", default="")
    args = parser.parse_args()
    previous = args.previous
    if previous and (not previous.startswith("v") or not VERSION.fullmatch(previous[1:])):
        parser.error("--previous must be empty or a numeric vX.Y.Z tag")
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "SHA256SUMS.txt").write_text(checksums(args.asset), encoding="utf-8", newline="\n")
    (args.output / "release-notes.md").write_text(
        release_notes(previous), encoding="utf-8", newline="\n"
    )


if __name__ == "__main__":
    main()
