/**
 * Back-of-the-envelope capacity plan for the order pipeline and its
 * dead-letter design, at 1x, 10x and 100x. Every number comes from the
 * assumptions below, so the README, the golden file and the diagram agree.
 * @module capacity
 *
 * Author: Animesh Kumar Dubey
 */

/** The assumptions (1x). */
export const ASSUMPTIONS = Object.freeze({
  messagesPerDay: 172_800_000, // 2,000 order events a second on average
  peakFactor: 4, // a sale or a holiday evening
  messageBytes: 1_024, // body and headers on the wire
  envelopeBytes: 4_096, // DLQ envelope: payload, headers, error, attempt history
  replication: 3,
  mainRetentionDays: 7,
  processMsPerMessage: 7, // one downstream call (the simulation's mean)
  consumerUtilisation: 0.5, // run partitions at 50% busy so a backlog drains
  partitionStep: 32,
  partitionsPerInstance: 8,
  transientRate: 0.01, // calls that fail transiently and go to the first tier
  tierPassOn: [0.3, 0.1], // share of tier 1 still failing in tier 2, and of tier 2 in tier 3
  dlqRate: 0.0001, // baseline: 1 in 10,000 messages is dead-lettered
  dlqRetentionDays: 14,
  stormFailRate: 0.4, // a bad deploy
  stormMinutesWithoutBreaker: 10, // until a human rolls back
  stormSecondsWithBreaker: 10, // until the storm breaker pauses the consumers
  partialOutageShare: 1 / 8, // one warehouse in eight down
  partialOutageMinutes: 10,
  eventsPerOrder: 3,
  downstreamHeadroom: 1.5, // the downstream is sized for 1.5x the peak
  callsPerReplay: 3, // the replayed head and the two events parked behind it
});

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;
const roundUp = (x, step) => Math.max(step, Math.ceil(x / step) * step);

/**
 * @param {number} multiplier 1, 10 or 100
 * @param {typeof ASSUMPTIONS} [a]
 */
export function planAt(multiplier, a = ASSUMPTIONS) {
  const perDay = a.messagesPerDay * multiplier;
  const avg = perDay / 86_400;
  const peak = avg * a.peakFactor;
  const perPartition = (1000 / a.processMsPerMessage) * a.consumerUtilisation;
  const partitions = roundUp(peak / perPartition, a.partitionStep);
  const tier1 = peak * a.transientRate;
  const tier2 = tier1 * a.tierPassOn[0];
  const tier3 = tier2 * a.tierPassOn[1];
  const dlqPerDay = perDay * a.dlqRate;
  const stormNoBreaker = peak * a.stormFailRate * a.stormMinutesWithoutBreaker * 60;
  const stormBreaker = peak * a.stormFailRate * a.stormSecondsWithBreaker;
  const headroom = peak * (a.downstreamHeadroom - 1);
  const safeRedrive = headroom / a.callsPerReplay;
  const outageMessages = peak * a.partialOutageShare * a.partialOutageMinutes * 60;
  const heldKeys = outageMessages / a.eventsPerOrder;
  const parked = outageMessages - heldKeys;
  return {
    multiplier,
    messagesPerDay: perDay,
    avgPerSec: Math.round(avg),
    peakPerSec: Math.round(peak),
    partitions,
    consumerInstances: Math.ceil(partitions / a.partitionsPerInstance),
    writeMBpsReplicated: r1((peak * a.messageBytes * a.replication) / 1e6),
    mainStorageTB: r2((perDay * a.messageBytes * a.replication * a.mainRetentionDays) / 1e12),
    tierPerSec: [Math.round(tier1), Math.round(tier2), Math.round(tier3)],
    dlqPerDay: Math.round(dlqPerDay),
    dlqStorageGB: r2((dlqPerDay * a.dlqRetentionDays * a.envelopeBytes * a.replication) / 1e9),
    stormEntriesNoBreaker: Math.round(stormNoBreaker),
    stormEntriesBreaker: Math.round(stormBreaker),
    dlqMaxEntries: roundUp(stormNoBreaker * 1.2, 100_000),
    stormGBNoBreaker: r1((stormNoBreaker * a.envelopeBytes * a.replication) / 1e9),
    safeRedrivePerSec: Math.round(safeRedrive),
    redriveStormMinutes: r1(stormNoBreaker / safeRedrive / 60),
    redriveStormBreakerSec: r1(stormBreaker / safeRedrive),
    heldKeys: Math.round(heldKeys),
    parkedMessages: Math.round(parked),
    parkingLotGB: r2((parked * a.messageBytes * a.replication) / 1e9),
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityPlan() {
  return { assumptions: JSON.parse(JSON.stringify(ASSUMPTIONS)), at: [1, 10, 100].map((m) => planAt(m)) };
}
