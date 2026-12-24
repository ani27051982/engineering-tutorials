/**
 * The worked examples as text. `run-scenarios.js` prints these lines, the
 * README quotes them, and a regression test checks the quotes against the
 * golden files.
 * @module report
 *
 * @author Animesh Kumar Dubey
 */

import { BURST_COLUMNS, capacityTable, show, table } from './tables.js';

const list = (names) => (names.length === 0 ? 'nothing' : names.join('; '));
const answer = (a) => (Array.isArray(a) ? `[${a.join(' ')}]` : a);
const walkLines = (r) => r.steps.flatMap((s) => [
  s.write, `    clears ${list(s.cleared)}`,
  ...s.wrong.map((w) => `    WRONG  ${w.query}: cached ${answer(w.cached)}, right ${answer(w.right)}`),
]);

/** [title, golden file name, lines(result)] for every worked example. */
export const SECTIONS = [
  ['1. Row tags: each result remembers the rows it read', 'row_tags', (r) => [
    ...Object.entries(r.tags).map(([name, t]) => `${name.padEnd(22)} = ${String(answer(t.answer)).padEnd(24)} rows ${t.rowIds.join(',')}`), ...walkLines(r),
  ]],
  ['2. The missing row: what row tags cannot see', 'missing_row', walkLines],
  ['3. Range tags: predicate and page boundary, old and new image', 'range_tags', (r) => [
    ...Object.entries(r.arrivals.tags).map(([name, t]) => `${name.padEnd(22)} depends on prices ${t.priceRange.join(' to ')}${t.boundary ? `, page ends at row ${t.boundary}` : ''}`),
    'the writes of example 2:', ...walkLines(r.arrivals), 'rows that leave, and page boundaries:', ...walkLines(r.leaving),
    ...r.halfBlind.map((h) => `engine looks at ${h.images.padEnd(15)} ${show(h.wrongAnswers)} wrong cached answers over ${h.writes} writes`),
  ]],
  ['4. Group versions: one counter per category in the key', 'group_versions', (r) => [
    ...r.trace.map((t) => `${t.step.padEnd(56)} ${t.source.padEnd(4)} ${t.key}`),
    ...r.byWriteShare.map((s) => `${String(s.readsPerWrite).padStart(4)} reads per write: groups hit ${s.groups.hitPct}% (${show(s.groups.entriesKept)} entries kept), ranges hit ${s.ranges.hitPct}% (${show(s.ranges.entriesKept)} entries kept)`),
  ]],
  ['5. Updating in place, and the fallback', 'in_place', (r) => [
    ...r.traces.flatMap((t) => [`headroom ${t.headroom}: ${t.dbQueries} database queries, page dropped ${t.fallbacks} time${t.fallbacks === 1 ? '' : 's'}`,
      ...t.steps.map((s) => `    ${s.write.padEnd(50)} page ${answer(s.page)} (${s.pageFrom}), count ${s.count} (${s.countFrom})`)]),
    ...r.headroomSweep.map((h) => `headroom ${String(h.headroom).padStart(2)}: ${show(h.updatedInPlace)} updates, ${h.requeries} requeries, ${h.rowsKept} rows kept for ${h.pages} pages, ${h.wrong} wrong`),
  ]],
  ['6. The race: an old read stored after its invalidation', 'store_race', (r) => r.runs.flatMap((x) => [
    x.name, ...x.timeline.map((t) => `    t=${String(t.atMs).padStart(5)} ms  LSN ${t.snapshot}  ${t.event}${t.answer ? `: ${answer(t.answer)}` : ''}${t.source ? ` (${t.source})` : ''}`),
    `    next reader ${x.nextReaderWrong ? 'gets a WRONG answer' : 'is right'}; after 59 s ${x.wrongAfter59s ? 'still WRONG' : 'right'}`,
  ])],
  ['7. A burst of writes to one popular category', 'write_burst', (r) => table(r.results, BURST_COLUMNS).split('\n')],
  ['8. Matching cost, and results on several nodes', 'scaling', (r) => [
    ...r.matching.map((m) => `${show(m.cachedQueries).padStart(6)} cached: index reads ${m.index.nodesPerWrite} nodes and tests ${m.index.testedPerWrite}, scan tests ${show(m.scan.testedPerWrite)}; ${m.index.affectedPerWrite} affected per write`),
    ...r.placement.map((p) => `${r.nodes} nodes by ${p.by.padEnd(8)}: ${p.messagesPerWrite} feed messages per write, busiest node ${p.busiestNodePct}% of reads`),
  ]],
  ['9. Capacity', 'capacity', (r) => capacityTable(r).split('\n')],
];
