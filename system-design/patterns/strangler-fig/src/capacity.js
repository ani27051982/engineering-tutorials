/**
 * Back-of-the-envelope numbers for a large deployment of the facade and
 * the migration pipeline, as code so the README's numbers are checked
 * (tests/regression/golden/capacity.json).
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

const ceil = Math.ceil;
const round1 = (x) => Math.round(x * 10) / 10;

/** The assumptions (a large shop's order and customer APIs). */
export const ASSUMPTIONS = Object.freeze({
  avgRequestsPerSec: 3000,
  peakFactor: 3,
  writeShare: 0.1, // POST /orders, cancels, PUT /customers
  readShadowShare: 0.1, // legacy reads mirrored during a rollout
  facadeCpuMsPerRequest: 0.5, // TLS, parse, route, proxy a ~2 KB answer
  facadeCpuMsPerMirror: 0.3, // second call plus the diff
  coresPerInstance: 4,
  targetUtilisation: 0.6,
  minInstances: 3, // one per availability zone
  requestBytes: 600,
  responseBytes: 1800,
  legacyRows: 5_000_000_000, // ten years of orders and their history rows, at 1x
  legacyRowBytes: 1200,
  newRowBytes: 900,
  backfillRowsPerSec: 20_000, // the pace the legacy DBA allows
  checksumRowsPerSec: 200_000,
  cdcEventsPerSecPerPartition: 1000,
  cdcCatchUpMinutes: 15, // after a 30-minute consumer outage
  cdcOutageMinutes: 30,
  cdcEventBytes: 1500,
  cdcRetentionDays: 7,
  logBytesPerRequest: 400,
});

/**
 * @param {number} [multiplier=1] traffic multiplier (10x, 100x)
 * @param {object} [a]
 */
export function plan(multiplier = 1, a = ASSUMPTIONS) {
  const avg = a.avgRequestsPerSec * multiplier;
  const peak = avg * a.peakFactor;
  const mirrorsPeak = peak * (1 - a.writeShare) * a.readShadowShare;
  const cpuMsPerSec = peak * a.facadeCpuMsPerRequest + mirrorsPeak * a.facadeCpuMsPerMirror;
  const perInstance = a.coresPerInstance * 1000 * a.targetUtilisation;
  const writesPeak = peak * a.writeShare;
  const writesAvg = avg * a.writeShare;
  // Catch up a backlog of `outage` minutes of writes in `catchUp` minutes while new writes keep coming.
  const backlog = writesPeak * a.cdcOutageMinutes * 60;
  const neededRate = writesPeak + backlog / (a.cdcCatchUpMinutes * 60);
  return {
    multiplier,
    requestsPerSecPeak: peak,
    mirrorsPerSecPeak: Math.round(mirrorsPeak),
    facadeInstances: Math.max(a.minInstances, ceil(cpuMsPerSec / perInstance)),
    facadeInstancesWithoutShadow: Math.max(a.minInstances, ceil((peak * a.facadeCpuMsPerRequest) / perInstance)),
    egressMBps: round1((peak * a.responseBytes) / 1e6),
    shadowExtraMBps: round1((mirrorsPeak * (a.requestBytes + a.responseBytes)) / 1e6),
    writesPerSecPeak: writesPeak,
    cdcPartitions: {
      steady: ceil(writesPeak / a.cdcEventsPerSecPerPartition),
      forCatchUp: ceil(neededRate / a.cdcEventsPerSecPerPartition),
    },
    cdcLogGBPerDay: round1((writesAvg * 86_400 * a.cdcEventBytes) / 1e9),
    cdcRetainedTB: round1((writesAvg * 86_400 * a.cdcEventBytes * a.cdcRetentionDays) / 1e12),
    // A shop with 10x the traffic has about 10x the history to move.
    backfill: {
      rows: a.legacyRows * multiplier,
      legacyTB: round1((a.legacyRows * multiplier * a.legacyRowBytes) / 1e12),
      newTB: round1((a.legacyRows * multiplier * a.newRowBytes) / 1e12),
      hoursAtOnePace: round1((a.legacyRows * multiplier) / a.backfillRowsPerSec / 3600),
      checksumHours: round1((a.legacyRows * multiplier) / a.checksumRowsPerSec / 3600),
    },
    ordersPerDay: Math.round(writesAvg * 0.6 * 86_400), // 60% of writes create an order
    newStoreGBPerDay: round1((writesAvg * 0.6 * 86_400 * a.newRowBytes) / 1e9),
    logsGBPerDay: round1((avg * 86_400 * a.logBytesPerRequest) / 1e9),
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityReport() {
  return { assumptions: ASSUMPTIONS, at: [1, 10, 100].map((m) => plan(m)) };
}
