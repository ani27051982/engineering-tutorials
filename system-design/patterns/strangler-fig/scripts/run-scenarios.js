/**
 * Prints every worked example (the same code as the golden files), one
 * section each. `make run-all` runs this before its server smoke check.
 *
 *   node scripts/run-scenarios.js
 *
 * @author Animesh Kumar Dubey
 */

import { capacityScenario, consistencyScenario, cutoverScenario, migrationScenario, routingScenario, scalingScenario, shadowScenario } from './scenarios.js';

const j = (v) => JSON.stringify(v);

const sections = [
  ['1. Routing: rules, sticky buckets, skew, instant rollback', routingScenario, (r) => [
    ...r.decisions.map((d) => `${d.route.padEnd(14)} ${d.userId.padEnd(3)} ${d.tenant.padEnd(7)} bucket ${String(d.bucket).padStart(4)} -> ${d.backend.padEnd(6)} (${d.reason})${d.shadow ? `, mirror to ${d.shadow}` : ''}${d.note ? `  [${d.note}]` : ''}`),
    ...r.stickiness.stages.map((s) => `stage ${String(s.percent).padStart(3)}%: ${s.usersOnNewPct}% of users on new; kept from the previous stage ${s.keptFromPreviousStagePct ?? '-'}% (new salt per stage: ${s.keptIfResaltedPct ?? '-'}%)`),
    `Math.random per request at 10%: ${r.stickiness.randomPerRequest.usersWhoSawBothBackendsPct}% of users saw both backends in 10 requests`,
    ...r.trafficShare.map((t) => `${String(t.percent).padStart(3)}% bucket: ${t.usersPct}% of users, ${t.requestsPct}% of requests`),
    `orders per tenant: ${r.tenantShare.map((t) => `${t.tenant} ${t.ordersPct}%`).join(', ')}`,
    `rollback at ${r.rollback.atMs} ms (rules v${r.rollback.ruleVersionBefore} -> v${r.rollback.ruleVersionAfter}): ${r.rollback.sentBeforeAnsweredByNew} of ${r.rollback.sentBefore} earlier requests finished on new (last at ${r.rollback.lastNewAnswerAtMs} ms), ${r.rollback.sentAfterAnsweredByLegacy} of ${r.rollback.sentAfter} later ones went to legacy`,
  ]],
  ['2. Shadow traffic and the diff engine (2,000 orders)', shadowScenario, (r) => [
    `naive byte-for-byte diff: ${r.naiveDiff.mismatchPct}% mismatches (first differences: ${j(r.naiveDiff.byPath)})`,
    `with the rules (ignore generatedAt and servedBy, timestamps as instants, lines by sku): ${r.withRules.mismatchPct}% mismatches ${j(r.withRules.byPath)}`,
    `  e.g. ${j(r.withRules.sample)}`,
    `checksums through the fixed ACL find ${r.aclFix.damagedKeysFoundByChecksum} damaged orders (through the same buggy ACL: ${r.aclFix.foundWithTheSameBuggyAcl}); repaired ${r.aclFix.repaired}; mismatches now ${r.afterFix.mismatchPct}%`,
    `100 changes not yet applied by CDC: lag-aware compare ${j(r.lag.lagAware)}, lag-blind ${j(r.lag.lagBlind)}, after catch-up ${j(r.lag.afterCdcCaughtUp)}`,
    ...r.sideEffects.map((e) => `shadowed POST /orders, writes ${e.writes.padEnd(7)}: ${e.realCharges} real charges for ${e.ordersPlaced} orders (${e.doubleCharges} double), ${e.phantomOrdersInNewStore} phantom orders in the new store, ${e.compared} compared, ${e.skipped} skipped`),
    `new service at ${r.overload.newServiceMs} ms, ${r.overload.requests} requests: ${r.overload.mirrored} mirrored, ${r.overload.dropped} dropped at maxInFlight ${r.overload.maxInFlight}; user p99 ${r.overload.userP99Ms} ms`,
  ]],
  ['3. Data migration: backfill, CDC, dual writes, checksums', migrationScenario, (r) => [
    ...r.backfillRace.map((b) => `backfill during 300 updates, ${b.guarded ? 'upsertIfNewer' : 'blind writes  '}: ${b.skippedAsStale} skipped as stale, ${b.driftKeys} keys left behind, ${b.checksumKeysDiffering} found by checksums`),
    `CDC crash: read ${r.cdcReplay.readBeforeCrash} of ${r.cdcReplay.changes}, checkpoint at ${r.cdcReplay.checkpointAtCrash}, ${r.cdcReplay.readAgainAfterRestart} read again, ${r.cdcReplay.replayedAsDuplicates} skipped as duplicates, drift ${r.cdcReplay.driftKeys}`,
    ...Object.entries(r.dualWriteVsCdc).map(([k, v]) => `${k.padEnd(10)}: ${v.secondWritesLost} second writes lost, ${v.keysDiffering} keys differ; checksums hashed ${v.checksum.rowsHashed} rows, compared ${v.checksum.rowsComparedOneByOne} one by one in ${v.checksum.mismatchedRanges} of ${v.checksum.ranges} ranges; after repair ${v.keysDifferingAfterRepair}`),
  ]],
  ['4. The ACL and the cutover', cutoverScenario, (r) => [
    `legacy ${j(r.acl.legacy)}`,
    `domain ${j(r.acl.domain)} (round trip equal: ${r.acl.roundTripEqual})`,
    `poison row: ${r.deadLetter.deadLettered} dead-lettered (${r.deadLetter.entry.error}); the next change still applied: ${r.deadLetter.nextChangeApplied}`,
    ...r.strategies.map((s) => `${s.strategy.padEnd(13)} window ${String(s.windowMs).padStart(4)} ms: ${s.writesRejected503} of ${s.writes} writes rejected, write max ${s.writeMaxMs} ms; rollback afterwards finds ${s.rollbackAfterCutover.foundOnLegacy} of ${s.rollbackAfterCutover.ordersCreatedOnNew} new orders on legacy (reverse sync ${s.rollbackAfterCutover.withReverseSync ? 'on' : 'off'})`),
  ]],
  ['5. Consistency', consistencyScenario, (r) => [
    ...r.readYourWrites.map((s) => `${String(s.atMs).padStart(4)} ms ${s.step}: ${s.backend} -> ${s.email}`),
    ...r.twoWriters.map((t) => `${t.routing}: served by ${t.servedBy.join(' and ')}; legacy ${t.legacyHas}, new ${t.newHas}${t.diverged ? '  DIVERGED' : ''}`),
  ]],
  ['6. Scaling the pipeline', scalingScenario, (r) => [
    ...r.cdcPartitions.map((p) => `CDC ${String(p.partitions).padStart(2)} partitions by ${p.keyBy.padEnd(8)}: busiest ${p.busiestPartitionPct}% of events, max lag ${p.maxLagMs} ms`),
    ...r.repartition.map((p) => `4 -> 8 partitions at ${p.applyMs} ms per event ${p.barrier ? 'with a barrier   ' : 'without a barrier'}, ${p.guarded ? 'versioned' : 'blind    '} apply: ${p.reordered} events reordered, ${p.wrongFinal} keys wrong at the end${p.barrier ? `, paused ${p.barrierPauseMs} ms` : ''}`),
    ...r.backfillWorkers.runs.map((b) => `backfill ${String(b.workers).padStart(2)} workers: ${b.rows} rows in ${b.seconds} s (${b.rowsPerSec} rows/s; legacy pace ${r.backfillWorkers.legacyPaceRowsPerSec})`),
  ]],
  ['7. Capacity', capacityScenario, (r) => r.at.map((a) => `${String(a.multiplier).padStart(3)}x: ${a.requestsPerSecPeak.toLocaleString('en-US')} req/s at peak, ${a.facadeInstances} facade instances, ${a.cdcPartitions.forCatchUp} CDC partitions, backfill ${a.backfill.hoursAtOnePace} h at one pace`)],
];

for (const [title, fn, lines] of sections) {
  console.log(`\n== ${title}`);
  for (const l of lines(await fn())) console.log(`  ${l}`);
}
console.log('\nOK: every worked example ran');
