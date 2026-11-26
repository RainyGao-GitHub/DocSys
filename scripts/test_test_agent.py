#!/usr/bin/env python3
"""Offline runner tests; fake subprocesses never invoke application/model endpoints."""

import hashlib
import io
import os
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import test_agent as runner


class AgentRunnerTests(unittest.TestCase):
    def test_selection_and_unknown_name(self):
        tests = {"a.TestOne": Path("one"), "b.TestTwo": Path("two")}
        self.assertEqual(runner.select_tests(tests, []), list(tests))
        self.assertEqual(runner.select_tests(tests, ["TestOne", "a.TestOne"]), ["a.TestOne"])
        self.assertEqual(runner.select_tests(tests, ["*TestT*"]), ["b.TestTwo"])
        with self.assertRaises(ValueError):
            runner.select_tests(tests, ["missing"])

    def test_discovery_only_java_main_in_agent(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            agent = root / "src/com/DocSystem/agent"
            agent.mkdir(parents=True)
            (agent / "TestOne.java").write_text("package a;\npublic class TestOne { public static void main(String[] a) {} }")
            (agent / "TestHelper.java").write_text("package a;\npublic class TestHelper {}")
            (root / "live-test.py").write_text("raise RuntimeError('must not run')")
            self.assertEqual(list(runner.discover_tests(root)), ["a.TestOne"])

    def run_fake(self, directory, script, timeout=5):
        return runner.process([sys.executable, "-c", script], Path(directory), os.environ.copy(),
                              Path(directory) / "test.log", timeout)

    def test_nonzero_assertions_and_skips_are_independent(self):
        with tempfile.TemporaryDirectory() as directory:
            result = self.run_fake(directory, "print('[SKIP] Windows assertion'); print('[PASS] portable assertion')")
            self.assertEqual(result["status"], "PASS")
            self.assertEqual(len(result["skips"]), 1)
            result = self.run_fake(directory, "print('[SKIP] unavailable source'); print('[FAIL] real regression')")
            self.assertEqual(result["status"], "FAIL")
            result = self.run_fake(directory, "print('9 passed, 1 failed')")
            self.assertEqual(result["status"], "FAIL")
            result = self.run_fake(directory, "raise SystemExit(3)")
            self.assertEqual(result["exit_code"], 3)
            self.assertEqual(result["status"], "FAIL")

    def test_timeout_reaps_descendant_and_next_test_runs(self):
        with tempfile.TemporaryDirectory() as directory:
            script = ("import subprocess,sys,time; "
                      "p=subprocess.Popen([sys.executable,'-c',\"import time; time.sleep(1); open('leaked','w').write('bad')\"]); "
                      "print(p.pid,flush=True); time.sleep(10)")
            result = self.run_fake(directory, script, timeout=0.2)
            self.assertEqual(result["status"], "TIMEOUT")
            time.sleep(1.1)
            self.assertFalse((Path(directory) / "leaked").exists())
            self.assertEqual(self.run_fake(directory, "print('[PASS] next test')")["status"], "PASS")

    def test_per_class_paths_and_environment_are_isolated(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source"
            source.mkdir()
            (source / "fixture.txt").write_text("original")
            first = runner.prepare_case(root / "one", source)
            second = runner.prepare_case(root / "two", source)
            (first[0] / "fixture.txt").write_text("changed")
            self.assertEqual((second[0] / "fixture.txt").read_text(), "original")
            self.assertEqual((source / "fixture.txt").read_text(), "original")
            env = runner.clean_env(first[1], first[2], Path("/jdk"))
            self.assertEqual(env["HOME"], str(first[1]))
            for name in ["OPENAI_API_KEY", "HTTP_PROXY", "JAVA_TOOL_OPTIONS", "CLASSPATH"]:
                self.assertNotIn(name, env)
            self.assertIn(str(root / "one"), (first[5] / "docSysConfig.properties").read_text())

    def test_snapshot_uses_current_sources_without_runtime_artifacts(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "checkout"
            for relative in ["src", "WebRoot/web/agent", "WebRoot/WEB-INF/classes"]:
                (root / relative).mkdir(parents=True)
            (root / "src/Current.java").write_text("current source")
            (root / "src/Stale.class").write_bytes(b"stale bytecode")
            (root / "WebRoot/WEB-INF/classes/Current.class").write_bytes(b"old production bytecode")
            (root / "WebRoot/web/project.js").write_text("current UI")
            copied = Path(directory) / "snapshot"
            runner.snapshot(root, copied)
            self.assertEqual((copied / "src/Current.java").read_text(), "current source")
            self.assertFalse(list(copied.rglob("*.class")))
            (root / "src/Current.java").write_text("later edit")
            self.assertEqual((copied / "src/Current.java").read_text(), "current source")

    def test_dependency_pinning_and_refuse_corruption(self):
        with tempfile.TemporaryDirectory() as directory:
            libs = Path(directory)
            with self.assertRaises(ValueError):
                runner.verify_dependencies(libs)
            (libs / runner.VAVR_NAME).write_bytes(b"corrupt")
            with self.assertRaises(ValueError):
                runner.verify_dependencies(libs)
            with patch.object(runner.urllib.request, "urlopen") as network:
                with self.assertRaises(ValueError):
                    runner.install_dependency(libs)
                network.assert_not_called()
            (libs / runner.VAVR_NAME).unlink()
            with patch.object(runner.urllib.request, "urlopen", return_value=io.BytesIO(b"wrong download")):
                with self.assertRaises(ValueError):
                    runner.install_dependency(libs)
            self.assertFalse((libs / runner.VAVR_NAME).exists())

    def test_dependency_install_checks_fixed_url_and_hash(self):
        with tempfile.TemporaryDirectory() as directory:
            payload = b"fixed test jar"
            with patch.object(runner, "VAVR_SHA256", hashlib.sha256(payload).hexdigest()), \
                    patch.object(runner.urllib.request, "urlopen", return_value=io.BytesIO(payload)) as network:
                runner.install_dependency(Path(directory))
                network.assert_called_once_with(runner.VAVR_URL, timeout=30)
                runner.verify_dependencies(Path(directory))


if __name__ == "__main__":
    unittest.main()
