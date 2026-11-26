#!/usr/bin/env python3
"""Exercise the pinned PPT converter, native SDK save, reopen and live edits."""

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[2]
OFFICE = ROOT / "WebRoot/web/static/office-editor"
NS = {"a": "http://schemas.openxmlformats.org/drawingml/2006/main",
      "p": "http://schemas.openxmlformats.org/presentationml/2006/main"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--base-engine", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--source", type=Path, help="Additional original failure input; copied, never changed")
    args = parser.parse_args()
    output, build = args.output.resolve(), args.build.resolve()
    output.mkdir(parents=True, exist_ok=False)
    java = Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip())
    spec = importlib.util.spec_from_file_location("journey", ROOT / "scripts/acceptance/office_journey_checks.py")
    oracle = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(oracle)
    classes = output / "classes"
    classes.mkdir()
    libraries = [p for p in sorted((ROOT / "WebRoot/WEB-INF/lib").glob("*.jar")) if p.name != "mxsdoc.jar"]
    common = [str(classes), str(build / "classes"), *map(str, libraries)]
    cp = ":".join([str(build / "mxsdoc.jar"), *common])
    subprocess.run([str(java / "bin/javac"), "-encoding", "UTF-8", "-cp", cp, "-d", str(classes),
                    str(Path(__file__).with_name("PptFidelityFixture.java")),
                    str(ROOT / "scripts/acceptance/OfficeJourneyFixture.java")], check=True)

    def run(label, arguments, base=False):
        classpath = ":".join([str(args.base_engine), *common]) if base else cp
        with (output / (label + ".log")).open("w") as log:
            subprocess.run([str(java / "bin/java"), "-Xmx1500m", "-Dpolyglot.engine.WarnInterpreterOnly=false",
                            "-cp", classpath, *map(str, arguments)], stdout=log, stderr=subprocess.STDOUT,
                           check=True, timeout=90)

    def sdk_copy(name, patched, edit=False):
        target = output / name
        (target / "sdkjs/slide").mkdir(parents=True)
        (target / "server/FileConverter/bin").mkdir(parents=True)
        for folder in ("word", "cell"):
            (target / "sdkjs" / folder).symlink_to(OFFICE / "sdkjs" / folder)
        if edit:
            shutil.copytree(OFFICE / "sdkjs/common/Native", target / "sdkjs/common/Native")
            for child in (OFFICE / "sdkjs/common").iterdir():
                if child.name != "Native":
                    (target / "sdkjs/common" / child.name).symlink_to(child)
            native = target / "sdkjs/common/Native/native.js"
            with native.open("a") as stream:
                stream.write("\n" + Path(__file__).with_name("ppt-fidelity-model.js").read_text())
        else:
            (target / "sdkjs/common").symlink_to(OFFICE / "sdkjs/common")
        (target / "web-apps").symlink_to(OFFICE / "web-apps")
        for child in (OFFICE / "server/FileConverter/bin").iterdir():
            (target / "server/FileConverter/bin" / child.name).symlink_to(child)
        shutil.copy2(OFFICE / "sdkjs/slide/sdk-all-min.js", target / "sdkjs/slide/sdk-all-min.js")
        shutil.copy2(build / "sdkjs/slide/sdk-all.js" if patched else OFFICE / "sdkjs/slide/sdk-all.js",
                     target / "sdkjs/slide/sdk-all.js")
        return target / "server/FileConverter/bin"

    fonts = sdk_copy("patched-sdk", True)
    old_fonts = sdk_copy("released-sdk", False)
    edit_fonts = sdk_copy("edited-sdk", True, edit=True)
    sources = {}
    for kind in ("body", "textbox"):
        source = output / (kind + ".pptx")
        run("create-" + kind, ["PptFidelityFixture", "create", source, kind])
        sources[kind] = source
    journey = output / "journey.pptx"
    run("create-journey", ["OfficeJourneyFixture", "pptx", journey])
    sources["journey"] = journey
    if args.source:
        sources["original"] = output / "original.pptx"
        shutil.copy2(args.source, sources["original"])
    report = {"passed": False, "scope": "Real converter and native SDK; no browser, model, deployment or visual acceptance",
              "jarSha256": hashlib.sha256((build / "mxsdoc.jar").read_bytes()).hexdigest(),
              "sdkSha256": hashlib.sha256((build / "sdkjs/slide/sdk-all.js").read_bytes()).hexdigest(),
                "checks": {}, "cases": {}, "equivalentSerialization": []}

    def inspect(path):
        result = oracle.inspect_pptx(path)
        with zipfile.ZipFile(path) as package:
            for index, slide in enumerate(result["slides"]):
                # The released converter adds an empty timing element on the
                # second import. It has no animation nodes, attributes or text.
                # Keep every nonempty timing node in the comparison.
                content = slide["content"]
                empty_timing = ("{" + NS["p"] + "}timing", [], "", [])
                if empty_timing in content[3]:
                    content[3].remove(empty_timing)
                    content[1][:] = [attr for attr in content[1] if attr[0] != "showMasterPhAnim"]
                    report["equivalentSerialization"].append({"file": str(path), "slide": index + 1,
                                                              "difference": "Empty p:timing, no animation payload"})
        return result

    def compare(before, after):
        return {"pageSize": not oracle.semantic_differences(before["size"], after["size"]),
                "themeAndMaster": not oracle.semantic_differences(before["typography"], after["typography"]),
                "notes": [s["noteText"] for s in before["slides"]] == [s["noteText"] for s in after["slides"]],
                "slides": not oracle.semantic_differences([s["content"] for s in before["slides"]],
                                                         [s["content"] for s in after["slides"]])}

    for name, source in sources.items():
        before = inspect(source)
        run(name + "-patched", ["PptFidelityFixture", "roundtrip", source, output / name, fonts])
        run(name + "-released", ["PptFidelityFixture", "roundtrip", source, output / (name + "-released"), old_fonts], base=True)
        final = output / name / "empty-changes.pptx"
        run(name + "-reopen", ["PptFidelityFixture", "roundtrip", final, output / (name + "-reopened"), fonts])
        after = inspect(final)
        checks = {}
        for stage, path in [("direct", output / name / "direct.pptx"), ("saved", final),
                            ("reopened", output / (name + "-reopened") / "empty-changes.pptx")]:
            reference = after if stage == "reopened" else before
            for key, value in compare(reference, inspect(path)).items():
                checks[stage + "-" + key] = value
        old = inspect(output / (name + "-released") / "empty-changes.pptx")
        checks["releasedThemeFailureDetected"] = not compare(before, old)["themeAndMaster"]
        if name in ("textbox", "original"):
            checks["releasedNotesFailureDetected"] = not compare(before, old)["notes"]
        else:
            checks["releasedStandardNotesPreserved"] = compare(before, old)["notes"]
        report["cases"][name] = {"checks": checks,
            "typographyDifferences": oracle.semantic_differences(before["typography"], after["typography"]),
            "cumulativeReopenContentDifferences": oracle.semantic_differences(
                [s["content"] for s in before["slides"]],
                [s["content"] for s in inspect(output / (name + "-reopened") / "empty-changes.pptx")["slides"]]),
            "savedNotes": [s["noteText"] for s in after["slides"]]}
        report["checks"].update({name + "-" + k: v for k, v in checks.items()})

    run("live-edits", ["PptFidelityFixture", "export", output / "journey/data/Editor.bin",
                        output / "edited.pptx", edit_fonts])
    with zipfile.ZipFile(output / "edited.pptx") as archive:
        theme = ET.fromstring(archive.read("ppt/theme/theme1.xml"))
        master = ET.fromstring(archive.read("ppt/slideMasters/slideMaster1.xml"))
        major = theme.find("a:themeElements/a:fontScheme/a:majorFont", NS)
        body = master.find("p:txStyles/p:bodyStyle/a:lvl1pPr", NS)
        report["checks"]["editedHansFontSaved"] = any(n.get("script") == "Hans"
            and n.get("typeface") == "Noto Sans CJK SC" for n in major.findall("a:font", NS))
        report["checks"]["editedLatinFontSaved"] = major.find("a:latin", NS).get("typeface") == "DejaVu Sans"
        report["checks"]["editedPercentSpacingSaved"] = body.find("a:spcBef/a:spcPct", NS).get("val") == "35000"
        report["checks"]["editedKerningSaved"] = body.find("a:defRPr", NS).get("kern") == "1400"
    edited = inspect(output / "edited.pptx")
    before = inspect(journey)
    kept = [0, 1, 3, 4, 5, 6, 7]
    report["checks"]["deletedSlideAndNotesFollowIdentity"] = len(edited["slides"]) == 7 and all(
        edited["slides"][i]["noteText"] == before["slides"][old]["noteText"] for i, old in enumerate(kept) if i != 0)
    report["checks"]["editedNotesSaved"] = "New speaker note" in str(edited["slides"][0]["noteText"])
    report["checks"]["editedSlideSaved"] = "Edited" in str(edited["slides"][1]["text"])
    run("edited-reopen", ["PptFidelityFixture", "roundtrip", output / "edited.pptx", output / "edited-reopened", fonts])
    reopened = inspect(output / "edited-reopened/empty-changes.pptx")
    report["checks"].update({"editedReopen-" + k: v for k, v in compare(edited, reopened).items()})
    report["passed"] = all(report["checks"].values())
    (output / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps({"passed": report["passed"], "checks": len(report["checks"]),
                      "failures": [k for k, v in report["checks"].items() if not v],
                      "result": str(output / "result.json")}, ensure_ascii=False))
    raise SystemExit(0 if report["passed"] else 1)


if __name__ == "__main__":
    main()
