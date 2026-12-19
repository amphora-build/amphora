#!/usr/bin/env python3
"""Unit tests for read-only tools/amphora.py status cockpit."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import amphora as cli  # noqa: E402


class AmphoraStatusTest(unittest.TestCase):
    def test_offline_status_runs_cleanly_on_repo(self) -> None:
        report = cli.collect_status(offline=True, skip_adb=True)
        self.assertIn(report["overall"], ("OK", "ATTENTION"))
        self.assertTrue(report["identity"]["recipe_id"])
        self.assertTrue(report["identity"]["recipe_runtime"].startswith("amphora-wine-"))
        self.assertEqual(report["drift"]["catalog_status"], "PASS")
        self.assertTrue(report["repos"]["amphora"]["present"])
        rendered = cli.render_human(report)
        self.assertIn("=== Amphora Status:", rendered)
        self.assertIn("[Runtime Identity Chain]", rendered)

    def test_tree_equivalence_detects_identical_trees_with_different_commits(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "fake-repo"
            repo.mkdir()
            env = {
                "GIT_AUTHOR_NAME": "Test",
                "GIT_AUTHOR_EMAIL": "t@example.com",
                "GIT_COMMITTER_NAME": "Test",
                "GIT_COMMITTER_EMAIL": "t@example.com",
                "PATH": "/usr/bin:/bin:/opt/homebrew/bin",
            }
            subprocess.run(["git", "init", "-q"], cwd=repo, check=True, env=env)
            (repo / "a.txt").write_text("hello\n", encoding="utf-8")
            subprocess.run(["git", "add", "a.txt"], cwd=repo, check=True, env=env)
            subprocess.run(["git", "commit", "-q", "-m", "c1"], cwd=repo, check=True, env=env)
            c1 = subprocess.run(["git", "rev-parse", "HEAD"], cwd=repo, capture_output=True, text=True, check=True).stdout.strip()

            # Create a second commit with the exact same tree (empty commit) -> different SHA, same ^{tree}.
            subprocess.run(["git", "commit", "-q", "--allow-empty", "-m", "c2"], cwd=repo, check=True, env=env)
            c2 = subprocess.run(["git", "rev-parse", "HEAD"], cwd=repo, capture_output=True, text=True, check=True).stdout.strip()
            self.assertNotEqual(c1, c2)

            exact = cli.check_pin_alignment(repo, c2)
            self.assertEqual(exact["status"], "exact")

            tree_eq = cli.check_pin_alignment(repo, c1)
            self.assertEqual(tree_eq["status"], "tree_equal")

            # Now mutate the file -> true mismatch.
            (repo / "a.txt").write_text("changed\n", encoding="utf-8")
            subprocess.run(["git", "commit", "-q", "-am", "c3"], cwd=repo, check=True, env=env)
            mismatch = cli.check_pin_alignment(repo, c1)
            self.assertEqual(mismatch["status"], "mismatch")

    def test_cli_json_roundtrip(self) -> None:
        script = str(Path(__file__).resolve().parent / "amphora.py")
        proc = subprocess.run(
            [sys.executable, script, "status", "--offline", "--no-adb", "--json"],
            capture_output=True,
            text=True,
            timeout=15,
            check=True,
        )
        data = json.loads(proc.stdout)
        self.assertIn("overall", data)
        self.assertIn("identity", data)
        self.assertIn("repos", data)


if __name__ == "__main__":
    unittest.main()
