/**
 * `make load-test`: (a) the deterministic simulation on a virtual clock
 * (src/simulation.js), compared with its golden file, then (b) a short real
 * HTTP run on 127.0.0.1 (scripts/http-load.js).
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
console.log(`(a) Simulation on a virtual clock: ${w.users.toLocaleString('en-US')} users x ${w.devicesPerUser} devices (Zipf s=${w.zipfS} activity), `
  + `${w.uploadsPerSec} uploads/s for ${w.durationSec} s, a shared folder with ${w.hotMembers} members, ${w.dropRate * 100}% of block transfers dropped, `
  + `${w.abandonRate * 100}% of uploads abandoned, rack ${w.failRack} of ${w.racks} lost at ${w.failRackAtSec} s (6+3 erasure coding)`);
console.log(table(sim.results, [
  ['config', 'config'],
  ['commitsPerSec', 'uploads/s'],
  ['uploadedMiB', 'MiB sent'],
  ['deduplicatedMiB', 'MiB de-duplicated'],
  ['journalReadsPerSec', 'journal reads/s'],
  ['shedPct', 'shed %'],
  ['retries', 'retries'],
  ['notifyToPullP50Ms', 'sync p50 ms'],
  ['notifyToPullP95Ms', 'sync p95 ms'],
  ['notifyToPullP99Ms', 'sync p99 ms'],
  ['shardLoadMaxOverMean', 'shard max/mean'],
  ['conflictedCopies', 'conflicted copies'],
]));
console.log(table(sim.results, [
  ['config', 'config'],
  ['droppedTransfers', 'dropped transfers'],
  ['abandoned', 'abandoned'],
  ['expiredSessions', 'sessions expired'],
  ['blocksCollected', 'blocks collected'],
  ['namespacesMoved', 'namespaces moved'],
  ['fragmentsRepaired', 'fragments repaired'],
  ['lostFiles', 'lost files'],
  ['corruptedFiles', 'corrupted files'],
  ['orphanBlocks', 'orphan blocks'],
  ['quotaMismatches', 'quota mismatches'],
]));
const golden = JSON.parse(await readFile(new URL('../tests/regression/golden/load_test.json', import.meta.url), 'utf8'));
const same = isDeepStrictEqual(JSON.parse(JSON.stringify(sim)), golden);
console.log(same ? 'matches tests/regression/golden/load_test.json' : 'DIFFERS from tests/regression/golden/load_test.json (run make golden if intended)');
const unsafe = sim.results.filter((r) => r.lostFiles || r.corruptedFiles || r.orphanBlocks || r.quotaMismatches || r.openSessions);

console.log('\n(b) Real HTTP run on 127.0.0.1 (numbers depend on the machine; only correctness is checked)');
const real = await httpLoad();
console.log(table([real], [['clients', 'clients'], ['requests', 'requests'], ['files', 'files'], ['droppedParts', 'dropped parts'], ['dedupMiB', 'MiB de-duplicated'],
  ['reqPerSec', 'req/s'], ['p50Ms', 'p50 ms'], ['p95Ms', 'p95 ms'], ['p99Ms', 'p99 ms'], ['watcherSaw', 'watcher saw'], ['metricsUploads', '/metrics uploads']]));
if (real.problems.length > 0) {
  console.error(`FAILED: ${real.problems.length} problems, first: ${real.problems.slice(0, 5).join('; ')}`);
  process.exit(1);
}
if (unsafe.length > 0) {
  console.error(`FAILED: the simulation lost or corrupted data in: ${unsafe.map((r) => r.config).join(', ')}`);
  process.exit(1);
}
if (!same) process.exit(1);
console.log('OK: no errors, every file intact, every dropped part resumed, counts add up');
