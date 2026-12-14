"""Tests for app_version.py. Run: python3 -m unittest discover -s tools/release"""
import io
import subprocess
import sys
import unittest
from pathlib import Path

import app_version

SCRIPT = Path(__file__).with_name("app_version.py")

LS_REMOTE = """\
1111111111111111111111111111111111111111\trefs/tags/chess-core-v0.3.0
2222222222222222222222222222222222222222\trefs/tags/v1.9.0
3333333333333333333333333333333333333333\trefs/tags/v1.10.0
4444444444444444444444444444444444444444\trefs/tags/v1.10.0^{}
5555555555555555555555555555555555555555\trefs/tags/on-device-ai-v0.1.4
6666666666666666666666666666666666666666\trefs/tags/v1.2.3-rc1
"""


def run(*args, stdin=""):
    return subprocess.run([sys.executable, str(SCRIPT), *args], input=stdin, capture_output=True, text=True, check=True).stdout.strip()


class AppVersionTest(unittest.TestCase):
    def test_newest_release_is_compared_numerically_not_as_text(self):
        self.assertEqual(app_version.latest(LS_REMOTE.splitlines(), "1.0.0"), (1, 10, 0))

    def test_library_and_prerelease_tags_are_ignored(self):
        self.assertEqual(app_version.parse(["refs/tags/chess-core-v9.9.9", "v2.0.0-rc1", "v2.0"]), [])

    def test_bare_tag_names_are_accepted(self):
        self.assertEqual(app_version.parse(["v1.4.0", "", "v1.3.2"]), [(1, 4, 0), (1, 3, 2)])

    def test_no_release_tag_starts_from_the_default(self):
        self.assertEqual(run("current", stdin=""), "1.0.0")
        self.assertEqual(run("next", stdin=""), "1.1.0")

    def test_previous_is_empty_before_the_first_release_tag(self):
        self.assertEqual(run("previous", stdin="x\trefs/tags/chess-core-v0.3.0\n"), "")
        self.assertEqual(run("previous", stdin=LS_REMOTE), "1.10.0")

    def test_minor_bump_resets_patch(self):
        self.assertEqual(run("next", stdin="v1.4.2\n"), "1.5.0")

    def test_other_bumps(self):
        self.assertEqual(run("next", "--bump", "patch", stdin=LS_REMOTE), "1.10.1")
        self.assertEqual(run("next", "--bump", "major", stdin=LS_REMOTE), "2.0.0")

    def test_bad_default_is_refused(self):
        with self.assertRaises(ValueError):
            app_version.parse_version("1.0")


if __name__ == "__main__":
    unittest.main()
