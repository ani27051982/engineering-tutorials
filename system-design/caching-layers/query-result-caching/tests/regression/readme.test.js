/**
 * The README against the golden files: its tables and the output it quotes
 * are built again from the golden JSON, and the tests it names must exist.
 * A number that is out of date fails here.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { it } from 'node:test';
import { SECTIONS } from '../../scripts/report.js';
import { BURST_COLUMNS, SIMULATION_COLUMNS, WORK_COLUMNS, capacityTable, table } from '../../scripts/tables.js';

const root = new URL('../../', import.meta.url);
const read = (path) => readFile(new URL(path, root), 'utf8');
const golden = async (name) => JSON.parse(await read(`tests/regression/golden/${name}.json`));
const readme = await read('README.md');

/** The text of one "## " section. */
const section = (title) => readme.split(/^## /m).find((s) => s.startsWith(`${title}\n`));

it('every quoted line of a worked example is a line the example prints', async () => {
  const printed = new Set();
  for (const [, name, lines] of SECTIONS) for (const l of lines(await golden(name))) printed.add(l);
  const quoted = [...section('Worked examples').matchAll(/```text\n([\s\S]*?)```/g)].flatMap((m) => m[1].trimEnd().split('\n'));
  assert.ok(quoted.length > 60, `${quoted.length} lines`);
  assert.deepEqual(quoted.filter((l) => !printed.has(l)), []);
});

it('the tables are the golden numbers', async () => {
  const { results } = await golden('load_test');
  assert.ok(readme.includes(table(results, SIMULATION_COLUMNS)), 'simulation table');
  assert.ok(readme.includes(table(results, WORK_COLUMNS)), 'work table');
  assert.ok(readme.includes(table((await golden('write_burst')).results, BURST_COLUMNS)), 'burst table');
  assert.ok(readme.includes(capacityTable(await golden('capacity'))), 'capacity table');
});

it('every test that the failure table names exists, and every named bug is listed', async () => {
  const sources = [];
  for (const dir of ['unit', 'integration', 'regression']) {
    for (const file of await readdir(new URL(`tests/${dir}/`, root))) if (file.endsWith('.test.js')) sources.push(await read(`tests/${dir}/${file}`));
  }
  const all = sources.join('\n');
  const rows = section('Failure modes').split('\n').filter((l) => l.startsWith('| ')).slice(1);
  const named = rows.flatMap((l) => [...l.split(' | ').at(-1).matchAll(/`([^`]+)`/g)].map((m) => m[1]));
  assert.ok(named.length >= rows.length);
  assert.deepEqual(named.filter((n) => !all.includes(`it('${n}'`)), []);
  const bugs = [...all.matchAll(/it\('(bug_\w+)'/g)].map((m) => m[1]);
  assert.deepEqual(bugs.filter((b) => !section('Tests').includes(`\`${b}\``)), []);
});
