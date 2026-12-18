/**
 * The cost model: pay per request and per GB-second against an always-on
 * container fleet.
 *
 * Prices are an illustrative list price in one region (the numbers AWS
 * has published for Lambda on x86 and for Fargate in us-east-1 for a long
 * time). They change, they differ by region, architecture and volume
 * tier, and free tiers are ignored: read the provider's price page before
 * you decide anything. The point of the model is the shape, not the cent:
 *
 * - serverless cost is linear in requests and in billed duration x memory,
 *   and it bills wall-clock time, I/O waiting included;
 * - a container fleet costs the same at 1 request a second as at its
 *   capacity, needs a minimum size for availability and must be sized for
 *   the peak (or autoscale with a lag);
 * - so there is a break-even request rate below which serverless is
 *   cheaper, and above which the fleet is.
 * @module cost
 *
 * @author Animesh Kumar Dubey
 */

import { cpuFactor } from './platform.js';

/** Illustrative prices in US dollars (see the module comment). */
export const PRICES = Object.freeze({
  requestPerMillion: 0.2, // per invocation
  gbSecond: 0.0000166667, // on-demand duration
  provisionedGbSecond: 0.0000041667, // provisioned concurrency, for every second it is configured
  provisionedDurationGbSecond: 0.0000097222, // duration of invocations that ran on provisioned instances
  gatewayPerMillion: 1.0, // an HTTP API front door, per request
  transitionsPerThousand: 0.025, // a standard workflow, per state transition
  containerVcpuHour: 0.04048,
  containerGbHour: 0.004445,
  loadBalancerMonthly: 16.43, // the fixed hourly part of a load balancer, for 730 hours
});

/** Seconds in the 730-hour month that cloud price pages use. */
export const MONTH_SECONDS = 730 * 3600;

const r2 = (x) => Math.round(x * 100) / 100;
const r4 = (x) => Math.round(x * 10_000) / 10_000;
const r6 = (x) => Math.round(x * 1e6) / 1e6;

/** GB-seconds of one invocation. */
export const gbSeconds = (billedMs, memoryMb) => (billedMs / 1000) * (memoryMb / 1024);

/**
 * The cost of measured usage (a simulation run, one function's stats).
 * @param {{invocations: number, gbSeconds: number, provisionedGbSeconds?: number, provisionedDurationGbSeconds?: number, gatewayRequests?: number}} u
 * @param {typeof PRICES} [p]
 */
export function usageCost(u, p = PRICES) {
  const requests = (u.invocations / 1e6) * p.requestPerMillion;
  const duration = u.gbSeconds * p.gbSecond;
  const provisioned = (u.provisionedGbSeconds ?? 0) * p.provisionedGbSecond + (u.provisionedDurationGbSeconds ?? 0) * p.provisionedDurationGbSecond;
  const gateway = ((u.gatewayRequests ?? 0) / 1e6) * p.gatewayPerMillion;
  return { requests: r6(requests), duration: r6(duration), provisioned: r6(provisioned), gateway: r6(gateway), total: r6(requests + duration + provisioned + gateway) };
}

/**
 * The per-request profile of a function: billed time per invocation
 * (handler plus the share of billed init time from cold starts).
 * @param {{cpuMs: number, ioMs: number, memoryMb: number, coldStartRate?: number, initMs?: number}} f
 */
export function billedMsPerRequest({ cpuMs, ioMs, memoryMb, coldStartRate = 0, initMs = 0 }) {
  return Math.ceil(cpuMs * cpuFactor(memoryMb) + ioMs) + coldStartRate * Math.ceil(initMs);
}

/**
 * Serverless cost for a month at an average request rate.
 * @param {number} rps average requests per second
 * @param {object} f the function profile (see billedMsPerRequest), plus `gateway` (bool)
 */
export function serverlessMonthly(rps, f, p = PRICES) {
  const requests = rps * MONTH_SECONDS;
  const perRequest = (p.requestPerMillion + (f.gateway ? p.gatewayPerMillion : 0)) / 1e6 + gbSeconds(billedMsPerRequest(f), f.memoryMb) * p.gbSecond;
  return requests * perRequest;
}

/**
 * Containers needed for a rate: the peak (average x peakFactor) at a target
 * CPU utilisation, never fewer than `minContainers` (spread over zones).
 * Each container serves `vcpu * 1000 / cpuMs` requests a second at 100% CPU:
 * an event-loop server overlaps the I/O waits that a function is billed for.
 * @param {number} rps
 * @param {{cpuMs: number, vcpu?: number, memoryGb?: number, targetUtil?: number, peakFactor?: number, minContainers?: number}} c
 */
export function containersFor(rps, { cpuMs, vcpu = 1, targetUtil = 0.6, peakFactor = 3, minContainers = 2 }) {
  const perContainer = (vcpu * 1000 * targetUtil) / cpuMs;
  return Math.max(minContainers, Math.ceil((rps * peakFactor) / perContainer));
}

/** Monthly cost of a fleet for an average rate. */
export function fleetMonthly(rps, c, p = PRICES) {
  const n = containersFor(rps, c);
  const hourly = (c.vcpu ?? 1) * p.containerVcpuHour + (c.memoryGb ?? 2) * p.containerGbHour;
  return n * hourly * 730 + (c.loadBalancer === false ? 0 : p.loadBalancerMonthly);
}

/**
 * The average request rate above which the fleet is cheaper. The fleet's
 * cost is a staircase (one step per container), serverless is a line
 * through zero, so the first crossing is found step by step.
 * @returns {number|null} requests per second (null if serverless never costs more)
 */
export function breakEvenRps(f, c, p = PRICES) {
  const k = serverlessMonthly(1, f, p); // dollars a month per request a second
  const perContainer = ((c.vcpu ?? 1) * 1000 * (c.targetUtil ?? 0.6)) / c.cpuMs / (c.peakFactor ?? 3);
  const perContainerMonthly = ((c.vcpu ?? 1) * p.containerVcpuHour + (c.memoryGb ?? 2) * p.containerGbHour) * 730;
  const minN = c.minContainers ?? 2;
  for (let n = minN; n < 1_000_000; n++) {
    const lo = n === minN ? 0 : (n - 1) * perContainer;
    const hi = n * perContainer;
    const fleet = fleetMonthly(hi, c, p);
    const cross = fleet / k;
    if (cross <= hi) return r2(Math.max(lo, cross));
    // Past the minimum fleet, each container's worth of traffic adds k * perContainer to serverless:
    // if that is less than a container costs, the line never catches the staircase.
    if (k * perContainer <= perContainerMonthly) return null;
  }
  return null;
}

/**
 * A table of monthly costs at several average rates.
 * @param {number[]} rates
 */
export function costTable(rates, f, c, p = PRICES) {
  return rates.map((rps) => {
    const s = serverlessMonthly(rps, f, p);
    const fl = fleetMonthly(rps, c, p);
    return { rps, requestsPerMonthM: r2((rps * MONTH_SECONDS) / 1e6), serverless: r2(s), containers: containersFor(rps, c), fleet: r2(fl), cheaper: s <= fl ? 'serverless' : 'fleet' };
  });
}

/**
 * Memory tuning: the same work at several memory sizes. Below one full
 * vCPU the CPU part slows down in proportion; above it a single-threaded
 * handler gets no faster, so the extra memory is pure cost.
 * @param {{cpuMs: number, ioMs: number}} work
 * @param {number[]} sizes MB
 */
export function memoryTuning({ cpuMs, ioMs }, sizes = [128, 256, 512, 1024, 1769, 3008], p = PRICES) {
  return sizes.map((memoryMb) => {
    const durationMs = r2(cpuMs * cpuFactor(memoryMb) + ioMs);
    const billedMs = Math.ceil(durationMs);
    const gbs = gbSeconds(billedMs, memoryMb);
    return { memoryMb, durationMs, billedMs, gbSecondsPerMillion: r2(gbs * 1e6), costPerMillion: r4(p.requestPerMillion + gbs * 1e6 * p.gbSecond) };
  });
}

/** Provisioned concurrency for a month: kept warm all month, plus the duration it serves. */
export function provisionedMonthly(units, memoryMb, servedGbSeconds = 0, p = PRICES) {
  return units * (memoryMb / 1024) * MONTH_SECONDS * p.provisionedGbSecond + servedGbSeconds * p.provisionedDurationGbSecond;
}
