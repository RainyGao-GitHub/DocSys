#!/usr/bin/env python3
"""Install pinned dependencies explicitly and build the isolated Java 8 verifier offline."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import urllib.request
import zipfile


ROOT = Path(__file__).resolve().parents[2]
MANIFEST = Path(__file__).with_name("verifier-dependencies.json")
RUNTIME = Path("WebRoot/WEB-INF/office-verifier")
SOURCE_DIR = Path("src/com/DocSystem/agent/office")
SOURCE_NAMES = ("PresentationSnapshotVerifier", "DocumentSnapshotVerifier",
                "SpreadsheetSnapshotVerifier", "OfficeVerificationScope", "OfficeVerificationWorker")
MAIN_CLASS = "com.DocSystem.agent.office.OfficeVerificationWorker"


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def dependencies():
    return json.loads(MANIFEST.read_text(encoding="utf-8"))["dependencies"]


def verify_java8_jar(path):
    # Java 8 ignores module descriptors and multi-release overlays.
    with zipfile.ZipFile(path) as archive:
        for name in archive.namelist():
            if not name.endswith(".class") or name.startswith("META-INF/versions/") or name == "module-info.class":
                continue
            with archive.open(name) as entry:
                header = entry.read(8)
            if len(header) != 8 or header[:4] != b"\xca\xfe\xba\xbe" or struct.unpack(">H", header[6:8])[0] > 52:
                raise ValueError("Not Java 8 bytecode: " + str(path) + "!" + name)


def verify_dependencies(lib_dir):
    lib_dir = Path(lib_dir)
    expected = {item["file"] for item in dependencies()}
    extra = {p.name for p in lib_dir.glob("*.jar")} - expected
    if extra:
        raise ValueError("Unexpected Office verifier jars: " + ", ".join(sorted(extra)))
    for item in dependencies():
        jar = lib_dir / item["file"]
        if not jar.is_file():
            raise ValueError("Missing Office verifier dependency: " + str(jar)
                             + "; run python3 scripts/dev.py install-office-verifier")
        if sha256(jar) != item["sha256"]:
            raise ValueError("Office verifier SHA-256 mismatch: " + str(jar))
        verify_java8_jar(jar)


def install(root):
    lib_dir = Path(root) / RUNTIME / "lib"
    lib_dir.mkdir(parents=True, exist_ok=True)
    for item in dependencies():
        target = lib_dir / item["file"]
        if target.exists():
            if sha256(target) != item["sha256"]:
                raise ValueError("Office verifier SHA-256 mismatch: " + str(target))
            continue
        with urllib.request.urlopen(item["url"], timeout=60) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != item["sha256"]:
            raise ValueError("Downloaded Office verifier SHA-256 mismatch: " + item["url"])
        with tempfile.TemporaryDirectory(prefix=".download-", dir=lib_dir) as staging:
            jar = Path(staging) / item["file"]
            jar.write_bytes(data)
            verify_java8_jar(jar)
            jar.replace(target)
        print("Installed " + item["file"] + " SHA-256 " + item["sha256"], flush=True)
    verify_dependencies(lib_dir)
    print("Office verifier dependencies verified (Java 8): " + str(lib_dir))


def source_hashes(root):
    result = {}
    for name in SOURCE_NAMES:
        relative = SOURCE_DIR / (name + ".java")
        path = Path(root) / relative
        if not path.is_file():
            raise ValueError("Missing Office verifier source: " + str(path))
        result[relative.as_posix()] = sha256(path)
    return result


def build(root, output_dir, java_home, dependency_dir=None):
    """Compile only four snapshot sources; never download or use business jars/classes."""
    root, output_dir, java_home = Path(root).resolve(), Path(output_dir).resolve(), Path(java_home)
    lib_dir = Path(dependency_dir) if dependency_dir is not None else root / RUNTIME / "lib"
    verify_dependencies(lib_dir)
    sources = source_hashes(root)
    version = subprocess.check_output([str(java_home / "bin/javac"), "-version"], stderr=subprocess.STDOUT, text=True)
    if not version.strip().startswith("javac 1.8."):
        raise ValueError("Office verifier requires JDK 8, found: " + version.strip())
    output_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".build-", dir=output_dir) as temporary:
        staging = Path(temporary)
        classes, empty = staging / "classes", staging / "empty-sourcepath"
        classes.mkdir()
        empty.mkdir()
        jars = [lib_dir / item["file"] for item in dependencies()]
        subprocess.run([str(java_home / "bin/javac"), "-g", "-encoding", "UTF-8",
                        "-source", "8", "-target", "8", "-implicit:none", "-sourcepath", str(empty),
                        "-cp", os.pathsep.join(str(p.resolve()) for p in jars),
                        "-d", str(classes), *[str(root / p) for p in sources]], check=True, cwd=root)
        if source_hashes(root) != sources:
            raise ValueError("Office verifier sources changed during compilation; rebuild required")
        if not (classes / (MAIN_CLASS.replace(".", "/") + ".class")).is_file():
            raise ValueError("Office verifier main class was not compiled")
        target_lib = output_dir / "lib"
        if lib_dir.resolve() != target_lib.resolve():
            target_lib.mkdir(exist_ok=True)
            for jar in jars:
                shutil.copy2(jar, target_lib / jar.name)
        report = {"main_class": MAIN_CLASS, "java_release": 8,
                  "dependencies_sha256": sha256(MANIFEST), "sources": sources,
                  "classes": {p.relative_to(classes).as_posix(): sha256(p) for p in sorted(classes.rglob("*.class"))}}
        if (output_dir / "classes").exists():
            shutil.rmtree(output_dir / "classes")
        classes.replace(output_dir / "classes")
        (output_dir / "build.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    verify_runtime(root, output_dir)
    print("Built isolated Office verifier: " + str(output_dir), flush=True)
    return output_dir


def verify_runtime(root, output_dir):
    output_dir = Path(output_dir)
    verify_dependencies(output_dir / "lib")
    report_file = output_dir / "build.json"
    if not report_file.is_file():
        raise ValueError("Missing Office verifier build.json; run python3 scripts/dev.py build")
    report = json.loads(report_file.read_text(encoding="utf-8"))
    if report.get("sources") != source_hashes(root) or report.get("dependencies_sha256") != sha256(MANIFEST):
        raise ValueError("Office verifier build is stale; run python3 scripts/dev.py build")
    classes = output_dir / "classes"
    actual = {p.relative_to(classes).as_posix(): sha256(p) for p in sorted(classes.rglob("*.class"))}
    main = MAIN_CLASS.replace(".", "/") + ".class"
    if main not in actual or actual != report.get("classes"):
        raise ValueError("Office verifier classes missing or SHA-256 mismatch; rebuild required")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["install", "build", "verify"])
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--java-home", type=Path)
    args = parser.parse_args()
    output = args.output or args.root / RUNTIME
    try:
        if args.command == "install":
            install(args.root)
        elif args.command == "verify":
            verify_runtime(args.root, output)
            print("Office verifier runtime verified: " + str(output))
        else:
            java = args.java_home or Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip())
            build(args.root, output, java)
    except (OSError, ValueError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        parser.exit(1, str(error) + "\n")


if __name__ == "__main__":
    main()
