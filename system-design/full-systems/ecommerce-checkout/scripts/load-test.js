/**
 * `make load-test`: (a) the deterministic simulation on a virtual clock
 * (src/simulation.js): a normal day for five designs and a flash sale for
 * four, compared with its golden file; then (b) a short real HTTP run on
 * 127.0.0.1 (scripts/http-load.js).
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
  const cell = (v) => (v === null || v === undefined ? '-' : typeof v === 'number' ? v.toLocaleString('en-US') : String(v));
  const widths = columns.map(([key, title]) => Math.max(title.length, ...rows.map((r) => cell(r[key]).length)));
  const line = (cells) => '| ' + cells.map((c, i) => cell(c).padEnd(widths[i])).join(' | ') + ' |';
  return [line(columns.map(([, t]) => t)), '|' + widths.map((w) => '-'.repeat(w + 2)).join('|') + '|', ...rows.map((r) => line(columns.map(([k]) => r[k])))].join('\n');
}

const t0 = performance.now();
const sim = runAll();
const d = sim.workload.day;
const f = sim.workload.flash;
console.log(`(a) Simulation on a virtual clock.\n\nNormal day: ${d.shoppersPerSec} shoppers/s for ${d.durationSec} s (then ${d.tailSec} s to finish), ${d.signedInPct}% signed in, ` +
  `${d.abandonCartPct}% leave the cart, ${d.abandonPayPct}% leave at the payment page, ${d.doubleClickPct}% double-click pay, a price change every ${d.priceChangeEverySec} s; ` +
  `processor A browns out from ${d.brownout.fromSec} to ${d.brownout.toSec} s (${d.brownout.lostResponse * 100}% responses lost, ${d.brownout.lostRequest * 100}% requests lost, ${d.brownout.error * 100}% errors, +${d.brownout.slowMs} ms); ` +
  `the event bus delivers ${d.dupRate * 100}% twice; the order service dies after ${d.crashAfterWriteRate * 100}% of its writes.`);
console.log(table(sim.normalDay, [
  ['config', 'design'], ['orders', 'orders'], ['conversionPct', 'conv %'], ['doubleOrders', 'double orders'], ['doubleCharged', 'charged twice'], ['oversold', 'oversold'],
  ['leakedUnits', 'units leaked'], ['openAuths', 'auths left open'], ['lostEvents', 'events lost'], ['shippedTwice', 'shipped twice'], ['staleOrders', 'stale price orders'],
  ['serverErrorPct', '5xx %'], ['recsServedPct', 'recs served %'], ['payP50Ms', 'pay p50 ms'], ['payP99Ms', 'pay p99 ms'],
]));
console.log('\nPer step, last design (ms):');
console.log(table(sim.steps, [['step', 'step'], ['count', 'count'], ['p50Ms', 'p50'], ['p95Ms', 'p95'], ['p99Ms', 'p99']]));
console.log(`\nFlash sale: ${f.units.toLocaleString('en-US')} units of one sneaker; ${(f.humans + f.bots * f.accountsPerBot).toLocaleString('en-US')} shoppers ` +
  `(${f.humans.toLocaleString('en-US')} people arriving over the first minutes, ${f.bots.toLocaleString('en-US')} bots with ${f.accountsPerBot} accounts each in the first ${f.botWindowMs} ms); ` +
  `hold TTL ${f.ttlSec} s; one inventory partition serves an operation in ${f.inventory.serviceMs} ms and sheds past ${f.inventory.maxQueueMs} ms of queue.`);
console.log(table(sim.flashSale, [
  ['config', 'design'], ['unitsSold', 'sold'], ['oversold', 'oversold'], ['heldAtEnd', 'stuck in holds'], ['sold99Sec', '99% sold at s'], ['unitsPerSec', 'units/s'],
  ['startErrorPct', 'start 5xx %'], ['checkoutP50Ms', 'checkout p50 ms'], ['checkoutP99Ms', 'checkout p99 ms'], ['botSharePct', 'bots got %'],
  ['hottestPartitionPct', 'hottest partition %'], ['admittedWaitP50Sec', 'queue wait p50 s'],
]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(`(simulated in ${((performance.now() - t0) / 1000).toFixed(1)} s of wall time) ` + (same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)'));

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [
  ['shoppers', 'shoppers'], ['flashShoppers', 'flash shoppers'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p99Ms', 'p99 ms'],
  ['payP99Ms', 'pay p99 ms'], ['orders', 'orders'], ['flashSold', 'flash sold / 300'], ['oversold', 'oversold'], ['openAuths', 'auths open'],
  ['statusQueries', 'status queries'], ['fallbacks', 'fallbacks'], ['compensations', 'compensations'],
]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log(`OK: ${real.requests} requests; nothing oversold, one order per checkout however often it was clicked, every authorization captured or voided, no event lost, no stock left held, /metrics agrees`);
