from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from test_state_branches import create_git_repo, git


CLI = Path(__file__).resolve().parents[1] / "l10n_sync.py"
KEY = "worktree_guard_key"


class ResourceCommandPathTest(unittest.TestCase):

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)

        self.temp = Path(temp.name)
        self.root = self.temp / "repository"
        self.root.mkdir()

        create_git_repo(self.root)

        self.feature = self.root / ".worktree/feature/nested"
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

        self.res = self.feature / "app/src/main/res"
        self.xml = self.write_resource(self.res)

        self.reference = self.feature / "app/Example.java"
        self.reference.write_text(
            f"class Example {{ int value = R.string.{KEY}; }}\n",
            encoding="utf-8",
        )

        self.original = self.xml.read_bytes()

    def write_resource(self, res):
        xml = res / "values/strings.xml"
        xml.parent.mkdir(parents=True, exist_ok=True)

        xml.write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources>\n'
            f'    <string name="{KEY}">Example</string>\n'
            '</resources>\n',
            encoding="utf-8",
        )

        return xml

    def run_cli(self, command, *args, cwd=None, input_text=""):
        return subprocess.run(
            [
                sys.executable,
                str(CLI),
                command,
                *map(str, args),
            ],
            cwd=cwd or self.root,
            input=input_text,
            text=True,
            capture_output=True,
            timeout=15,
        )

    def assert_resource_unchanged(self):
        self.assertEqual(self.original, self.xml.read_bytes())

    def assert_rejected(self, result):
        self.assertEqual(
            2,
            result.returncode,
            result.stdout + result.stderr,
        )
        self.assertIn("ERROR", result.stderr)
        self.assert_resource_unchanged()

    def test_remove_key_detects_worktree_from_res(self):
        result = self.run_cli(
            "remove-key",
            "--res", self.res,
            "--no-interactive",
            "--apply",
            KEY,
        )

        self.assert_resource_unchanged()

        self.assertIn(
            f"project_root = {self.feature}",
            result.stdout,
        )
        self.assertIn("Refusing to delete", result.stdout)

    def test_unused_keys_detects_worktree_from_res(self):
        result = self.run_cli(
            "unused-keys",
            "--res", self.res,
            "--no-interactive",
        )

        self.assertEqual(0, result.returncode, result.stderr)

        self.assertIn(
            f"project_root = {self.feature}",
            result.stdout,
        )

        self.assertIn(
            "Candidates (strict hits == 0): 0",
            result.stdout,
        )

        self.assert_resource_unchanged()

    def test_remove_key_rejects_parent_checkout(self):
        result = self.run_cli(
            "remove-key",
            "--res", self.res,
            "--project-root", self.root,
            "--no-interactive",
            "--apply",
            "--force",
            KEY,
        )

        self.assert_rejected(result)

    def test_unused_keys_rejects_parent_checkout(self):
        result = self.run_cli(
            "unused-keys",
            "--res", self.res,
            "--project-root", self.root,
            "--interactive",
            "--apply",
            "--yes",
            input_text="d\n",
        )

        self.assert_rejected(result)

    def test_remove_key_accepts_matching_explicit_root(self):
        self.reference.unlink()

        result = self.run_cli(
            "remove-key",
            "--res", self.res,
            "--project-root", self.feature,
            "--no-interactive",
            "--apply",
            KEY,
        )

        self.assertEqual(
            0, result.returncode,
            result.stdout + result.stderr,
        )

        self.assertNotIn(
            f'name="{KEY}"',
            self.xml.read_text(encoding="utf-8"),
        )

    def test_unused_keys_accepts_matching_explicit_root(self):
        result = self.run_cli(
            "unused-keys",
            "--res", self.res,
            "--project-root", self.feature,
            "--no-interactive",
        )

        self.assertEqual(0, result.returncode, result.stderr)

        self.assertIn(
            "Candidates (strict hits == 0): 0",
            result.stdout,
        )

        self.assert_resource_unchanged()

    def test_standalone_project_with_matching_cwd(self):
        standalone = self.temp / "standalone"
        res = standalone / "app/src/main/res"
        xml = self.write_resource(res)

        result = self.run_cli(
            "remove-key",
            "--res", res,
            "--no-interactive",
            "--apply",
            KEY,
            cwd=standalone,
        )

        self.assertEqual(
            0, result.returncode,
            result.stdout + result.stderr,
        )

        self.assertNotIn(
            f'name="{KEY}"',
            xml.read_text(encoding="utf-8"),
        )

    def test_standalone_project_with_explicit_root(self):
        standalone = self.temp / "standalone"
        res = standalone / "app/src/main/res"
        xml = self.write_resource(res)

        result = self.run_cli(
            "remove-key",
            "--res", res,
            "--project-root", standalone,
            "--no-interactive",
            "--apply",
            KEY,
        )

        self.assertEqual(
            0, result.returncode,
            result.stdout + result.stderr,
        )

        self.assertNotIn(
            f'name="{KEY}"',
            xml.read_text(encoding="utf-8"),
        )


    def assert_symlink_rejected(self, command, *, directory):
        self.reference.unlink()

        external_res = self.root / "app/src/main/res"
        external_xml = self.write_resource(external_res)
        external_original = external_xml.read_bytes()

        locale = self.res / "values-fr"

        if directory:
            locale.symlink_to(
                external_xml.parent,
                target_is_directory=True,
            )
        else:
            locale.mkdir()
            (locale / "strings.xml").symlink_to(external_xml)

        if command == "remove-key":
            result = self.run_cli(
                command,
                "--res", self.res,
                "--no-interactive",
                "--apply",
                "--force",
                KEY,
                cwd=self.feature,
            )
        else:
            result = self.run_cli(
                command,
                "--res", self.res,
                "--interactive",
                "--apply",
                "--yes",
                cwd=self.feature,
                input_text="d\n",
            )

        self.assertEqual(
            2,
            result.returncode,
            result.stdout + result.stderr,
        )

        self.assertIn("ERROR", result.stderr)
        self.assertIn("symlink", result.stderr.lower())

        self.assert_resource_unchanged()

        self.assertEqual(
            external_original,
            external_xml.read_bytes(),
        )

    def test_remove_key_rejects_symlinked_locale(self):
        self.assert_symlink_rejected(
            "remove-key",
            directory=True,
        )

    def test_remove_key_rejects_symlinked_xml(self):
        self.assert_symlink_rejected(
            "remove-key",
            directory=False,
        )

    def test_unused_keys_rejects_symlinked_locale(self):
        self.assert_symlink_rejected(
            "unused-keys",
            directory=True,
        )

    def test_unused_keys_rejects_symlinked_xml(self):
        self.assert_symlink_rejected(
            "unused-keys",
            directory=False,
        )

    def test_remove_key_returns_failure_for_used_resource(self):
        result = self.run_cli(
            "remove-key",
            "--res", self.res,
            "--no-interactive",
            "--apply",
            KEY,
            cwd=self.feature,
        )

        self.assert_resource_unchanged()

        self.assertIn("Refusing to delete", result.stdout)

        self.assertEqual(
            1,
            result.returncode,
            result.stdout + result.stderr,
        )


    def assert_broken_symlink_rejected(self, *, directory):
        self.reference.unlink()

        locale = self.res / "values-fr"
        missing = self.temp / "nonexistent-target"

        if directory:
            locale.symlink_to(
                missing,
                target_is_directory=True,
            )
        else:
            locale.mkdir()
            (locale / "strings.xml").symlink_to(missing)

        for command in ("remove-key", "unused-keys"):
            with self.subTest(command=command):
                args = [
                    "--res", self.res,
                    "--no-interactive",
                ]

                if command == "remove-key":
                    args.extend(["--apply", "--force", KEY])

                result = self.run_cli(
                    command,
                    *args,
                    cwd=self.feature,
                )

                self.assert_rejected(result)
                self.assertIn("symlink", result.stderr.lower())

    def test_rejects_broken_locale_symlink(self):
        self.assert_broken_symlink_rejected(directory=True)

    def test_rejects_broken_xml_symlink(self):
        self.assert_broken_symlink_rejected(directory=False)

    def test_standalone_rejects_unrelated_project_root(self):
        standalone = self.temp / "standalone"
        res = standalone / "app/src/main/res"
        xml = self.write_resource(res)
        original = xml.read_bytes()

        unrelated = self.temp / "unrelated"
        unrelated.mkdir()

        for command in ("remove-key", "unused-keys"):
            with self.subTest(command=command):
                args = [
                    "--res", res,
                    "--project-root", unrelated,
                    "--no-interactive",
                ]

                if command == "remove-key":
                    args.extend(["--apply", "--force", KEY])

                result = self.run_cli(command, *args)

                self.assertEqual(
                    2,
                    result.returncode,
                    result.stdout + result.stderr,
                )

                self.assertIn("ERROR", result.stderr)
                self.assertEqual(original, xml.read_bytes())

    def test_remove_key_loop_preserves_failure(self):
        unused = "another_unused_resource"

        self.xml.write_text(
            '<resources>'
            f'<string name="{KEY}">Used</string>'
            f'<string name="{unused}">Unused</string>'
            '</resources>',
            encoding="utf-8",
        )

        result = self.run_cli(
            "remove-key",
            "--res", self.res,
            "--interactive",
            "--loop",
            "--apply",
            KEY,
            cwd=self.feature,
            input_text=f"n\n{unused}\nq\n",
        )

        self.assertEqual(
            1,
            result.returncode,
            result.stdout + result.stderr,
        )

        content = self.xml.read_text(encoding="utf-8")

        self.assertIn(f'name="{KEY}"', content)
        self.assertNotIn(f'name="{unused}"', content)

    def test_unused_keys_rechecks_usage_before_deletion(self):
        from types import SimpleNamespace
        from unittest.mock import patch

        from l10n_tool.commands import unused_keys

        self.reference.unlink()

        def create_reference_and_confirm():
            self.reference.write_text(
                f"class Example {{ int value = R.string.{KEY}; }}\n",
                encoding="utf-8",
            )
            return "delete"

        args = SimpleNamespace(
            res=str(self.res),
            project_root=str(self.feature),
            interactive=True,
            apply=True,
            yes=True,
            limit=200,
        )

        with patch.object(
            unused_keys,
            "_prompt_action",
            side_effect=create_reference_and_confirm,
        ):
            result = unused_keys.command(args)

        self.assertEqual(0, result)
        self.assertTrue(self.reference.exists())
        self.assert_resource_unchanged()


if __name__ == "__main__":
    unittest.main()
