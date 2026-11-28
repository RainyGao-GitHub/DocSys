// Test harness helpers for the installed browser runtime (scripts/browser/install.py).
// The product starts workers from Java (BrowserRuntime); these mirror that command for scripts.
import { execFileSync } from 'node:child_process';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const WORKERS = {
  office: 'com.DocSystem.agent.browser.worker.OfficeWorker',
  browser: 'com.DocSystem.agent.browser.worker.BrowserWorker',
};

function javaHome() {
  if (process.env.JAVA_HOME) return process.env.JAVA_HOME;
  return execFileSync('/usr/libexec/java_home', ['-v', '1.8'], { encoding: 'utf8' }).trim();
}

/** spawn(command, args, { env }) for a worker speaking the line-delimited JSON protocol. */
export function workerCommand(runtime, kind = 'office') {
  const classpath = [path.join(runtime, 'worker.jar'),
    ...['playwright', 'driver', 'gson'].map(name => path.join(runtime, 'lib', name + '.jar'))].join(path.delimiter);
  return {
    command: path.join(javaHome(), 'bin', 'java'),
    args: ['-Xmx256m', '-XX:+UseSerialGC', '-XX:TieredStopAtLevel=1', '-Djava.awt.headless=true',
      '-Dfile.encoding=UTF-8', '-Dplaywright.cli.dir=' + path.join(runtime, 'driver'), '-cp', classpath, WORKERS[kind]],
    env: { PATH: '/usr/bin:/bin', HOME: process.env.HOME, PLAYWRIGHT_BROWSERS_PATH: path.join(runtime, 'browsers'),
      PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD: '1' },
  };
}

/** The runtime's Playwright driver package is playwright-core of the same pinned version. */
export function playwrightUrl(runtime) {
  return pathToFileURL(path.join(runtime, 'driver/package/index.mjs')).href;
}
