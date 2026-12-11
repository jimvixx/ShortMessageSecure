from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from test_state_branches import create_git_repo, git, write_resources

from l10n_tool.state import resolve_state_path
from l10n_tool.utils import save_json


CLI = Path(__file__).resolve().parents[1] / "l10n_sync.py"


class SharedStateMigrationTest(unittest.TestCase):

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)

        self.root = Path(temp.name) / "repository"
        self.root.mkdir()
        create_git_repo(self.root)

        self.main_res = write_resources(self.root)

        self.feature = Path(temp.name) / "feature-worktree"
        self.branch = "feature/migration"

        git(
            self.root,
            "worktree",
            "add",
            "-b",
            self.branch,
            str(self.feature),
            "main",
        )

        self.feature_res = write_resources(self.feature)

        self.main_state_path = (
            self.root / ".smsecure-l10n" / "state.json"
        )

        self.feature_state_path = (
            self.feature / ".smsecure-l10n" / "state.json"
        )

        self.shared_state_path = (
            self.root / ".git" / ".smsecure-l10n" / "state.json"
        )

        self.main_state = {
            "base": {"string:hello": "main-hash"},
            "langs": {
                "de": {
                    "string:hello": {
                        "status": "ok",
                        "translation_hash": "translation-hash",
                    }
                }
            },
            "glossaries": {
                "de": {"id": "test-glossary"},
            },
            "custom_metadata": {"preserve": True},
        }

        self.feature_state = {
            "created_from": "main",
            "base": {"string:hello": "feature-hash"},
            "langs": {},
            "glossaries": {},
        }

        save_json(
            self.main_state_path,
            {
                "version": 2,
                "branches": {
                    "main": self.main_state,
                },
            },
        )

        save_json(
            self.feature_state_path,
            {
                "version": 2,
                "branches": {
                    "main": self.main_state,
                    self.branch: self.feature_state,
                },
            },
        )

    def migrate(self, *, apply=False):
        command = [
            sys.executable,
            str(CLI),
            "migrate-state",
            "--res",
            str(self.feature_res),
        ]

        if apply:
            command.append("--apply")

        return subprocess.run(
            command,
            cwd=self.feature,
            capture_output=True,
            text=True,
            timeout=15,
        )

    def assert_success(self, result):
        self.assertEqual(
            0,
            result.returncode,
            result.stdout + result.stderr,
        )

    def assert_rejected(self, result, pattern):
        output = result.stdout + result.stderr

        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("invalid choice", output)
        self.assertIn("[MIGRATION] ERROR:", output)
        self.assertRegex(output, pattern)

    def test_dry_run_does_not_create_shared_state(self):
        original_main = self.main_state_path.read_bytes()
        original_feature = self.feature_state_path.read_bytes()

        result = self.migrate()

        self.assert_success(result)
        self.assertRegex(
            result.stdout,
            "(?i)dry.run",
        )

        self.assertFalse(self.shared_state_path.exists())

        self.assertEqual(
            original_main,
            self.main_state_path.read_bytes(),
        )

        self.assertEqual(
            original_feature,
            self.feature_state_path.read_bytes(),
        )

    def test_apply_merges_and_preserves_all_branch_metadata(self):
        original_main = self.main_state_path.read_bytes()
        original_feature = self.feature_state_path.read_bytes()

        result = self.migrate(apply=True)
        self.assert_success(result)

        shared = json.loads(
            self.shared_state_path.read_text(encoding="utf-8")
        )

        self.assertEqual(
            {
                "version": 2,
                "branches": {
                    "main": self.main_state,
                    self.branch: self.feature_state,
                },
            },
            shared,
        )

        self.assertEqual(
            original_main,
            self.main_state_path.read_bytes(),
        )

        self.assertEqual(
            original_feature,
            self.feature_state_path.read_bytes(),
        )

        self.assertEqual(
            0o600,
            self.shared_state_path.stat().st_mode & 0o777,
        )

    def test_repeated_migration_is_idempotent(self):
        self.assert_success(self.migrate(apply=True))

        original = self.shared_state_path.read_bytes()
        original_mtime = self.shared_state_path.stat().st_mtime_ns

        self.assert_success(self.migrate(apply=True))

        self.assertEqual(
            original,
            self.shared_state_path.read_bytes(),
        )

        self.assertEqual(
            original_mtime,
            self.shared_state_path.stat().st_mtime_ns,
        )

    def test_conflicting_source_branches_are_rejected(self):
        state = json.loads(
            self.feature_state_path.read_text(encoding="utf-8")
        )

        state["branches"]["main"]["base"]["string:hello"] = "conflict"

        save_json(self.feature_state_path, state)

        original_main = self.main_state_path.read_bytes()
        original_feature = self.feature_state_path.read_bytes()

        result = self.migrate(apply=True)

        self.assert_rejected(result, "(?i)conflict")

        self.assertFalse(self.shared_state_path.exists())

        self.assertEqual(
            original_main,
            self.main_state_path.read_bytes(),
        )

        self.assertEqual(
            original_feature,
            self.feature_state_path.read_bytes(),
        )

    def test_existing_shared_state_conflict_is_rejected(self):
        save_json(
            self.shared_state_path,
            {
                "version": 2,
                "branches": {
                    "main": {
                        "base": {
                            "string:hello": "newer-shared-value",
                        },
                        "langs": {},
                        "glossaries": {},
                    },
                },
            },
        )

        original = self.shared_state_path.read_bytes()

        result = self.migrate(apply=True)

        self.assert_rejected(result, "(?i)conflict")

        self.assertEqual(
            original,
            self.shared_state_path.read_bytes(),
        )

    def test_invalid_source_state_is_rejected(self):
        for raw in (
            b"{broken json",
            b'{"version": 999, "branches": {}}',
            b'{"version": 2, "branches": []}',
            b'{"version": 2, "branches": {"main": null}}',
        ):
            with self.subTest(raw=raw):
                self.feature_state_path.write_bytes(raw)

                result = self.migrate(apply=True)

                self.assert_rejected(
                    result,
                    "(?i)invalid|unsupported|malformed|version|JSON",
                )

                self.assertFalse(
                    self.shared_state_path.exists()
                )

                self.assertEqual(
                    raw,
                    self.feature_state_path.read_bytes(),
                )

    def test_unmigrated_state_in_other_worktree_is_detected(self):
        # Only the main checkout contains the old database.
        self.feature_state_path.unlink()

        with self.assertRaisesRegex(SystemExit, "(?i)migration"):
            resolve_state_path(
                self.feature_res,
                "",
            )

        self.assertFalse(self.shared_state_path.exists())


    def assert_invalid_session_state(self, raw):
        from l10n_tool.state import open_state_session

        self.main_state_path.write_bytes(raw)

        for read_only in (False, True):
            with self.subTest(read_only=read_only):
                with self.assertRaisesRegex(
                    SystemExit,
                    "(?i)invalid|unsupported|version|JSON|object",
                ):
                    open_state_session(
                        res_dir=self.main_res,
                        state_dir_arg=str(self.root),
                        read_only=read_only,
                    )

                self.assertEqual(
                    raw,
                    self.main_state_path.read_bytes(),
                )

                self.assertFalse(
                    list(
                        self.main_state_path.parent.glob(
                            "state.json.legacy-backup*"
                        )
                    )
                )

    def test_session_rejects_unknown_state_version(self):
        self.assert_invalid_session_state(
            b'{"version": 999, "branches": {}}'
        )

    def test_session_rejects_malformed_v2_state(self):
        self.assert_invalid_session_state(
            b'{"version": 2, "branches": []}'
        )

    def test_session_rejects_existing_null_state(self):
        self.assert_invalid_session_state(b'null')


    def test_session_rejects_duplicate_json_keys(self):
        for raw in (
            b'{"version": 2, "version": 2, "branches": {}}',
            b'{"version": 2, "branches": {"main": {}, "main": {}}}',
            b'{"base": {}, "base": {}}',
        ):
            with self.subTest(raw=raw):
                self.assert_invalid_session_state(raw)

    def test_session_rejects_non_finite_json_numbers(self):
        for value in (b"NaN", b"Infinity", b"-Infinity", b"1e999"):
            raw = (
                b'{"version": 2, "branches": {"main": '
                b'{"custom_metadata": ' + value + b'}}}'
            )

            with self.subTest(value=value):
                self.assert_invalid_session_state(raw)

    def test_save_rejects_duplicate_keys_in_latest_state(self):
        from l10n_tool.state import open_state_session

        session = open_state_session(
            res_dir=self.main_res,
            state_dir_arg=str(self.root),
        )

        original = self.main_state_path.read_bytes()

        # Insert a duplicate key without changing the value
        # returned by a permissive JSON parser.
        corrupted = b'{"version": 2,' + original.lstrip()[1:]

        self.main_state_path.write_bytes(corrupted)

        session.branch_state["base"]["string:hello"] = "updated"

        with self.assertRaisesRegex(
            SystemExit,
            "(?i)invalid|duplicate|JSON",
        ):
            session.save()

        self.assertEqual(
            corrupted,
            self.main_state_path.read_bytes(),
        )


    def test_save_rejects_non_finite_numbers(self):
        from l10n_tool.state import open_state_session

        session = open_state_session(
            res_dir=self.main_res,
            state_dir_arg=str(self.root),
        )

        original = self.main_state_path.read_bytes()

        for value in (float("nan"), float("inf"), float("-inf")):
            with self.subTest(value=value):
                session.branch_state["custom_metadata"] = {
                    "number": value,
                }

                with self.assertRaises(ValueError):
                    session.save()

                self.assertEqual(
                    original,
                    self.main_state_path.read_bytes(),
                )

        # A failed serialization must not prevent a later save.
        session.branch_state["custom_metadata"] = {
            "number": 1.5,
        }

        session.save()

        state = json.loads(
            self.main_state_path.read_text(encoding="utf-8")
        )

        self.assertEqual(
            1.5,
            state["branches"]["main"]["custom_metadata"]["number"],
        )


if __name__ == "__main__":
    unittest.main()
