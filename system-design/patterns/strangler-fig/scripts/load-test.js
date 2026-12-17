/**
 * `make load-test`: (a) the deterministic staged-rollout simulation on a
 * virtual clock (src/simulation.js), compared with its golden file, then
 * (b) a short real HTTP run on 127.0.0.1 (scripts/http-load.js).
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
  const widths = columns.map(([key, title]) => Math.max(title.length, ...rows.map((r) => String(r[key]).length)));
  const line = (cells) => '| ' + cells.map((c, i) => String(c).padEnd(widths[i])).join(' | ') + ' |';
  return [line(columns.map(([, t]) => t)), '|' + widths.map((w) => '-'.repeat(w + 2)).join('|') + '|', ...rows.map((r) => line(columns.map(([k]) => r[k])))].join('\n');
}

const sim = await runAll();
const w = sim.workload;
console.log(`(a) Simulation on a virtual clock: ${w.requests.toLocaleString('en-US')} requests in ${w.durationSec} s (${w.requestsPerSec}/s, ${w.users} users), ` +
  `orders reads rolled out ${w.stages.join('% -> ')}% at ${w.stageSec} s a stage with ${w.shadowPercent}% shadowed; ` +
  `a bug in the new orders service ships at ${Math.floor(w.bugAtSec / 60)}:${String(w.bugAtSec % 60).padStart(2, '0')}; ` +
  `SLO ${w.slo * 100}%, burn-rate alert at ${w.burnRateThreshold}x over ${w.windowsSec.long} s and ${w.windowsSec.short} s`);
const rows = sim.results.map((r) => ({
  config: r.config,
  errors: r.totals.userErrors5xx,
  bug: r.totals.bugErrors,
  rollback: r.totals.rollbackAt ?? 'none',
  orders: r.totals.ordersFinal,
  shadow: `${r.shadow.mismatchPct}%`,
  lag: r.data.maxLagMs,
  drift: r.data.maxDriftKeys,
  p50: r.facadeAddedMs.p50,
  p95: r.facadeAddedMs.p95,
  p99: r.facadeAddedMs.p99,
  double: r.charges.doubleCharges,
}));
console.log(table(rows, [
  ['config', 'config'],
  ['errors', 'user 5xx'],
  ['bug', 'from the bug'],
  ['rollback', 'rollback at'],
  ['orders', 'orders reads end on'],
  ['shadow', 'shadow mismatch'],
  ['lag', 'max CDC lag ms'],
  ['drift', 'max drift keys'],
  ['p50', 'added p50 ms'],
  ['p95', 'added p95 ms'],
  ['p99', 'added p99 ms'],
  ['double', 'double charges'],
]));
const noGuard = sim.results.find((r) => r.config === 'no-guard');
console.log(`\nPer stage without a guard (error rate of requests on new):`);
console.log(table(noGuard.stages, [['stage', 'stage'], ['minutes', 'minutes'], ['requests', 'requests'], ['toNewPct', 'on new %'], ['newErrorPct', 'new errors %'], ['userErrorPct', 'user errors %'], ['action', 'action']]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [['clients', 'clients'], ['requests', 'requests'], ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['onNew', 'on new'], ['shadowCompared', 'shadow compared'], ['shadowMismatches', 'mismatches'], ['shadowLag', 'lag'], ['realCharges', 'charges'], ['connectionsOpened', 'connections opened']]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log('OK: every status as expected, /metrics adds up per route and per backend, no shadow mismatch, no double charge, sockets reused');
