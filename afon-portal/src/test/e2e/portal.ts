import { test as base, expect } from '@playwright/test';
import { spawn, type ChildProcess } from 'node:child_process';
import { readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { makeHome, PROJECT_STACKS, type Files } from './home';

const TARGET = fileURLToPath(new URL('../../../target', import.meta.url));
const START_MILLIS = 60_000;

/** A portal that is running. */
export interface Portal {
  url: string;
  signInLink: string;
  home: string;
  stop: () => Promise<void>;
}

/** The jar that the build packaged, else that of AFON_PORTAL_JAR. */
function jar(): string {
  if (process.env.AFON_PORTAL_JAR) {
    return resolve(process.env.AFON_PORTAL_JAR);
  }
  const name = readdirSync(TARGET).find((file) => /^afon-portal-.*\.jar$/.test(file));
  if (!name) {
    throw new Error(`There is no portal jar in ${TARGET}: package the portal first`);
  }
  return join(TARGET, name);
}

/** The env without what would make the portal read the deployer's own home, config or theme. */
function cleanEnv(): NodeJS.ProcessEnv {
  return Object.fromEntries(Object.entries(process.env).filter(([name]) => !name.startsWith('AFON_')));
}

/** The sign in link that the portal prints once it is ready. */
function signInLink(portal: ChildProcess): Promise<string> {
  return new Promise((done, failed) => {
    let output = '';
    const fail = (why: string) => failed(new Error(`${why}:\n${output}`));
    const timer = setTimeout(() => fail(`The portal did not start within ${START_MILLIS / 1000}s`), START_MILLIS);
    const read = (data: Buffer) => {
      output += data;
      const link = output.match(/Afon portal: (\S+)\r?\n/);
      if (link) {
        clearTimeout(timer);
        done(link[1]);
      }
    };
    portal.stdout!.on('data', read);
    portal.stderr!.on('data', read);
    portal.on('error', (error) => fail(error.message));
    portal.on('exit', (code) => fail(`The portal stopped with ${code}`));
  });
}

/** Starts the jar, on a free port, over a new home with the files. */
export async function startPortal(files: Files): Promise<Portal> {
  const { home, cli, remove } = makeHome(files);
  const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', 'java') : 'java';
  const child = spawn(java, [`-Dafon.home=${home}`, '-jar', jar(), '--server.port=0', `--afon.portal.home=${home}`, `--afon.portal.cli=${cli}`,
    '--afon.portal.theme=emrys-afon'], { env: cleanEnv() });
  const stop = async () => {
    if (child.exitCode === null && child.signalCode === null) {
      const exited = new Promise((done) => child.once('exit', done));
      child.kill();
      await exited;
    }
    remove();
  };
  try {
    const link = await signInLink(child);
    return { url: new URL(link).origin, signInLink: link, home, stop };
  } catch (error) {
    await stop();
    throw error;
  }
}

/**
 * The test of the portal over {@link PROJECT_STACKS}, one for each worker, so tests must not change its home: one that does starts its own.  Every
 * test fails if the page logs an error that it did not expect, or asks for anything that is not the portal's.
 */
export const test = base.extend<{ expectedErrors: RegExp[]; guard: void }, { portal: Portal }>({
  portal: [
    async ({}, use) => {
      const portal = await startPortal(PROJECT_STACKS);
      await use(portal);
      await portal.stop();
    },
    { scope: 'worker' },
  ],
  baseURL: async ({ portal }, use) => use(portal.url),
  expectedErrors: [[], { option: true }],
  guard: [
    async ({ page, expectedErrors }, use) => {
      const errors: string[] = [];
      const outside: string[] = [];
      page.on('pageerror', (error) => errors.push(error.message));
      page.on('console', (message) => message.type() === 'error' && errors.push(message.text()));
      page.on('request', (request) => {
        const { protocol, hostname, href } = new URL(request.url());
        if (protocol.startsWith('http') && hostname !== '127.0.0.1') {
          outside.push(href);
        }
      });
      await use();
      expect(errors.filter((error) => !expectedErrors.some((expected) => expected.test(error))), 'errors of the page').toEqual([]);
      expect(outside, 'requests that left the machine').toEqual([]);
    },
    { auto: true },
  ],
});

export { expect };
