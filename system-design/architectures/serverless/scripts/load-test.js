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
  const cell = (v) => (v === null || v === undefined ? '-' : String(v));
  const widths = columns.map(([key, title]) => Math.max(title.length, ...rows.map((r) => cell(r[key]).length)));
  const line = (cells) => '| ' + cells.map((c, i) => cell(c).padEnd(widths[i])).join(' | ') + ' |';
  return [line(columns.map(([, t]) => t)), '|' + widths.map((w) => '-'.repeat(w + 2)).join('|') + '|', ...rows.map((r) => line(columns.map(([k]) => r[k])))].join('\n');
}

const sim = runAll();
const s = sim.spiky;
const w = s.workload;
const phases = w.phases.map(([a, b, rps]) => `${rps}/s for ${b - a} s`).join(', ');
console.log(`(a) Simulation on a virtual clock, part 1: spiky API traffic (GET product), ${s.results[0].requests.toLocaleString('en-US')} requests: ${phases}; ` +
  `${w.slowRate * 100}% of calls ${w.slowExtraMs} ms slower (past the 3 s timeout); account limit ${w.accountLimit}; a batch neighbour sends ${w.report.perSec}/s in two windows in the noisy rows`);
console.log(table(s.results.map((r) => ({ ...r, throttles: r.throttleReasons ? Object.entries(r.throttleReasons).filter(([, n]) => n).map(([k, n]) => `${k} ${n}`).join(', ') || '0' : '-' })), [
  ['config', 'config'],
  ['okPct', 'ok %'],
  ['throttledPct', '429 %'],
  ['errorPct', 'error %'],
  ['throttles', 'throttles by reason'],
  ['coldStarts', 'cold starts'],
  ['coldPct', 'cold %'],
  ['p50Ms', 'p50 ms'],
  ['p95Ms', 'p95 ms'],
  ['p99Ms', 'p99 ms'],
  ['p999Ms', 'p99.9 ms'],
  ['coldP50Ms', 'cold p50 ms'],
  ['peakConcurrency', 'peak conc.'],
  ['scaledToZero', 'scaled to zero'],
  ['costUsd', 'cost $'],
  ['costPerMillion', '$ per M'],
]));
const q = sim.queue;
const qw = q.workload;
console.log(`\n(a) part 2: a payments queue, ${qw.perSec.toLocaleString('en-US')} messages/s for ${qw.durationSec} s on ${qw.partitions} partitions, ` +
  `${qw.customers.toLocaleString('en-US')} customers (Zipf ${qw.zipfS}), batches of ${qw.batchSize}, ${qw.batchFailRate * 100}% of batches fail once (retry after ${qw.retryDelayMs} ms)`);
console.log(table(q.results.map((r) => ({ ...r, lanes: r.busiestLanePct === null ? '-' : `${r.busiestLanePct} (even ${r.evenLanePct})` })), [
  ['config', 'config'],
  ['concurrencyPeak', 'peak conc.'],
  ['p50AgeMs', 'age p50 ms'],
  ['p99AgeMs', 'age p99 ms'],
  ['maxDepth', 'max depth'],
  ['catchUpSec', 'catch-up s'],
  ['inversions', 'per-key inversions'],
  ['staleKeys', 'keys left stale'],
  ['redeliveries', 'redeliveries'],
  ['dlq', 'DLQ'],
  ['lanes', 'busiest lane %'],
]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([{ ...real, burstText: `${real.burst.ok} ok, ${real.burst.throttled} x 429` }], [
  ['clients', 'clients'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['getP50Ms', 'GET p50 ms'], ['getP95Ms', 'GET p95 ms'], ['getP99Ms', 'GET p99 ms'],
  ['postP50Ms', 'POST p50 ms'], ['postP99Ms', 'POST p99 ms'], ['coldStarts', 'cold starts'], ['peakInstances', 'peak instances'], ['burstText', 'burst on reserved 2'],
]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log(`OK: ${real.orders} orders (${real.repeats} POSTed twice) charged exactly once each (${real.duplicatesAbsorbed} duplicate deliveries absorbed), ` +
  `the payments queue drained with an empty DLQ, the reserved-concurrency burst got 429s with Retry-After, the checkout workflow ${real.workflow.toLowerCase()}, and /metrics adds up`);
