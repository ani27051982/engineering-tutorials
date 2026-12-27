/**
 * Prints every worked example (the same code that writes the golden
 * files), for `make run-all` and `npm run scenarios`.
 *
 *   node scripts/run-scenarios.js
 *
 * @author Animesh Kumar Dubey
 */

import {
  capacityScenario, choreographyScenario, consistencyScenario, eventStylesScenario, flowScenario, orderingScenario, schemaEvolutionScenario,
} from './scenarios.js';

const sections = [
  ['1. One order through the system, rebuilt from logs', flowScenario, (r) => [
    `choreography: ${r.choreography.events} events, ${r.choreography.durationMs} ms, outcome ${r.choreography.outcome}`,
    ...r.choreography.tree,
    `view history (lag per event): ${r.choreography.view.history.map((h) => `${h.type} ${h.lagMs} ms`).join(', ')}`,
    `orchestration: ${r.orchestration.events} events + ${r.orchestration.commands} commands, ${r.orchestration.durationMs} ms`,
    ...r.orchestration.tree,
    `declined card (${r.declined.correlationId}), outcome ${r.declined.outcome}:`,
    ...r.declined.tree,
    `poison order: complete ${r.poison.complete}, stuck after ${r.poison.stuck.after} waiting for ${r.poison.stuck.waitingFor}, ${r.poison.failures} failed attempts, dead-lettered by ${r.poison.deadLettered.map((d) => d.service).join(', ')}`,
  ]],
  ['2. Event notification, event-carried state, event sourcing', eventStylesScenario, (r) => [
    ...r.styles.map((s) => `${s.style.padEnd(12)} ${s.bytesPerEvent} bytes/event, ${s.callbacksPerOrder} call-backs/order; order API down 10 s: ${s.outage.completedWhileDown} of ${s.outage.orders} orders finished while down, slowest flow ${s.outage.slowestFlowMs} ms, ${s.outage.apiFailures} failed call-backs`),
    `fields of OrderPlaced each consumer depends on (state style): ${r.coupling.map((c) => `${c.consumer} ${c.fieldsFromEvent} (v${c.readsVersion})`).join(', ')}`,
    `event sourcing: fold of ${r.eventSourcing.events.length} events -> ${r.eventSourcing.folded.status} v${r.eventSourcing.folded.version}, same as the view: ${r.eventSourcing.matchesView}`,
  ]],
  ['3. Schema evolution', schemaEvolutionScenario, (r) => [
    ...r.compatibility.map((c) => `${c.change.padEnd(64)} BACKWARD ${String(c.BACKWARD).padEnd(5)} FORWARD ${String(c.FORWARD).padEnd(5)} FULL_TRANSITIVE ${c.FULL_TRANSITIVE}`),
    ...r.deploys.map((d) => `register ${d.schema.padEnd(34)} ${d.registered ? `ok, version ${d.version}` : `REJECTED: ${d.problems.join('; ')}`}`),
    `producer check of v3 data without total: ${r.producerCheck.join('; ')}`,
    `v1 London order read as v3: with upcaster ${JSON.stringify(r.upcast.withUpcaster)}, defaults only ${JSON.stringify(r.upcast.defaultsOnly)}`,
    ...r.matrix.map((m) => `${m.consumer.padEnd(12)} reads ${m.reads}: v1 ${m.v1}, v2 ${m.v2}, v3 ${m.v3}, v3 breaking ${m['v3 breaking']}`),
    `value of ${r.revenueFromV1.orders} v1 orders: with upcaster ${JSON.stringify(r.revenueFromV1.withUpcaster)}, defaults only ${JSON.stringify(r.revenueFromV1.defaultsOnly)} (cents)`,
  ]],
  ['4. Partitions, ordering, duplicates, poison events', orderingScenario, (r) => [
    `${r.partitioning.orders} orders on 8 partitions: keyed by order ${JSON.stringify(r.partitioning.byOrder.counts)} (max/mean ${r.partitioning.byOrder.maxOverMean}), by restaurant ${JSON.stringify(r.partitioning.byRestaurant.counts)} (max/mean ${r.partitioning.byRestaurant.maxOverMean}; ${r.partitioning.hottestRestaurant.id} has ${r.partitioning.hottestRestaurant.sharePct}%)`,
    ...r.rebalances.map((x) => `${x.what.padEnd(34)} generation ${x.generation}, ${x.members} members, ${x.moved} of 8 partitions moved, ${x.idle} idle`),
    `per key: ${r.perKey.perKeyInversions} inversions in ${r.perKey.events} events; ${r.perKey.arrivedAfterALaterPublishedEvent} events arrived after an event of another key that was published later`,
    `4 -> 8 partitions with a backlog: ${r.repartition.keysMoved} of ${r.repartition.keys} keys moved, ${r.repartition.eventsOutOfOrder} events out of order on ${r.repartition.keysOutOfOrder} keys; naive view ${r.repartition.naiveDelivered} delivered (${r.repartition.naiveRegressions} regressions), version-checked view ${r.repartition.viewDelivered} delivered (${r.repartition.viewParked} parked)`,
    ...r.crossTopic.map((x) => `arrives ${x.arrives.padEnd(18)} v${x.orderVersion}: ${x.versionCheck.padEnd(9)} view ${x.viewStatus.padEnd(16)} naive ${x.naiveStatus}`),
    `${r.idempotency.redelivered} records delivered again: charges ${r.idempotency.charges.before} -> ${r.idempotency.charges.after}; analytics value ${JSON.stringify(r.idempotency.analyticsValue.afterDedupe)} with dedupe, ${JSON.stringify(r.idempotency.analyticsValue.afterNaive)} without (cents)`,
    ...r.poison.map((x) => `poison event, DLQ ${x.dlq ? 'on ' : 'off'}: ${x.handled} of 99 good events handled in 10 s, lag ${x.lagAfter10s}, ${x.deadLettered} dead-lettered`),
  ]],
  ['5. Eventual consistency in the UI', consistencyScenario, (r) => [
    ...r.rows.map((x) => `${x.view.padEnd(32)} order visible after p50 ${x.placedLagP50Ms} ms, p99 ${x.placedLagP99Ms} ms; found after ${Object.entries(x.foundAfter).map(([k, v]) => `${k}: ${v}%`).join(', ')}`),
    ...r.rows.map((x) => `${x.view.padEnd(32)} read ${r.readAfterMs} ms after POST: without token ${x.withoutToken.notFoundPct}% not found; with X-Min-Version ${x.withToken.readModelPct}% read model, ${x.withToken.afterWaitPct}% after a wait (p99 ${x.withToken.waitP99Ms} ms), ${x.withToken.writeModelPct}% from the write model, 0% not found`),
  ]],
  ['6. Choreography vs orchestration', choreographyScenario, (r) => r.rows.flatMap((x) => [
    `${x.flow.padEnd(14)} ${x.messagesPerOrder} messages/order, p50 ${x.p50Ms} ms, p99 ${x.p99Ms} ms, ${x.subscriptions} subscriptions, ${x.serviceEdges.length} service-to-service edges`,
    `${''.padEnd(14)} add a fraud check: change ${x.addFraudCheck.change.join(' and ')}; where is my order: ${x.whereIsMyOrder}`,
  ])],
  ['7. Capacity', capacityScenario, (r) => r.at.map((a) => `${String(a.multiplier).padStart(3)}x: ${a.peakOrdersPerSec.toLocaleString('en-US')} orders/s at peak, ${a.peakEventsPerSec.toLocaleString('en-US')} events/s, ${a.partitionsPerTopic} partitions per topic, ${a.brokers} brokers, ${a.replicatedGBPerDay.toLocaleString('en-US')} GB/day replicated, replay a day in ${a.replayOneDaySec} s`)],
];

for (const [title, fn, lines] of sections) {
  console.log(`\n== ${title}`);
  for (const l of lines(await fn())) console.log(`  ${l}`);
}
console.log('\nOK: every worked example ran');
