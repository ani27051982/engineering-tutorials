/**
 * `make load-test`: (a) the deterministic New Year's Eve simulation on a
 * virtual clock (src/simulation.js), compared with its golden file, then
 * (b) a short real HTTP run on 127.0.0.1 with real devices and real
 * crypto (scripts/http-load.js).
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

const n = (x) => x.toLocaleString('en-US');
const sec = (ms) => (ms === null || ms === undefined ? '-' : ms >= 10_000 ? `${Math.round(ms / 100) / 10} s` : `${n(ms)} ms`);
const t0 = performance.now();
const sim = runAll();
const w = sim.workload;
console.log(`(a) Simulation on a virtual clock: ${n(w.users)} users with ${n(w.devices)} devices, ${w.groups} groups, one of them with ${n(w.hotGroup)} members; ` +
  `${w.baselinePerSec} messages/s, then ${w.spikePerSec}/s from midnight (t = ${w.spikeAtSec} s) for ${w.holdSec} s, decaying over ${w.decaySec} s; ` +
  `${Math.round(w.onlineAtStart * 100)}% of devices online at the start; ${w.gateways} gateways (${w.acceptPerSec} handshakes/s each in this scaled model), ` +
  `${w.sequencerShards} sequencer and ${w.inboxShards} inbox shards; ${w.sendResponseLoss * 100}% of send responses and ${w.ackLoss * 100}% of acks lost; ` +
  `crash configs lose ${w.crash.gateway} at ${w.crash.atSec} s`);
console.log(table(sim.results.map((r) => ({
  ...r, deliveriesText: `${n(r.deliveries)}/${n(r.expected)}`, online: `${r.onlineP50Ms}/${r.onlineP95Ms}/${r.onlineP99Ms}`,
  all: `${sec(r.p50Ms)} / ${sec(r.p99Ms)}`, crashText: r.crashDelayed ? `${n(r.crashDelayed)}, p99 ${sec(r.crashDelayedP99Ms)}` : '-',
  reconnect: r.reconnectP50Sec === null ? '-' : `${r.reconnectP50Sec} / ${r.reconnectP99Sec} s`,
})), [
  ['config', 'config'], ['deliveriesText', 'delivered'], ['outOfOrder', 'out of order'], ['duplicatesDropped', 'dups dropped'], ['online', 'online p50/p95/p99 ms'],
  ['all', 'all p50 / p99'], ['encryptionsPerMessage', 'encryptions/msg'], ['uploadMB', 'upload MB'], ['maxInboxEntries', 'max inbox'],
  ['crashText', 'delayed by crash'], ['handshakesRejected', 'refused handshakes'], ['reconnect', 'reconnect p50 / p99'],
]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(`(simulated in ${((performance.now() - t0) / 1000).toFixed(1)} s of wall time) ` + (same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)'));
let simProblems = 0;
for (const r of sim.results) if (r.missing || r.outOfOrder || r.notConnectedAtEnd || r.leftInInbox) simProblems++;
if (simProblems) console.error(`FAILED: ${simProblems} simulated configs lost, reordered or stranded messages`);

console.log('\n(b) Real HTTP run on 127.0.0.1 with real devices and crypto (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [
  ['users', 'users'], ['devices', 'devices'], ['messages', 'messages'], ['deliveries', 'deliveries'], ['sendPerSec', 'sends/s'],
  ['sendP50Ms', 'send p50 ms'], ['sendP99Ms', 'send p99 ms'], ['e2eP50Ms', 'end-to-end p50 ms'], ['e2eP95Ms', 'p95 ms'], ['e2eP99Ms', 'p99 ms'],
  ['droppedByCrash', 'dropped by crash'], ['sessionSwitches', 'crossed sessions'],
]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same || simProblems) process.exit(1);
console.log(`OK: ${n(real.messages)} messages (${real.photos} photos) to ${real.devices} devices; all ${n(real.expected)} deliveries arrived exactly once and in server order ` +
  `through a crash of gw-1 (${real.droppedByCrash} connections dropped); ${n(real.inboxWritesChecked)} inbox writes and ${n(real.logLines)} log lines checked: no plaintext; inboxes empty, /metrics adds up`);
