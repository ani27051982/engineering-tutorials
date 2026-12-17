/**
 * Back-of-the-envelope capacity for a BFF tier in front of a large shop.
 * Pure arithmetic over stated assumptions; pinned by
 * tests/regression/golden/capacity.json and printed in the README.
 *
 * The per-screen numbers (calls, bytes, CPU) are rounded from the load
 * simulation (make load-test), so the estimate and the measurement agree.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

/** The assumptions (change them and rerun `make golden`). */
export const DEFAULTS = Object.freeze({
  dailyUsers: 20_000_000,
  mobileShare: 0.7,
  screensPerMobileUser: 40,
  screensPerWebUser: 25,
  peakFactor: 3,
  cpuMsPerScreen: { mobile: 4, web: 9 }, // JSON decode + shape + encode, one core
  coresPerInstance: 4,
  targetUtilisation: 0.6,
  minInstancesPerBff: 3, // one per availability zone
  bytesPerScreen: { mobile: 1_700, web: 12_600, generic: 36_000 },
  callsPerScreen: { bffFull: 3.2, bffNaive: 29, direct: 6.7 },
  downstreamCallMs: 15, // mean latency BFF -> service, for Little's law
  socketsPerDownstreamPerInstance: 32,
  logBytesPerScreen: 350,
  cacheEntryBytes: 2_500,
  hotProducts: 200_000, // products read at least once per TTL at peak
});

const r1 = (x) => Math.round(x * 10) / 10;

/**
 * @param {typeof DEFAULTS} [a]
 * @param {number} [multiplier=1] traffic multiplier (10x, 100x)
 * @returns {object}
 */
export function estimate(a = DEFAULTS, multiplier = 1) {
  const users = a.dailyUsers * multiplier;
  const mobileScreens = users * a.mobileShare * a.screensPerMobileUser;
  const webScreens = users * (1 - a.mobileShare) * a.screensPerWebUser;
  const perDay = mobileScreens + webScreens;
  const avg = perDay / 86_400;
  const peak = avg * a.peakFactor;
  const peakMobile = (mobileScreens / 86_400) * a.peakFactor;
  const peakWeb = (webScreens / 86_400) * a.peakFactor;
  const instances = (screensPerSec, cpuMs) => Math.max(a.minInstancesPerBff, Math.ceil((screensPerSec * cpuMs) / (a.coresPerInstance * 1000 * a.targetUtilisation)));
  const mobileInstances = instances(peakMobile, a.cpuMsPerScreen.mobile);
  const webInstances = instances(peakWeb, a.cpuMsPerScreen.web);
  const callsPeak = (k) => Math.round(peak * a.callsPerScreen[k]);
  const egressMBps = (peakMobile * a.bytesPerScreen.mobile + peakWeb * a.bytesPerScreen.web) / 1e6;
  const genericEgressMBps = (peak * a.bytesPerScreen.generic) / 1e6;
  const inFlightCalls = (callsPeak('bffFull') * a.downstreamCallMs) / 1000; // Little's law
  return {
    multiplier,
    dailyUsers: users,
    screensPerDay: Math.round(perDay),
    screensPerSecAvg: Math.round(avg),
    screensPerSecPeak: Math.round(peak),
    peakMobile: Math.round(peakMobile),
    peakWeb: Math.round(peakWeb),
    instances: { mobile: mobileInstances, web: webInstances },
    downstreamCallsPerSecPeak: { bffFull: callsPeak('bffFull'), bffNaive: callsPeak('bffNaive'), direct: callsPeak('direct') },
    egressMBpsPeak: { bff: r1(egressMBps), generic: r1(genericEgressMBps) },
    mobileGBPerDay: { bff: r1((mobileScreens * a.bytesPerScreen.mobile) / 1e9), generic: r1((mobileScreens * a.bytesPerScreen.generic) / 1e9) },
    inFlightDownstreamCalls: Math.round(inFlightCalls),
    socketsAtEachDownstream: (mobileInstances + webInstances) * a.socketsPerDownstreamPerInstance,
    logsGBPerDay: r1((perDay * a.logBytesPerScreen) / 1e9),
    sharedCacheGB: r1((a.hotProducts * Math.min(multiplier, 10) * 3 * a.cacheEntryBytes) / 1e9),
  };
}

/** @returns {object} 1x, 10x and 100x side by side */
export function capacityTable(a = DEFAULTS) {
  return { assumptions: a, at: [1, 10, 100].map((m) => estimate(a, m)) };
}
