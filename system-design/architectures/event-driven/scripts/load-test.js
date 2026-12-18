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
const w = sim.workload;
const p = sim.platform;
console.log(`(a) Simulation on a virtual clock: ${w.ordersPerMin.toLocaleString('en-US')} orders/min for ${w.durationSec} s (Poisson, ${sim.results[0].orders.toLocaleString('en-US')} orders), ` +
  `then ${w.drainSec} s to drain; ${p.partitions} partitions per topic; payment ${p.costs.payment} ms per event, dispatch ${p.costs.dispatch} ms, kitchen ${p.costs.kitchen} ms; ` +
  `fetch wait ${p.fetchWaitMs} ms, ${p.batchOverheadMs} ms per batch; ${w.producerDuplicateRate * 100}% of publishes written twice; 1 order in ${w.poisonEvery.toLocaleString('en-US')} is a poison event`);
console.log(table(sim.results.map((r) => ({ ...r, lag: `${r.maxLagEvents} (${r.maxLagGroup})` })), [
  ['config', 'config'],
  ['completedPerSec', 'orders/s done'],
  ['errorPct', 'not done %'],
  ['p50Ms', 'p50 ms'],
  ['p95Ms', 'p95 ms'],
  ['p99Ms', 'p99 ms'],
  ['lag', 'max lag (group)'],
  ['catchUpSec', 'catch-up s'],
  ['eventsPerOrder', 'events/order'],
  ['messagesPerOrder', 'msgs/order'],
  ['callbacksPerOrder', 'callbacks/order'],
  ['bytesPerEvent', 'bytes/event'],
  ['duplicatesAbsorbed', 'dups absorbed'],
  ['dlq', 'DLQ'],
  ['viewLagP99Ms', 'view lag p99 ms'],
  ['readAfterWriteMissPct', 'read 50 ms after POST misses %'],
]));
const rp = sim.replay;
console.log(`\nReplay of ${rp.minutes} minutes (${rp.orders.toLocaleString('en-US')} orders, ${rp.results[0].events.toLocaleString('en-US')} events, the first ${rp.v1Minutes} minutes written as OrderPlaced v1) into a fresh analytics projection; one consumer per partition, ${rp.applyMs} ms per event, ${rp.fetchMs} ms per batch of ${rp.batch}:`);
console.log(table(rp.results, [['config', 'config'], ['rebuildSec', 'rebuild s'], ['eventsPerSec', 'events/s'], ['busiestPartitionPct', 'busiest partition %'], ['evenSharePct', 'even share %'], ['sameResult', 'same result']]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([{ ...real, sources: Object.entries(real.readSources).map(([k, v]) => `${k} ${v}`).join(', ') }], [
  ['clients', 'clients'], ['orders', 'orders'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['postP50Ms', 'POST p50 ms'], ['postP99Ms', 'POST p99 ms'],
  ['getP50Ms', 'GET p50 ms'], ['getP95Ms', 'GET p95 ms'], ['getP99Ms', 'GET p99 ms'], ['flowP99Ms', 'flow p99 ms'], ['sources', 'read sources'],
]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log(`OK: ${real.orders} orders all ${real.delivered} delivered or ${real.cancelled} cancelled, ${real.flowsChecked} flows rebuilt from logs with unbroken causation chains, ` +
  `${real.eventsPublished.toLocaleString('en-US')} events published and counted in /metrics, consumer lag 0, DLQ empty, replay matches the live projection`);
