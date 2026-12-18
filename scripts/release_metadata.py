"""Check the component release version and prepare its public metadata."""
from __future__ import annotations

import argparse
import hashlib
import re
import subprocess
from pathlib import Path
from xml.etree import ElementTree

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


def check_version(version: str, ref: str, commit: str) -> None:
    if ref != "refs/heads/main" or git("rev-parse", "HEAD").strip() != commit:
        raise ValueError("必须检出触发时 main 的提交 / expected the dispatched main commit")
    if not VERSION.fullmatch(version):
        raise ValueError("版本必须是 X.Y.Z / version must be X.Y.Z")
    major, minor, patch = (int(field) for field in version.split("."))
    if minor >= 100 or patch >= 100:
        raise ValueError("次版本和修订号必须小于 100 / minor and patch must be smaller than 100")
    manifest = ElementTree.parse("ime/AndroidManifest.xml").getroot()
    if manifest.get(ANDROID + "versionName") != version:
        raise ValueError("versionName 与输入不符 / versionName does not match the input")
    if manifest.get(ANDROID + "versionCode") != str(major * 10000 + minor * 100 + patch):
        raise ValueError("versionCode 与 versionName 不符 / versionCode does not match versionName")
    tags = git("tag", "--list").splitlines()
    if f"v{version}" in tags:
        raise ValueError("发版 tag 已存在 / release tag already exists")
    versions = [
        tuple(map(int, tag[1:].split(".")))
        for tag in tags if tag.startswith("v") and VERSION.fullmatch(tag[1:])
    ]
    if versions and (major, minor, patch) <= max(versions):
        raise ValueError("必须大于最大的三段版本 tag / version must exceed the greatest three-part tag")


def last_release_tag() -> str | None:
    tags = [
        tag for tag in git("tag", "--list", "--merged", "HEAD").splitlines()
        if tag.startswith("v") and VERSION.fullmatch(tag[1:])
    ]
    # The historical v1.0.0 predates v0.x. Use the closest released ancestor
    # for the changelog cutoff; version validation still counts every tag.
    if not tags:
        return None
    patterns = [arg for tag in tags for arg in ("--match", tag)]
    return git("describe", "--tags", "--abbrev=0", *patterns, "HEAD").strip()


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
    check = modes.add_parser("check")
    check.add_argument("version")
    check.add_argument("ref")
    check.add_argument("commit")
    metadata = modes.add_parser("metadata")
    metadata.add_argument("--asset", type=Path, action="append", required=True)
    metadata.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.mode == "check":
        check_version(args.version, args.ref, args.commit)
    else:
        args.output.mkdir(parents=True, exist_ok=True)
        (args.output / "SHA256SUMS.txt").write_text(checksums(args.asset), encoding="utf-8", newline="\n")
        (args.output / "release-notes.md").write_text(
            release_notes(last_release_tag()), encoding="utf-8", newline="\n"
        )


if __name__ == "__main__":
    main()
