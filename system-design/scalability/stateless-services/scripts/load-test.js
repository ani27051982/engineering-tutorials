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

const t0 = performance.now();
const sim = runAll();
const w = sim.workload;
console.log(`(a) Simulation on a virtual clock: shoppers arrive at ${w.phases.map((p) => `${p.usersPerSec}/s from ${p.fromSec} s`).join(', ')} for ${w.durationSec} s ` +
  `(${w.steps.length} steps each, think time exp(${w.thinkMeanMs / 1000} s), checkout pays for ${w.paymentMs} ms); fleet ${w.scale.map((s) => `${s.instances} at ${s.atSec} s`).join(', ')}; ` +
  `round-robin balancer, health check every ${w.lb.hcIntervalMs / 1000} s (out after ${w.lb.unhealthyThreshold} failures), pre-stop ${w.lb.preStopMs / 1000} s; ` +
  `store hop ${w.storeLatency.baseMs} ms + exp(${w.storeLatency.meanExtraMs} ms), ${w.storeLatency.tailP * 100}% tail ${w.storeLatency.tailMinMs} to ${w.storeLatency.tailMaxMs} ms; ` +
  `replica lag ${w.replicaLag.baseMs} ms + exp(${w.replicaLag.meanExtraMs} ms), ${w.replicaLag.tailP * 100}% ${w.replicaLag.tailMinMs} to ${w.replicaLag.tailMaxMs} ms; ` +
  `a bot sends ${w.bot.perSec} req/s from one IP (limit ${w.rateLimit.limit} per ${w.rateLimit.windowMs / 1000} s).`);
const rows = sim.results.map((r) => ({ ...r, bot: r.botAllowedPerSec.join(' / '), lost: `${r.brokenCheckouts} / ${r.itemsLost}` }));
console.log(table(rows, [
  ['config', 'config'], ['requests', 'requests'], ['errorPct', 'errors %'], ['loggedOut', 'logged out'], ['lost', 'bad checkouts / items lost'],
  ['staleViewPct', 'stale cart reads %'], ['sessionsDestroyed', 'sessions destroyed'], ['bot', 'bot req/s at 2 / 8 / 3'],
  ['hopsPerRequest', 'store hops/req'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['loadMaxOverMean', 'load max/mean'],
]));
console.log(`\nRolling deploy of ${sim.deploy.instances} instances under ${sim.deploy.usersPerSec} shoppers/s, starting at ${sim.deploy.startSec} s:`);
console.log(table(sim.deploy.rows, [
  ['config', 'config'], ['requests', 'requests'], ['errors', 'errors'], ['refused', 'refused'], ['cut', 'cut in flight'], ['loggedOut', 'logged out'],
  ['itemsLost', 'items lost'], ['sessionsDestroyed', 'sessions destroyed'], ['p99Ms', 'p99 ms'], ['deploySec', 'deploy s'],
]));
console.log(`\nSession store down for ${sim.outage.downForSec} s at ${sim.outage.downFromSec} s (${sim.outage.instances} instances, ${sim.outage.usersPerSec} shoppers/s):`);
console.log(table(sim.outage.rows.map((r) => ({ ...r, ok: `${r.okDuringOutagePct.login} / ${r.okDuringOutagePct.browse} / ${r.okDuringOutagePct.cart} / ${r.okDuringOutagePct.checkout}` })), [
  ['config', 'config'], ['requests', 'requests'], ['errorPct', 'errors %'], ['ok', 'ok during outage % (login / browse / cart / checkout)'], ['lostWrites', 'writes lost'], ['itemsLost', 'items lost'],
]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(`(simulated in ${((performance.now() - t0) / 1000).toFixed(1)} s of wall time) ` + (same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)'));

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [
  ['clients', 'clients'], ['users', 'shoppers'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'],
  ['instancesSeen', 'instances seen'], ['staleViews', 'stale cart reads'], ['badCheckouts', 'bad checkouts'],
]));
console.log(`stateful comparison: ${real.stateful.users} shoppers, ${real.stateful.requests} requests, ${real.stateful.unauthorizedPct}% answered 401, ${real.stateful.badCheckouts} bad checkouts`);
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log(`OK: ${real.requests} requests from ${real.users} shoppers while the fleet went 4 -> 7 -> 2 instances: all 200, no refused or cut request, every cart read saw the client's own writes (replicas 5 ms behind), every checkout ordered its 3 items, /metrics adds up`);
