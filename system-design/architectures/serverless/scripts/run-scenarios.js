/**
 * Prints every worked example (the same code that writes the golden
 * files), for `make run-all` and `npm run scenarios`.
 *
 *   node scripts/run-scenarios.js
 *
 * @author Animesh Kumar Dubey
 */

import {
  asyncScenario, capacityScenario, coldStartScenario, concurrencyScenario, connectionsScenario, costScenario, orchestrationScenario, partitionsScenario,
} from './scenarios.js';

const fmt = (n) => n.toLocaleString('en-US');
const reasons = (o) => Object.entries(o.reasons).map(([k, v]) => `${v} ${k}`).join(', ') || 'none';

const sections = [
  ['1. Cold starts, warm starts, scale to zero', coldStartScenario, (r) => [
    ...r.timeline.map((t) => `${String(t.atMs).padStart(6)} ms  ${t.what.padEnd(22)} ${t.instanceId.padEnd(15)} ${t.coldStart ? `COLD init ${t.initMs} ms + handler ${t.durationMs} ms` : `warm handler ${t.durationMs} ms`} -> ${t.latencyMs} ms`),
    `${r.stats.invocations} invocations, ${r.stats.coldStarts} cold, ${r.stats.scaledToZero} instances scaled to zero; billed ${r.stats.billedMs} ms of handler and ${r.stats.initBilledMs} ms of init`,
    `REPORT line: ${JSON.stringify(r.reportLines[0])}`,
    `provisioned 2, burst of 5: ${r.provisioned.provisionedStarts} served by provisioned instances, ${r.provisioned.coldStarts} cold starts; ${r.provisioned.provisionedGbSeconds} GB-s billed for keeping them ready`,
    `leaky cache (+${r.leak.leakMbPerInvocation} MB per warm call, ${r.leak.memoryMb} MB limit): memory ${r.leak.usedMbBefore.join(', ')} MB ..., OOM at call ${r.leak.firstOomAt}, the next call is cold: ${r.leak.nextIsCold}`,
  ]],
  ['2. Concurrency limits and throttling', concurrencyScenario, (r) => [
    ...r.rows.map((x) => `${x.case.padEnd(70)} ${['api', 'apiLater', 'batch'].filter((k) => x[k]).map((k) => `${k}: ${x[k].ok} ok, 429 ${reasons(x[k])}`).join('; ')}${x.async ? `async: ${x.async.succeeded} of ${x.async.accepted} done by ${x.async.lastFinishedSec} s after ${fmt(x.async.throttleRetries)} throttled tries, 0 errors` : ''}`),
    ...r.refusals.map((x) => `set ${x.function} reserved ${x.reserved}${x.provisioned ? ` provisioned ${x.provisioned}` : ''}: ${x.accepted ? 'accepted' : `refused (${x.error})`}`),
  ]],
  ['3. Async invocation, retries, dead letters, double charges', asyncScenario, (r) => [
    `always failing: ${r.failing.attempts.map((a) => `attempt ${a.attempt} at ${a.atSec} s ${a.outcome}`).join(', ')} -> DLQ ${r.failing.dlq[0].reason} after ${r.failing.dlq[0].attempts} attempts`,
    `reserved 0, max event age ${r.throttledUntilTooOld.maxEventAgeSec} s: ${r.throttledUntilTooOld.throttleRetries} throttled tries, DLQ ${JSON.stringify(r.throttledUntilTooOld.deadLettered)}`,
    `90 s outage of a dependency, 120 events: ${r.outage.succeeded} succeeded, attempts needed ${JSON.stringify(r.outage.attempts)}, DLQ ${r.outage.deadLettered}`,
    ...r.doubleCharge.map((c) => `${c.cause.padEnd(46)} ${c.mode.padEnd(9)} ${String(c.deliveries).padStart(2)} deliveries -> ${c.charges} charges for ${c.orders} orders${c.extraCharges ? `  DOUBLE CHARGED x${c.extraCharges}` : ''}`),
  ]],
  ['4. Database connections', connectionsScenario, (r) => r.rows.map((x) => `${x.case.padEnd(34)} errors ${x.errorPct}% (${JSON.stringify(x.errors)}), db peak ${x.dbPeak} of ${r.database.maxConnections}, ` +
    `held by idle instances ${x.heldByIdleInstances}, instances created ${fmt(x.instancesCreated)}, p50 ${x.p50Ms} ms, p99 ${x.p99Ms} ms`)],
  ['5. Fan-out with an orchestrator', orchestrationScenario, (r) => [
    ...r.runs.map((x) => `${x.style.padEnd(48)} ${x.durationMs} ms, ${x.invocations} invocations, ${x.transitions} transitions, ${x.waitingGbSeconds} GB-s spent waiting, $${x.usdPerMillion.total} per million checkouts (${x.usdPerMillion.transitions} of it transitions)`),
    `sold-out item: ${r.failure.status}, ${r.failure.events.join(' > ')}; stock ${r.failure.stockBefore} -> ${r.failure.stockAfter}, charged ${r.failure.charged}`,
    `card network down 1.5 s: ${r.retried.status} after ${r.retried.retries} retry, charged ${r.retried.charged}`,
    ...r.compensated.map((x) => `${`${x.fault}:`.padEnd(54)} ${x.status}, last state ${x.endedIn}, after ${(x.durationMs / 1000).toFixed(2)} s; charged ${x.charges} (${x.chargedCents} cents), refunded ${x.refunds} (${x.refundedCents} cents) in ${x.refundTries} ${x.refundTries === 1 ? 'try' : 'tries'}, stock ${x.stockAfter}`),
    ...r.fanout.map((x) => `100 checkouts, map maxConcurrency ${x.maxConcurrency}: reserve-stock peak concurrency ${x.reservePeakConcurrency}, p50 ${x.p50Ms} ms, p99 ${x.p99Ms} ms`),
  ]],
  ['6. Partitions, rebalancing, per-key order', partitionsScenario, (r) => [
    `${fmt(r.routing.keys)} keys on ${r.routing.partitions} partitions: ${JSON.stringify(r.routing.counts)} (max/mean ${r.routing.maxOverMean})`,
    ...r.rebalance.map((x) => `${x.strategy.padEnd(7)} 32 lanes: ${x.steps.map((s) => `${s.from}->${s.to} moved ${s.moved} (least ${s.leastPossible})`).join(', ')}`),
    ...r.order.map((x) => `${x.mode.padEnd(10)} ${x.events} events on ${x.keys} keys: ${x.inversions} per-key inversions, ${x.keysEndingStale} keys end stale; acct-7 applied ${x.acct7FirstApplied.join(',')}`),
    `hot key with ${r.hot.hotShare * 100}% of events: busiest lane ${r.hot.busiestLanePct}% (even share ${r.hot.evenLanePct}%)`,
  ]],
  ['Cost model', costScenario, (r) => [
    `break-even: API profile ${r.breakEvenRps.api} req/s, I/O-heavy profile ${r.breakEvenRps.ioHeavy} req/s`,
    ...r.table.map((x) => `${String(x.rps).padStart(6)} req/s: serverless $${fmt(x.serverless)}/month, ${x.containers} containers $${fmt(x.fleet)}/month -> ${x.cheaper}`),
  ]],
  ['Capacity', capacityScenario, (r) => r.at.map((a) => `${String(a.multiplier).padStart(3)}x: peak ${fmt(a.peakRps)} req/s, spike concurrency ${fmt(a.spikeConcurrency)}, account limit needed ${fmt(a.accountLimitNeeded)}, ` +
    `db connections ${fmt(a.dbConnectionsViaProxy)} via proxy vs ${fmt(a.dbConnectionsDirect)} direct, ${fmt(a.logGBPerDay)} GB logs/day, $${fmt(a.monthly.total)}/month`)],
];

for (const [title, fn, lines] of sections) {
  console.log(`\n== ${title}`);
  for (const l of lines(await fn())) console.log(`  ${l}`);
}
console.log('\nOK: every worked example ran');
