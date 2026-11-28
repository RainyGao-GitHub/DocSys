#!/usr/bin/env python3
"""Office Service acceptance through real 8102 Agent HTTP and the real worker.

Run after deployment/login checks and exclusive fake-model ownership are granted:
    python3 scripts/acceptance/office-service.py --instance INSTANCE \
        --runtime RUNTIME --exclusive-model-plan

Uses the existing P1 repository and private/p0-poi/fixture.docx. Creates unique
documents, temporary vision-declared fake models and owned chats. Documents remain
for inspection; chats/artifacts/models are removed and model controls restored.
Never starts, deploys, kills or reconfigures the server/worker. Cancellation uses
the product HTTP endpoint; idle really waits 120 seconds with no Office requests.
Only this run's validated PNG mtime is changed to exercise immediate expiry.
The hourly artifact sweep is covered by TestOfficeCoEditLifecycle, not accelerated
here. Raw cookies, tickets, confirmation tokens, SSE and model bodies are not saved.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import stat
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

sys.dont_write_bytecode = True
from http_acceptance import (ACTIVE, BASE, TERMINAL, AcceptanceFailure, ModelPlan,
                             agent, confirm, guarded, require, start_stream, wait_run)
from isolated import Client, state, write_json


class OfficeAcceptance:
    def __init__(self, instance, info, runtime):
        self.instance, self.info, self.runtime = instance, info, runtime
        self.name = "office-service-" + secrets.token_hex(6)
        self.private = instance / "private" / self.name
        self.evidence = instance / "evidence" / self.name
        self.private.mkdir(mode=0o700)
        self.evidence.mkdir(mode=0o700)
        self.report = {"status": "running", "scope": "REAL_AGENT_HTTP_REAL_OFFICE_WORKER",
                       "model_kind": "SCRIPTED_FAKE_OPENAI", "vision_declared": True,
                       "namespace": self.name, "checks": [], "runs": [], "cleanup": []}
        self.clients, self.users, self.models, self.sessions = {}, {}, {}, {}
        self.runs, self.worker_pids = [], set()
        self.plan = None
        self.phase = "setup"
        self.save()

    def save(self):
        write_json(self.evidence / "report.json", self.report)
        write_json(self.private / "resources.json", {"sessions": self.sessions, "models": self.models})

    def check(self, name, passed, **facts):
        self.report["checks"].append({"name": name, "passed": bool(passed), **facts})
        self.save()
        require(passed, name)

    def processes(self):
        output = subprocess.check_output(["ps", "-axo", "pid=,ppid=,command="], text=True)
        return {int(p[0]): (int(p[1]), p[2]) for line in output.splitlines()
                if len(p := line.strip().split(None, 2)) == 3}

    def workers(self):
        driver = "-Dplaywright.cli.dir=" + str(self.runtime / "driver")
        return {pid for pid, (parent, command) in self.processes().items()
                if parent == self.info["tomcat_pid"] and driver in command.split()
                and command.endswith(" com.DocSystem.agent.browser.worker.OfficeWorker")}

    def family(self, roots):
        processes, found = self.processes(), set(roots)
        while True:
            children = {pid for pid, (parent, _) in processes.items() if parent in found}
            if children <= found:
                return found
            found |= children

    def wait_closed(self, pids, timeout=10):
        deadline = time.monotonic() + timeout
        while pids & self.processes().keys():
            require(time.monotonic() < deadline, "Worker or browser child survived graceful shutdown")
            time.sleep(0.2)

    def setup(self):
        processes = self.processes()
        command = processes.get(self.info["tomcat_pid"], (None, ""))[1]
        self.check("process belongs to the supplied instance and Office runtime",
                   "-Dcatalina.base=" + str(self.instance / "runtime/tomcat") in command
                   and "-Ddocsys.browser.runtime=" + str(self.runtime) in command)
        self.check("no pre-existing Service workers", not self.workers())
        credentials = json.loads((self.instance / "private/credentials.json").read_text())
        for role in ("admin", "user"):
            user, client = credentials[role], guarded(Client())
            code, result = client.request("/User/login.do", {"userName": user["name"],
                "pwd": base64.b64encode(user["password"].encode()).decode(), "rememberMe": "0"}, form=True)
            self.check(role + " login", code == 200 and result.get("status") == "ok")
            self.clients[role], self.users[role] = client, user["name"]
        require(self.users["admin"] != self.users["user"], "Two distinct users are required")
        code, metrics = self.clients["admin"].request("/agent/metrics")
        gauges = [m for m in metrics.get("meters", []) if m.get("name") == "agent.active.runs"]
        self.check("no active runs before taking the fake plan", code == 200 and len(gauges) == 1
                   and gauges[0].get("measurements") == [{"statistic": "VALUE", "value": 0.0}])
        prior = json.loads((self.instance / "evidence/p1-identity.json").read_text())
        require(prior.get("passed") is True and type(prior.get("repositoryId")) is int
                and prior["repositoryId"] > 0, "A successful P1 repository is required")
        self.vid = prior["repositoryId"]
        self.plan = ModelPlan(self.instance, self.private)
        for role, client in self.clients.items():
            model = agent(client, "/agent/models/custom", {"name": self.name + "-" + role,
                "modelName": "acceptance-fake", "supportsVision": "true",
                "endpoint": "http://127.0.0.1:" + str(self.info["fake_port"]) + "/v1"})
            require(model.get("selector") == "user:" + str(model.get("id")), "Unexpected model selector")
            self.models[role] = model
            self.save()
        self.targets = [self.upload(label) for label in ("slot0", "slot1", "slot2", "slot3",
                                                        "slot4", "cancel", "idle")]
        self.report["repository_id"] = self.vid
        self.report["documents"] = [target["name"] for target in self.targets]
        self.save()

    def upload(self, label, content=None):
        if content is None:
            fixture = self.instance / "private/p0-poi/fixture.docx"
            require(fixture.is_file() and not fixture.is_symlink(), "P0 DOCX fixture is required")
            content = fixture.read_bytes()
            extension, mime = ".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        else:
            extension, mime = ".png", "image/png"
        name, boundary = self.name + "-" + label + extension, "office-" + secrets.token_hex(16)
        fields = {"reposId": self.vid, "path": "", "name": name, "type": 1, "size": len(content)}
        parts = []
        for key, value in fields.items():
            parts.append(("--" + boundary + '\r\nContent-Disposition: form-data; name="' + key
                          + '"\r\n\r\n' + str(value) + "\r\n").encode())
        parts.extend([("--" + boundary + '\r\nContent-Disposition: form-data; name="uploadFile"; filename="'
                       + name + '"\r\nContent-Type: ' + mime + '\r\n\r\n').encode(), content,
                      ("\r\n--" + boundary + "--\r\n").encode()])
        request = urllib.request.Request(BASE + "/Doc/uploadDoc.do", data=b"".join(parts),
            headers={"Content-Type": "multipart/form-data; boundary=" + boundary,
                     "X-Requested-With": "XMLHttpRequest"}, method="POST")
        with self.clients["admin"].opener.open(request, timeout=45) as response:
            result = json.load(response)
            require(response.status == 200 and result.get("status") == "ok", "Fixture upload failed")
        return {"vid": self.vid, "path": "", "name": name}

    def session(self, label, role="admin"):
        client = self.clients[role]
        sid = agent(client, "/agent/sessions", {"title": self.name + "-" + label})["sessionId"]
        require(isinstance(sid, str) and re.fullmatch(r"[A-Za-z0-9_-]+", sid), "Invalid chat ID")
        self.sessions[sid] = role
        self.save()
        result = agent(client, "/agent/permission/mode", {"sessionId": sid, "mode": "manual"}, form=True)
        require(result.get("mode") == "manual", "Manual confirmation is required")
        return sid

    @staticmethod
    def tool(name, target, ops=None):
        return {"name": "office_" + name, "arguments": {**target, **({"ops": ops} if ops is not None else {})}}

    def calls(self, scenario):
        path = self.instance / "evidence/model-calls.jsonl"
        if not path.exists():
            return []
        return [record for line in path.read_bytes().splitlines(keepends=True)
                if line.endswith(b"\n") and (record := json.loads(line)).get("scenario") == scenario]

    def drive(self, label, sid, steps, *, blocked=False):
        role, scenario = self.sessions[sid], self.name + "-" + label
        self.plan.set(scenario, steps, block=blocked)
        if blocked:
            control = json.loads(self.plan.paths[0].read_text())
            control["blockAfter"] = len(steps)
            write_json(self.plan.paths[0], control)
            self.plan.expected[0] = self.plan.paths[0].read_bytes()
        stream = start_stream(self.clients[role], sid, self.models[role]["selector"], scenario, False)
        entry = {"sid": sid, "role": role, "stream": stream, "id": None, "approvals": {}}
        self.runs.append(entry)
        start = stream.wait_event("start", timeout=30)
        require(start.get("sessionId") == sid and start.get("runId"), "Unexpected run identity")
        entry["id"] = start["runId"]
        approved, deadline = set(), time.monotonic() + 180
        while time.monotonic() < deadline:
            run = agent(self.clients[role], "/agent/sessions/" + sid + "/run", timeout=5)
            require(run and run.get("id") == entry["id"], "Run changed during acceptance")
            pending = run.get("confirmation") or {}
            token = pending.get("confirmToken")
            if run.get("status") == "waiting_confirmation" and token not in approved:
                index = len(run.get("steps", [])) - 1
                require(0 <= index < len(steps) and steps[index]["name"] == "office_edit",
                        "Unexpected write confirmation")
                require(run["steps"][index].get("arguments") == steps[index]["arguments"],
                        "Confirmation does not match the exact scripted operations")
                pending_items = agent(self.clients[role], "/agent/confirm/pending?sessionId=" + sid)["items"]
                require(len(pending_items) == 1 and pending_items[0].get("confirmToken") == token
                        and pending_items[0].get("operation") == "office_edit",
                        "Office edit has no matching persistent pending audit")
                params = json.loads(pending_items[0]["params"])
                expected = steps[index]["arguments"]
                self.check(label + " pending audit retains locator and redacts ops",
                           all(str(params.get(k)) == str(expected[k]) for k in ("vid", "path", "name"))
                           and isinstance(params.get("ops"), str)
                           and re.fullmatch(r"\[REDACTED length=\d+ sha256=[0-9a-f]{64}\]", params["ops"]) is not None)
                confirm(self.clients[role], token)
                entry["approvals"][index] = token
                approved.add(token)
            actual = run.get("steps", [])
            require(len(actual) <= len(steps), "An Office operation was retried or an extra tool ran")
            if (blocked and len(actual) == len(steps) and all(s.get("status") == "success" for s in actual)
                    and any(c.get("step") == len(steps) and not c.get("completionReview") for c in self.calls(scenario))):
                require(run.get("status") == "running" and not stream.ended, "Blocked run ended before cancellation")
                break
            if run.get("status") in TERMINAL:
                require(not blocked, "Run ended before reaching the blocking fake model")
                stream.finish(timeout=15)
                break
            time.sleep(0.2)
        else:
            raise AcceptanceFailure("Office Agent run timed out")
        self.check(label + " exact tool sequence", [s.get("name") for s in actual] == [s["name"] for s in steps],
                   statuses=[s.get("status") for s in actual], confirmations=len(approved))
        self.report["runs"].append({"scenario": scenario, "status": run.get("status"),
                                    "tools": [{"name": s.get("name"), "status": s.get("status")} for s in actual]})
        if entry["approvals"]:
            self.audit(label, sid, run, entry)
        self.save()
        return run, scenario, entry

    def success(self, label, sid, steps):
        run, scenario, entry = self.drive(label, sid, steps)
        self.check(label + " tool receipts", all(s.get("status") == "success" for s in run["steps"])
                   and run.get("status") in {"completed", "partial"})
        for step, requested in zip(run["steps"], steps):
            if step["name"] == "office_edit":
                data = step.get("data") or {}
                ops = requested["arguments"]["ops"]
                require(data.get("complete") is True and data.get("applied") == len(ops)
                        and data.get("results") == [{"index": i, "op": op["op"], "status": "applied"}
                                                  for i, op in enumerate(ops)],
                        "Edit did not return all exact complete live receipts")
        return run, scenario, entry

    def audit(self, label, sid, run, entry):
        database = self.instance / "runtime/acceptance.sqlite"
        require(database.is_file() and not database.is_symlink(), "Isolated audit database is missing")
        with sqlite3.connect(database.as_uri() + "?mode=ro", uri=True) as connection:
            connection.execute("PRAGMA query_only=ON")
            rows = connection.execute(
                "SELECT status,confirm_token,operation_params,result_message FROM audit_logs "
                "WHERE user_id=? AND session_id=? AND operation='office_edit'",
                (self.users[entry["role"]], sid)).fetchall()
        for index, token in entry["approvals"].items():
            args = run["steps"][index]["arguments"]
            approved = [r for r in rows if r[1] == token and r[0] == "APPROVED"]
            terminal = [r for r in rows if r[1] is None
                        and r[0] == ("COMPLETED" if run["steps"][index]["status"] == "success" else "FAILED")
                        and all(str(json.loads(r[2]).get(k)) == str(args[k]) for k in ("vid", "path", "name"))]
            self.check(label + " approved and execution audit events persisted", len(approved) == 1 and bool(terminal)
                       and all(re.fullmatch(r"\[REDACTED length=\d+ sha256=[0-9a-f]{64}\]", r[3] or "")
                               and isinstance(json.loads(r[2]).get("ops"), str)
                               and re.fullmatch(r"\[REDACTED length=\d+ sha256=[0-9a-f]{64}\]", json.loads(r[2])["ops"])
                               for r in terminal), outcome=run["steps"][index]["status"])

    def deny(self, label, sid, target, code):
        before = self.workers()
        run, _, _ = self.drive(label, sid, [self.tool("read", target)])
        step = run["steps"][0]
        self.check(label + " explicit refusal without a new worker", step.get("status") == "failed"
                   and code in str(step.get("error")) + str(step.get("summary")) and self.workers() == before, code=code)

    def new_worker(self, before):
        added = self.workers() - before
        require(len(added) == 1, "Expected exactly one real Service worker")
        self.worker_pids |= added
        return next(iter(added))

    def cancel(self, sid, run_id):
        started = time.monotonic()
        family = self.family(self.workers())
        agent(self.clients[self.sessions[sid]], "/agent/sessions/" + sid + "/run/cancel",
              {"runId": run_id}, timeout=12)
        self.wait_closed(family)
        self.check("cancel closed worker and browser processes within grace", time.monotonic() - started < 10.5,
                   elapsed_seconds=round(time.monotonic() - started, 3), processes=len(family))

    def delete(self, sid):
        agent(self.clients[self.sessions[sid]], "/agent/sessions/" + sid, method="DELETE", timeout=12)
        del self.sessions[sid]
        self.save()

    def persisted(self, target, marker):
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            code, result = self.clients["admin"].request("/Doc/getDoc.do",
                {"reposId": self.vid, "path": target["path"], "name": target["name"], "docType": 1}, form=True)
            require(code == 200 and result.get("status") == "ok", "Cannot read persisted DOCX over HTTP")
            doc = result.get("data") or {}
            file = Path(doc["localRootPath"]) / doc["path"] / doc["name"]
            require(file.resolve().is_relative_to(self.instance / "runtime/data") and file.name == target["name"],
                    "Persisted DOCX escaped the isolated repository")
            with zipfile.ZipFile(file) as archive:
                root = ET.fromstring(archive.read("word/document.xml"))
            ns = {"w": "http://schemas.openxmlformats.org/wordprocessingml/2006/main"}
            paragraphs = ["".join(t.text or "" for t in p.findall(".//w:t", ns))
                          for p in root.findall(".//w:body/w:p", ns)]
            if marker in paragraphs and marker in doc.get("docText", ""):
                self.check("closed editor persisted the exact marker and preserved other paragraphs",
                           "Human concurrent paragraph" in paragraphs and "Preserved ending" in paragraphs,
                           file=target["name"], sha256=hashlib.sha256(file.read_bytes()).hexdigest())
                return file
            time.sleep(1)
        raise AcceptanceFailure("Accepted edit did not persist after worker shutdown")

    @staticmethod
    def edit(read, marker):
        matches = [p for p in read["elements"] if p.get("type") == "paragraph" and p.get("text") == "Preserved introduction"]
        require(len(matches) == 1, "Fixture introduction did not match the live read")
        p = matches[0]
        return [{"op": "set_paragraph_text", "paragraph": p["index"], "expectedText": p["text"], "text": marker}]

    def png(self, client, sid, artifact_id):
        request = urllib.request.Request(BASE + "/agent/office/artifacts/" + sid + "/" + artifact_id)
        try:
            with guarded(client).opener.open(request, timeout=10) as response:
                return response.status, response.headers, response.read(10 * 1024 * 1024 + 1)
        except urllib.error.HTTPError as error:
            error.close()
            return error.code, {}, b""

    def artifacts(self, sid, other_sid, run, scenario):
        screenshots = [s["data"] for s in run["steps"] if s["name"] == "office_screenshot"]
        owner = self.users["admin"]
        key = hashlib.sha256((str(len(owner.encode("utf-16-le")) // 2) + ":" + owner + sid).encode()).hexdigest()
        directory = self.runtime / "office-artifacts" / key
        for shot in screenshots:
            artifact_id = shot["artifactId"]
            require(re.fullmatch(r"[0-9a-f-]{36}", artifact_id), "Unexpected screenshot artifact ID")
            code, headers, png = self.png(self.clients["admin"], sid, artifact_id)
            self.check("owner received a private valid PNG", code == 200 and png[:8] == b"\x89PNG\r\n\x1a\n"
                       and len(png) == shot["bytes"] <= 10 * 1024 * 1024 and png[12:16] == b"IHDR"
                       and struct.unpack(">II", png[16:24]) == (shot["width"], shot["height"])
                       and headers.get_content_type() == "image/png"
                       and headers.get("Cache-Control") == "private, no-store"
                       and headers.get("X-Content-Type-Options") == "nosniff")
            digest = hashlib.sha256(png).hexdigest()
            file = directory / (artifact_id + ".png")
            self.check("PNG stored only under the private owner hash", not directory.is_symlink() and not file.is_symlink()
                       and file.read_bytes() == png and stat.S_IMODE(file.stat().st_mode) == 0o600
                       and stat.S_IMODE(directory.stat().st_mode) == 0o700
                       and stat.S_IMODE(directory.parent.stat().st_mode) == 0o700)
            self.check("actual screenshot pixels reached the vision-declared fake model",
                       any(image.get("sha256") == digest and image.get("bytes") == len(png)
                           for call in self.calls(scenario) if call.get("step", 0) >= 2 and not call.get("completionReview")
                           for image in call.get("images", [])), bytes=len(png), sha256=digest)
            self.check("cross-chat screenshot denied", self.png(self.clients["admin"], other_sid, artifact_id)[0] == 404)
            self.check("other-user screenshot denied", self.png(self.clients["user"], sid, artifact_id)[0] == 403)
            self.check("anonymous screenshot denied", self.png(guarded(Client()), sid, artifact_id)[0] == 401)
        file = directory / (screenshots[0]["artifactId"] + ".png")
        before, digest = file.stat(), hashlib.sha256(file.read_bytes()).hexdigest()
        try:
            near = time.time_ns() - (7 * 86400 - 60) * 1_000_000_000
            os.utime(file, ns=(before.st_atime_ns, near), follow_symlinks=False)
            self.check("PNG readable immediately before seven days",
                       self.png(self.clients["admin"], sid, screenshots[0]["artifactId"])[0] == 200)
            expired = time.time_ns() - 7 * 86400 * 1_000_000_000
            os.utime(file, ns=(before.st_atime_ns, expired), follow_symlinks=False)
            self.check("expired PNG denied immediately without waiting for hourly sweep",
                       self.png(self.clients["admin"], sid, screenshots[0]["artifactId"])[0] == 404)
        finally:
            if file.is_file() and not file.is_symlink() and hashlib.sha256(file.read_bytes()).hexdigest() == digest:
                os.utime(file, ns=(before.st_atime_ns, before.st_mtime_ns), follow_symlinks=False)
        return directory, screenshots[-1]["artifactId"]

    def capacity_and_artifacts(self):
        owner, other, denied = self.session("slots"), self.session("other-chat"), self.session("permission", "user")
        before = self.workers()
        run, scenario, _ = self.success("screenshots", owner, [self.tool("read", self.targets[0]),
            self.tool("screenshot", self.targets[0]), self.tool("screenshot", self.targets[0])])
        self.new_worker(before)
        first = run["steps"][0]["data"]
        self.deny("same-document-across-chats", other, self.targets[0], "DOCUMENT_BUSY")
        self.deny("insufficient-edit-permission", denied, self.targets[0], "NO_PERMISSION")
        directory, artifact_id = self.artifacts(owner, other, run, scenario)
        for index in range(1, 4):
            before = self.workers()
            self.success("open-slot-" + str(index), owner, [self.tool("read", t) for t in self.targets[:index + 1]])
            self.new_worker(before)
            self.check("all reserved workers remain alive", len(self.workers()) == index + 1, workers=index + 1)
        self.deny("global-four-worker-limit", other, self.targets[4], "WORKER_LIMIT")
        marker = self.name + " normal-close-save"
        run, _, entry = self.success("normal-close-edit", owner,
            [self.tool("read", t) for t in self.targets[:4]]
            + [self.tool("edit", self.targets[0], self.edit(first, marker))])
        family = self.family(self.workers())
        started = time.monotonic()
        self.delete(owner)
        self.wait_closed(family)
        self.check("deleting a completed chat gracefully closed four editors", time.monotonic() - started < 10.5,
                   elapsed_seconds=round(time.monotonic() - started, 3))
        self.check("four slots released only after workers exited", not self.workers())
        self.persisted(self.targets[0], marker)
        self.check("chat deletion revoked PNG access and purged its owner directory",
                   self.png(self.clients["admin"], owner, artifact_id)[0] == 403 and not directory.exists())
        before = self.workers()
        reopened, _, _ = self.success("document-reopens-in-other-chat", other, [self.tool("read", self.targets[0])])
        self.new_worker(before)
        self.check("document reservation released with saved contents",
                   any(p.get("text") == marker for p in reopened["steps"][0]["data"]["elements"]))
        family = self.family(self.workers())
        self.delete(other)
        self.wait_closed(family)
        self.delete(denied)

    def cancellation(self):
        sid, target = self.session("cancel-save"), self.targets[5]
        before = self.workers()
        run, _, _ = self.success("cancel-open", sid, [self.tool("read", target)])
        self.new_worker(before)
        marker = self.name + " cancelled-save"
        steps = [self.tool("read", target), self.tool("edit", target, self.edit(run["steps"][0]["data"], marker))]
        run, _, entry = self.drive("cancel-after-applied-edit", sid, steps, blocked=True)
        require(run["steps"][1]["data"].get("complete") is True, "No complete edit receipt before cancellation")
        self.cancel(sid, entry["id"])
        cancelled = wait_run(self.clients["admin"], sid, "cancelled", timeout=10, run_id=entry["id"])
        entry["stream"].finish(timeout=10)
        self.check("active run cancelled before fake-model release", not self.plan.paths[1].exists() and not self.workers())
        self.plan.release()
        after = wait_run(self.clients["admin"], sid, "cancelled", run_id=entry["id"])
        self.check("release did not revive cancelled work", after.get("finishedAt") == cancelled.get("finishedAt"))
        self.persisted(target, marker)
        self.delete(sid)

    def idle(self):
        sid, target = self.session("real-idle-save"), self.targets[6]
        before = self.workers()
        run, _, _ = self.success("idle-open", sid, [self.tool("read", target)])
        pid = self.new_worker(before)
        marker = self.name + " idle-save"
        self.success("idle-edit", sid, [self.tool("read", target),
            self.tool("edit", target, self.edit(run["steps"][0]["data"], marker))])
        lower = time.monotonic()
        final, _, _ = self.success("idle-final-read", sid, [self.tool("read", target)])
        upper = time.monotonic()
        require(any(p.get("text") == marker for p in final["steps"][0]["data"]["elements"]), "Idle marker absent in live editor")
        family, last_progress = self.family({pid}), 0
        while pid in self.processes():
            elapsed = time.monotonic() - lower
            require(time.monotonic() < upper + 143, "Scheduled 120-second idle close did not run")
            if elapsed >= last_progress:
                print(json.dumps({"phase": "real-120-second-idle", "elapsed_seconds": round(elapsed, 1)}), flush=True)
                last_progress += 30
            time.sleep(0.5)
        elapsed = time.monotonic() - lower
        self.check("real idle kept the worker for 120 seconds then scheduled graceful close", elapsed >= 120,
                   elapsed_seconds=round(elapsed, 3), last_action_receipt_window=round(upper - lower, 3))
        self.wait_closed(family, timeout=8)
        self.check("idle closed all browser children and released capacity", not self.workers())
        self.persisted(target, marker)
        other = self.session("after-idle")
        before = self.workers()
        self.success("reservation-released-after-idle", other, [self.tool("read", target)])
        self.new_worker(before)
        family = self.family(self.workers())
        self.delete(other)
        self.wait_closed(family)
        self.delete(sid)

    def repository_image(self):
        sid, target = self.session("repository-image"), self.upload("image-doc")
        image = self.upload("image-source", base64.b64decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII="))
        source = {"vid": image["vid"], "path": image["path"], "name": image["name"]}
        run, _, _ = self.success("image-live-read", sid, [self.tool("read", target)])
        marker = self.name + " repository-image"
        ops = self.edit(run["steps"][0]["data"], marker) + [
            {"op": "insert_image", "paragraph": 0, "expectedText": marker,
             "source": source, "width": 10, "height": 10}]
        run, _, _ = self.success("authorized-repository-image", sid,
            [self.tool("edit", target, ops), self.tool("read", target)])
        self.check("repository image was downloaded privately and inserted into the live editor",
                   run["steps"][1]["data"]["elements"][0]["images"] == 1
                   and "data:image/" not in json.dumps(run["steps"]))
        family = self.family(self.workers())
        self.delete(sid)
        self.wait_closed(family)
        file = self.persisted(target, marker)
        with zipfile.ZipFile(file) as archive:
            self.check("authorized repository image persisted in the saved DOCX",
                       len([n for n in archive.namelist() if n.startswith("word/media/") and not n.endswith("/")]) == 1)

    def cleanup(self):
        # Only cancel/delete this run's chats. Preserve backups if reconciliation fails.
        clean = True
        for sid, role in list(self.sessions.items()):
            try:
                run = agent(self.clients[role], "/agent/sessions/" + sid + "/run")
                if run and run.get("status") in ACTIVE:
                    agent(self.clients[role], "/agent/sessions/" + sid + "/run/cancel", {"runId": run["id"]}, timeout=12)
            except Exception:
                clean = False
        if self.plan is not None:
            try:
                self.plan.release()
            except Exception:
                clean = False
        for entry in self.runs:
            try:
                if entry["sid"] in self.sessions:
                    wait_run(self.clients[entry["role"]], entry["sid"], TERMINAL, timeout=15)
                entry["stream"].finish(timeout=15)
            except Exception:
                clean = False
        for sid in list(self.sessions):
            try:
                self.delete(sid)
            except Exception:
                clean = False
        for role, model in list(self.models.items()):
            try:
                agent(self.clients[role], "/agent/models/custom/" + str(model["id"]), method="DELETE")
                del self.models[role]
            except Exception:
                clean = False
        self.report["cleanup"].append({"name": "owned chats, streams, artifacts and fake models reconciled", "passed": clean})
        if self.plan is not None and clean:
            try:
                self.plan.restore()
                self.report["cleanup"].append({"name": "original fake-model controls restored exactly", "passed": True})
            except Exception:
                clean = False
        if not clean and self.plan is not None:
            self.report["cleanup"].append({"name": "inspect private backups before handing over the fake plan", "passed": False})
        remaining = self.workers()
        self.report["cleanup"].append({"name": "Service worker processes zero",
                                       "passed": not remaining, "remaining_workers": len(remaining)})
        if not clean or remaining:
            self.report["status"] = "failed"
        self.save()

    def run(self):
        try:
            for phase in ("setup", "capacity_and_artifacts", "cancellation", "idle", "repository_image"):
                self.phase = phase
                print(json.dumps({"phase": phase, "model_kind": "SCRIPTED_FAKE_OPENAI"}), flush=True)
                getattr(self, phase)()
            self.report["status"] = "passed"
        except (Exception, KeyboardInterrupt) as error:
            self.report["status"] = "failed"
            self.report["failure"] = {"phase": self.phase, "error_type": type(error).__name__}
            if isinstance(error, AcceptanceFailure):
                self.report["failure"]["check"] = str(error)
        finally:
            self.cleanup()
        print(json.dumps({"status": self.report["status"], "report": str(self.evidence / "report.json"),
                          "remaining_service_workers": len(self.workers())}), flush=True)
        return 0 if self.report["status"] == "passed" else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--instance", type=Path, required=True)
    parser.add_argument("--runtime", type=Path, required=True, help="Actual docsys.browser.runtime of the isolated server")
    parser.add_argument("--exclusive-model-plan", action="store_true", required=True,
                        help="Confirm deployment/login readiness and exclusive fake-plan/Service-worker ownership")
    args = parser.parse_args()
    os.umask(0o077)
    instance, runtime = args.instance.resolve(), args.runtime.resolve()
    info = state(instance)
    require(info.get("port") == 8102 and info.get("model_kind") == "SCRIPTED_FAKE_OPENAI"
            and info.get("initialized") is True and info.get("phase") not in {"stopped", "cleaned"},
            "An initialized isolated 8102 instance is required")
    require(type(info.get("fake_port")) is int and 1024 <= info["fake_port"] <= 65535
            and info["fake_port"] not in {8100, 8102} and type(info.get("tomcat_pid")) is int,
            "Invalid fake-model port or Tomcat identity")
    for relative in ("private", "evidence", "runtime/data", "runtime/tomcat"):
        folder = instance / relative
        require(folder.is_dir() and folder.resolve().is_relative_to(instance), "Instance directory escapes isolation")
    require((runtime / "driver/package/cli.js").is_file() and (runtime / "worker.jar").is_file(), "Office runtime is missing")
    return OfficeAcceptance(instance, info, runtime).run()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as error:
        print(json.dumps({"status": "failed", "phase": "setup_or_cleanup", "error_type": type(error).__name__}), file=sys.stderr)
        sys.exit(1)
