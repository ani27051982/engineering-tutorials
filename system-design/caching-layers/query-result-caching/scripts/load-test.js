/**
 * `make load-test`: (a) the simulation on a virtual clock, compared with its
 * golden file, then (b) a short real HTTP run on 127.0.0.1.
 *
 *   node scripts/load-test.js
 *
 * @author Animesh Kumar Dubey
 */

import { readFile } from 'node:fs/promises';
import { isDeepStrictEqual } from 'node:util';
import { runAll } from '../src/simulation.js';
import { httpLoad } from './http-load.js';
import { HTTP_COLUMNS, SIMULATION_COLUMNS, WORK_COLUMNS, table } from './tables.js';

const sim = await runAll();
const w = sim.workload;
const [first] = sim.results;
console.log(`(a) Simulation on a virtual clock: ${first.reads} reads and ${first.writes} writes in ${w.durationMs / 1000} s, ${w.categories * w.perCategory} products, ` +
  `${sim.distinctQueries} distinct queries whose answers changed ${sim.answerChanges} times; feed delay ${w.feedDelayMs} ms, TTL ${w.ttlMs / 1000} s unless named; ` +
  `an answer is wrong when it had been out of date for more than ${w.lagBoundMs} ms`);
console.log(table(sim.results, SIMULATION_COLUMNS));
console.log('\nThe work behind it:');
console.log(table(sim.results, WORK_COLUMNS));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const runs = [await httpLoad({ strategy: 'ranges' }), await httpLoad({ strategy: 'inplace' })];
console.log(table(runs, HTTP_COLUMNS));
const problems = runs.flatMap((r) => r.problems);
if (problems.length > 0) console.error(`FAILED: ${problems.length} problems, first: ${problems.slice(0, 5).join('; ')}`);
else console.log('OK: every answer equals a slow scan of the table at its own LSN, no stale answer past the bound, every client saw its own writes');
process.exit(same && problems.length === 0 ? 0 : 1);
