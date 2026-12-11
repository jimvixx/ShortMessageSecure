# l10n_tool/state.py
# -*- coding: utf-8 -*-

from __future__ import annotations

import copy
import json
import math
import os
import re
import subprocess
from contextlib import contextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Dict, Optional, Tuple

from .constants import STATE_DIR, STATE_FILE
from .utils import save_json


DEFAULT_BRANCH_STATE: Dict[str, Any] = {
    "base": {},
    "langs": {},
    "glossaries": {},
}

_CREATED_FROM_RE = re.compile(r"^branch: Created from (?P<source>.+)$")


def empty_branch_state() -> Dict[str, Any]:
    return copy.deepcopy(DEFAULT_BRANCH_STATE)


def find_project_root_by_git(start: Path) -> Path:
    current = start.expanduser().resolve()

    if current.is_file():
        current = current.parent

    while True:
        if (current / ".git").exists():
            return current

        if current.parent == current:
            raise SystemExit(
                "Could not find project root by walking up to locate '.git'. "
                "Use --state-dir to specify where state should be stored."
            )

        current = current.parent


def resolve_project_root(res_dir: Path, state_dir_arg: str) -> Path:
    """Resolve the current checkout independently of state storage."""
    try:
        return find_project_root_by_git(res_dir)
    except SystemExit:
        if state_dir_arg:
            # Preserve explicit state-directory support outside Git.
            return Path(state_dir_arg).expanduser().resolve()
        raise


def resolve_git_common_dir(project_root: Path) -> Path:
    """Resolve the Git directory shared by all linked worktrees."""
    common_dir = _run_git(
        project_root,
        "rev-parse",
        "--path-format=absolute",
        "--git-common-dir",
    )

    if not common_dir:
        raise SystemExit(
            f"Could not determine Git common directory: {project_root}. "
            "Use --state-dir to specify where state should be stored."
        )

    return Path(common_dir).resolve()


def legacy_state_paths(project_root: Path) -> list[Path]:
    """Find old state locations in all registered Git worktrees."""
    try:
        output = subprocess.check_output(
            [
                "git", "-C", str(project_root),
                "worktree", "list", "--porcelain", "-z",
            ],
            stderr=subprocess.PIPE,
        )
    except (OSError, subprocess.CalledProcessError) as exc:
        raise SystemExit(
            f"Cannot enumerate Git worktrees: {project_root}"
        ) from exc

    paths = []

    for field in output.split(b"\0"):
        if field.startswith(b"worktree "):
            checkout = Path(os.fsdecode(field[len(b"worktree "):]))
            paths.append(checkout / STATE_DIR / STATE_FILE)

    return list(dict.fromkeys(paths))


def resolve_state_path(res_dir: Path, state_dir_arg: str) -> Path:
    """Resolve state storage independently of the current Git branch."""
    if state_dir_arg:
        state_root = Path(state_dir_arg).expanduser().resolve()
        return state_root / STATE_DIR / STATE_FILE

    project_root = resolve_project_root(res_dir, "")
    state_root = resolve_git_common_dir(project_root)

    state_path = state_root / STATE_DIR / STATE_FILE
    if not state_path.exists():
        for legacy_path in legacy_state_paths(project_root):
            if legacy_path.exists():
                raise SystemExit(
                    f"Existing localization state requires migration: {legacy_path}. "
                    f"Target state path: {state_path}. "
                    "Run migrate-state before using shared state."
                )

    return state_path


def _run_git(project_root: Path, *args: str) -> Optional[str]:
    try:
        result = subprocess.run(
            ["git", "-C", str(project_root), *args],
            check=False,
            capture_output=True,
            text=True,
        )
    except OSError:
        return None

    if result.returncode != 0:
        return None

    value = result.stdout.strip()
    return value or None


def current_branch_name(project_root: Path) -> str:
    branch = _run_git(project_root, "symbolic-ref", "--quiet", "--short", "HEAD")
    if branch:
        return branch

    commit = _run_git(project_root, "rev-parse", "--short=12", "HEAD") or "unknown"
    return f"detached/{commit}"


def _normalize_branch_candidate(candidate: str) -> str:
    value = candidate.strip()
    if value.startswith("refs/heads/"):
        return value[len("refs/heads/"):]
    return value


def infer_parent_branch(
    project_root: Path,
    branch: str,
    available_branches: Dict[str, Any],
) -> Optional[str]:
    """Infer only an explicit Git branch-creation parent from the reflog."""
    subjects = _run_git(
        project_root,
        "reflog",
        "show",
        "--format=%gs",
        branch,
    )
    if not subjects:
        return None

    candidates = []
    for subject in subjects.splitlines():
        match = _CREATED_FROM_RE.match(subject.strip())
        if not match:
            continue

        candidate = _normalize_branch_candidate(match.group("source"))
        if candidate == branch or candidate not in available_branches:
            continue
        if candidate not in candidates:
            candidates.append(candidate)

    if len(candidates) == 1:
        return candidates[0]
    return None


def _backup_legacy_state(path: Path) -> Path:
    """Create a non-overwriting byte-for-byte backup of a legacy state file."""
    for index in range(1000):
        suffix = ".legacy-backup" if index == 0 else f".legacy-backup.{index}"
        backup_path = path.with_name(path.name + suffix)
        try:
            fd = os.open(
                backup_path,
                os.O_CREAT | os.O_EXCL | os.O_WRONLY,
                0o600,
            )
        except FileExistsError:
            continue

        try:
            with os.fdopen(fd, "wb") as backup_file:
                backup_file.write(path.read_bytes())
                backup_file.flush()
                os.fsync(backup_file.fileno())
        except Exception:
            try:
                backup_path.unlink()
            except FileNotFoundError:
                pass
            raise

        return backup_path

    raise SystemExit(f"Could not create a non-overwriting backup for legacy state: {path}")


def _is_v2_state(raw: Any) -> bool:
    return (
        isinstance(raw, dict)
        and type(raw.get("version")) is int
        and raw["version"] == 2
        and isinstance(raw.get("branches"), dict)
    )


def _unique_json_object(pairs):
    result = {}

    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate JSON key: {key!r}")

        result[key] = value

    return result


def _reject_json_constant(value):
    raise ValueError(f"Invalid JSON constant: {value}")


def _parse_finite_float(value):
    number = float(value)

    if not math.isfinite(number):
        raise ValueError(f"Non-finite JSON number: {value}")

    return number


def load_state_checked(
    path: Path,
    *,
    require_v2: bool = False,
) -> Any:
    """Distinguish missing state from invalid or unsupported JSON."""
    try:
        text = path.read_text(encoding="utf-8")

        raw = json.loads(
            text,
            object_pairs_hook=_unique_json_object,
            parse_constant=_reject_json_constant,
            parse_float=_parse_finite_float,
        )

    except FileNotFoundError:
        return None

    except (ValueError, UnicodeError) as exc:
        raise SystemExit(
            f"Invalid localization state JSON: {path}: {exc}"
        ) from exc

    if not isinstance(raw, dict):
        raise SystemExit(
            f"Invalid localization state: expected JSON object: {path}"
        )

    # A versioned or branch-aware file must never be treated
    # as an unversioned legacy state.
    if require_v2 or "version" in raw or "branches" in raw:
        version = raw.get("version")

        if type(version) is not int or version != 2:
            raise SystemExit(
                f"Unsupported localization state version "
                f"{version!r}: {path}"
            )

        if not _is_v2_state(raw):
            raise SystemExit(
                f"Invalid State v2 structure: {path}"
            )

        for branch, data in raw["branches"].items():
            if not branch or not isinstance(data, dict):
                raise SystemExit(
                    f"Invalid state branch {branch!r}: {path}"
                )

            for section in ("base", "langs", "glossaries"):
                if section in data and not isinstance(
                    data[section], dict
                ):
                    raise SystemExit(
                        f"Invalid state section {section!r} "
                        f"in branch {branch!r}: {path}"
                    )

    return raw


def _require_branch_state(branches: Dict[str, Any], branch: str) -> Dict[str, Any]:
    value = branches.get(branch)
    if not isinstance(value, dict):
        raise SystemExit(f"State branch {branch!r} must contain a JSON object.")
    return value


def _select_parent_branch(
    *,
    project_root: Path,
    branch: str,
    branches: Dict[str, Any],
    from_branch: str,
) -> Tuple[str, str]:
    if from_branch:
        if from_branch == branch:
            raise SystemExit("--from-branch must name a different branch.")
        if from_branch not in branches:
            raise SystemExit(
                f"Cannot inherit {branch!r} from {from_branch!r}: that branch has no state. "
                "Run the localization tool on the source branch first, or choose an existing state branch."
            )
        return from_branch, "--from-branch"

    inferred = infer_parent_branch(project_root, branch, branches)
    if inferred:
        return inferred, "Git reflog"

    raise SystemExit(
        f"Cannot determine the parent branch for {branch!r}. "
        "Use --from-branch BRANCH with a branch already present in state.json."
    )


@contextmanager
def state_write_lock(state_path: Path):
    """Serialize writes to a localization state file."""
    try:
        import fcntl
    except ImportError as exc:
        raise RuntimeError(
            "Localization state locking requires fcntl on this platform"
        ) from exc

    state_path.parent.mkdir(parents=True, exist_ok=True)
    lock_path = state_path.with_name("state.lock")

    fd = os.open(
        lock_path,
        os.O_CREAT | os.O_RDWR,
        0o600,
    )

    with os.fdopen(fd, "a+b") as lock_file:
        fcntl.flock(lock_file.fileno(), fcntl.LOCK_EX)

        try:
            yield
        finally:
            fcntl.flock(lock_file.fileno(), fcntl.LOCK_UN)


@dataclass
class StateSession:
    state_path: Path
    project_root: Path
    branch: str
    root_state: Dict[str, Any]
    branch_state: Dict[str, Any]
    read_only: bool
    notice: Optional[str] = None
    legacy_backup: Optional[Path] = None
    _original_state: Any = field(default=None, repr=False)

    def save(self) -> None:
        if self.read_only:
            raise RuntimeError("Cannot save a read-only localization state session")

        with state_write_lock(self.state_path):
            latest = load_state_checked(self.state_path)
            original = self._original_state

            if _is_v2_state(original):
                if not _is_v2_state(latest):
                    raise RuntimeError(
                        "Localization state conflict: "
                        "state format changed or file was removed"
                    )

                original_branches = original["branches"]
                latest_branches = latest["branches"]

                original_branch = (
                    self.branch in original_branches,
                    original_branches.get(self.branch),
                )
                latest_branch = (
                    self.branch in latest_branches,
                    latest_branches.get(self.branch),
                )

                if original_branch != latest_branch:
                    raise RuntimeError(
                        f"Localization state conflict for branch "
                        f"{self.branch!r}: reopen the session and retry"
                    )

                updated = latest

            else:
                # Initial creation or legacy migration must not
                # overwrite state changed by another session.
                if latest != original:
                    raise RuntimeError(
                        "Localization state conflict during "
                        "initialization or migration"
                    )

                updated = self.root_state

            branches = updated.setdefault("branches", {})
            branches[self.branch] = self.branch_state
            updated["version"] = 2

            save_json(self.state_path, updated)

            self.root_state = updated
            self._original_state = copy.deepcopy(updated)



def open_state_session(
    *,
    res_dir: Path,
    state_dir_arg: str,
    from_branch: str = "",
    read_only: bool = False,
) -> StateSession:
    state_path = resolve_state_path(res_dir, state_dir_arg)
    project_root = resolve_project_root(res_dir, state_dir_arg)
    branch = current_branch_name(project_root)

    raw = load_state_checked(state_path)
    original_state = copy.deepcopy(raw)
    legacy_backup = None

    def make_session(*args: Any, **kwargs: Any) -> StateSession:
        return StateSession(
            *args,
            **kwargs,
            _original_state=original_state,
        )

    if raw is None:
        root_state: Dict[str, Any] = {"version": 2, "branches": {}}
        branches = root_state["branches"]

        if from_branch:
            raise SystemExit(
                f"Cannot inherit {branch!r} from {from_branch!r}: {state_path} does not contain any branch state yet. "
                "Run the localization tool on the source branch first."
            )

        if branch == "main":
            branch_state = empty_branch_state()
            branches[branch] = branch_state
            return make_session(state_path, project_root, branch, root_state, branch_state, read_only)

        raise SystemExit(
            f"Cannot determine the parent branch for {branch!r}: {state_path} does not exist. "
            "Run the localization tool on main first, then use --from-branch BRANCH if Git cannot identify the parent."
        )

    if not isinstance(raw, dict):
        raise SystemExit(f"Localization state must be a JSON object: {state_path}")

    if _is_v2_state(raw):
        root_state = raw
        branches = root_state["branches"]

        if branch in branches:
            branch_state = _require_branch_state(branches, branch)
            return make_session(state_path, project_root, branch, root_state, branch_state, read_only)

        if branch == "main":
            branch_state = empty_branch_state()
            if not read_only:
                branches[branch] = branch_state
            notice = (
                "State had no main branch; initialized an empty main branch."
                if not read_only
                else "State had no main branch; report used an empty main state."
            )
            return make_session(
                state_path,
                project_root,
                branch,
                root_state,
                branch_state,
                read_only,
                notice=notice,
            )

        parent, reason = _select_parent_branch(
            project_root=project_root,
            branch=branch,
            branches=branches,
            from_branch=from_branch,
        )
        branch_state = copy.deepcopy(_require_branch_state(branches, parent))
        branch_state["created_from"] = parent
        if not read_only:
            branches[branch] = branch_state
        action = "Initialized" if not read_only else "Report selected"

        return make_session(
            state_path,
            project_root,
            branch,
            root_state,
            branch_state,
            read_only,
            notice=f"{action} {branch!r} from {parent!r} ({reason}).",
        )

    legacy_state = copy.deepcopy(raw)
    if not read_only:
        legacy_backup = _backup_legacy_state(state_path)

    root_state = {"version": 2, "branches": {}}
    branches = root_state["branches"]
    branches["main"] = copy.deepcopy(legacy_state)

    if branch == "main":
        branch_state = branches["main"]
        notice = "Migrated legacy localization state into branches.main."
    else:
        branch_state = copy.deepcopy(legacy_state)
        branch_state["created_from"] = "main"
        branches[branch] = branch_state
        notice = f"Migrated legacy localization state into branches.main and {branch!r}."

    if read_only:
        branch_state = copy.deepcopy(legacy_state)
        notice += " Report is read-only; migration was not written."

    return make_session(
        state_path,
        project_root,
        branch,
        root_state,
        branch_state,
        read_only,
        notice=notice,
        legacy_backup=legacy_backup,
    )
