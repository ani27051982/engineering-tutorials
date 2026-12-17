/**
 * Back-of-the-envelope capacity plan for a CDN in front of a news and
 * media site, at 1x, 10x and 100x. Pure arithmetic from stated
 * assumptions, so the numbers in the README are reproducible and checked
 * by the golden test (capacity.json).
 *
 * Hit ratios: the 30 s load test starts with empty caches, so its ratios
 * (edge 65.7%, shield 44.1%) are a cold-start floor. A warm CDN for this
 * kind of site is planned at 90% at the edge and 60% at the shield. The
 * origin must still survive the cold case (after a purge-all, a new PoP or
 * a deploy that changes every URL), so it is sized for both.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

export const ASSUMPTIONS = Object.freeze({
  dailyUsers: 50e6,
  requestsPerUserPerDay: 150,
  peakFactor: 3,
  avgResponseBytes: 48_000, // load test: 2.16 GB for 45,181 requests
  warm: { edgeHit: 0.9, shieldHit: 0.6 },
  cold: { edgeHit: 0.657, shieldHit: 0.441 }, // load test, shield + collapsing
  edgeServerReqPerSec: 25_000, // TLS termination and cache lookups per server at target load
  edgeServerBytesPerSec: 3e9, // 40 Gbit/s NIC at 60%
  minServersPerPop: 4,
  pops: { 1: 12, 10: 40, 100: 120 },
  originReqPerSecPerServer: 400, // rendering an article page
  logBytesPerRequest: 400,
  edgeServerCacheTB: 4, // NVMe per edge server
  editsPerDay: 20_000, // purges by tag (newsroom edits)
});

const round = (x, d = 0) => Math.round(x * 10 ** d) / 10 ** d;

/** One scale. */
export function planAt(multiplier, a = ASSUMPTIONS) {
  const reqPerDay = a.dailyUsers * multiplier * a.requestsPerUserPerDay;
  const avg = reqPerDay / 86_400;
  const peak = avg * a.peakFactor;
  const egress = peak * a.avgResponseBytes;
  const pops = a.pops[multiplier] ?? Math.ceil(12 * multiplier ** 0.5);
  const byReq = Math.ceil(peak / a.edgeServerReqPerSec);
  const byBytes = Math.ceil(egress / a.edgeServerBytesPerSec);
  // Traffic is not spread evenly: the busiest PoP takes about 3 times its share.
  const perPop = Math.max(a.minServersPerPop, Math.ceil((3 * Math.max(byReq, byBytes)) / pops));
  const origin = (h) => peak * (1 - h.edgeHit) * (1 - h.shieldHit);
  const warm = origin(a.warm);
  const cold = origin(a.cold);
  return {
    multiplier,
    requestsPerDay: reqPerDay,
    avgReqPerSec: Math.round(avg),
    peakReqPerSec: Math.round(peak),
    peakEgressGbps: round((egress * 8) / 1e9, 1),
    edgeServersNeeded: { byRequests: byReq, byBandwidth: byBytes },
    pops,
    serversPerPop: perPop,
    edgeServers: perPop * pops,
    edgeCacheTB: perPop * pops * a.edgeServerCacheTB,
    shieldRequestsPerSec: Math.round(peak * (1 - a.warm.edgeHit)),
    originReqPerSec: { warm: Math.round(warm), cold: Math.round(cold) },
    originServers: { warm: Math.ceil(warm / a.originReqPerSecPerServer), cold: Math.ceil(cold / a.originReqPerSecPerServer) },
    originEgressGbps: { warm: round((warm * a.avgResponseBytes * 8) / 1e9, 2), cold: round((cold * a.avgResponseBytes * 8) / 1e9, 2) },
    bytesSavedPctWarm: round(100 * (1 - (1 - a.warm.edgeHit) * (1 - a.warm.shieldHit)), 1),
    logsTBPerDay: round((reqPerDay * a.logBytesPerRequest) / 1e12, 1),
    purgeMessagesPerSec: round(((a.editsPerDay * multiplier) / 86_400) * (pops + 3), 1),
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityPlan(a = ASSUMPTIONS) {
  return { assumptions: a, at: [1, 10, 100].map((m) => planAt(m, a)) };
}
