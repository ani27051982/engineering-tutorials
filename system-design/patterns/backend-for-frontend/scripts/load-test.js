/**
 * `make load-test`: (a) the deterministic simulation on a virtual clock
 * (src/simulation.js), compared with its golden file, then (b) a short
 * real HTTP run on 127.0.0.1 (scripts/http-load.js).
 *
 *   node scripts/load-test.js
 *
 * @author Animesh Kumar Dubey
 */

import { readFile } from 'node:fs/promises';
import { isDeepStrictEqual } from 'node:util';
import { runAll } from '../src/simulation.js';
import { httpLoad } from './http-load.js';

/** A Markdown table. */
export function table(rows, columns) {
  const widths = columns.map(([key, title]) => Math.max(title.length, ...rows.map((r) => String(r[key]).length)));
  const line = (cells) => '| ' + cells.map((c, i) => String(c).padEnd(widths[i])).join(' | ') + ' |';
  return [line(columns.map(([, t]) => t)), '|' + widths.map((w) => '-'.repeat(w + 2)).join('|') + '|', ...rows.map((r) => line(columns.map(([k]) => r[k])))].join('\n');
}

const sim = await runAll();
const w = sim.workload;
console.log(`(a) Simulation on a virtual clock: ${w.screens.toLocaleString('en-US')} screens in ${w.durationSec} s ` +
  `(${w.screensPerSec.mobile}/s phones, ${w.screensPerSec.web}/s browsers), ${w.products} products, Zipf ${w.zipfS}; ` +
  `phone ${w.links.mobile.rttMs} ms RTT at 4 Mbit/s, browser ${w.links.web.rttMs} ms at 50 Mbit/s; ` +
  `recommendations: ${w.services.recommendations.slowShare * 100}% of calls ${w.services.recommendations.slowMinMs} to ${w.services.recommendations.slowMaxMs} ms slower`);
console.log(table(sim.results, [
  ['config', 'config'],
  ['client', 'client'],
  ['roundTripsPerScreen', 'round trips/screen'],
  ['bytesPerScreen', 'bytes/screen'],
  ['p50Ms', 'p50 ms'],
  ['p95Ms', 'p95 ms'],
  ['p99Ms', 'p99 ms'],
  ['downstreamCallsPerScreen', 'downstream calls/screen'],
  ['partialPct', 'partial %'],
  ['errorPct', 'errors %'],
]));
const k = sim.keys.bff;
console.log(`Keys asked for by the full BFFs: ${k.fetched} fetched, ${k.shared_cache} from the shared cache, ${k.coalesced} coalesced, ${k.request_cache} from the per-request cache`);
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [['clients', 'clients'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['downstreamCalls', 'downstream calls'], ['connectionsOpened', 'connections opened'], ['retriedPosts', 'retried POSTs']]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log('OK: no errors, every shape as expected, retries deduplicated, /metrics adds up, sockets reused');
