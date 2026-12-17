// Unit tests for the runnable demos: every lesson folder has exactly one code file that ends
// with `if (process.argv[1] === import.meta.filename) main();`. Each such file must run on its
// own (`node <file>`), exit 0 and print something, and importing it must print nothing.
// The files are discovered at run time, so adding a lesson never requires editing this test;
// a new lesson WITHOUT a demo makes the count check fail.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { promisify } from 'node:util';
import { LANGUAGE_ROOT } from '../helpers/fixtures.js';

const run = promisify(execFile);

/** The guard each demo ends with; only the entry-point file runs its `main()`. */
const GUARD = 'if (process.argv[1] === import.meta.filename) main();';

/**
 * @param {string} dir absolute directory
 * @returns {string[]} names of the sub-folders of `dir`, sorted
 */
function subfolders(dir) {
  return readdirSync(dir, { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name)
    .sort();
}

/**
 * Lesson folders, relative to the language folder: every data-structure topic and every
 * algorithm under `algorithms/<category>/<algorithm>/` (not `algorithms/graphutil`, which is
 * support code, and not the category folders themselves).
 * @returns {string[]}
 */
function lessonFolders() {
  const topics = subfolders(path.join(LANGUAGE_ROOT, 'datastructures')).map((t) => `datastructures/${t}`);
  const algorithms = subfolders(path.join(LANGUAGE_ROOT, 'algorithms'))
    .filter((category) => category !== 'graphutil')
    .flatMap((category) =>
      subfolders(path.join(LANGUAGE_ROOT, 'algorithms', category)).map((a) => `algorithms/${category}/${a}`));
  return [...topics, ...algorithms];
}

/**
 * Code files (not `index.js` barrels) in `folder` that contain the demo guard.
 * @param {string} folder relative to the language folder
 * @returns {string[]} paths relative to the language folder
 */
function demoFiles(folder) {
  return readdirSync(path.join(LANGUAGE_ROOT, folder))
    .filter((name) => name.endsWith('.js') && name !== 'index.js')
    .map((name) => `${folder}/${name}`)
    .filter((file) => readFileSync(path.join(LANGUAGE_ROOT, file), 'utf8').includes(GUARD));
}

const FOLDERS = lessonFolders();
const DEMOS = FOLDERS.flatMap(demoFiles);

describe('runnable demos (main programs)', () => {
  it('there is one lesson folder per catalogue entry (15 topics + 74 algorithms)', () => {
    assert.equal(FOLDERS.length, 15 + 74);
  });

  it('every lesson folder has exactly one file with a main() demo', () => {
    for (const folder of FOLDERS) {
      assert.equal(demoFiles(folder).length, 1, `${folder} should have exactly one demo`);
    }
    assert.equal(DEMOS.length, FOLDERS.length);
  });

  it('importing every demo file prints nothing (main runs only as the entry point)', async () => {
    const imports = DEMOS.map((file) => `await import(${JSON.stringify(pathToFileURL(path.join(LANGUAGE_ROOT, file)).href)});`);
    const { stdout } = await run(process.execPath, ['--input-type=module', '-e', imports.join('\n')], {
      cwd: LANGUAGE_ROOT,
    });
    assert.equal(stdout, '');
  });

  describe('each demo runs on its own, exits 0 and prints', { concurrency: true }, () => {
    for (const file of DEMOS) {
      it(file, async () => {
        // execFile rejects (failing the test) on a non-zero exit code or a timeout.
        const { stdout, stderr } = await run(process.execPath, [file], { cwd: LANGUAGE_ROOT, timeout: 10_000 });
        assert.equal(stderr, '', `${file} wrote to stderr`);
        assert.match(stdout, /^== .+ ==$/m, `${file} should print a "== Title ==" heading`);
        assert.ok(stdout.trim().split('\n').length >= 3, `${file} should print a few steps`);
      });
    }
  });
});
