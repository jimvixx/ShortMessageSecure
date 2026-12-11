from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

from test_state_branches import create_git_repo, git

from l10n_tool.commands._resource_ops import (
    scan_usage,
    scan_usage_with_context,
)


class ResourceScanWorktreeTest(unittest.TestCase):

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)

        self.root = Path(temp.name) / "repository"
        self.root.mkdir()
        create_git_repo(self.root)

        self.feature = self.root / ".worktree" / "feature" / "nested"
        self.feature.parent.mkdir(parents=True)

        git(
            self.root,
            "worktree",
            "add",
            "-b",
            "feature/nested",
            str(self.feature),
            "main",
        )

        self.other = self.root / "other-checkout"

        git(
            self.root,
            "worktree",
            "add",
            "-b",
            "feature/other",
            str(self.other),
            "main",
        )

    def write_reference(self, checkout, key):
        path = checkout / "app" / "Example.java"
        path.parent.mkdir(parents=True, exist_ok=True)

        path.write_text(
            f"class Example {{ int value = R.string.{key}; }}\n",
            encoding="utf-8",
        )

        return path

    def test_main_ignores_nested_worktree_directory(self):
        self.write_reference(
            self.feature,
            "nested_only_key",
        )

        result = scan_usage_with_context(
            self.root,
            "nested_only_key",
        )

        self.assertEqual([], result.strict_files)
        self.assertEqual([], result.soft_files)

    def test_main_ignores_nested_git_checkout_with_other_name(self):
        self.write_reference(
            self.other,
            "other_only_key",
        )

        self.assertEqual(
            [],
            scan_usage(self.root, "other_only_key"),
        )

    def test_nested_worktree_scans_its_own_files(self):
        path = self.write_reference(
            self.feature,
            "own_worktree_key",
        )

        result = scan_usage_with_context(
            self.feature,
            "own_worktree_key",
        )

        self.assertEqual(
            [str(path)],
            result.strict_files,
        )

    def test_arrays_xml_references_remain_visible(self):
        path = (
            self.feature
            / "app/src/main/res/values/arrays.xml"
        )

        path.parent.mkdir(parents=True)

        path.write_text(
            '<resources>'
            '<string-array name="example">'
            '<item>@string/array_reference_key</item>'
            '</string-array>'
            '</resources>',
            encoding="utf-8",
        )

        result = scan_usage_with_context(
            self.feature,
            "array_reference_key",
        )

        self.assertEqual(
            [str(path)],
            result.strict_files,
        )


    def test_external_symlinks_are_not_scanned(self):
        external = self.root.parent / "external"
        external.mkdir()

        reference = self.write_reference(
            external,
            "external_only_key",
        )

        (self.root / "External.java").symlink_to(reference)

        (self.root / "external-directory").symlink_to(
            external,
            target_is_directory=True,
        )

        result = scan_usage_with_context(
            self.root,
            "external_only_key",
        )

        self.assertEqual([], result.strict_files)
        self.assertEqual([], result.soft_files)


if __name__ == "__main__":
    unittest.main()
