import contextlib
import io
import os
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import unittest

HOME = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HOME / "tools"))
from analyse import collect, dependencies, subsystem
from database import rebuild, snapshot
from report import compare, reports


class IndexTest(unittest.TestCase):
    def test_specific_rules_win(self):
        self.assertEqual("terrain", subsystem("voxel-core/src/main/java/dev/jayms/net/AlpineSnow.java"))
        self.assertEqual("duels", subsystem("voxel-sandbox/src/main/java/dev/jayms/combat/duel/Wire.java"))
        self.assertEqual("unclassified", subsystem("voxel-core/src/main/java/dev/jayms/newpkg/A.java"))

    def test_dependencies_ignore_ambiguous_wildcards_and_self(self):
        owners = [("a.Widget", "a"), ("b.Widget", "b"), ("app.Client", "c")]
        packages = {"c": "app"}
        refs = {"c": {"Widget", "Client"}}
        imports = {"c": [("a", True), ("b", True)]}
        self.assertEqual([], dependencies(packages, owners, imports, refs))
        imports["c"].append(("b.Widget", False))
        self.assertEqual([("c", "b")], dependencies(packages, owners, imports, refs))

    def test_snapshot_round_trip(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            base, out = root / "base", root / "out"
            def git(*args, date="2025-06-01T12:00:00Z"):
                env = dict(os.environ, GIT_AUTHOR_DATE=date, GIT_COMMITTER_DATE=date)
                subprocess.run(["git", "-c", "user.name=Test", "-c", "user.email=test@example.org",
                                "-c", "commit.gpgsign=false", *args], cwd=root, env=env, check=True)

            git("init", "-q", "-b", "main")
            body = "\n".join(f"    n += {i};" for i in range(40))
            for module, name in [("voxel-core", "Camera"), ("voxel-sandbox", "Café")]:
                src = root / module / "src/main/java/dev/jayms"
                src.mkdir(parents=True)
                (src / f"{name}.java").write_text(
                    f"package dev.jayms;\nclass {name} {{\n"
                    "  void work(int n) {\n    if (n > 1) { while (n > 0) n--; }\n"
                    + body + "\n  }\n  void work(String... args) {}\n  class Nested { void inner() {} }\n}\n")
            git("add", ".")
            git("commit", "-qm", "old", date="2024-01-01T00:00:00Z")
            source = src / "Café.java"
            source.write_text(source.read_text() + "// new\n")
            git("commit", "-qam", "recent")
            git("checkout", "-qb", "experiment")
            content = source.read_text()
            source.write_text(content + "// experiment\n")
            git("commit", "-qam", "experiment")
            source.write_text(content)
            git("commit", "-qam", "revert experiment")
            git("checkout", "-q", "main")
            git("merge", "--no-ff", "-qm", "merge reverted work", "experiment")
            revision, date, tables = collect(root)
            for dest in (base, out, out):
                snapshot(dest, revision, date, tables)
                rebuild(dest)
                reports(dest, revision)
            self.assertEqual((base / "history/snapshots.csv").read_bytes(),
                             (out / "history/snapshots.csv").read_bytes())
            with contextlib.closing(sqlite3.connect(out / "code-health.db")) as db:
                self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
                self.assertEqual((6, 4), db.execute(
                    "SELECT count(*), count(distinct class_name) FROM methods").fetchone())
                self.assertEqual((3, 3, 2, 43), db.execute(
                    "SELECT cyclomatic, cognitive_complexity, nesting, lines FROM methods "
                    "WHERE method_name = 'work(int)'").fetchone())
                self.assertEqual([(0,), (3,)], db.execute("SELECT changes_90d FROM files ORDER BY path").fetchall())
                self.assertGreater(db.execute("SELECT sum(duplicate_lines) FROM files").fetchone()[0], 0)
                self.assertEqual(2, db.execute(
                    "SELECT count(*) FROM methods WHERE method_name='work(String...)'").fetchone()[0])
                self.assertEqual(9, db.execute("SELECT max(score) FROM hotspots").fetchone()[0])
            summary = io.StringIO()
            with contextlib.redirect_stdout(summary):
                compare(base, out)
            self.assertIn("voxel-sandbox", summary.getvalue())
            self.assertNotIn("(+1)", summary.getvalue())
            source.write_text("class Broken {")
            with self.assertRaisesRegex(ValueError, "Commit Java"):
                collect(root)
