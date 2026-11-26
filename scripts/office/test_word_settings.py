#!/usr/bin/env python3
"""Real DOCX -> bin -> native SDK save/reopen compatibility regression."""

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET
import zipfile

from patch_word_sdk import patched_word_sdk

ROOT = Path(__file__).resolve().parents[2]
OFFICE = ROOT / "WebRoot/web/static/office-editor"
W = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
URI = "http://schemas.microsoft.com/office/word"
EDIT = "DOCSYS_SETTINGS_EDIT"
ET.register_namespace("w", W[1:-1])


def settings(path):
    with zipfile.ZipFile(path) as archive:
        root = ET.fromstring(archive.read("word/settings.xml"))
    return [dict(n.attrib) for n in root.findall(W + "compat/" + W + "compatSetting")]


def document(path):
    with zipfile.ZipFile(path) as archive:
        root = ET.fromstring(archive.read("word/document.xml"))
    # Compare content, direct formatting and layout independently of SDK internals.
    def canonical(node):
        attrs = {k: v for k, v in node.attrib.items() if "rsid" not in k}
        return [node.tag, sorted(attrs.items()), node.text or "", [canonical(n) for n in node]]
    return canonical(root)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True, help="Original failure source, never modified")
    parser.add_argument("--engine", type=Path, default=ROOT / "WebRoot/WEB-INF/lib/mxsdoc.jar")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    source_hash = hashlib.sha256(args.source.read_bytes()).hexdigest()
    original = (OFFICE / "sdkjs/word/sdk-all.js").read_bytes()
    patched = patched_word_sdk(original)
    assert patched_word_sdk(patched) == patched
    try:
        patched_word_sdk(original + b" ")
        raise AssertionError("Changed SDK must be rejected")
    except ValueError:
        pass
    java = Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip())
    classes = output / "classes"
    classes.mkdir()
    libraries = [p for p in sorted((ROOT / "WebRoot/WEB-INF/lib").glob("*.jar")) if p.name != "mxsdoc.jar"]
    cp = ":".join(map(str, [args.engine.resolve(), classes, args.engine.resolve().parent / "classes",
                           ROOT / "WebRoot/WEB-INF/classes", *libraries]))
    subprocess.run([str(java / "bin/javac"), "-encoding", "UTF-8", "-cp", cp, "-d", str(classes),
                    str(Path(__file__).with_name("WordSettingsFixture.java"))], check=True)

    def sdk_copy(name, content, edit=False, fresh=False):
        target = output / name
        (target / "sdkjs/word").mkdir(parents=True)
        (target / "server/FileConverter/bin").mkdir(parents=True)
        for folder in ("slide", "cell"):
            (target / "sdkjs" / folder).symlink_to(OFFICE / "sdkjs" / folder)
        if edit:
            shutil.copytree(OFFICE / "sdkjs/common/Native", target / "sdkjs/common/Native")
            for child in (OFFICE / "sdkjs/common").iterdir():
                if child.name != "Native":
                    (target / "sdkjs/common" / child.name).symlink_to(child)
            with (target / "sdkjs/common/Native/native.js").open("a") as stream:
                stream.write("\nvar settingsOpen=NativeOpenFileData;NativeOpenFileData=function(){"
                             "settingsOpen.apply(this,arguments);" +
                             ("Api.Ea.Ua=new AscCommonWord.GBa(Api.Ea.Fd,true);"
                              "if(Api.Ea.Ua.xj.docsysCompatSettings!==undefined)"
                              "throw new Error('Fresh document inherited import settings');" if fresh else "") +
                             "var run=Api.Ea.Ua.aa[0].aa[0];"
                             "if(typeof run.Uj!=='function')throw new Error('Missing text run');"
                             "run.Uj(' " + EDIT + "');};\n")
        else:
            (target / "sdkjs/common").symlink_to(OFFICE / "sdkjs/common")
        (target / "web-apps").symlink_to(OFFICE / "web-apps")
        for child in (OFFICE / "server/FileConverter/bin").iterdir():
            (target / "server/FileConverter/bin" / child.name).symlink_to(child)
        shutil.copy2(OFFICE / "sdkjs/word/sdk-all-min.js", target / "sdkjs/word/sdk-all-min.js")
        (target / "sdkjs/word/sdk-all.js").write_bytes(content)
        return target / "server/FileConverter/bin"

    old_fonts = sdk_copy("released-sdk", original)
    fonts = sdk_copy("patched-sdk", patched)
    edited_fonts = sdk_copy("edited-sdk", patched, True)
    fresh_fonts = sdk_copy("fresh-sdk", patched, True, True)
    old_fresh_fonts = sdk_copy("fresh-released-sdk", original, True, True)

    def run(label, arguments):
        with (output / (label + ".log")).open("w") as log:
            subprocess.run([str(java / "bin/java"), "-Xmx1500m", "-Dpolyglot.engine.WarnInterpreterOnly=false",
                            "-cp", cp, "WordSettingsFixture", *map(str, arguments)],
                           stdout=log, stderr=subprocess.STDOUT, check=True, timeout=90)

    report = {"passed": False, "scope": "REAL_CONVERTER_NATIVE_SDK_NO_SERVER_MODEL_OR_VISUAL_ACCEPTANCE",
              "engineSha256": hashlib.sha256(args.engine.read_bytes()).hexdigest(),
              "sdkSha256": hashlib.sha256(patched).hexdigest(), "checks": {}, "cases": {}}
    for name, entries in {"empty": [], "disabled": [("compatibilityMode", "14"),
            ("enableOpenTypeFeatures", "0"), ("overrideTableStyleFontSizeAndJustification", "0"),
            ("doNotFlipMirrorIndents", "0")], "enabled": [("compatibilityMode", "15"),
            ("enableOpenTypeFeatures", "1"), ("overrideTableStyleFontSizeAndJustification", "1"),
            ("doNotFlipMirrorIndents", "1")], "custom": [("enableOpenTypeFeatures", "0"),
            ("customCompatibilitySetting", "9"),
            ("vendorFeature", "false", "https://example.org/word/compat")],
            "boolean": [("enableOpenTypeFeatures", "false"),
                        ("overrideTableStyleFontSizeAndJustification", "true"),
                        ("doNotFlipMirrorIndents", "false")]}.items():
        source = output / (name + ".docx")
        if name == "empty":
            shutil.copy2(args.source, source)
            assert settings(source) == []
        else:
            with zipfile.ZipFile(args.source) as before, zipfile.ZipFile(source, "w") as after:
                for item in before.infolist():
                    data = before.read(item.filename)
                    if item.filename == "word/settings.xml":
                        root = ET.fromstring(data)
                        for compat in root.findall(W + "compat"):
                            root.remove(compat)
                        compat = ET.SubElement(root, W + "compat")
                        for entry in entries:
                            key, value = entry[:2]
                            ET.SubElement(compat, W + "compatSetting",
                                          {W + "name": key, W + "uri": entry[2] if len(entry) == 3 else URI,
                                           W + "val": value})
                        data = ET.tostring(root)
                    after.writestr(item, data)
        run(name + "-old", ["roundtrip", source, output / (name + "-old"), old_fonts])
        run(name + "-new", ["roundtrip", source, output / name, fonts])
        saved = output / name / "empty-changes.docx"
        run(name + "-reopen", ["roundtrip", saved, output / (name + "-reopen"), fonts])
        run(name + "-edit", ["export", output / name / "data/Editor.bin", output / (name + "-edited.docx"), edited_fonts])
        run(name + "-edit-reopen", ["roundtrip", output / (name + "-edited.docx"), output / (name + "-edited-reopen"), fonts])
        expected = settings(source)
        stages = {"direct": output / name / "direct.docx", "saved": saved,
                  "reopened": output / (name + "-reopen") / "empty-changes.docx",
                  "edited": output / (name + "-edited.docx"),
                  "editedReopened": output / (name + "-edited-reopen") / "empty-changes.docx"}
        checks = {stage + "Settings": settings(path) == expected for stage, path in stages.items()}
        old = output / (name + "-old/empty-changes.docx")
        checks["releasedFailureDetected"] = settings(old) != expected
        checks["patchedSaveKeepsOldBody"] = document(saved) == document(old)
        checks["bodyStableOnReopen"] = document(saved) == document(stages["reopened"])
        for stage in ("edited", "editedReopened"):
            with zipfile.ZipFile(stages[stage]) as archive:
                doc = ET.fromstring(archive.read("word/document.xml"))
                checks[stage + "Text"] = EDIT in "".join(doc.itertext())
        checks["editedBodyStableOnReopen"] = document(stages["edited"]) == document(stages["editedReopened"])
        edited_body = document(stages["edited"])
        def remove_edit(node):
            if node[0] == W + "t":
                node[2] = node[2].replace(" " + EDIT, "")
            for child in node[3]:
                remove_edit(child)
        remove_edit(edited_body)
        checks["editChangesTextOnly"] = edited_body == document(saved)
        report["cases"][name] = {"checks": checks, "expected": expected, "old": settings(old),
                                 "saved": settings(saved)}
        report["checks"].update({name + "-" + k: v for k, v in checks.items()})
    for label, sdk in [("fresh", fresh_fonts), ("fresh-old", old_fresh_fonts)]:
        run(label, ["export", output / "empty/data/Editor.bin", output / (label + ".docx"), sdk])
    report["checks"]["freshDocumentKeepsReleasedSettings"] = settings(output / "fresh.docx") == settings(output / "fresh-old.docx")
    report["checks"]["freshDocumentHasCompatibilityDefaults"] = len(settings(output / "fresh.docx")) == 4
    report["checks"]["freshDocumentKeepsReleasedBody"] = document(output / "fresh.docx") == document(output / "fresh-old.docx")
    report["checks"].update({"idempotentPatch": patched_word_sdk(patched) == patched, "unknownSdkRejected": True})
    report["checks"]["sourceUnchanged"] = source_hash == hashlib.sha256(args.source.read_bytes()).hexdigest()
    spec = importlib.util.spec_from_file_location("journey", ROOT / "scripts/acceptance/office_journey_checks.py")
    oracle = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(oracle)
    report["originalOracleDiagnostic"] = oracle.check_original("docx-minutes", output / "empty.docx",
                                                             output / "empty/empty-changes.docx")
    report["remainingSettingsSerialization"] = "Java emits doNotCompress and an empty compat element; not changed or waived here."
    report["passed"] = all(report["checks"].values())
    (output / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps({"passed": report["passed"], "checks": len(report["checks"]),
                      "failures": [k for k, v in report["checks"].items() if not v],
                      "result": str(output / "result.json")}, ensure_ascii=False))
    raise SystemExit(0 if report["passed"] else 1)


if __name__ == "__main__":
    main()
