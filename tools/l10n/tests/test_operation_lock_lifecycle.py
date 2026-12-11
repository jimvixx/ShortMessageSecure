from __future__ import annotations

import fcntl
import multiprocessing
import time
import tempfile
import unittest

from pathlib import Path

from test_state_branches import create_git_repo, write_resources

from l10n_tool.operation_lock import (
    operation_lock,
    resolve_operation_lock_path,
)


def lock_worker(res_dir, ready):
    with operation_lock(Path(res_dir)):
        ready.set()
        time.sleep(30)


class OperationLockLifecycleTest(unittest.TestCase):

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)

        self.temp_root = Path(temp.name)
        self.root = self.temp_root / "repository"
        self.root.mkdir()

        create_git_repo(self.root)
        self.res_dir = write_resources(self.root)

    def assert_os_lock_is_held(self, res_dir):
        path = resolve_operation_lock_path(res_dir)

        with path.open("a+b") as probe:
            with self.assertRaises(BlockingIOError):
                fcntl.flock(
                    probe.fileno(),
                    fcntl.LOCK_EX | fcntl.LOCK_NB,
                )

    def assert_os_lock_is_free(self, res_dir):
        path = resolve_operation_lock_path(res_dir)

        with path.open("a+b") as probe:
            fcntl.flock(
                probe.fileno(),
                fcntl.LOCK_EX | fcntl.LOCK_NB,
            )

            fcntl.flock(
                probe.fileno(),
                fcntl.LOCK_UN,
            )

    def test_nested_lock_preserves_outer_lock(self):
        with operation_lock(self.res_dir):
            self.assert_os_lock_is_held(self.res_dir)

            with operation_lock(self.res_dir):
                self.assert_os_lock_is_held(self.res_dir)

            self.assert_os_lock_is_held(self.res_dir)

        self.assert_os_lock_is_free(self.res_dir)

    def test_exception_releases_operation_lock(self):
        with self.assertRaisesRegex(
            ValueError,
            "simulated failure",
        ):
            with operation_lock(self.res_dir):
                raise ValueError("simulated failure")

        self.assert_os_lock_is_free(self.res_dir)

        with operation_lock(self.res_dir):
            self.assert_os_lock_is_held(self.res_dir)

    def test_process_termination_releases_operation_lock(self):
        ctx = multiprocessing.get_context("spawn")

        ready = ctx.Event()

        process = ctx.Process(
            target=lock_worker,
            args=(
                str(self.res_dir),
                ready,
            ),
        )

        process.start()

        try:
            self.assertTrue(
                ready.wait(timeout=10),
                "Worker did not acquire the lock",
            )

            self.assert_os_lock_is_held(self.res_dir)

            with self.assertRaisesRegex(
                RuntimeError,
                "(?i)lock|busy|already running",
            ):
                with operation_lock(self.res_dir):
                    self.fail("Unexpected lock acquisition")

            process.terminate()
            process.join(timeout=10)

            self.assertFalse(process.is_alive())

            self.assert_os_lock_is_free(self.res_dir)

            with operation_lock(self.res_dir):
                self.assert_os_lock_is_held(self.res_dir)

        finally:

            if process.is_alive():
                process.kill()

            process.join(timeout=5)
            process.close()

    def test_standalone_resource_directory(self):
        standalone = self.temp_root / "standalone"
        standalone.mkdir()

        res_dir = write_resources(standalone)

        expected = (
            standalone
            / ".smsecure-l10n"
            / "operation.lock"
        )

        self.assertEqual(
            expected,
            resolve_operation_lock_path(res_dir),
        )

        with operation_lock(res_dir):
            self.assert_os_lock_is_held(res_dir)

        self.assert_os_lock_is_free(res_dir)


if __name__ == "__main__":
    unittest.main()
