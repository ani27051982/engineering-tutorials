/**
 * Back-of-the-envelope capacity plan for the stateless shop at 1x, 10x and
 * 100x. Inputs are the assumptions below (the CPU per request is the one the
 * load test is given) plus two numbers measured on the lesson code: the
 * store hops per request in the load test, and the token overhead from
 * tokens.js.
 * @module capacity
 *
 * Author: Animesh Kumar Dubey
 */

import { Keyring, tokenSize } from './tokens.js';

export const ASSUMPTIONS = Object.freeze({
  dailyActiveUsers: 20_000_000,
  requestsPerUserPerDay: 40,
  peakFactor: 4,
  cpuMsPerRequest: 2.5, // what the simulation assumes too: 1.5 ms + exp(1 ms)
  targetCpu: 0.6,
  zones: 3, // survive losing one zone: run 3/2 of the peak need
  storeHopsPerRequest: 2.98, // load test, session store
  opsPerShardPlanned: 40_000, // a single-threaded Redis-like primary does about 100k simple ops/s; plan at 40%
  peakConcurrentShare: 0.1, // share of daily users with a live session at the peak
  sessionBytes: 200, // key + value + overhead
  cartShare: 0.3,
  cartTtlDays: 7,
  cartBytes: 400,
  replicas: 1,
  writeShare: 0.25, // requests that change a cart (each one publishes a cart event)
  connectionsPerActiveUser: 1.5,
  logoutsPerUserPerDay: 0.2,
  tokenLifetimeSec: 900,
  denyEntryBytes: 60,
  uploadShare: 0.02,
  uploadKB: 300,
  bootSec: 5,
  preStopSec: 5,
  deploySurge: 0.1, // replace 10% of the fleet at a time
});

const ceil = Math.ceil;
const r1 = (x) => Math.round(x * 10) / 10;

/**
 * @param {number} multiplier
 * @param {typeof ASSUMPTIONS} [a]
 */
export function planAt(multiplier, a = ASSUMPTIONS) {
  const dau = a.dailyActiveUsers * multiplier;
  const avgRps = (dau * a.requestsPerUserPerDay) / 86_400;
  const peakRps = avgRps * a.peakFactor;
  const perInstance = (1000 / a.cpuMsPerRequest) * a.targetCpu;
  const instances = ceil(peakRps / perInstance);
  const instancesZoneSafe = ceil((instances * a.zones) / (a.zones - 1));
  const storeOps = peakRps * a.storeHopsPerRequest;
  const shards = Math.max(2, ceil(storeOps / a.opsPerShardPlanned));
  const sessionsGB = (dau * a.peakConcurrentShare * a.sessionBytes) / 1e9;
  const cartsGB = (dau * a.cartShare * a.cartTtlDays * a.cartBytes) / 1e9;
  const storeGB = (sessionsGB + cartsGB) * (1 + a.replicas);
  const overhead = tokenSize(new Keyring({ seed: 'capacity' })).overhead;
  const tokenMBps = (peakRps * overhead) / 1e6;
  const cartEventsPerSec = peakRps * a.writeShare;
  const broadcastDeliveries = cartEventsPerSec * instancesZoneSafe;
  const targetedDeliveries = cartEventsPerSec * Math.min(instancesZoneSafe, ceil(a.connectionsPerActiveUser)); // whole instances: 1.5 connections count as 2
  const denyEntries = ((dau * a.logoutsPerUserPerDay) / 86_400) * a.peakFactor * a.tokenLifetimeSec;
  const uploadsGBPerDay = (dau * a.uploadShare * a.uploadKB) / 1e6;
  const batch = Math.max(1, ceil(instancesZoneSafe * a.deploySurge));
  const deployMin = (ceil(instancesZoneSafe / batch) * (a.bootSec + a.preStopSec + 1)) / 60;
  return {
    multiplier,
    avgRps: Math.round(avgRps),
    peakRps: Math.round(peakRps),
    instances,
    instancesZoneSafe,
    storeOpsPerSec: Math.round(storeOps),
    shards,
    storeGB: r1(storeGB),
    sessionsGB: r1(sessionsGB),
    cartsGB: r1(cartsGB),
    tokenOverheadBytes: overhead,
    tokenMBps: r1(tokenMBps),
    cartEventsPerSec: Math.round(cartEventsPerSec),
    broadcastDeliveriesPerSec: Math.round(broadcastDeliveries),
    targetedDeliveriesPerSec: Math.round(targetedDeliveries),
    denyListEntries: Math.round(denyEntries),
    denyListMB: r1((denyEntries * a.denyEntryBytes) / 1e6),
    uploadsGBPerDay: Math.round(uploadsGBPerDay),
    uploadsTBPerYear: r1((uploadsGBPerDay * 365) / 1000),
    deployBatch: batch,
    rollingDeployMin: r1(deployMin),
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityPlan(a = ASSUMPTIONS) {
  return { assumptions: a, at: [1, 10, 100].map((m) => planAt(m, a)) };
}
