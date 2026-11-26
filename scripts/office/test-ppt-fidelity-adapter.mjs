import fs from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { spawn, spawnSync } from 'node:child_process';
const [build, source, output] = process.argv.slice(2);
assert.ok(output, 'Usage: node test-ppt-fidelity-adapter.mjs BUILD SOURCE_PPTX OUTPUT');
await fs.mkdir(output, { recursive: true });
const sdk = await fs.readFile(path.join(build, 'sdkjs/slide/sdk-all.js'), 'utf8');
let harness = await fs.readFile(new URL('./test-presentation-insert-locks.mjs', import.meta.url), 'utf8');
for (const relative of ['./docsys-ai/presentation.js', '../acceptance/OfficeJourneyFixture.java', '../browser/office-worker.mjs']) {
    harness = harness.replaceAll("'" + relative + "'", JSON.stringify(new URL(relative, import.meta.url).href));
}
const workerPatch = worker => worker
    .replace("'open', 'read', 'exec'", "'export_model', 'open', 'read', 'exec'")
    .replace("  if (message.action === 'flush') {", "  if (message.action === 'export_model') { const editor=page.frames().find(f=>f.url().includes('/presentationeditor/main/index.html')); return {bin:await editor.evaluate(()=>window.editor.asc_nativeGetFile())}; }\n  if (message.action === 'flush') {")
    .replace('await page.goto(editorUrl);', () => 'await page.route("**/sdkjs/slide/sdk-all.js*",route=>route.fulfill({contentType:"text/javascript",body:' + JSON.stringify(sdk) + '})); await page.goto(editorUrl);');
harness = harness.replace('await fs.writeFile(workerPath,workerSource);', 'await fs.writeFile(workerPath,(' + workerPatch.toString() + ')(workerSource));');
harness = harness.replace("assert.equal((await call('open',{baseUrl:base,reposId:1,path:'',name,ticket:ticket.ticket})).success,true);",
    "const opened=await call('open',{baseUrl:base,reposId:1,path:'',name,ticket:ticket.ticket});assert.equal(opened.success,true,JSON.stringify(opened));");
const cases = [
    "async function exportModel(label) { const reply=await call('export_model');assert.equal(reply.success,true);await fs.mkdir(path.join(tmp,label));await fs.writeFile(path.join(tmp,label,'Editor.bin'),reply.data.bin); }",
    "await exportModel('fidelity-initial');",
    "const duplicate=await command({action:'exec',ops:[{op:'duplicate_slide',slideId:initial.slides[1].id,expected:initial.slides[1].expected}]});assert.equal(duplicate.complete,true);",
    "await exportModel('fidelity-duplicated');",
    "const fresh=await command({action:'read'}),deleteTarget=fresh.slides[3];const deleteCheck=await command({action:'exec',ops:[{op:'delete_slide',slideId:deleteTarget.id,expected:deleteTarget.expected}]});assert.equal(deleteCheck.complete,true);",
    "await exportModel('fidelity-deleted');",
    "report.fidelityAdapterChecks=['duplicate slide and notes','delete original slide and notes'];"
].join('\n');
harness = harness.replace('    report.failedFont=', cases + '\n    report.failedFont=');
harness = 'const sdk=' + JSON.stringify(sdk) + ';\n' + harness;
const generated = path.join(output, 'adapter-regression.mjs');
await fs.writeFile(generated, harness);
const child = spawn(process.execPath, [generated, output, new URL('./docsys-ai/presentation.js', import.meta.url).pathname, source], { stdio: 'inherit' });
const code = await new Promise(resolve => child.on('exit', resolve));
if (code) process.exit(code);
const runs = (await fs.readdir(output)).filter(name => name.startsWith('ppt-insert-locks-'));
assert.equal(runs.length, 1, 'Output must contain exactly one fresh regression');
const evidence = path.join(output, runs[0]);
const verify = [
    'import sys,zipfile,subprocess,importlib.util,json',
    'from pathlib import Path',
    'build,root=map(Path,sys.argv[1:]);repo=Path.cwd()',
    'java=Path(subprocess.check_output(["/usr/libexec/java_home","-v","1.8"],text=True).strip())',
    'classes=root/"classes";classes.mkdir()',
    'libs=[p for p in (repo/"WebRoot/WEB-INF/lib").glob("*.jar") if p.name!="mxsdoc.jar"]',
    'cp=":".join(map(str,[classes,build/"mxsdoc.jar",build/"classes",*libs]))',
    'subprocess.run([str(java/"bin/javac"),"-encoding","UTF-8","-cp",cp,"-d",str(classes),str(repo/"scripts/office/PptFidelityFixture.java")],check=True)',
    'fonts=repo/"WebRoot/web/static/office-editor/server/FileConverter/bin"',
    'with zipfile.ZipFile(root/"source.pptx") as source:',
    ' for folder in sorted(root.glob("fidelity-*")):',
    '  if not folder.is_dir():continue',
    '  (folder/"media").mkdir(exist_ok=True)',
    '  for n in source.namelist():',
    '   if n.startswith("ppt/media/"):(folder/"media"/Path(n).name).write_bytes(source.read(n))',
    '  with (folder/"export.log").open("w") as log:',
    '   subprocess.run([str(java/"bin/java"),"-Xmx1500m","-cp",cp,"PptFidelityFixture","export",str(folder/"Editor.bin"),str(folder/"saved.pptx"),str(fonts)],check=True,stdout=log,stderr=subprocess.STDOUT,timeout=90)',
    'spec=importlib.util.spec_from_file_location("oracle",repo/"scripts/acceptance/office_journey_checks.py");o=importlib.util.module_from_spec(spec);spec.loader.exec_module(o)',
    'source=o.inspect_pptx(root/"source.pptx");baseline=o.inspect_pptx(root/"fidelity-initial/saved.pptx")',
    'report={"checks":{},"differences":{}}',
    'for name,mapping in [("initial",list(range(8))),("duplicated",[0,1,1,2,3,4,5,6,7]),("deleted",[0,1,1,3,4,5,6,7])]:',
    ' current=o.inspect_pptx(root/("fidelity-"+name)/"saved.pptx")',
    ' report["checks"][name+"-themeAndMaster"]=not o.semantic_differences(source["typography"],current["typography"])',
    ' report["checks"][name+"-notes"]=[s["noteText"] for s in current["slides"]]==[source["slides"][i]["noteText"] for i in mapping]',
    ' report["checks"][name+"-pageCount"]=len(current["slides"])==len(mapping)',
    ' diffs=[]',
    ' for n,i in enumerate(mapping):',
    '  for component in ["content","fonts","pictures","tables"]:',
    '   d=o.semantic_differences(baseline["slides"][i][component],current["slides"][n][component])',
    '   if d:diffs.append({"old":i,"new":n,"component":component,"diff":d})',
    ' report["checks"][name+"-content"]=not diffs;report["differences"][name]=diffs',
    'report["passed"]=all(report["checks"].values());(root/"fidelity-files.json").write_text(json.dumps(report,ensure_ascii=False,indent=2))',
    'print(json.dumps({"passed":report["passed"],"fileChecks":len(report["checks"])}));sys.exit(0 if report["passed"] else 1)'
].join('\n');
const verified = spawnSync('python3', ['-c', verify, build, evidence], { stdio: 'inherit' });
process.exitCode = verified.status || 0;
