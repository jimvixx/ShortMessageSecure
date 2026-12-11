from __future__ import annotations

import fcntl
import io
import json
import tempfile
import unittest

from contextlib import contextmanager, redirect_stdout
from pathlib import Path
from unittest.mock import patch

from test_state_branches import (
    create_git_repo,
    git,
    sync_args,
    write_resources,
)

import l10n_tool.commands.sync as sync_module

from l10n_tool.commands.sync import sync_command
from l10n_tool.commands.translate import translate_command
from l10n_tool.utils import save_json


class OperationLockTest(unittest.TestCase):

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)

        self.root = Path(temp.name) / "repository"
        self.root.mkdir()
        create_git_repo(self.root)

        self.main_res = write_resources(self.root)

        self.feature = Path(temp.name) / "feature-worktree"
        self.branch = "feature/operation-lock"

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

        self.state_root = self.root / ".git"
        self.state_path = (
            self.state_root / ".smsecure-l10n" / "state.json"
        )

        sync_command(
            sync_args(self.main_res, self.state_root)
        )

    @contextmanager
    def hold_operation_lock(self, checkout):
        git_dir = Path(
            git(checkout, "rev-parse", "--absolute-git-dir")
        )

        lock_path = (
            git_dir / ".smsecure-l10n" / "operation.lock"
        )

        lock_path.parent.mkdir(parents=True, exist_ok=True)

        with lock_path.open("a+b") as lock_file:
            fcntl.flock(
                lock_file.fileno(),
                fcntl.LOCK_EX | fcntl.LOCK_NB,
            )

            try:
                yield
            finally:
                fcntl.flock(
                    lock_file.fileno(),
                    fcntl.LOCK_UN,
                )

    def translate_args(self, *, sync=False):
        args = sync_args(self.main_res, self.state_root)

        vars(args).update(
            status="missing",
            deepl_key="test-key",
            deepl_base_url="https://example.invalid",
            sleep_ms=0,
            verbose=False,
            sync=sync,
            glossary_sync=False,
        )

        return args

    def snapshot_xml(self, res_dir):
        return {
            str(path.relative_to(res_dir)): path.read_bytes()
            for path in res_dir.rglob("*.xml")
        }

    def test_sync_rejects_busy_worktree_with_other_state_dir(self):
        alternate_root = self.root / "alternate-state"
        alternate_path = (
            alternate_root / ".smsecure-l10n" / "state.json"
        )

        save_json(
            alternate_path,
            json.loads(
                self.state_path.read_text(encoding="utf-8")
            ),
        )

        original_state = alternate_path.read_bytes()
        original_xml = self.snapshot_xml(self.main_res)

        with self.hold_operation_lock(self.root):
            with self.assertRaisesRegex(
                RuntimeError,
                "(?i)lock|busy|already running",
            ):
                sync_command(
                    sync_args(self.main_res, alternate_root)
                )

        self.assertEqual(
            original_state,
            alternate_path.read_bytes(),
        )

        self.assertEqual(
            original_xml,
            self.snapshot_xml(self.main_res),
        )

    def test_translate_rejects_busy_worktree_before_api_call(self):
        original_state = self.state_path.read_bytes()
        original_xml = self.snapshot_xml(self.main_res)

        with self.hold_operation_lock(self.root):
            with patch(
                "l10n_tool.commands.translate."
                "deepl_get_supported_target_langs",
                return_value=[],
            ) as deepl:
                with self.assertRaisesRegex(
                    RuntimeError,
                    "(?i)lock|busy|already running",
                ):
                    translate_command(self.translate_args())

                deepl.assert_not_called()

        self.assertEqual(
            original_state,
            self.state_path.read_bytes(),
        )

        self.assertEqual(
            original_xml,
            self.snapshot_xml(self.main_res),
        )

    def test_other_worktree_can_sync_while_main_is_locked(self):
        with self.hold_operation_lock(self.root):
            sync_command(
                sync_args(
                    self.feature_res,
                    self.state_root,
                    from_branch="main",
                )
            )

        state = json.loads(
            self.state_path.read_text(encoding="utf-8")
        )

        self.assertIn(self.branch, state["branches"])

    def test_translate_with_nested_sync(self):
        output = io.StringIO()

        with patch(
            "l10n_tool.commands.translate."
            "deepl_get_supported_target_langs",
            return_value=[],
        ):
            with redirect_stdout(output):
                result = translate_command(
                    self.translate_args(sync=True)
                )

        self.assertEqual(0, result)

        self.assertIn(
            "[SYNC] Running sync before translate...",
            output.getvalue(),
        )

        self.assertIn(
            "[SYNC] Running sync after translate...",
            output.getvalue(),
        )

    def test_sync_validates_state_before_preparing_base_xml(self):
        with patch(
            "l10n_tool.commands.sync.open_state_session",
            side_effect=SystemExit("state unavailable"),
        ):
            with patch(
                "l10n_tool.commands.sync._prepare_base_for_sync",
                wraps=sync_module._prepare_base_for_sync,
            ) as prepare:
                with self.assertRaisesRegex(
                    SystemExit,
                    "state unavailable",
                ):
                    sync_command(
                        sync_args(
                            self.main_res,
                            self.state_root,
                        )
                    )

                prepare.assert_not_called()


    def remove_key_args(self):
        from argparse import Namespace

        return Namespace(
            res=str(self.main_res),
            project_root=str(self.root),
            key="hello",
            interactive=False,
            loop=False,
            apply=True,
            force=False,
        )

    def unused_keys_args(self):
        from argparse import Namespace

        return Namespace(
            res=str(self.main_res),
            project_root=str(self.root),
            interactive=True,
            apply=True,
            yes=True,
            limit=200,
        )

    def test_remove_key_rejects_busy_worktree(self):
        from l10n_tool.commands import remove_key

        original_xml = self.snapshot_xml(self.main_res)

        with patch.object(
            remove_key, "scan_usage", return_value=[]
        ):
            with self.hold_operation_lock(self.root):
                with self.assertRaisesRegex(
                    RuntimeError,
                    "(?i)lock|busy|already running",
                ):
                    remove_key.command(
                        self.remove_key_args()
                    )

        self.assertEqual(
            original_xml,
            self.snapshot_xml(self.main_res),
        )

    def test_unused_keys_rejects_busy_worktree(self):
        from types import SimpleNamespace
        from l10n_tool.commands import unused_keys

        original_xml = self.snapshot_xml(self.main_res)

        usage = SimpleNamespace(
            strict_files=[],
            soft_files=[],
            examples_soft=[],
        )

        with patch.object(
            unused_keys,
            "scan_usage_with_context",
            return_value=usage,
        ):
            with patch.object(
                unused_keys,
                "_prompt_action",
                return_value="delete",
            ) as prompt:
                with self.hold_operation_lock(self.root):
                    with self.assertRaisesRegex(
                        RuntimeError,
                        "(?i)lock|busy|already running",
                    ):
                        unused_keys.command(
                            self.unused_keys_args()
                        )

                prompt.assert_not_called()

        self.assertEqual(
            original_xml,
            self.snapshot_xml(self.main_res),
        )

    def test_remove_key_works_when_unlocked(self):
        from l10n_tool.commands import remove_key

        with patch.object(
            remove_key, "scan_usage", return_value=[]
        ):
            result = remove_key.command(
                self.remove_key_args()
            )

        self.assertEqual(0, result)

        self.assertFalse(
            remove_key.find_key_hits(
                self.main_res, "hello"
            )
        )

    def test_unused_keys_works_when_unlocked(self):
        from types import SimpleNamespace
        from l10n_tool.commands import unused_keys

        usage = SimpleNamespace(
            strict_files=[],
            soft_files=[],
            examples_soft=[],
        )

        with patch.object(
            unused_keys,
            "scan_usage_with_context",
            return_value=usage,
        ):
            with patch.object(
                unused_keys,
                "_prompt_action",
                return_value="delete",
            ):
                result = unused_keys.command(
                    self.unused_keys_args()
                )

        self.assertEqual(0, result)

        self.assertFalse(
            unused_keys.find_key_hits(
                self.main_res, "hello"
            )
        )


if __name__ == "__main__":
    unittest.main()
