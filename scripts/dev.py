#!/usr/bin/env python3
"""Build and run the local macOS Agent development environment."""

import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile


if len(sys.argv) > 1 and sys.argv[1] == "test":
    from test_agent import main
    sys.exit(main(sys.argv[2:]))

if len(sys.argv) > 1 and sys.argv[1] == "install-browser":
    installer = Path(__file__).resolve().parent / "browser/install.py"
    os.execv(sys.executable, [sys.executable, str(installer), *sys.argv[2:]])


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument(
    "command", choices=["build", "install-office", "install-office-verifier", "install-browser", "install-test-deps", "deploy", "run", "test"]
)
args = parser.parse_args()

root = Path(__file__).resolve().parent.parent
# A git worktree is a parallel stream; without its own instance it would overwrite the live 8100 Tomcat.
if (root / ".git").is_file() and args.command in ("deploy", "run") and not ("DOCSYS_HOME" in os.environ and "DOCSYS_PORT" in os.environ):
    sys.exit("This is a worktree: set DOCSYS_HOME and DOCSYS_PORT to its own instance before deploy/run.")
# DOCSYS_HOME/DOCSYS_PORT select a cloned dev instance (one per parallel worktree); default is 8100.
runtime = Path(os.environ.get("DOCSYS_HOME", Path.home() / ".local/share/docsys-dev"))
port = os.environ.get("DOCSYS_PORT", "8100")
tomcat = runtime / "apache-tomcat-9.0.123"
classes = root / "WebRoot/WEB-INF/classes"
libs = root / "WebRoot/WEB-INF/lib"
app = tomcat / "webapps/DocSystem"
if args.command == "install-office-verifier":
    from office.build_verifier import install
    try:
        install(root)
    except (OSError, ValueError) as error:
        raise SystemExit(str(error))
    sys.exit(0)
if args.command == "install-test-deps":
    from test_agent import install_dependency
    try:
        install_dependency(libs)
    except (OSError, ValueError) as error:
        raise SystemExit(str(error))
    sys.exit(0)
java_home = Path(subprocess.check_output(
    ["/usr/libexec/java_home", "-v", "1.8"], text=True
).strip())
classpath = os.pathsep.join([str(classes), str(libs / "*"), str(tomcat / "lib/*")])

if args.command == "build":
    from test_agent import verify_dependencies
    from office.build_verifier import build as build_verifier, verify_dependencies as verify_verifier_dependencies
    verify_dependencies(libs)
    verify_verifier_dependencies(root / "WebRoot/WEB-INF/office-verifier/lib")
    sources = sorted(
        p for p in (root / "src").rglob("*.java")
        if "test" not in p.relative_to(root / "src").parts
        and not p.name.startswith("Test")
        and not p.name.endswith("Test.java")
    )
    classes.mkdir(parents=True, exist_ok=True)
    for p in classes.rglob("*.class"):
        p.unlink()
    from office.websocket_overlay import source_root, stage
    with tempfile.TemporaryDirectory(prefix="docsys-websocket-") as folder:
        # DocSys imports co-edit classes that only exist in DocSys-websocket source, not the release jar.
        websocket_sources = stage(source_root(root), folder)
        subprocess.run([
            str(java_home / "bin/javac"), "-g", "-encoding", "UTF-8",
            "-source", "8", "-target", "8", "-cp", classpath,
            "-d", str(classes), *map(str, sources + websocket_sources),
        ], check=True, cwd=root)
    for p in (root / "src").rglob("*"):
        if p.is_file() and p.suffix not in {".java", ".class"} and p.name != ".DS_Store":
            target = classes / p.relative_to(root / "src")
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(p, target)
    print(f"Compiled {len(sources)} production sources and copied resources.")
    build_verifier(root, root / "WebRoot/WEB-INF/office-verifier", java_home)

elif args.command == "install-office":
    office = root / "WebRoot/web/static/office-editor"
    revision = "2a8be618d8c30b24b63e8383c4df6188c3361481"
    if not office.exists():
        subprocess.run(["git", "init", str(office)], check=True)
        subprocess.run([
            "git", "-C", str(office), "fetch", "--depth", "1",
            "https://gitee.com/RainyGao/office-editor.git", revision,
        ], check=True)
        subprocess.run([
            "git", "-C", str(office), "checkout", "--detach", revision,
        ], check=True)
    installed = subprocess.check_output([
        "git", "-C", str(office), "rev-parse", "HEAD",
    ], text=True).strip()
    if installed != revision:
        raise SystemExit(f"Expected Office revision {revision}, found {installed}.")
    subprocess.run([
        str(java_home / "bin/java"), "-Xmx2g", "-cp", classpath,
        "com.DocSystem.websocket.office.FontGenerator.FontGenerator",
        "--officeEditor", str(office), "--relative", "true",
        "--use-system", "false", "--force", "false", "--thumbnails", "true",
    ], check=True, cwd=root)
    for name in [
        "web-apps/apps/api/documents/api.js", "sdkjs/common/AllFonts.js",
        "server/FileConverter/bin/AllFonts.js",
        "server/FileConverter/bin/font_selection.bin",
    ]:
        artifact = office / name
        if not artifact.is_file() or artifact.stat().st_size == 0:
            raise SystemExit(f"Missing Office artifact: {artifact}")
    if not any((office / "fonts").iterdir()):
        raise SystemExit("Office web fonts are empty.")
    shutil.copytree(root / "scripts/office/docsys-ai", office / "sdkjs-plugins/docsys-ai", dirs_exist_ok=True)
    print(f"Office {revision} and fonts are ready. Run deploy after stopping Tomcat.")

elif args.command == "deploy":
    from test_agent import verify_dependencies
    from office.build_verifier import verify_runtime
    from office.patch_sdk import patched_cell_sdk
    from office.patch_sdk_structure import patched_sheet_tabs, patched_structure_sdk
    from office.build_backend import patched_presentation_sdk
    from office.patch_word_sdk import patched_word_sdk
    from office.patch_spreadsheet_engine import patch as patch_spreadsheet_engine
    verify_dependencies(libs)
    verify_runtime(root, root / "WebRoot/WEB-INF/office-verifier")
    cell_sdk = Path("web/static/office-editor/sdkjs/cell/sdk-all.js")
    cell_ui_sdk = cell_sdk.with_name("sdk-all-min.js")
    patched_sdk = patched_structure_sdk(patched_cell_sdk((root / "WebRoot" / cell_sdk).read_bytes()))
    patched_cell_ui = patched_sheet_tabs((root / "WebRoot" / cell_ui_sdk).read_bytes())
    slide_sdk = Path("web/static/office-editor/sdkjs/slide/sdk-all.js")
    patched_slides = patched_presentation_sdk((root / "WebRoot" / slide_sdk).read_bytes())
    word_sdk = Path("web/static/office-editor/sdkjs/word/sdk-all.js")
    patched_word = patched_word_sdk((root / "WebRoot" / word_sdk).read_bytes())
    if not (classes / "com/DocSystem/agent/controller/AgentController.class").is_file():
        raise SystemExit("Run build before deploy.")
    listeners = subprocess.run([
        "lsof", "-nP", f"-iTCP:{port}", "-sTCP:LISTEN",
    ], capture_output=True, text=True)
    if listeners.returncode == 0:
        raise SystemExit("Stop the development server before deploying.")
    print(f"Deploy source: {root / 'WebRoot'} -> {app}")
    print(f"Business classes source: {classes}; run dev.py build after source changes before deploying.")
    print(f"External Office backend: {libs / 'mxsdoc.jar'} (DocSys-Libs dependency repository).")
    print(f"External Office frontend: {root / 'WebRoot/web/static/office-editor'} (installed separately).")
    target_classes = app / "WEB-INF/classes"
    for p in target_classes.rglob("*.class"):
        p.unlink()
    shutil.copytree(
        root / "WebRoot", app, dirs_exist_ok=True,
        ignore=shutil.ignore_patterns(".git", ".DS_Store"),
    )
    shutil.copytree(root / "scripts/office/docsys-ai",
                    app / "web/static/office-editor/sdkjs-plugins/docsys-ai", dirs_exist_ok=True)
    # The pinned editor merges both catalogs after loading. Its 404 handler skips
    # the merge, so an absent server catalog makes startup order-dependent.
    plugin_catalog = app / "web/static/office-editor/plugins.json"
    if not plugin_catalog.exists():
        plugin_catalog.write_text('{"pluginsData":[]}\n', encoding="utf-8")
    (app / cell_sdk).write_bytes(patched_sdk)
    (app / cell_ui_sdk).write_bytes(patched_cell_ui)
    (app / slide_sdk).write_bytes(patched_slides)
    (app / word_sdk).write_bytes(patched_word)
    # Chain pinned converter fixes without mutating the release dependency.
    with tempfile.TemporaryDirectory(prefix="docsys-office-engine-") as folder:
        office_engine = Path(folder) / "engine.jar"
        patch_spreadsheet_engine(root, libs / "mxsdoc.jar", office_engine, java_home)
        asm = libs / "truffle-api-21.2.0.jar"
        subprocess.run([str(java_home / "bin/javac"), "-cp", str(asm), "-d", folder,
                        str(root / "scripts/office/PatchWordCommentImport.java")], check=True)
        subprocess.run([str(java_home / "bin/java"), "-cp", os.pathsep.join([folder, str(asm)]),
                        "PatchWordCommentImport", str(office_engine), str(app / "WEB-INF/lib/mxsdoc.jar")], check=True)
    from office.websocket_overlay import REVISION, overlay, source_root
    overlaid = overlay(source_root(root), app / "WEB-INF/lib/mxsdoc.jar",
                       os.pathsep.join([str(app / "WEB-INF/lib/*"), str(tomcat / "lib/*"), str(app / "WEB-INF/classes")]),
                       java_home)
    print(f"Co-edit server classes from DocSys-websocket {REVISION[:9]}: {len(overlaid)} overlaid")
    browser_runtime = runtime / "browser-runtime"
    if browser_runtime.is_dir():
        shutil.copy2(root / "scripts/browser/office-worker.mjs", browser_runtime / "office-worker.mjs")
        print(f"Office worker source: {root / 'scripts/browser/office-worker.mjs'} -> {browser_runtime}")
    ini = tomcat / "webapps/docSys.ini"
    for name in ["docSysConfig.properties", "jdbc.properties"]:
        config = ini / name
        if config.is_file():
            shutil.copy2(config, target_classes / name)
    print(f"Deployed to {app}")

elif args.command == "run":
    os.chdir(tomcat)
    # Dev machines run many test instances on one disk; do not block uploads at 10% free.
    # bin/setenv.sh overwrites CATALINA_OPTS, so pass it through JAVA_OPTS.
    os.environ["JAVA_OPTS"] = (os.environ.get("JAVA_OPTS", "") + " -Ddocsys.upload.minFreeDiskPercent=0").strip()
    os.execv(str(tomcat / "bin/catalina.sh"), ["catalina.sh", "run"])
