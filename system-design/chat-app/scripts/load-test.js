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

const sim = runAll();
const w = sim.workload;
const n = (x) => x.toLocaleString('en-US');
console.log(`(a) Simulation on a virtual clock: ${n(w.users)} users, ${n(w.directConversations)} direct chats, ${n(w.smallGroups)} small groups, ` +
  `${w.largeGroups} groups of ${n(w.largeGroupSize)}; ${n(w.messagesPerSec)} messages/s for ${w.durationSec} s; ${w.gateways} gateways, ${w.partitions} partitions; ` +
  `crash of ${w.crashGateway} at ${w.crashAtSec} s in the crash configs`);
console.log(
  table(sim.results, [
    ['config', 'config'],
    ['messagesPerSec', 'msgs/s'],
    ['deliveriesPerSec', 'deliveries/s'],
    ['inboxWritesPerSec', 'inbox writes/s'],
    ['p50Ms', 'p50 ms'],
    ['p95Ms', 'p95 ms'],
    ['p99Ms', 'p99 ms'],
    ['reconnectPeakPerSec', 'reconnect peak/s'],
    ['rejectedHandshakes', 'rejected'],
    ['reconnectP99Ms', 'reconnect p99 ms'],
    ['presenceReadsPeakPerSec', 'presence reads peak/s'],
    ['sendRetries', 'send retries'],
    ['duplicatesDroppedByClients', 'dups dropped'],
    ['lostMessages', 'lost'],
    ['duplicatesToApp', 'dups to app'],
  ]),
);
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');
const broken = sim.results.filter((r) => r.lostMessages !== 0 || r.duplicatesToApp !== 0 || r.outOfOrder !== 0 || r.heldAtEnd !== 0 || r.unackedAtEnd !== 0 || !r.storedEqualsTaps);
if (broken.length > 0) console.error(`FAILED: delivery guarantee broken in ${broken.map((r) => r.config).join(', ')}`);

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [['clients', 'clients'], ['streams', 'SSE streams'], ['requests', 'sends'], ['retries', 'retries'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['pushP50Ms', 'push p50 ms'], ['pushP99Ms', 'push p99 ms'], ['eventsDelivered', 'events checked']]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same || broken.length > 0) process.exit(1);
console.log('OK: no errors, every message delivered once and in order, /metrics adds up');
