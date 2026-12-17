/**
 * `make load-test`: (a) the deterministic simulations on a virtual clock
 * (src/simulation.js), compared with their golden file, then (b) a short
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
  const cell = (r, key) => (typeof key === 'function' ? key(r) : r[key]);
  const widths = columns.map(([key, title]) => Math.max(title.length, ...rows.map((r) => String(cell(r, key)).length)));
  const line = (cells) => '| ' + cells.map((c, i) => String(c).padEnd(widths[i])).join(' | ') + ' |';
  return [line(columns.map(([, t]) => t)), '|' + widths.map((w) => '-'.repeat(w + 2)).join('|') + '|', ...rows.map((r) => line(columns.map(([k]) => cell(r, k))))].join('\n');
}

const fmt = (n) => n.toLocaleString('en-US');
const sim = runAll();

const tw = sim.transcode.workload;
console.log(`(a1) Transcode on a virtual clock: ${tw.uploadsPerSec} upload/s for ${tw.durationSec} s (70% under 1 min, 5% 20-60 min), ` +
  `${tw.workers} workers, ${tw.failRate * 100}% of attempts fail, ${tw.crashRate * 100}% crash (half only pause past the ${tw.leaseMs / 1000} s lease)`);
console.log(table(sim.transcode.results, [
  ['config', 'config'],
  ['throughputVideoMinPerMin', 'video min/min'],
  ['errorRatePct', 'failed attempts %'],
  [(r) => r.readyS.p50, 'ready p50 s'],
  [(r) => r.readyS.p95, 'p95 s'],
  [(r) => r.readyS.p99, 'p99 s'],
  [(r) => r.playableS.p50, 'playable p50 s'],
  ['shortReadyP50S', 'short p50 s'],
  ['popularReadyP50S', 'popular p50 s'],
  ['leaseExpiries', 'lease expiries'],
  ['staleRejected', 'stale rejected'],
  ['utilisationPct', 'busy %'],
]));

const dw = sim.delivery.workload;
console.log(`\n(a2) Delivery on a virtual clock: ${dw.sessionsPerSec} sessions/s, Zipf s=${dw.zipfS} over ${fmt(dw.videos)} videos, ` +
  `${dw.regions} regions x ${dw.popsPerRegion} PoPs; at ${dw.viralAtSec} s one new video gets ${fmt(dw.viralBurst)} viewers in ${dw.viralBurstSec} s, then ${dw.viralShare * 100}% of sessions`);
console.log(table(sim.delivery.results, [
  ['config', 'config'],
  ['throughputRps', 'segments/s'],
  ['errorRatePct', 'errors %'],
  [(r) => r.firstByteMs.p50, 'first byte p50 ms'],
  [(r) => r.firstByteMs.p95, 'p95 ms'],
  [(r) => r.firstByteMs.p99, 'p99 ms'],
  ['originRefused', 'origin 503s'],
  ['rebufferRatioPct', 'rebuffer %'],
  [(r) => `${r.hitRatioPct.edge} / ${r.hitRatioPct.regional ?? '-'} / ${r.hitRatioPct.shield ?? '-'}`, 'hit % edge/reg/shield'],
  ['originGB', 'origin GB'],
  ['offloadPct', 'offload %'],
  ['viralOriginFetches', 'viral origin fetches'],
]));

const vw = sim.views.workload;
console.log(`\n(a3) View counting on a virtual clock: ${fmt(vw.eventsPerSec)} reports/s for ${vw.durationSec} s, ${vw.viralShare * 100}% for one viral video, ` +
  `${vw.nodes} counter nodes, aggregation every ${vw.aggregateEveryMs / 1000} s`);
console.log(table(sim.views.results, [
  ['config', 'config'],
  ['counted', 'counted'],
  ['repeat', 'repeats'],
  ['tooShort', 'too short'],
  ['duplicateEvents', 'redelivered'],
  ['busiestNodeWritesPerSec', 'busiest node writes/s'],
  ['meanNodeWritesPerSec', 'mean node writes/s'],
  [(r) => `${fmt(r.viralAtSnapshot.displayed)} / ${fmt(r.viralAtSnapshot.exact)}`, `viral at ${vw.snapshotAtMs / 1000} s: page / exact`],
  [(r) => r.lagS.p50, 'lag p50 s'],
  [(r) => r.lagS.p99, 'lag p99 s'],
]));

const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [['clients', 'clients'], ['uploads', 'resumable uploads'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['viewReports', 'view reports'], ['viewsCounted', 'views counted'], ['edgeHitRatioPct', 'edge hit %']]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log('OK: every upload resumed and completed, every segment byte-exact, views and requests add up');
