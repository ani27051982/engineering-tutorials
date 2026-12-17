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

function table(rows, columns) {
  const widths = columns.map(([key, title]) => Math.max(title.length, ...rows.map((r) => String(r[key]).length)));
  const line = (cells) => '| ' + cells.map((c, i) => String(c).padEnd(widths[i])).join(' | ') + ' |';
  return [line(columns.map(([, t]) => t)), '|' + widths.map((w) => '-'.repeat(w + 2)).join('|') + '|', ...rows.map((r) => line(columns.map(([k]) => r[k])))].join('\n');
}

const sim = await runAll();
const w = sim.workload;
console.log(`(a) Simulation on a virtual clock: ${w.legitQps.toLocaleString('en-US')} redirects/s (Zipf s=${w.zipfS} over ${w.links.toLocaleString('en-US')} links) + ` + `${w.scanQps.toLocaleString('en-US')}/s scan attack from ${w.botIps} IPs, ${w.durationSec} s, ${w.shards} shards x ${w.followers + 1} nodes`);
console.log(
  table(sim.results, [
    ['config', 'config'],
    ['throughputRps', 'served req/s'],
    ['errorRatePct', 'errors %'],
    ['dbReadsPerSec', 'DB reads/s'],
    ['maxNodeReadsPerSec', 'busiest node/s'],
    ['hitRatioPct', 'hit ratio %'],
    ['rateLimited', '429s'],
    ['p50Ms', 'p50 ms'],
    ['p95Ms', 'p95 ms'],
    ['p99Ms', 'p99 ms'],
  ]),
);
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [['clients', 'clients'], ['redirects', 'redirects'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['metricsRedirects', '/metrics count'], ['analyticsClicks', 'analytics clicks'], ['cacheHitRatioPct', 'hit ratio %']]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log('OK: no errors, every redirect correct, counts add up');
