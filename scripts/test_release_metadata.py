"""Offline release checks with an isolated Git history and fake assets."""
from __future__ import annotations

import hashlib
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import release_metadata as release


class MetadataTest(unittest.TestCase):
    def setUp(self) -> None:
        previous = Path.cwd()
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.addCleanup(os.chdir, previous)
        os.chdir(folder.name)
        self.git("init", "--quiet")
        self.git("config", "user.name", "Release Fixture")
        self.git("config", "user.email", "fixture@example.invalid")
        self.git("config", "commit.gpgsign", "false")
        self.git("config", "tag.gpgsign", "false")
        self.git("config", "core.autocrlf", "false")
        self.manifest("1.1.0", "10100")
        self.commit("legacy")

    def git(self, *args: str) -> str:
        return subprocess.check_output(["git", *args], encoding="utf-8").strip()

    def commit(self, title: str) -> None:
        self.git("add", ".")
        self.git("commit", "--quiet", "--allow-empty", "-m", title)

    def manifest(self, name: str, code: str) -> None:
        Path("ime").mkdir(exist_ok=True)
        Path("ime/AndroidManifest.xml").write_text(
            f'<manifest xmlns:android="{release.ANDROID[1:-1]}" '
            f'android:versionName="{name}" android:versionCode="{code}"/>',
            encoding="utf-8",
        )

    def fragment(self, filename: str, content: str) -> None:
        Path("changelog.d").mkdir(exist_ok=True)
        (Path("changelog.d") / filename).write_text(content, encoding="utf-8")

    def test_exact_main_version_code_and_numeric_version(self) -> None:
        self.git("tag", "v1.0.0")
        self.git("tag", "v0.54.0")
        self.git("tag", "ksu-src-999")
        self.git("tag", "v99.0.0-rc")
        head = self.git("rev-parse", "HEAD")
        release.check_version("1.1.0", "refs/heads/main", head)
        with self.assertRaisesRegex(ValueError, "dispatched main commit"):
            release.check_version("1.1.0", "refs/heads/release/0.54", head)
        with self.assertRaisesRegex(ValueError, "dispatched main commit"):
            release.check_version("1.1.0", "refs/heads/main", "0" * 40)
        with self.assertRaisesRegex(ValueError, "version must be"):
            release.check_version("v1.1.0", "refs/heads/main", head)
        with self.assertRaisesRegex(ValueError, "versionName"):
            release.check_version("1.1.1", "refs/heads/main", head)
        self.manifest("1.1.0", "100")
        with self.assertRaisesRegex(ValueError, "versionCode"):
            release.check_version("1.1.0", "refs/heads/main", head)
        self.manifest("1.1.100", "10200")
        with self.assertRaisesRegex(ValueError, "smaller than 100"):
            release.check_version("1.1.100", "refs/heads/main", head)
        self.manifest("1.100.0", "20000")
        with self.assertRaisesRegex(ValueError, "smaller than 100"):
            release.check_version("1.100.0", "refs/heads/main", head)
        self.manifest("1.0.0", "10000")
        with self.assertRaisesRegex(ValueError, "already exists"):
            release.check_version("1.0.0", "refs/heads/main", head)
        self.manifest("0.55.0", "5500")
        with self.assertRaisesRegex(ValueError, "greatest"):
            release.check_version("0.55.0", "refs/heads/main", head)

    def test_last_release_uses_history_not_historic_version_number(self) -> None:
        self.git("tag", "v1.0.0")
        self.fragment("already.feat.md", "已经发布\nAlready shipped\n")
        self.commit("last published package release")
        self.git("tag", "-a", "v0.54.0", "-m", "published")
        self.fragment("already.feat.md", "改写过的旧说明\nEdited prior note\n")
        self.fragment("new.fix.md", "修复输入\nFix typing\n")
        self.fragment("new.remove.md", "去掉等待\nRemove waiting\n")
        self.fragment("new.feat.md", "新增文字支持\nAdd text support\n")
        self.fragment("new.change.md", "改布局\nChange layout\n")
        self.fragment("README.md", "Guide only\n")
        self.commit("current release")
        self.git("tag", "unrelated-newest")
        previous = release.last_release_tag()
        self.assertEqual(previous, "v0.54.0")
        self.assertEqual(
            release.release_notes(previous),
            "## 简体中文\n\n### 新增\n\n- 新增文字支持\n\n"
            "### 修复\n\n- 修复输入\n\n### 变更\n\n- 改布局\n\n### 移除\n\n- 去掉等待\n\n"
            "## English\n\n### Added\n\n- Add text support\n\n"
            "### Fixed\n\n- Fix typing\n\n### Changed\n\n- Change layout\n\n### Removed\n\n- Remove waiting\n",
        )

    def test_no_notes_and_first_release(self) -> None:
        self.assertIsNone(release.last_release_tag())
        self.assertEqual(release.release_notes(None), "无用户可见改动 / No user-visible changes\n")
        self.fragment("first.feat.md", "新特性\nFirst feature\n")
        self.commit("first change")
        self.assertIn("- First feature\n", release.release_notes(None))
        self.fragment("invalid.fix.md", "too many\n or too\n few lines")
        self.commit("bad change")
        with self.assertRaisesRegex(ValueError, "two bilingual lines"):
            release.release_notes(None)

    def test_checksums_sorted_by_bytes_and_lowercase(self) -> None:
        files = [Path(name) for name in ("b.apk", "a.apk")]
        for asset in files:
            asset.write_bytes(asset.name.encode())
        self.assertEqual(
            release.checksums(files),
            "".join(
                f"{hashlib.sha256(asset.name.encode()).hexdigest()}  {asset.name}\n"
                for asset in reversed(files)
            ),
        )


if __name__ == "__main__":
    unittest.main()
