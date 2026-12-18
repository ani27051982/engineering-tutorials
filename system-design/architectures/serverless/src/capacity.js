/**
 * Back-of-the-envelope capacity plan for the shop on a serverless
 * platform, at 1x, 10x and 100x. Every number is derived from the
 * assumptions below (several measured in the simulation), so the README,
 * the golden file and the diagram agree.
 * @module capacity
 *
 * @author Animesh Kumar Dubey
 */

import { containersFor, fleetMonthly, MONTH_SECONDS, PRICES } from './cost.js';

/** The assumptions (1x). */
export const ASSUMPTIONS = Object.freeze({
  apiRequestsPerDay: 100_000_000, // product reads and order writes through the gateway
  peakFactor: 4, // evening peak over the daily average
  spikeConcurrencyFactor: 4.5, // a step spike needs this much more concurrency than steady state (measured: 820 / 180)
  apiBilledMs: 50, // handler, billed (simulation p50 46 ms)
  apiMemoryMb: 512,
  coldStartRate: 0.005, // share of API requests that are cold (simulation: 0.85% with two spikes in 12 minutes)
  initMs: 260,
  apiCpuMs: 9, // at one vCPU: what a container would spend per request
  chargesPerDay: 2_000_000, // queued payments
  chargeBilledMs: 300, // the card network dominates
  chargeMemoryMb: 256,
  dbShareOfApi: 0.7, // share of API invocations that hold a database connection for their whole duration
  directPoolSize: 10,
  reportLineBytes: 380, // one REPORT line per invocation
  appLogLinesPerInvocation: 2,
  appLogLineBytes: 220,
  accountDefaultLimit: 1000, // a common default regional quota (it varies; raise it before you need it)
});

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;

/**
 * @param {number} multiplier 1, 10 or 100
 * @param {typeof ASSUMPTIONS} [a]
 */
export function planAt(multiplier, a = ASSUMPTIONS) {
  const apiPerDay = a.apiRequestsPerDay * multiplier;
  const avgRps = apiPerDay / 86_400;
  const peakRps = avgRps * a.peakFactor;
  const perRequestMs = a.apiBilledMs + a.coldStartRate * a.initMs;
  // Little's law: concurrency = arrival rate x time in the system.
  const steadyConcurrency = Math.ceil(peakRps * (perRequestMs / 1000));
  const spikeConcurrency = Math.ceil(steadyConcurrency * a.spikeConcurrencyFactor);
  const chargesPerSec = (a.chargesPerDay * multiplier) / 86_400;
  const chargeConcurrency = Math.ceil(chargesPerSec * a.peakFactor * (a.chargeBilledMs / 1000));
  const accountLimitNeeded = Math.ceil((spikeConcurrency + chargeConcurrency) * 1.25);
  const dbConcurrency = Math.ceil(steadyConcurrency * a.dbShareOfApi);
  const invocationsPerDay = apiPerDay + a.chargesPerDay * multiplier;
  const logGBPerDay = (invocationsPerDay * (a.reportLineBytes + a.appLogLinesPerInvocation * a.appLogLineBytes)) / 1e9;
  // Monthly cost (illustrative prices, see cost.js).
  const apiPerMonth = avgRps * MONTH_SECONDS;
  const apiGbs = apiPerMonth * ((a.apiBilledMs + a.coldStartRate * a.initMs) / 1000) * (a.apiMemoryMb / 1024);
  const chargesPerMonth = chargesPerSec * MONTH_SECONDS;
  const chargeGbs = chargesPerMonth * (a.chargeBilledMs / 1000) * (a.chargeMemoryMb / 1024);
  const compute = (apiGbs + chargeGbs) * PRICES.gbSecond + ((apiPerMonth + chargesPerMonth) / 1e6) * PRICES.requestPerMillion;
  const gateway = (apiPerMonth / 1e6) * PRICES.gatewayPerMillion;
  const fleetProfile = { cpuMs: a.apiCpuMs, vcpu: 1, memoryGb: 2, targetUtil: 0.6, peakFactor: a.peakFactor, minContainers: 2 };
  return {
    multiplier, apiPerDay, avgRps: r1(avgRps), peakRps: r1(peakRps), steadyConcurrency, spikeConcurrency, chargeConcurrency,
    accountLimitNeeded, overDefaultLimit: accountLimitNeeded > a.accountDefaultLimit,
    dbConnectionsViaProxy: dbConcurrency, dbConnectionsDirect: Math.ceil(spikeConcurrency * a.dbShareOfApi) * a.directPoolSize,
    coldStartsPerDay: Math.round(apiPerDay * a.coldStartRate), logGBPerDay: r1(logGBPerDay),
    monthly: { compute: Math.round(compute), gateway: Math.round(gateway), total: Math.round(compute + gateway) },
    fleet: { containers: containersFor(avgRps, fleetProfile), monthly: Math.round(fleetMonthly(avgRps, fleetProfile)) },
    gbSecondsPerMonthM: r2((apiGbs + chargeGbs) / 1e6),
  };
}

/** The plan at 1x, 10x and 100x. */
export function capacityPlan() {
  return { assumptions: { ...ASSUMPTIONS }, at: [1, 10, 100].map((m) => planAt(m)) };
}
