#!/usr/bin/env python3
"""Install an isolated, pinned browser runtime; never called by application requests.

The runtime needs no system Node.js or npm. Playwright for Java brings its own driver; only the
current platform's copy is unpacked. Layout:
  lib/       Playwright for Java and its runtime dependency (worker classpath only, not WEB-INF/lib)
  driver/    Playwright driver for this platform (passed as -Dplaywright.cli.dir)
  browsers/  Chromium headless shell
  worker.jar DocSys browser and Office workers
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shlex
import shutil
import stat
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

PLAYWRIGHT = '1.65.0'
MAVEN = 'https://repo1.maven.org/maven2/'
# Worker classpath; the driver bundle is only unpacked, never put on a classpath.
JARS = {
    'playwright': ('com/microsoft/playwright/playwright/1.65.0/playwright-1.65.0.jar',
                   'e8433b478fa8b1465b2592d3472f7867eb1ba38db7bf8cd5ed46857c041ed1e9'),
    'driver': ('com/microsoft/playwright/driver/1.65.0/driver-1.65.0.jar',
               '3924c019c0c80bfd9aca5bded67d9b367afa120e4c7ebdbf11a9b56dd00e71bd'),
    'gson': ('com/google/code/gson/gson/2.15.0/gson-2.15.0.jar',
             '96d3dd843dc2911de01cdabcd50064cb9e860353102a0a78c96fd833d396fc7d'),
}
BUNDLE = ('com/microsoft/playwright/driver-bundle/1.65.0/driver-bundle-1.65.0.jar',
          'e34600216d6128bd37e18b6beeec8b98eaf7b4f4a9646cb759ca72c10a243294')
# Files from the earlier Node/npm runtime; removed so readiness cannot mistake them for this one.
LEGACY = ['bin/node', 'node_modules', 'package.json', 'package-lock.json', 'worker.mjs',
          'office-worker.mjs', 'npm-user.conf', 'npm-global.conf', 'NODE-LICENSE']


def driver_platform():
    system, machine = platform.system(), platform.machine().lower()
    arm = machine in ('arm64', 'aarch64')
    if system == 'Darwin':
        return 'mac-arm64' if arm else 'mac'
    if system == 'Linux':
        return 'linux-arm64' if arm else 'linux'
    if system == 'Windows' and not arm:
        return 'win32_x64'
    raise SystemExit('Playwright driver has no build for ' + system + '/' + machine)


def default_java_home():
    if os.environ.get('JAVA_HOME'):
        return Path(os.environ['JAVA_HOME'])
    if Path('/usr/libexec/java_home').is_file():
        return Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '1.8'], text=True).strip())
    return None


def fetch(cache, relative, sha256):
    target = cache / Path(relative).name
    if not target.is_file() or hashlib.sha256(target.read_bytes()).hexdigest() != sha256:
        print('下载 ' + MAVEN + relative, flush=True)
        partial = target.with_suffix('.part')
        with urllib.request.urlopen(MAVEN + relative) as response, open(partial, 'wb') as out:
            shutil.copyfileobj(response, out)
        digest = hashlib.sha256(partial.read_bytes()).hexdigest()
        if digest != sha256:
            partial.unlink()
            raise SystemExit('校验失败：' + relative + ' sha256=' + digest)
        partial.replace(target)
    return target


def extract(jar, prefix, destination):
    with zipfile.ZipFile(jar) as archive:
        for entry in archive.infolist():
            if not entry.filename.startswith(prefix) or entry.is_dir():
                continue
            relative = Path(entry.filename[len(prefix):])
            if relative.is_absolute() or '..' in relative.parts:
                raise SystemExit('Unsafe driver entry: ' + entry.filename)
            target = destination / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(entry) as source, open(target, 'wb') as out:
                shutil.copyfileobj(source, out)


def build_worker(runtime, java_home):
    """Compile the Java workers against the pinned jars into runtime/worker.jar."""
    sources = sorted((Path(__file__).resolve().parent / 'java/com/DocSystem/agent/browser/worker').glob('*.java'))
    javac = java_home / 'bin' / ('javac.exe' if os.name == 'nt' else 'javac')
    if not javac.is_file():
        raise SystemExit('需要 JDK 8 的 javac 来编译浏览器 worker：' + str(javac))
    classpath = os.pathsep.join(str(runtime / 'lib' / (name + '.jar')) for name in JARS)
    with tempfile.TemporaryDirectory(prefix='docsys-browser-worker-') as folder:
        subprocess.run([str(javac), '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn',
                        '-cp', classpath, '-d', folder, *map(str, sources)], check=True)
        partial = runtime / 'worker.jar.part'
        with zipfile.ZipFile(partial, 'w', zipfile.ZIP_DEFLATED) as jar:
            for path in sorted(Path(folder).rglob('*.class')):
                jar.write(path, path.relative_to(folder).as_posix())
        partial.replace(runtime / 'worker.jar')
    # Lets acceptance scripts prove the deployed worker was built from the checkout.
    (runtime / 'worker-sources.json').write_text(json.dumps(
        {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}, indent=2, sort_keys=True) + '\n')
    return sources


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--runtime', type=Path, default=Path.home() / '.local/share/docsys-dev/browser-runtime')
    parser.add_argument('--java-home', type=Path, default=default_java_home())
    parser.add_argument('--cache', type=Path, help='Download cache; defaults to <runtime>/.download-cache')
    parser.add_argument('--worker-only', action='store_true',
                        help='Only recompile worker.jar into an installed runtime (development deploys)')
    args = parser.parse_args()
    if args.java_home is None:
        raise SystemExit('请用 --java-home 指定 JDK 8')
    runtime = args.runtime.expanduser().resolve()
    java_home = args.java_home.expanduser().resolve()
    if args.worker_only:
        if not all((runtime / 'lib' / (name + '.jar')).is_file() for name in JARS):
            raise SystemExit('浏览器运行环境未安装：' + str(runtime))
        build_worker(runtime, java_home)
        print('浏览器 worker 已更新：' + str(runtime / 'worker.jar'))
        return
    cache = (args.cache or runtime / '.download-cache').expanduser().resolve()
    cache.mkdir(parents=True, exist_ok=True)
    runtime.mkdir(parents=True, exist_ok=True)

    (runtime / 'lib').mkdir(exist_ok=True)
    for name, (relative, sha256) in JARS.items():
        shutil.copy2(fetch(cache, relative, sha256), runtime / 'lib' / (name + '.jar'))
    target = driver_platform()
    driver = runtime / 'driver'
    staging = runtime / 'driver.part'
    shutil.rmtree(staging, ignore_errors=True)
    extract(fetch(cache, *BUNDLE), 'driver/' + target + '/', staging)
    extract(runtime / 'lib/driver.jar', 'driver/package/', staging / 'package')
    node = staging / ('node.exe' if target.startswith('win') else 'node')
    node.chmod(node.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP)
    shutil.rmtree(driver, ignore_errors=True)
    staging.replace(driver)

    for name in LEGACY:
        legacy = runtime / name
        if legacy.is_dir() and not legacy.is_symlink():
            shutil.rmtree(legacy)
        elif legacy.exists() or legacy.is_symlink():
            legacy.unlink()
    if (runtime / 'bin').is_dir() and not any((runtime / 'bin').iterdir()):
        (runtime / 'bin').rmdir()

    sources = build_worker(runtime, java_home)
    env = {key: value for key, value in os.environ.items() if not key.startswith(('NODE_', 'npm_'))}
    env['PLAYWRIGHT_BROWSERS_PATH'] = str(runtime / 'browsers')
    subprocess.run([str(driver / node.name), str(driver / 'package/cli.js'),
                    'install', 'chromium', '--only-shell'], cwd=runtime, env=env, check=True)

    manifest = {
        'playwright': PLAYWRIGHT, 'driverPlatform': target,
        'platform': platform.system(), 'architecture': platform.machine(),
        'browsers': json.loads((driver / 'package/browsers.json').read_text())['browsers'],
        'sha256': {**{'lib/' + name + '.jar': sha for name, (_, sha) in JARS.items()},
                   'driver-bundle': BUNDLE[1],
                   **{'worker/' + p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}},
    }
    (runtime / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    print('浏览器运行环境已安装（不依赖系统 Node.js/npm）：' + str(runtime))
    print('下一步：在 Tomcat 的 $CATALINA_BASE/bin/setenv.sh 末尾增加以下配置（已有该项时更新原值）：')
    jvm_option = shlex.quote('-Ddocsys.browser.runtime=' + str(runtime))
    print('export CATALINA_OPTS="${CATALINA_OPTS:-}"' + shlex.quote(' ' + jvm_option))
    print('缺少此配置时浏览器工具保持不可用。配置在下次启动 Tomcat 时生效。')
    print('安装器不会修改 Tomcat 配置，不会部署或重启 DocSys。')


if __name__ == '__main__':
    sys.exit(main())
