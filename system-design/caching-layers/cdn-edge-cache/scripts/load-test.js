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
  const widths = columns.map(([key, title]) => Math.max(title.length, ...rows.map((r) => String(r[key] ?? '-').length)));
  const line = (cells) => '| ' + cells.map((c, i) => String(c ?? '-').padEnd(widths[i])).join(' | ') + ' |';
  return [line(columns.map(([, t]) => t)), '|' + widths.map((w) => '-'.repeat(w + 2)).join('|') + '|', ...rows.map((r) => line(columns.map(([k]) => r[k])))].join('\n');
}

const sim = await runAll();
const w = sim.workload;
console.log(`(a) Simulation on a virtual clock: ${sim.results[0].requests.toLocaleString('en-US')} requests in ${w.durationSec} s ` +
  `(${w.ratePerSec}/s, Poisson) from 3 regions to 12 PoPs (${w.serversPerPop} servers each); articles Zipf ${w.articleZipf} over ${w.articles}, ` +
  `images Zipf ${w.imageZipf} over ${w.images}; a breaking story takes ${w.breaking.share * 100}% of requests from ${w.breaking.atMs / 1000} s; ` +
  `origin ${w.origin.workers} workers, ${w.origin.baseMs} ms + ${w.origin.msPer20KB} ms per 20 KB`);
console.log(table(sim.results.map((r) => ({ ...r, purgeDone: r.purge ? `${(r.purge.completedAtMs - r.purge.issuedAtMs) / 1000} s` : '-' })), [
  ['config', 'config'],
  ['edgeHitPct', 'edge hit %'],
  ['shieldHitPct', 'shield hit %'],
  ['originRequests', 'origin req'],
  ['originReqPerSec', 'origin req/s'],
  ['originPeakPerSec', 'origin peak/s'],
  ['breakingStoryOriginRequests', 'breaking story at origin'],
  ['p50Ms', 'p50 ms'],
  ['p95Ms', 'p95 ms'],
  ['p99Ms', 'p99 ms'],
  ['errorPct', 'errors %'],
  ['staleIfError', 'stale-if-error'],
  ['bytesSavedPct', 'bytes saved %'],
  ['staleAfterEdit', 'stale after edit'],
  ['staleAfterEditMaxMs', 'last stale ms'],
]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [['clients', 'clients'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['edgeHitPct', 'edge hit %'], ['shieldRequests', 'shield requests'], ['originRequests', 'origin requests']]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log(`OK: no errors, every answer as expected, ${real.personalAnswersChecked} personal answers never leaked, /metrics adds up from edge to shield to origin`);
