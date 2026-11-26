#!/usr/bin/env python3
"""Offline checks using the explicitly installed verifier jars and JDK 8."""

import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import build_verifier as verifier


class BuildVerifierTest(unittest.TestCase):
    def test_dev_build_and_deploy_reject_missing_runtime(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for relative in ("scripts/dev.py", "scripts/test_agent.py", "scripts/office/build_verifier.py",
                             "scripts/office/verifier-dependencies.json", "scripts/office/patch_sdk.py",
                             "WebRoot/WEB-INF/lib/vavr-0.10.2.jar"):
                target = root / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(verifier.ROOT / relative, target)
            for command in ("build", "deploy"):
                result = subprocess.run(["python3", str(root / "scripts/dev.py"), command],
                                        capture_output=True, text=True, timeout=15)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Missing Office verifier dependency", result.stderr)
                self.assertFalse((root / "WebRoot/WEB-INF/classes").exists())

    def test_missing_and_corrupt_dependencies_fail_offline(self):
        with tempfile.TemporaryDirectory() as temporary, patch("urllib.request.urlopen", side_effect=AssertionError("Unexpected network")):
            lib = Path(temporary)
            with self.assertRaisesRegex(ValueError, "Missing Office verifier dependency"):
                verifier.verify_dependencies(lib)
            (lib / verifier.dependencies()[0]["file"]).write_bytes(b"corrupt")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                verifier.verify_dependencies(lib)

    def test_newer_base_bytecode_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            jar = Path(temporary) / "bad.jar"
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("Example.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x35")
            with self.assertRaisesRegex(ValueError, "Not Java 8 bytecode"):
                verifier.verify_java8_jar(jar)

    def test_snapshot_build_and_worker_java8(self):
        java = Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip())
        installed = verifier.ROOT / verifier.RUNTIME / "lib"
        with tempfile.TemporaryDirectory(prefix="docsys-verifier-check-") as temporary:
            output = Path(temporary)
            snapshot = output / "source"
            for name in verifier.SOURCE_NAMES:
                relative = verifier.SOURCE_DIR / (name + ".java")
                target = snapshot / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(verifier.ROOT / relative, target)
            runtime = output / "office-verifier"
            with patch("urllib.request.urlopen", side_effect=AssertionError("Unexpected network")):
                verifier.build(snapshot, runtime, java, dependency_dir=installed)
            self.assertFalse((snapshot / "WebRoot").exists())
            self.assertFalse((runtime / "classes/com/DocSystem/agent/office/OfficeVerificationProcess.class").exists())
            cp = os.pathsep.join([str(runtime / "classes"), str(runtime / "lib/*")])
            fixture = output / "Fixture.java"
            fixture.write_text(r'''
import java.nio.file.*;
import java.io.*;
import org.apache.poi.xslf.usermodel.*;
import org.apache.poi.xwpf.usermodel.*;
import org.apache.poi.xssf.usermodel.*;
import org.apache.poi.sl.usermodel.ShapeType;
public class Fixture {
    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[0]);
        try (XMLSlideShow ppt = new XMLSlideShow(); OutputStream out = Files.newOutputStream(root.resolve("sample.pptx"))) {
            ppt.createSlide().createAutoShape().setShapeType(ShapeType.RECT);
            ppt.write(out);
        }
        try (XWPFDocument doc = new XWPFDocument(); OutputStream out = Files.newOutputStream(root.resolve("sample.docx"))) {
            doc.createParagraph().createRun().setText("probe");
            doc.write(out);
        }
        try (XSSFWorkbook book = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(root.resolve("sample.xlsx"))) {
            book.createSheet("Data").createRow(0).createCell(0).setCellValue(42);
            book.write(out);
        }
    }
}
''', encoding="utf-8")
            subprocess.run([str(java / "bin/javac"), "-cp", cp, "-d", str(output), str(fixture)], check=True)
            subprocess.run([str(java / "bin/java"), "-Xmx64m", "-cp", str(output) + os.pathsep + cp, "Fixture", str(output)], check=True)
            pptx = output / "sample.pptx"
            with zipfile.ZipFile(pptx) as archive:
                entries = {name: archive.read(name) for name in archive.namelist()}
            self.assertIn(b'id="2"', entries["ppt/slides/slide1.xml"])
            entries["ppt/slides/slide1.xml"] = entries["ppt/slides/slide1.xml"].replace(b'id="2"', b'id="2147483646"')
            with zipfile.ZipFile(pptx, "w", zipfile.ZIP_DEFLATED) as archive:
                for name, data in entries.items():
                    archive.writestr(name, data)
            observations = {
                "pptx": {"full": True, "slides": [{"shapes": [{"type": "shape", "shapeType": "rect"}]}]},
                "docx": {"elements": [{"index": 0, "type": "paragraph", "text": "probe", "runs": []}], "header": "", "footer": "", "images": []},
                "xlsx": {"sheets": [{"name": "Data"}], "sheet": {"name": "Data"}, "range": "A1", "totalCells": 1, "cells": [{"address": "A1", "value": 42, "formula": None, "format": {}}]},
            }
            for format, observation in observations.items():
                observed, result = output / (format + ".json"), output / (format + "-result.json")
                observed.write_text(json.dumps(observation), encoding="utf-8")
                subprocess.run([str(java / "bin/java"), "-Xmx64m", "-Djava.awt.headless=true", "-cp", cp, verifier.MAIN_CLASS,
                                format, str(observed), str(output / ("sample." + format)), str(result)], check=True, timeout=30)
                reply = json.loads(result.read_text(encoding="utf-8"))
                self.assertTrue(reply["success"], reply)
                self.assertEqual(reply["verification"]["parser"]["poiVersion"], "5.5.1")
                if format == "pptx":
                    self.assertEqual(reply["verification"]["status"], "VERIFIED", reply)
                print(format + " worker Java 8 / 64 MiB: " + json.dumps(reply, ensure_ascii=False), flush=True)
            worker = runtime / "classes/com/DocSystem/agent/office/OfficeVerificationWorker.class"
            original = worker.read_bytes()
            worker.write_bytes(original + b"changed")
            with self.assertRaisesRegex(ValueError, "classes missing or SHA-256 mismatch"):
                verifier.verify_runtime(snapshot, runtime)
            worker.write_bytes(original)
            source = snapshot / verifier.SOURCE_DIR / "OfficeVerificationWorker.java"
            source.write_text(source.read_text(encoding="utf-8") + "\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "build is stale"):
                verifier.verify_runtime(snapshot, runtime)


if __name__ == "__main__":
    unittest.main()
