/**
 * Prints every worked example (the same code as the golden files), one
 * section each. `make run-all` runs this before its server smoke check.
 *
 *   node scripts/run-scenarios.js
 *
 * @author Animesh Kumar Dubey
 */

import { capacityScenario, coalescingScenario, consistencyScenario, deadlinesScenario, ownershipScenario, scalingScenario, shapingScenario } from './scenarios.js';

const sections = [
  ['1. Response shaping per client', shapingScenario, (r) => r.rows.map((x) => `${x.client.padEnd(20)} ${x.screen.padEnd(8)} ${String(x.bytes).padStart(6)} bytes  ${x.roundTrips} round trip(s)${x.items ? `  ${x.items} items, ${x.fieldsPerCard} fields per card, ${x.pagination}` : ''}`)],
  ['2. Deadlines, budget and partial responses (product page)', deadlinesScenario, (r) => r.results.map((x) => `${x.case.padEnd(28)} ${x.client.padEnd(16)} ${x.status}  ${String(x.ms).padStart(6)} ms  ${x.status !== 200 ? 'error' : x.partial.length ? `partial: ${x.partial.join(', ')}` : 'complete'}`)],
  ['3. Coalescing, batching and caches', coalescingScenario, (r) => [
    ...Object.entries(r.stampede).map(([k, v]) => `20 phones, same product, ${k.padEnd(19)}: ${v.downstreamCalls} downstream calls`),
    ...Object.entries(r.nPlusOne).map(([k, v]) => `web product page, ${k.padEnd(23)}: ${v.downstreamCalls} calls for ${v.keys} keys`),
    ...r.sharedCache.map((v) => `same page at ${String(v.atMs).padStart(5)} ms: ${v.downstreamCalls} calls, ${v.keys.shared_cache} keys from the shared cache`),
  ]],
  ['4. Consistency', consistencyScenario, (r) => [
    ...r.reviews.map((s) => `${s.step}: ${JSON.stringify(Object.fromEntries(Object.entries(s).filter(([k]) => k !== 'step')))}`),
    ...r.priceTimeline.map((p) => `price shown at ${p.atMs} ms after a change: ${p.shown}`),
  ]],
  ['5. Ownership, versions, contracts, duplication', ownershipScenario, (r) => [
    `v1 card ${JSON.stringify(r.versions.v1.card)}`,
    `v2 card ${JSON.stringify(r.versions.v2.card)}`,
    `provider verification: ${r.contracts.providerVerification.filter((c) => c.violations === 0).length} of ${r.contracts.providerVerification.length} contracts hold`,
    `pricing renames amountCents: ${r.contracts.renamedField.violations.join('; ')} -> at runtime ${r.contracts.atRuntime.status}`,
    ...r.duplication.options.map((o) => `${o.option.padEnd(52)} ${String(o.disagreeing).padStart(4)} of ${r.duplication.discounted} discounted products disagree`),
  ]],
  ['6. Scaling', scalingScenario, (r) => [
    `instances: ${r.instances.results.ok} ok, ${r.instances.results.failed} failed, ${r.instances.results.retriedOnAnotherInstance} retried; ${r.instances.members.map((m) => `${m.id} served ${m.served}${m.up ? '' : ' (down)'}`).join(', ')}`,
    `cache ring 8 -> 9 shards: ${r.cacheRing.movedPct}% of keys move (ideal ${r.cacheRing.idealPct}%, modulo ${r.cacheRing.moduloMovedPct}%)`,
    `hot keys: hottest ${r.hotKeys.hottest.key} ${r.hotKeys.hottest.sharePct}% of reads; busiest shard ${r.hotKeys.withoutNearCache.busiestShard} -> ${r.hotKeys.withNearCache.busiestShard} reads/s with near caches`,
    ...r.concurrencyLimit.map((c) => `${c.config.padEnd(28)} partial ${c.partialPct}%, p99 ${c.p99Ms} ms, recs queue peak ${c.recsPeakQueue}, recs busy until ${c.recsBusyUntilMs} ms`),
  ]],
  ['7. Capacity', capacityScenario, (r) => r.at.map((a) => `${String(a.multiplier).padStart(3)}x: ${a.screensPerSecPeak.toLocaleString('en-US')} screens/s at peak, ${a.instances.mobile} mobile + ${a.instances.web} web BFF instances, ${a.downstreamCallsPerSecPeak.bffFull.toLocaleString('en-US')} downstream calls/s`)],
];

for (const [title, fn, lines] of sections) {
  console.log(`\n== ${title}`);
  for (const l of lines(await fn())) console.log(`  ${l}`);
}
console.log('\nOK: every worked example ran');
