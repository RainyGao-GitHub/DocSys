#!/usr/bin/env python3
"""Real-model DOCX acceptance without a human editor, using the isolated 8102 instance."""
import base64
import importlib.util
import json
from pathlib import Path
import sys
import time
import xml.etree.ElementTree as ET
import zipfile

sys.dont_write_bytecode = True
from http_acceptance import ACTIVE, TERMINAL, agent, confirm, guarded, require, start_stream
from isolated import Client, state, write_json

spec = importlib.util.spec_from_file_location("office_service", Path(__file__).with_name("office-service.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def main():
    instance, runtime = map(lambda value: Path(value).resolve(), sys.argv[1:])
    info = state(instance)
    require(info["port"] == 8102, "Only the isolated 8102 instance is allowed")
    acceptance = module.OfficeAcceptance(instance, info, runtime)
    acceptance.report.update({"scope": "REAL_MODEL_WITHOUT_HUMAN_EDITOR", "model_kind": "REAL_MODEL"})
    model = json.loads((instance / "private/real-office-model.json").read_text())
    credentials = json.loads((instance / "private/credentials.json").read_text())["admin"]
    client = guarded(Client())
    stream = None
    try:
        code, login = client.request("/User/login.do", {"userName": credentials["name"],
            "pwd": base64.b64encode(credentials["password"].encode()).decode(), "rememberMe": "0"}, form=True)
        require(code == 200 and login.get("status") == "ok", "Login failed")
        acceptance.clients["admin"], acceptance.users["admin"] = client, credentials["name"]
        acceptance.vid = json.loads((instance / "evidence/p1-identity.json").read_text())["repositoryId"]
        require(not acceptance.workers(), "A previous Office worker is still active")
        target = acceptance.upload("unopened")
        sid = acceptance.session("real-unopened")
        title, intro = "未打开文件的实时协作验收", "本次验证在没有真人打开编辑器时完成。"
        prompt = ("请直接编辑DOCX，仓库ID " + str(target["vid"]) + "，path=\"\"，name=\"" + target["name"]
                  + "\"。先office_read，在开头插入标题“" + title + "”，居中、加粗、16磅；将Preserved introduction"
                  + "整段改为“" + intro + "”。完整保留另外两段。每次expectedText来自office_read，"
                  + "通过确认执行，编辑后office_read核对。不要修改其他文件，不需要询问需求。")
        stream = start_stream(client, sid, model["selector"], prompt, False)
        started = stream.wait_event("start", timeout=30)
        approved, deadline = set(), time.monotonic() + 240
        print(json.dumps({"phase": "real-unopened-model-started"}), flush=True)
        while time.monotonic() < deadline:
            run = agent(client, "/agent/sessions/" + sid + "/run")
            require(run and run["id"] == started["runId"], "Run identity changed")
            pending = run.get("confirmation") or {}
            token = pending.get("confirmToken")
            if run["status"] == "waiting_confirmation" and token not in approved:
                require(run["steps"][-1]["name"] == "office_edit", "Unexpected write confirmation")
                confirm(client, token)
                approved.add(token)
            if run["status"] in TERMINAL:
                break
            time.sleep(0.2)
        else:
            raise module.AcceptanceFailure("Real-model run timed out")
        stream.finish(timeout=15)
        acceptance.report["run"] = {"status": run["status"], "steps": run["steps"], "answer": run.get("answer")}
        edits = [s for s in run["steps"] if s["name"] == "office_edit"]
        acceptance.check("real model confirmed and edited the unopened document",
                         bool(approved) and bool(edits) and all(s["status"] == "success" for s in edits))
        reads = [s for s in run["steps"] if s["name"] == "office_read" and s["status"] == "success"]
        final = reads[-1]["data"]["elements"]
        acceptance.check("live title and introduction match the request",
                         final[0]["text"] == title and final[0]["alignment"] == "center"
                         and all(r["format"]["bold"] and r["format"]["size"] == 16 for r in final[0]["runs"] if r["text"])
                         and any(p.get("text") == intro for p in final))
        before = time.monotonic()
        family = acceptance.family(acceptance.workers())
        print(json.dumps({"phase": "waiting-for-real-unopened-idle-save"}), flush=True)
        while acceptance.workers() and time.monotonic() - before < 145:
            time.sleep(0.5)
        acceptance.check("real model editor automatically closed after inactivity", not acceptance.workers())
        acceptance.wait_closed(family)
        file = acceptance.persisted(target, title)
        with zipfile.ZipFile(file) as archive:
            root = ET.fromstring(archive.read("word/document.xml"))
        ns = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}
        paragraphs = root.findall("w:body/w:p", ns)
        val = "{" + ns["w"] + "}val"
        acceptance.check("saved title retains centering and bold 16pt",
                         paragraphs[0].find("w:pPr/w:jc", ns).get(val) == "center"
                         and all(r.find("w:rPr/w:b", ns) is not None and r.find("w:rPr/w:sz", ns).get(val) == "32"
                                 for r in paragraphs[0].findall("w:r", ns) if r.find("w:t", ns) is not None))
        acceptance.report["status"] = "passed"
    except Exception as error:
        acceptance.report["status"] = "failed"
        acceptance.report["failure"] = {"type": type(error).__name__,
            "check": str(error) if isinstance(error, module.AcceptanceFailure) else "Unexpected acceptance failure"}
    finally:
        acceptance.cleanup()
        if stream:
            stream.finish(timeout=15)
        write_json(instance / "evidence/real-office-unopened.json", acceptance.report)
    print(json.dumps({"status": acceptance.report["status"], "report": "real-office-unopened.json"}))
    return 0 if acceptance.report["status"] == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
