from __future__ import annotations

import fcntl
import json
import multiprocessing
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from test_state_branches import create_git_repo, git, write_resources

from l10n_tool.state import open_state_session
from l10n_tool.utils import save_json


def worker(res_dir, value, barrier, results):
    session = open_state_session(
        res_dir=Path(res_dir),
        state_dir_arg="",
        from_branch="main",
    )

    session.branch_state["base"]["string:hello"] = value

    # Both processes must load state before either saves.
    barrier.wait(timeout=15)

    try:
        session.save()
    except RuntimeError as exc:
        if "conflict" not in str(exc).lower():
            raise
        results.put("conflict")
    else:
        results.put("saved")


class StateConcurrencyTest(unittest.TestCase):

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)

        self.root = Path(temp.name) / "repository"
        self.root.mkdir()
        create_git_repo(self.root)

        self.main_res = write_resources(self.root)

        self.feature = Path(temp.name) / "feature-worktree"

        git(
            self.root,
            "worktree",
            "add",
            "-b",
            "feature/concurrent",
            str(self.feature),
            "main",
        )

        self.feature_res = write_resources(self.feature)

        self.state_path = (
            self.root / ".git" / ".smsecure-l10n" / "state.json"
        )

        save_json(
            self.state_path,
            {
                "version": 2,
                "branches": {
                    "main": {
                        "base": {"string:hello": "original"},
                        "langs": {},
                        "glossaries": {},
                    },
                },
            },
        )

    def read_state(self):
        return json.loads(
            self.state_path.read_text(encoding="utf-8")
        )

    def run_workers(self, res_a, res_b):
        ctx = multiprocessing.get_context("spawn")
        barrier = ctx.Barrier(2)
        results = ctx.Queue()

        processes = [
            ctx.Process(
                target=worker,
                args=(str(res_a), "update-a", barrier, results),
            ),
            ctx.Process(
                target=worker,
                args=(str(res_b), "update-b", barrier, results),
            ),
        ]

        try:
            for process in processes:
                process.start()

            for process in processes:
                process.join(timeout=20)
                self.assertFalse(
                    process.is_alive(),
                    "Worker did not finish",
                )
                self.assertEqual(0, process.exitcode)

            return sorted([
                results.get(timeout=5),
                results.get(timeout=5),
            ])

        finally:
            for process in processes:
                if process.pid is not None:
                    if process.is_alive():
                        process.terminate()
                    process.join(timeout=5)

            results.close()
            results.join_thread()

    def test_processes_preserve_different_branches(self):
        results = self.run_workers(
            self.main_res,
            self.feature_res,
        )

        self.assertEqual(["saved", "saved"], results)

        branches = self.read_state()["branches"]

        self.assertEqual(
            "update-a",
            branches["main"]["base"]["string:hello"],
        )
        self.assertEqual(
            "update-b",
            branches["feature/concurrent"]["base"]["string:hello"],
        )

    def test_processes_detect_same_branch_conflict(self):
        results = self.run_workers(
            self.main_res,
            self.main_res,
        )

        self.assertEqual(["conflict", "saved"], results)

        value = self.read_state()["branches"]["main"]["base"]["string:hello"]

        self.assertIn(value, {"update-a", "update-b"})

    def test_save_failure_releases_lock(self):
        session = open_state_session(
            res_dir=self.main_res,
            state_dir_arg="",
        )

        session.branch_state["base"]["string:hello"] = "updated"

        original = self.state_path.read_bytes()
        lock_path = self.state_path.with_name("state.lock")

        def fail_while_locked(path, data):
            # A separate file descriptor must not acquire
            # the lock while the save operation holds it.
            with lock_path.open("a+b") as probe:
                with self.assertRaises(BlockingIOError):
                    fcntl.flock(
                        probe.fileno(),
                        fcntl.LOCK_EX | fcntl.LOCK_NB,
                    )

            raise OSError("simulated write failure")

        with patch(
            "l10n_tool.state.save_json",
            side_effect=fail_while_locked,
        ):
            with self.assertRaisesRegex(OSError, "simulated"):
                session.save()

        self.assertEqual(original, self.state_path.read_bytes())

        # Verify that another descriptor can acquire the lock.
        with lock_path.open("a+b") as lock_file:
            fcntl.flock(
                lock_file.fileno(),
                fcntl.LOCK_EX | fcntl.LOCK_NB,
            )
            fcntl.flock(lock_file.fileno(), fcntl.LOCK_UN)

        # Retrying the same session must succeed.
        session.save()

        self.assertEqual(
            "updated",
            self.read_state()["branches"]["main"]["base"]["string:hello"],
        )

    def test_session_can_save_multiple_times(self):
        session = open_state_session(
            res_dir=self.main_res,
            state_dir_arg="",
        )

        session.branch_state["base"]["string:hello"] = "first"
        session.save()

        session.branch_state["base"]["string:hello"] = "second"
        session.save()

        self.assertEqual(
            "second",
            self.read_state()["branches"]["main"]["base"]["string:hello"],
        )


if __name__ == "__main__":
    unittest.main()
