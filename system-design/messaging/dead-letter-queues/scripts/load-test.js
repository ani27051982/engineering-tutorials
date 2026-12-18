/**
 * `make load-test`: (a) the deterministic simulation on a virtual clock
 * (src/simulation.js), compared with its golden file, then (b) a short
 * real HTTP run on 127.0.0.1 (scripts/http-load.js).
 *
 *   node scripts/load-test.js
 *
 * Author: Animesh Kumar Dubey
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

const sec = (ms) => (ms >= 10_000 ? `${Math.round(ms / 100) / 10} s` : `${ms} ms`);
const t0 = performance.now();
const sim = runAll();
const w = sim.workload;
console.log(`(a) Simulation on a virtual clock: ${Math.round(w.ordersPerSec * w.eventsPerOrder)} messages/s (${w.ordersPerSec.toFixed(1)} orders/s, Poisson, 3 events each) for ${w.durationSec} s, run to ${w.endSec} s; ` +
  `${w.partitions} partitions; downstream ${w.downstream.baseMs} ms + exp(${w.downstream.meanExtraMs} ms), ${w.downstream.capacityPerSec.toLocaleString('en-US')} calls/s; ` +
  `injected: downstream down ${w.fullOutage.fromSec}-${w.fullOutage.toSec} s, ${w.poisonBurst.orders} poison orders at ${w.poisonBurst.atSec} s, ` +
  `warehouse ${w.warehouseOutage.warehouse} down ${w.warehouseOutage.fromSec}-${w.warehouseOutage.toSec} s, ${w.slowRate * 100}% slow calls, ${w.outOfStockRate * 100}% out of stock`);
const rows = sim.results.map((r) => ({
  ...r, p50: sec(r.p50Ms), p95: sec(r.p95Ms), p99: sec(r.p99Ms), retriesText: `${r.retries['5s']}/${r.retries['1m']}/${r.retries['10m']}${r.retries.inPlace ? ` (in place ${r.retries.inPlace})` : ''}`,
}));
console.log(table(rows, [
  ['config', 'config'], ['donePct', 'done %'], ['dlq', 'DLQ'], ['rejected', 'rejected'], ['p50', 'p50'], ['p95', 'p95'], ['p99', 'p99'],
  ['maxLag', 'max lag'], ['retriesText', 'retries 5s/1m/10m'], ['outOfOrder', 'out of order'], ['wrongFinalStatus', 'wrong status'], ['maxParked', 'max parked'],
]));
console.log(`\nDLQ storm: same traffic with 0.2% background poison and no other failures; a deploy at ${sim.storm.storm.badDeployFromSec} s makes ${sim.storm.storm.failRate * 100}% of messages throw a TypeError until the rollback at ${sim.storm.storm.rollbackSec} s; DLQ limit ${sim.storm.storm.dlqMaxEntries.toLocaleString('en-US')} entries:`);
console.log(table(sim.storm.rows.map((r) => ({ ...r, p99: sec(r.p99Ms), opens: Object.entries(r.breakerOpens).map(([k, v]) => `${k} ${v}`).join(', ') })), [
  ['config', 'config'], ['donePct', 'done %'], ['dlq', 'DLQ added'], ['dlqEvicted', 'evicted'], ['parkedAtEnd', 'parked at end'], ['p99', 'p99'], ['maxLag', 'max lag'],
  ['alertAfterSec', 'alert after s'], ['opens', 'breaker opens'], ['pausedSec', 'paused s'],
]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(`(simulated in ${((performance.now() - t0) / 1000).toFixed(1)} s of wall time) ` + (same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)'));

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [
  ['clients', 'clients'], ['messages', 'messages'], ['reqPerSec', 'POST req/s'], ['postP50Ms', 'POST p50 ms'], ['postP95Ms', 'POST p95 ms'], ['postP99Ms', 'POST p99 ms'],
  ['e2eP50Ms', 'end-to-end p50 ms'], ['e2eP95Ms', 'p95 ms'], ['e2eP99Ms', 'p99 ms'], ['drainSec', 'quiet after s'], ['redriveSec', 'redrive s'],
]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log(`OK: ${real.messages} messages from ${real.orders} orders; ${real.transientBlips} transient 503s went through the 5 s tier, ${real.oos} out-of-stock orders rejected, ` +
  `${real.poison} poison orders dead-lettered with their ${real.poison * 2} later events parked, then fixed and replayed; every order SHIPPED or REJECTED in order, DLQ and parking lot empty, /metrics adds up`);
