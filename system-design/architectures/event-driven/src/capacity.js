/**
 * Back-of-the-envelope capacity plan for the event-driven order platform,
 * at 1x, 10x and 100x. Every number is derived from the assumptions below
 * (and the per-event costs of the simulation), so the README, the golden
 * file and the diagram agree.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

/** The assumptions (1x). */
export const ASSUMPTIONS = Object.freeze({
  ordersPerDay: 7_200_000, // 5,000 a minute on average
  peakFactor: 3, // dinner peak
  eventsPerOrder: 6,
  eventBytesOnWire: 400, // 283 bytes of JSON measured, plus key and record headers
  readsPerEvent: 3.5, // consumer groups reading each event, weighted (orders 5, payments 4, kitchen 3, dispatch 3)
  replication: 3,
  hotRetentionDays: 7,
  archiveCompression: 4,
  paymentMsPerEvent: 30, // the slowest consumer bounds the partition count
  consumerHeadroom: 2, // run at 50% so a backlog drains at least as fast as it builds
  brokerWriteMBps: 50, // comfortable sustained writes per broker (replicas included)
  partitionsPerBroker: 4000, // replicas included
  topics: 4,
  logLinesPerEvent: 4, // one publish line and 3 handled lines (18 for the 6 events of an order; a group that skips an event logs nothing)
  logLineBytes: 300,
  replayEventsPerSecPerConsumer: 16_666, // measured in the replay simulation (0.05 ms per event, 5 ms per batch of 500)
  viewRowBytes: 1024,
  viewHotDays: 30,
});

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;
const roundUp8 = (x) => Math.max(8, Math.ceil(x / 8) * 8);

/**
 * @param {number} multiplier 1, 10 or 100
 * @param {typeof ASSUMPTIONS} [a]
 */
export function planAt(multiplier, a = ASSUMPTIONS) {
  const ordersPerDay = a.ordersPerDay * multiplier;
  const avgOrdersPerSec = ordersPerDay / 86_400;
  const peakOrdersPerSec = avgOrdersPerSec * a.peakFactor;
  const peakEventsPerSec = peakOrdersPerSec * a.eventsPerOrder;
  const writeMBps = (peakEventsPerSec * a.eventBytesOnWire) / 1e6;
  const replicatedWriteMBps = writeMBps * a.replication;
  const readMBps = writeMBps * a.readsPerEvent;
  const eventsPerDay = ordersPerDay * a.eventsPerOrder;
  const rawGBPerDay = (eventsPerDay * a.eventBytesOnWire) / 1e9;
  const paymentConsumers = Math.ceil((peakOrdersPerSec * a.paymentMsPerEvent) / 1000 * a.consumerHeadroom);
  const partitionsPerTopic = roundUp8(paymentConsumers);
  const brokers = Math.max(3, Math.ceil(replicatedWriteMBps / a.brokerWriteMBps), Math.ceil((partitionsPerTopic * a.topics * a.replication) / a.partitionsPerBroker));
  return {
    multiplier, ordersPerDay, avgOrdersPerSec: r1(avgOrdersPerSec), peakOrdersPerSec: r1(peakOrdersPerSec), peakEventsPerSec: Math.round(peakEventsPerSec),
    writeMBps: r2(writeMBps), replicatedWriteMBps: r2(replicatedWriteMBps), readMBps: r2(readMBps),
    eventsPerDay, rawGBPerDay: r1(rawGBPerDay), replicatedGBPerDay: r1(rawGBPerDay * a.replication),
    hotStorageGB: Math.round(rawGBPerDay * a.replication * a.hotRetentionDays), archiveTBPerYear: r2((rawGBPerDay * 365) / a.archiveCompression / 1000),
    paymentConsumers, partitionsPerTopic, brokers,
    // One consumer per partition number, each reading that partition of every topic.
    replayOneDaySec: Math.round(eventsPerDay / (partitionsPerTopic * a.replayEventsPerSecPerConsumer)),
    logsGBPerDay: r1((eventsPerDay * a.logLinesPerEvent * a.logLineBytes) / 1e9),
    viewHotGB: Math.round((ordersPerDay * a.viewRowBytes * a.viewHotDays) / 1e9),
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityPlan() {
  return { assumptions: { ...ASSUMPTIONS }, at: [1, 10, 100].map((m) => planAt(m)) };
}
