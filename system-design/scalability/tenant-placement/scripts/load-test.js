/**
 * `make load-test`: (a) the simulated day and the night of the tenfold growth, compared with their golden files, and
 * (b) a short run over real HTTP.
 *
 * @author Animesh Kumar Dubey
 */

import { readFile } from 'node:fs/promises';
import { isDeepStrictEqual } from 'node:util';
import { CLAIMS } from './claims.js';
import { httpLoad } from './http-load.js';
import { SCENARIOS } from './scenarios.js';
import { build } from './tables.js';

let bad = 0;
for (const [title, name, tables] of [
  ['One day of 1,000 customers; six of them have four times as much to do from nine o\'clock on (a model)', 'day', ['day']],
  ['The largest customer grows tenfold, minute by minute (a model)', 'night', ['night', 'timeline']],
]) {
  const result = JSON.parse(JSON.stringify(SCENARIOS[name]()));
  console.log(`\n(a) ${title}`);
  for (const t of tables) console.log(`\n${build(t, result)}`);
  const golden = JSON.parse(await readFile(new URL(`../tests/regression/golden/${name}.json`, import.meta.url), 'utf8'));
  const same = isDeepStrictEqual(result, golden);
  const broken = CLAIMS[name].filter(([, holds]) => !holds(result)).map(([claim]) => claim);
  if (!same || broken.length > 0) bad++;
  console.log(same ? `matches tests/regression/golden/${name}.json` : `DIFFERS from tests/regression/golden/${name}.json (make golden, if that is intended)`);
  for (const claim of broken) console.log(`BROKEN: ${claim}`);
}

console.log('\n(b) Real HTTP on 127.0.0.1. Speed depends on the machine and is not checked\n');
const r = await httpLoad();
const line = (what, value) => console.log(`${what.padEnd(52)} ${value}`);
line('requests of 12 customers, 24 clients', r.requests.toLocaleString('en-US'));
line('invoices acknowledged', r.acknowledged.toLocaleString('en-US'));
line('lost, doubled, changed', `${r.lost}, ${r.doubled}, ${r.wrong}`);
line('rows of somebody else', r.foreign);
line('customers with no owner or two', r.owners);
line('moves of a customer who was writing', r.movesUnderLoad);
line('requests that the old server sent on', r.redirects);
line('answers by status', Object.entries(r.byStatus).map(([s, n]) => `${s}: ${n}`).join(', '));
line('writes sent again with their key', r.sentAgain);
line('speed on this machine (not checked)', `${r.perSecond} requests/s, p50 ${r.p50Ms} ms, p99 ${r.p99Ms} ms`);
for (const p of r.problems) console.error(`PROBLEM: ${p}`);
console.log(bad + r.problems.length === 0 ? 'PASS' : 'FAILED');
process.exit(bad + r.problems.length === 0 ? 0 : 1);
