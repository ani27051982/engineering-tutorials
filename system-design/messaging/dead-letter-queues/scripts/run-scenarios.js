/**
 * Prints every worked example (the same code that writes the golden
 * files), for `make run-all` and `npm run scenarios`.
 *
 *   node scripts/run-scenarios.js
 *
 * Author: Animesh Kumar Dubey
 */

import { SCENARIOS } from './scenarios.js';

const n = (x) => (typeof x === 'number' ? x.toLocaleString('en-US') : String(x));
const ms = (x) => (x === null || x === undefined ? '-' : x >= 10_000 ? `${n(Math.round(x / 100) / 10)} s` : `${n(x)} ms`);

const sections = [
  ['1. Classify, then route: seven orders, four kinds of failure', 'classification', (r) => r.orders.flatMap((o) => [
    `${o.order} (${o.warehouse}): ${o.what}`,
    ...o.events.map((e) => `    seq ${e.seq}: ${e.route.join(' -> ')} => ${e.outcome}${e.kind ? ` (${e.kind})` : ''}${e.failures?.length ? `, failures ${e.failures.join(', ')}` : ''}${e.atSec !== null ? ` at ${e.atSec} s` : ''}${e.behind ? `, behind ${e.behind}` : ''}`),
  ])],
  ['2. Visibility timeout and max receive count (an SQS-style queue)', 'visibility', (r) => r.rows.map((x) =>
    `${x.case.padEnd(48)} receives ${x.receives}, deleted ${x.deleted}, stale deletes ${x.staleDeletes}, effects ${x.effects} (${x.duplicateEffects} duplicate), DLQ ${x.deadLettered} (${x.goodMessagesDeadLettered} good)${x.firstDeadLetterAtSec !== null ? `, first DLQ at ${x.firstDeadLetterAtSec} s` : ''}`)],
  ['3. Head-of-line blocking, per-key order and the parking lot', 'ordering', (r) => [
    r.setup,
    ...r.rows.map((x) => `${x.strategy.padEnd(48)} other orders p50 ${ms(x.otherOrdersP50Ms)}, max ${ms(x.otherOrdersMaxMs)}; order A applied ${x.orderA.map((a) => `${a.seq}@${a.atSec}s`).join(' ')} -> ${x.orderAStatus}; out of order ${x.outOfOrder}, stale overwrites ${x.staleOverwrites}, parked ${x.parked}, lost ${x.lostParked}`),
    ...r.poisonAtHead.map((x) => `poison at the head, ${x.strategy}: ${x.poisonAttempts} attempts, dead-lettered at ${ms(x.poisonDeadLetteredAtMs)}, good messages behind it p50 ${ms(x.goodP50Ms)}`),
  ]],
  ['4. Backoff and jitter after an outage', 'backoff', (r) => [
    r.setup,
    ...r.rows.map((x) => `${x.policy.padEnd(26)} ${n(x.calls)} calls (${x.callsPerClient}/client), peak ${x.peakPer100msAfterRecovery} per 100 ms after recovery, ${n(x.overloaded)} overloaded, done p50 ${x.p50DoneSec} s, p99 ${x.p99DoneSec} s`),
    `tiers: ${r.tiers.map((t) => `${t.tier} (+${t.delaySec} s, ${t.cumulativeSec} s in total)`).join(', ')}`,
  ]],
  ['5. The DLQ envelope, inspect, fix-and-replay, rate limits, dedupe', 'redrive', (r) => [
    `envelope of ${r.envelope.dlqId}: key ${r.envelope.key}, source ${r.envelope.source.topic}/${r.envelope.source.partition}@${r.envelope.source.offset}, error ${r.envelope.error.kind} ${r.envelope.error.class} ${r.envelope.error.stackHash}, ${r.envelope.attempts.length} attempt(s), producer "${r.envelope.headers.producer}"`,
    ...r.summary.map((g) => `summary: ${g.count} x ${g.kind} ${g.class} ${g.stackHash} on ${g.keys} keys: ${g.sample}`),
    ...r.dryRuns.map((d) => `dry run with fix ${d.fix ?? '(none)'}: would replay ${d.wouldReplay}, still invalid ${d.stillInvalid}`),
    ...r.rates.map((x) => `replay at ${String(x.rate).padEnd(9)} /s: ${x.succeeded} succeeded, ${x.failedAgain} back in the DLQ; ${n(x.overloaded503)} x 503; live traffic: ${x.liveSentToRetry} sent to retry, p99 ${ms(x.liveP99Ms)}, ${x.liveDeadLettered} dead-lettered; DLQ after ${x.dlqDepthAfter}`),
    ...r.dedupe.producerDuplicate.map((x) => `producer duplicate, parking ${x.parking}: ${x.dlqEntries} DLQ entries, skipped by consumer ${x.skippedByConsumer}, deduped by redrive ${x.dedupedByRedrive}, effects ${x.effectsApplied}`),
    ...r.dedupe.ambiguousTimeouts.map((x) => `timed out but applied, replayed, downstream idempotent ${x.idempotent}: ${x.duplicatesAbsorbed} duplicates absorbed, ${x.doubleShipments} double shipments`),
    `redrive worker crash: ${r.dedupe.workerCrash.replayed} replays for ${r.dedupe.workerCrash.entries} entries (${r.dedupe.workerCrash.replayedAgain} again after the crash), ${r.dedupe.workerCrash.duplicatesAbsorbed} absorbed, ${r.dedupe.workerCrash.effects} effects`,
  ]],
  ['6. DLQ storm: alert, storm breaker, retention, DLQ partitions', 'storm', (r) => [
    r.setup,
    ...r.runs.map((x) => `${x.run.padEnd(22)} DLQ added ${n(x.dlqAdded)}, evicted ${n(x.evicted)}, parked at end ${n(x.parkedAtEnd)}, p99 ${ms(x.p99Ms)}; alert ${x.alertAfterSec} s after the deploy (limit ${x.alertLimit}, baseline ${x.baselineBeforeDeploy}); breaker ${x.breaker.map((b) => `${b.to}@${b.atSec}s`).join(' ') || '-'}`),
    `retention ${r.retention.maxAgeDays} days: ${n(r.retention.expiredAfter15Days)} entries expired 15 days later`,
    `DLQ partitions keyed by order ${JSON.stringify(r.partitions.keyedByOrder)} (max/mean ${r.partitions.keyedByOrderMaxOverMean}), by merchant ${JSON.stringify(r.partitions.keyedByMerchant)} (max/mean ${r.partitions.keyedByMerchantMaxOverMean})`,
  ]],
  ['7. Capacity plan', 'capacity', (r) => r.at.map((x) => `${String(x.multiplier).padStart(3)}x: ${n(x.peakPerSec)} msg/s peak, ${n(x.partitions)} partitions, ${n(x.consumerInstances)} instances, tiers ${x.tierPerSec.join('/')} msg/s, ${n(x.dlqPerDay)} DLQ/day (${x.dlqStorageGB} GB kept), storm ${n(x.stormEntriesNoBreaker)} entries without a breaker vs ${n(x.stormEntriesBreaker)} with, safe redrive ${n(x.safeRedrivePerSec)}/s`)],
];

for (const [title, name, show] of sections) {
  console.log(`\n${title}`);
  for (const line of show(await SCENARIOS[name]())) console.log(`  ${line}`);
}
