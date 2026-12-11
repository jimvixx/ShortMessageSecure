from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

from test_state_branches import (
    create_git_repo,
    git,
    write_resources,
)

from l10n_tool.state import (
    open_state_session,
    resolve_state_path,
)
from l10n_tool.utils import save_json


class WorktreeStateTest(unittest.TestCase):

    def setUp(self) -> None:
        temp_dir = tempfile.TemporaryDirectory()
        self.addCleanup(temp_dir.cleanup)

        self.root = Path(temp_dir.name) / "repository"
        self.root.mkdir()

        create_git_repo(self.root)

        self.main_res = write_resources(self.root)

        self.branch = "feature/worktree"
        self.worktree = Path(temp_dir.name) / "feature-worktree"

        git(
            self.root,
            "worktree",
            "add",
            "-b",
            self.branch,
            str(self.worktree),
            "main",
        )

        self.feature_res = write_resources(self.worktree)

        self.shared_state_path = (
            self.root
            / ".git"
            / ".smsecure-l10n"
            / "state.json"
        )

    def seed_state(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)

        save_json(
            path,
            {
                "version": 2,
                "branches": {
                    "main": {
                        "base": {"string:hello": "main-hash"},
                        "langs": {},
                        "glossaries": {},
                    },
                },
            },
        )

    def test_worktrees_resolve_same_shared_state_path(self) -> None:
        main_path = resolve_state_path(
            self.main_res,
            "",
        )

        feature_path = resolve_state_path(
            self.feature_res,
            "",
        )

        self.assertEqual(main_path, feature_path)
        self.assertEqual(self.shared_state_path, main_path)

    def test_worktree_inherits_shared_parent_state(self) -> None:
        self.seed_state(self.shared_state_path)

        session = open_state_session(
            res_dir=self.feature_res,
            state_dir_arg="",
            from_branch="main",
        )

        self.assertEqual(self.branch, session.branch)
        self.assertEqual(self.worktree, session.project_root)
        self.assertEqual("main", session.branch_state["created_from"])

        self.assertEqual(
            "main-hash",
            session.branch_state["base"]["string:hello"],
        )

        session.branch_state["base"]["string:hello"] = "feature-hash"
        session.save()

        data = json.loads(
            self.shared_state_path.read_text(encoding="utf-8")
        )

        self.assertEqual(
            "main-hash",
            data["branches"]["main"]["base"]["string:hello"],
        )

        self.assertEqual(
            "feature-hash",
            data["branches"][self.branch]["base"]["string:hello"],
        )

    def test_state_dir_override_preserves_worktree_context(self) -> None:
        override_path = (
            self.root / ".smsecure-l10n" / "state.json"
        )

        self.seed_state(override_path)

        session = open_state_session(
            res_dir=self.feature_res,
            state_dir_arg=str(self.root),
            from_branch="main",
        )

        self.assertEqual(self.branch, session.branch)
        self.assertEqual(self.worktree, session.project_root)
        self.assertEqual(override_path, session.state_path)

        self.assertEqual(
            "main",
            session.branch_state["created_from"],
        )


    def test_interleaved_saves_preserve_different_branches(self) -> None:
        self.seed_state(self.shared_state_path)

        main_session = open_state_session(
            res_dir=self.main_res,
            state_dir_arg="",
        )

        feature_session = open_state_session(
            res_dir=self.feature_res,
            state_dir_arg="",
            from_branch="main",
        )

        main_session.branch_state["base"]["string:hello"] = "main-updated"
        feature_session.branch_state["base"]["string:hello"] = "feature-updated"

        main_session.save()
        feature_session.save()

        data = json.loads(
            self.shared_state_path.read_text(encoding="utf-8")
        )

        self.assertEqual(
            "main-updated",
            data["branches"]["main"]["base"]["string:hello"],
        )

        self.assertEqual(
            "feature-updated",
            data["branches"][self.branch]["base"]["string:hello"],
        )

    def test_interleaved_saves_detect_same_branch_conflict(self) -> None:
        self.seed_state(self.shared_state_path)

        session_a = open_state_session(
            res_dir=self.main_res,
            state_dir_arg="",
        )

        session_b = open_state_session(
            res_dir=self.main_res,
            state_dir_arg="",
        )

        session_a.branch_state["base"]["string:hello"] = "update-a"
        session_b.branch_state["base"]["string:hello"] = "update-b"

        session_a.save()

        original = self.shared_state_path.read_bytes()

        with self.assertRaisesRegex(RuntimeError, "(?i)conflict"):
            session_b.save()

        self.assertEqual(
            original,
            self.shared_state_path.read_bytes(),
        )


if __name__ == "__main__":
    unittest.main()
