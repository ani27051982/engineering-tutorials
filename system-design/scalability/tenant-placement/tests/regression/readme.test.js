/**
 * The README against the code: its tables are built again from the golden files, and every test, file and link that it
 * names must exist. A number that is out of date fails here.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { access, readFile, readdir } from 'node:fs/promises';
import { it } from 'node:test';
import { TABLES, build } from '../../scripts/tables.js';

const root = new URL('../../', import.meta.url);
const read = (path) => readFile(new URL(path, root), 'utf8');
const readme = await read('README.md');

/** The text of one "## " section. */
const section = (title) => readme.split(/^## /m).find((s) => s.startsWith(`${title}\n`));

/** The names of all tests of one suite. */
async function names(suite) {
  const files = (await readdir(new URL(`tests/${suite}/`, root))).filter((f) => f.endsWith('.test.js'));
  const sources = await Promise.all(files.map((f) => read(`tests/${suite}/${f}`)));
  return sources.flatMap((s) => [...s.matchAll(/^\s*it\('([^']+)'/gm)].map((m) => m[1]));
}
const tests = (await Promise.all(['unit', 'integration', 'regression'].map(names))).flat();

/** Printed by the examples only: the page has them as a sentence. */
const LEFT_OUT = new Set(['closing', 'timeline']);

for (const [name, [file]] of Object.entries(TABLES).filter(([n]) => !LEFT_OUT.has(n))) {
  it(`the table "${name}" holds the golden numbers`, async () => {
    assert.ok(readme.includes(`\n${build(name, JSON.parse(await read(`tests/regression/golden/${file}.json`)))}\n`));
  });
}

it('the sentences instead of the other tables', async () => {
  const night = JSON.parse(await read('tests/regression/golden/night.json'));
  const minutes = night.runs.find((r) => r.name.startsWith('the same')).events.map((e) => e.minute);
  assert.deepEqual(minutes, [5, 5.05, 7, 11, 20.23]);
});

it('every test that the failure table names exists', () => {
  const rows = section('Failure modes').split('\n').filter((l) => l.startsWith('| ')).slice(1);
  assert.ok(rows.length > 12);
  for (const row of rows) {
    const name = /`([^`]+)` \|$/.exec(row)?.[1];
    assert.ok(tests.includes(name), `there is no test "${name}"`);
  }
});

it('every named bug is listed', () => {
  const bugs = tests.filter((t) => t.startsWith('bug_'));
  assert.ok(bugs.length > 10);
  assert.deepEqual(bugs.filter((b) => !section('Tests').includes(`\`${b}\``)), []);
});

it('every file, folder and heading that is linked exists', async () => {
  const slugs = new Set([...readme.matchAll(/^#+ (.+)$/gm)].map(([, t]) => t.toLowerCase().replace(/[^\w\- ]/g, '').replaceAll(' ', '-')));
  const links = [...readme.matchAll(/\]\((?!https?:)([^)]+)\)/g)].map((m) => m[1]);
  assert.ok(links.length > 40);
  for (const link of links) {
    const [path, anchor] = link.split('#');
    if (path === '') assert.ok(slugs.has(anchor), link);
    else await access(new URL(path, root));
  }
});
