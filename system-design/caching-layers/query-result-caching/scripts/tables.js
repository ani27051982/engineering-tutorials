/**
 * Markdown tables for the scripts. The README holds the same tables, and a
 * regression test builds them again from the golden files, so a stale number
 * in the README fails the build.
 * @module tables
 *
 * @author Animesh Kumar Dubey
 */

/** A number with thousands separators; other values as they are. */
export function show(value) {
  return typeof value === 'number' ? value.toLocaleString('en-US', { maximumFractionDigits: 2 }) : String(value);
}

/**
 * @param {object[]} rows
 * @param {[(row: object) => any, string][]} columns how to read a cell, and its heading
 * @returns {string}
 */
export function table(rows, columns) {
  const line = (cells) => `| ${cells.join(' | ')} |`;
  return [line(columns.map(([, title]) => title)), `|${columns.map(() => '---').join('|')}|`, ...rows.map((r) => line(columns.map(([read]) => show(read(r)))))].join('\n');
}

const field = (name) => (row) => row[name];

/** Correctness and load on the database, per configuration. */
export const SIMULATION_COLUMNS = [
  [field('config'), 'configuration'], [field('hitPct'), 'hit %'], [field('wrongAnswers'), 'wrong answers'], [field('worstOutOfDateMs'), 'worst out of date, ms'],
  [field('dbQueries'), 'database queries'], [field('needlessReloads'), 'needless reloads'], [field('p95Ms'), 'p95 ms'], [field('p99Ms'), 'p99 ms'],
];

/** What each configuration does per write. */
export const WORK_COLUMNS = [
  [field('config'), 'configuration'], [field('invalidated'), 'entries dropped'], [field('updatedInPlace'), 'updated in place'], [field('storesRejected'), 'stores rejected'],
  [field('nodesPerWrite'), 'index nodes per write'], [field('testedPerWrite'), 'entries tested per write'], [field('entriesAtEnd'), 'entries at the end'], [field('tagsAtEnd'), 'tags at the end'],
];

/** The burst of worked example 7. */
export const BURST_COLUMNS = [
  [field('config'), 'configuration'], [field('dbQueriesDuringBurst'), 'database queries in the burst'], [field('dbPeakInFlight'), 'peak connections'], [field('dbPeakQueue'), 'peak database queue'],
  [field('p99Ms'), 'p99 ms'], [field('staleAnswers'), 'stale answers'], [field('worstOutOfDateMs'), 'worst out of date, ms'], [field('wrongAfterBurst'), 'wrong after the burst'],
];

/** The capacity plan, one column per scale. */
export function capacityTable({ at }) {
  const rows = [
    ['Query reads per second', (p) => p.readsPerSec], ['Writes per second', (p) => p.writesPerSec], ['Cached results', (p) => p.cachedQueries], ['Cache memory, GB', (p) => p.memoryGB],
    ['Cache nodes', (p) => p.cacheNodes], ['Database queries per second, no cache', (p) => p.dbQueriesPerSec.noCache], ['Database queries per second, group versions', (p) => p.dbQueriesPerSec.groupVersions],
    ['Database queries per second, range tags', (p) => p.dbQueriesPerSec.rangeTags],
    ['Read replicas: none / groups / ranges', (p) => [p.dbReplicas.noCache, p.dbReplicas.groupVersions, p.dbReplicas.rangeTags].map(show).join(' / ')],
    ['Matching steps per second', (p) => p.matchingStepsPerSec], ['Cores for matching', (p) => p.matchingCores],
    ['Feed messages per second, placed by query', (p) => p.feedMessagesPerSec.byQuery], ['Feed messages per second, placed by category', (p) => p.feedMessagesPerSec.byCategory],
  ];
  return table(rows, [[([name]) => name, ''], ...at.map((p) => [([, read]) => read(p), `${p.multiplier}x`])]);
}

/** The real HTTP run. */
export const HTTP_COLUMNS = ['strategy', 'clients', 'reads', 'writes', 'reqPerSec', 'p50Ms', 'p95Ms', 'p99Ms', 'hitPct', 'staleAnswers', 'dbQueries', 'answersChecked', 'ownWriteReads'].map((n) => [field(n), n]);
