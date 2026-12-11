from __future__ import annotations

import json

from pathlib import Path

from ..constants import STATE_DIR, STATE_FILE
from ..state import (
    find_project_root_by_git,
    legacy_state_paths,
    resolve_git_common_dir,
    load_state_checked,
    state_write_lock,
)
from ..utils import save_json


def _read_v2_state(path: Path):
    try:
        state = load_state_checked(
            path,
            require_v2=True,
        )
    except SystemExit as exc:
        raise ValueError(str(exc)) from exc

    if state is None:
        raise ValueError(f"State file not found: {path}")

    return state


def _canonical(value):
    return json.dumps(
        value,
        sort_keys=True,
        ensure_ascii=False,
        separators=(",", ":"),
        allow_nan=False,
    )


def _merge_states(sources):
    merged = {
        "version": 2,
        "branches": {},
    }

    branch_origins = {}
    metadata_origins = {}

    for path, state in sources:
        # Preserve unknown root metadata without silently
        # replacing conflicting values.
        for key, value in state.items():
            if key in ("version", "branches"):
                continue

            if key in merged:
                if _canonical(merged[key]) != _canonical(value):
                    raise RuntimeError(
                        f"Root metadata conflict for {key!r}: "
                        f"{metadata_origins[key]} and {path}"
                    )
            else:
                merged[key] = value
                metadata_origins[key] = path

        for branch, data in state["branches"].items():
            branches = merged["branches"]

            if branch in branches:
                if _canonical(branches[branch]) != _canonical(data):
                    raise RuntimeError(
                        f"State conflict for branch {branch!r}: "
                        f"{branch_origins[branch]} and {path}"
                    )
            else:
                branches[branch] = data
                branch_origins[branch] = path

    return merged


def _prepare_migration(project_root, target):
    paths = [
        path
        for path in legacy_state_paths(project_root)
        if path.exists() and path != target
    ]

    existing = (
        _read_v2_state(target)
        if target.exists()
        else None
    )

    sources = []

    if existing is not None:
        sources.append((target, existing))

    for path in paths:
        sources.append((path, _read_v2_state(path)))

    if not sources:
        raise RuntimeError(
            "No existing localization state files found."
        )

    merged = _merge_states(sources)

    return sources, existing, merged


def _print_plan(sources, target, merged):
    print("[MIGRATION] Source files:")

    for path, state in sources:
        print(
            f"  {path} "
            f"({len(state['branches'])} branches)"
        )

    print(f"[MIGRATION] Target: {target}")

    print("[MIGRATION] Resulting branches:")

    for branch in sorted(merged["branches"]):
        print(f"  {branch}")

    print(
        f"[MIGRATION] Total branches: "
        f"{len(merged['branches'])}"
    )


def migrate_state_command(args) -> int:
    res_dir = Path(args.res).expanduser().resolve()

    if not res_dir.is_dir():
        raise SystemExit(
            f"[MIGRATION] Invalid resource directory: {res_dir}"
        )

    project_root = find_project_root_by_git(res_dir)

    target = (
        resolve_git_common_dir(project_root)
        / STATE_DIR
        / STATE_FILE
    )

    try:
        if not args.apply:
            sources, existing, merged = _prepare_migration(
                project_root, target
            )

            _print_plan(sources, target, merged)

            print(
                "[MIGRATION] Dry-run: "
                "no files were modified."
            )

            return 0

        with state_write_lock(target):
            # Re-read every source under the shared state lock.
            sources, existing, merged = _prepare_migration(
                project_root, target
            )

            _print_plan(sources, target, merged)

            if (
                existing is not None
                and _canonical(existing) == _canonical(merged)
            ):
                print(
                    "[MIGRATION] Already up to date; "
                    "no state changes required."
                )
                return 0

            save_json(target, merged)

            print("[MIGRATION] Shared state saved.")
            print("[MIGRATION] Source files preserved.")

            return 0

    except (OSError, ValueError, RuntimeError) as exc:
        raise SystemExit(
            f"[MIGRATION] ERROR: {exc}"
        ) from exc


def register(subparsers) -> None:
    parser = subparsers.add_parser(
        "migrate-state",
        help="Merge existing State v2 files into shared Git state",
    )

    parser.add_argument(
        "--res",
        required=True,
        help="Path to Android res/ directory",
    )

    parser.add_argument(
        "--apply",
        action="store_true",
        help=(
            "Apply migration. Stop localization operations "
            "in all worktrees before using this option."
        ),
    )

    parser.set_defaults(func=migrate_state_command)
