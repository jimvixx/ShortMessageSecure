from __future__ import annotations

import os
import threading

from contextlib import contextmanager
from functools import wraps
from pathlib import Path

from .constants import STATE_DIR
from .state import find_project_root_by_git, _run_git


_thread_state = threading.local()


def resolve_operation_lock_path(res_dir: Path) -> Path:
    res_dir = res_dir.expanduser().resolve()

    try:
        project_root = find_project_root_by_git(res_dir)
    except SystemExit:
        # Preserve standalone resource-directory support.
        return res_dir.parent / STATE_DIR / "operation.lock"

    git_dir = _run_git(
        project_root,
        "rev-parse",
        "--absolute-git-dir",
    )

    if not git_dir:
        raise RuntimeError(
            f"Cannot determine Git directory: {project_root}"
        )

    return Path(git_dir).resolve() / STATE_DIR / "operation.lock"


@contextmanager
def operation_lock(res_dir: Path):
    try:
        import fcntl
    except ImportError as exc:
        raise RuntimeError(
            "Localization operation locking requires fcntl"
        ) from exc

    lock_path = resolve_operation_lock_path(res_dir)

    # Reentrancy is limited to the current process and thread.
    if getattr(_thread_state, "pid", None) != os.getpid():
        _thread_state.pid = os.getpid()
        _thread_state.held = set()

    held = _thread_state.held

    if lock_path in held:
        yield
        return

    lock_path.parent.mkdir(parents=True, exist_ok=True)

    fd = os.open(
        lock_path,
        os.O_CREAT | os.O_RDWR,
        0o600,
    )

    with os.fdopen(fd, "a+b") as lock_file:
        try:
            fcntl.flock(
                lock_file.fileno(),
                fcntl.LOCK_EX | fcntl.LOCK_NB,
            )
        except BlockingIOError as exc:
            raise RuntimeError(
                "Localization operation already running "
                f"in this worktree: {lock_path}"
            ) from exc

        held.add(lock_path)

        try:
            yield
        finally:
            held.remove(lock_path)
            fcntl.flock(
                lock_file.fileno(),
                fcntl.LOCK_UN,
            )


def operation_locked(command):
    @wraps(command)
    def wrapped(args):
        res_dir = Path(args.res).expanduser().resolve()

        # Let the command report invalid resource paths.
        if not res_dir.is_dir():
            return command(args)

        with operation_lock(res_dir):
            return command(args)

    return wrapped
