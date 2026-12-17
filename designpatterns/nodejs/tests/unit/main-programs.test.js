// Unit tests: the runnable main() at the end of every lesson file
//
// Each lesson module ends with
//   if (process.argv[1] === import.meta.filename) main();
// so `node <lesson file>` prints a short demo while `import` (tests, other
// lessons) does not. These tests run every such file as a child process and
// check that it exits 0 and prints something, and that no lesson folder is
// missing its main.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { pathToFileURL } from 'node:url';

const ROOT = join(import.meta.dirname, '..', '..');
const GROUPS = ['creational', 'structural', 'behavioral', 'microservices'];
const GUARD = 'if (process.argv[1] === import.meta.filename) main();';

/** Lesson folders, `<group>/<pattern>`, found by scanning the source tree. */
const lessonFolders = GROUPS.flatMap((group) =>
  readdirSync(join(ROOT, group), { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => join(group, entry.name)),
).sort();

/** Every lesson .js file that carries the main() guard. */
const mainFiles = lessonFolders
  .flatMap((folder) =>
    readdirSync(join(ROOT, folder))
      .filter((name) => name.endsWith('.js'))
      .map((name) => join(folder, name)),
  )
  .filter((file) => readFileSync(join(ROOT, file), 'utf8').includes(GUARD))
  .sort();

test('every lesson folder has exactly one file with a main() guard', () => {
  assert.ok(lessonFolders.length > 0, 'no lesson folders found');
  const owners = mainFiles.map((file) => relative(ROOT, join(ROOT, file, '..')));
  // A new lesson without a main, or a second main in one folder, fails here.
  assert.deepEqual(owners, lessonFolders);
  assert.equal(mainFiles.length, lessonFolders.length);
});

for (const file of mainFiles) {
  test(`node ${file} exits 0 and prints a demo`, () => {
    const result = spawnSync(process.execPath, [file], { cwd: ROOT, encoding: 'utf8', timeout: 10_000 });
    assert.equal(result.status, 0, `exit ${result.status}, stderr:\n${result.stderr}`);
    assert.equal(result.stderr, '', 'a demo must not write to stderr');
    assert.ok(result.stdout.trim().length > 0, 'the demo printed nothing');
    assert.match(result.stdout, /^== .+ ==$/m, 'the demo starts with a "== title ==" heading');
  });
}

test('importing a lesson module does not run its main()', () => {
  const lesson = join(ROOT, 'creational', 'singleton', 'app-config.js');
  const result = spawnSync(process.execPath, ['--input-type=module', '-e', `await import(${JSON.stringify(pathToFileURL(lesson).href)});`], {
    cwd: ROOT,
    encoding: 'utf8',
  });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout, '');
});
