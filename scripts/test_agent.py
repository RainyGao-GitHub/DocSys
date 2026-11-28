#!/usr/bin/env python3
"""Compile current sources and run Agent Java tests in disposable environments."""

import argparse
import fnmatch
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import urllib.request


ROOT = Path(__file__).resolve().parent.parent
VAVR_NAME = "vavr-0.10.2.jar"
VAVR_URL = "https://repo.maven.apache.org/maven2/io/vavr/vavr/0.10.2/" + VAVR_NAME
# resilience4j-{core,retry,circuitbreaker}:1.7.1 official Maven Central POMs.
VAVR_SHA256 = "1b2ae46cf352627e05b39ac1f1d3bda7b285a8f643cdc7472aea4aa279492e54"

# Legacy ReadProperties requires getResource("/"); BaseFunction needs a servlet path.
# This context has no component scan, repositories, model configuration or live server.
LAUNCHER = r'''
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Paths;
import com.DocSystem.common.Log;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.ContextLoader;
import org.springframework.web.context.support.StaticWebApplicationContext;

public class AgentTestLauncher {
    public static void main(String[] args) throws Throwable {
        String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
        URL[] urls = new URL[entries.length];
        for (int i = 0; i < entries.length; i++) urls[i] = new File(entries[i]).toURI().toURL();
        URL resources = Paths.get(args[1], "WEB-INF", "classes").toUri().toURL();
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(urls, null) {
            @Override public URL getResource(String name) {
                return "/".equals(name) ? resources : super.getResource(name);
            }
        }) {
            Thread.currentThread().setContextClassLoader(loader);
            loader.loadClass("AgentTestLauncher").getMethod("run", String.class, String.class)
                    .invoke(null, args[0], args[1]);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    public static void run(String test, String webRoot) throws Throwable {
        Log.logFile = System.getProperty("catalina.base") + "/logs/docsys.log";
        MockServletContext servlet = new MockServletContext() {
            @Override public String getRealPath(String path) { return webRoot + "/"; }
        };
        StaticWebApplicationContext context = new StaticWebApplicationContext();
        context.setServletContext(servlet);
        ContextLoader loader = new ContextLoader(context);
        loader.initWebApplicationContext(servlet);
        try {
            Class.forName(test).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        } finally {
            loader.closeWebApplicationContext(servlet);
        }
    }
}
'''


def verify_dependencies(libs):
    jar = libs / VAVR_NAME
    if not jar.is_file():
        raise ValueError("缺少生产依赖 vavr 0.10.2；执行 python3 scripts/dev.py install-test-deps")
    if hashlib.sha256(jar.read_bytes()).hexdigest() != VAVR_SHA256:
        raise ValueError("vavr 0.10.2 SHA-256 不匹配：" + str(jar))
    others = sorted(p.name for p in libs.glob("vavr-[0-9]*.jar") if p.name != VAVR_NAME)
    if others:
        raise ValueError("存在未获准的其他 vavr jar，需人工核对：" + ", ".join(others))


def install_dependency(libs):
    libs.mkdir(parents=True, exist_ok=True)
    target = libs / VAVR_NAME
    if target.exists():
        verify_dependencies(libs)
        print("已校验 " + str(target))
        return
    with urllib.request.urlopen(VAVR_URL, timeout=30) as response:
        data = response.read()
    if hashlib.sha256(data).hexdigest() != VAVR_SHA256:
        raise ValueError("下载的 vavr 0.10.2 SHA-256 不匹配，未安装")
    with tempfile.TemporaryDirectory(prefix=".vavr-download-", dir=str(libs)) as staging:
        downloaded = Path(staging) / VAVR_NAME
        downloaded.write_bytes(data)
        downloaded.replace(target)
    verify_dependencies(libs)
    print("已安装 " + str(target) + "\nSHA-256 " + VAVR_SHA256)


def discover_tests(root):
    tests = {}
    for source in sorted((root / "src/com/DocSystem/agent").rglob("Test*.java")):
        text = source.read_text(encoding="utf-8")
        if re.search(r"public\s+static\s+void\s+main\s*\(", text):
            package = re.search(r"^package\s+([\w.]+)\s*;", text, re.MULTILINE)
            if not package:
                raise ValueError("测试缺少 package：" + str(source))
            tests[package.group(1) + "." + source.stem] = source
    return tests


def select_tests(tests, patterns):
    if not patterns:
        return sorted(tests)
    selected = set()
    for pattern in patterns:
        matches = [name for name in tests if fnmatch.fnmatchcase(name, pattern)
                   or fnmatch.fnmatchcase(name.rsplit(".", 1)[-1], pattern)]
        if not matches:
            raise ValueError("未匹配测试：" + pattern + "；使用 --list 查看类名")
        selected.update(matches)
    return sorted(selected)


def process(command, cwd, env, logfile, timeout):
    started = time.monotonic()
    timed_out = False
    with logfile.open("w", encoding="utf-8") as log:
        child = subprocess.Popen(command, cwd=cwd, env=env, stdout=log,
                                 stderr=subprocess.STDOUT, start_new_session=True)
        try:
            code = child.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
            code = None
        finally:
            # Also reap subprocesses left by a failed/completed test (e.g. cancellation probes).
            try:
                os.killpg(child.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            child.wait()
    text = logfile.read_text(encoding="utf-8", errors="replace")
    failed_lines = [line for line in text.splitlines() if re.match(r"\s*\[FAIL\]", line)]
    summaries = re.findall(r"(\d+)\s+passed\s*[,/]\s*(\d+)\s+failed", text)
    summary_failed = any(int(failed) for _, failed in summaries)
    skipped = [line.strip() for line in text.splitlines() if re.match(r"\s*\[SKIP\]", line)]
    status = "TIMEOUT" if timed_out else "FAIL" if code != 0 or failed_lines or summary_failed else "PASS"
    return {"status": status, "exit_code": code, "seconds": round(time.monotonic() - started, 2),
            "skips": skipped, "failed_assertions": failed_lines, "log": str(logfile)}


def clean_env(home, tmp, java_home):
    # Do not pass model keys, application config, proxy settings or JVM injection options.
    env = {"PATH": str(java_home / "bin") + ":/usr/bin:/bin:/usr/sbin:/sbin",
           "HOME": str(home), "TMPDIR": str(tmp), "TMP": str(tmp), "TEMP": str(tmp),
           "JAVA_HOME": str(java_home), "LANG": "en_US.UTF-8", "LC_ALL": "en_US.UTF-8"}
    return env


def snapshot(root, destination):
    shutil.copytree(root / "src", destination / "src", ignore=shutil.ignore_patterns("*.class", ".DS_Store"))
    # Only source-lint fixtures; no deployed classes, credentials, databases or Office bundle.
    for relative in ["devDocs", "WebRoot/web/agent", "WebRoot/WEB-INF/skills", "scripts/browser", "scripts/office/docsys-ai"]:
        source = root / relative
        if source.exists():
            shutil.copytree(source, destination / relative,
                            ignore=shutil.ignore_patterns(".git", ".DS_Store", "*.pdf"))
    target = destination / "WebRoot/web/project.js"
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(root / "WebRoot/web/project.js", target)


def prepare_case(case, sources):
    work = case / "work"
    shutil.copytree(sources, work)
    home = case / "home"
    tmp = case / "tmp"
    container = case / "tomcat"
    web = container / "webapps/DocSystem"
    resources = web / "WEB-INF/classes"
    ini = container / "webapps/docSys.ini"
    for directory in [home, tmp, resources, ini, container / "logs", case / "data", case / "skills"]:
        directory.mkdir(parents=True, exist_ok=True)
    config = "MxsDocDataRoot=" + str(case / "data") + "/\nAgentSkillStorePath=" + str(case / "skills") + "/\n"
    for directory in [resources, ini]:
        (directory / "docSysConfig.properties").write_text(config, encoding="utf-8")
        (directory / "jdbc.properties").write_text(
            "jdbc.driver=org.sqlite.JDBC\njdbc.url=jdbc:sqlite:" + str(case / "test.db") + "\n", encoding="utf-8")
    (resources / "log4j.properties").write_text("log4j.rootLogger=OFF\n", encoding="utf-8")
    return work, home, tmp, container, web, resources


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("names", nargs="*", help="短类名、完整类名或带引号的通配符")
    parser.add_argument("--test", "--name", action="append", default=[], dest="tests", help="可重复选择测试")
    parser.add_argument("--list", action="store_true", help="只列出所选测试，不编译或运行")
    parser.add_argument("--timeout", type=float, default=180, help="每类超时秒数，默认 180")
    args = parser.parse_args(argv)
    if not math.isfinite(args.timeout) or args.timeout <= 0:
        parser.error("--timeout 必须是大于 0 的有限秒数")
    try:
        if args.list:
            selected = select_tests(discover_tests(ROOT), args.tests + args.names)
            print("\n".join(selected))
            print("共 " + str(len(selected)) + " 类；仅 Agent Java 测试，不包含真实 HTTP 验收脚本")
            return 0
        if sys.platform != "darwin":
            raise ValueError("此入口首版仅验证 macOS 单机；不隐式切换运行环境")
        libs = ROOT / "WebRoot/WEB-INF/lib"
        verify_dependencies(libs)
        from office.build_verifier import build as build_verifier, verify_dependencies as verify_verifier_dependencies
        verifier_libs = ROOT / "WebRoot/WEB-INF/office-verifier/lib"
        verify_verifier_dependencies(verifier_libs)
        java_home = Path(subprocess.check_output(["/usr/libexec/java_home", "-v", "1.8"], text=True).strip())
        tomcat = Path.home() / ".local/share/docsys-dev/apache-tomcat-9.0.123"
        if not (tomcat / "lib/servlet-api.jar").is_file():
            raise ValueError("缺少已配置的 Tomcat 9.0.123 依赖：" + str(tomcat / "lib"))
        output = Path(tempfile.mkdtemp(prefix="docsys-agent-tests-")).resolve()
        print("测试证据目录：" + str(output), flush=True)
        print("范围：Agent Java 离线测试及自建本机 HTTP 替身；不运行真实 HTTP 脚本或真实模型。", flush=True)
        sources = output / "source"
        snapshot(ROOT, sources)
        # Same co-edit sources `dev.py build` compiles; DocSys imports classes absent from the release jar.
        from office.websocket_overlay import source_root, stage
        stage(source_root(ROOT), sources)
        build_verifier(sources, output / "office-verifier", java_home, dependency_dir=verifier_libs)
        classes = output / "classes"
        classes.mkdir()
        home, tmp = output / "home", output / "tmp"
        home.mkdir()
        tmp.mkdir()
        env = clean_env(home, tmp, java_home)
        all_tests = discover_tests(sources)
        selected = select_tests(all_tests, args.tests + args.names)
        java_sources = sorted(p for p in (sources / "src").rglob("*.java")
                              if "test" not in p.relative_to(sources / "src").parts
                              and not p.name.startswith("Test") and not p.name.endswith("Test.java"))
        java_sources += sorted(all_tests.values())
        launcher = output / "AgentTestLauncher.java"
        launcher.write_text(LAUNCHER, encoding="utf-8")
        java_sources.append(launcher)
        # Match the container API before the legacy servlet-api alpha jar in DocSys-Libs.
        dependency_cp = os.pathsep.join([str(tomcat / "lib/*"), str(libs / "*")])
        empty_sourcepath = output / "empty-sourcepath"
        empty_sourcepath.mkdir()
        manifest = {str(p.relative_to(sources)): hashlib.sha256(p.read_bytes()).hexdigest()
                    for p in sorted(sources.rglob("*")) if p.is_file()}
        (output / "source-sha256.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
        report = {"scope": "offline-agent-java", "source_root": str(ROOT), "selected": selected,
                  "java_home": str(java_home), "timeout": args.timeout,
                  "office_verifier_runtime": str(output / "office-verifier"),
                  "dependency_classpath": dependency_cp, "vavr_sha256": VAVR_SHA256, "results": []}
        report_file = output / "report.json"
        print("从当前源码快照编译 " + str(len(java_sources)) + " 个文件（不使用运行 classes）", flush=True)
        compiled = process([str(java_home / "bin/javac"), "-g", "-encoding", "UTF-8", "-source", "8", "-target", "8",
                            "-sourcepath", str(empty_sourcepath), "-cp", dependency_cp, "-d", str(classes),
                            *map(str, java_sources)], sources, env, output / "compile.log", 180)
        report["compile"] = compiled
        report_file.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        if compiled["status"] != "PASS":
            print("编译 " + compiled["status"] + "：" + compiled["log"], flush=True)
            print((output / "compile.log").read_text(encoding="utf-8", errors="replace")[-6000:])
            return 1
        for guide in ("docx", "pptx", "xlsx"):
            resource = sources / ("src/com/DocSystem/agent/skill/" + guide + "/SKILL.md")
            target = classes / resource.relative_to(sources / "src")
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(resource, target)
        for index, name in enumerate(selected, 1):
            case = output / "cases" / name
            work, home, tmp, container, web, resources = prepare_case(case, sources)
            cp = os.pathsep.join([str(resources), str(classes), dependency_cp])
            command = [str(java_home / "bin/java"), "-ea", "-Xmx1g", "-Dfile.encoding=UTF-8",
                       "-Duser.home=" + str(home), "-Djava.io.tmpdir=" + str(tmp),
                       "-Dcatalina.home=" + str(container), "-Dcatalina.base=" + str(container),
                       "-Ddocsys.skills.dir=" + str(case / "skills"),
                       "-Dlog4j.configuration=" + (resources / "log4j.properties").as_uri(),
                       "-cp", cp, "AgentTestLauncher", name, str(web)]
            result = process(command, work, clean_env(home, tmp, java_home), case / "test.log", args.timeout)
            result["test"] = name
            result["rerun"] = "python3 scripts/dev.py test --test " + shlex.quote(name) + " --timeout " + str(args.timeout)
            report["results"].append(result)
            report_file.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
            print("[{}/{}] {} {} ({:.2f}s, {} SKIP)".format(
                index, len(selected), result["status"], name, result["seconds"], len(result["skips"])), flush=True)
            for skip in result["skips"]:
                print("  " + skip, flush=True)
            if result["status"] != "PASS":
                print("  日志：" + result["log"] + "\n  复跑：" + result["rerun"], flush=True)
        totals = {status: sum(r["status"] == status for r in report["results"]) for status in ["PASS", "FAIL", "TIMEOUT"]}
        totals["SKIP_assertions"] = sum(len(r["skips"]) for r in report["results"])
        report["totals"] = totals
        report_file.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print("结果：" + json.dumps(totals) + "\n报告：" + str(report_file), flush=True)
        return 1 if totals["FAIL"] or totals["TIMEOUT"] else 0
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        print("测试入口失败：" + str(error), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
