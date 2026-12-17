/**
 * Test helpers: a virtual clock, the four services and a transport with
 * fixed (or per-call) latencies and optional injected faults.
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualScheduler } from '../src/clock.js';
import { RequestContext } from '../src/context.js';
import { makeData } from '../src/data.js';
import { createServices } from '../src/services.js';
import { LocalTransport } from '../src/transport.js';

/** One shared data set (building it takes a few ms). */
export const DATA = makeData();

/**
 * @param {object} [o]
 * @param {Record<string, number>|Function} [o.latency] ms per service, or (service, op, args) => ms
 * @param {Function} [o.fault] (service, op, args) => 'unavailable' | null
 * @param {Record<string, number>} [o.workers]
 * @param {object} [o.services] replace some services
 */
export function world({ latency = { catalog: 10, pricing: 5, reviews: 12, recommendations: 30 }, fault, workers, services } = {}) {
  const timers = new VirtualScheduler(0);
  const all = { ...createServices(makeData()), ...services };
  const lat = typeof latency === 'function' ? latency : (s) => latency[s] ?? 1;
  const transport = new LocalTransport({ services: all, timers, latency: lat, fault, workers, link: { rttMs: 1, bytesPerMs: 125_000 } });
  return { timers, transport, services: all };
}

/** A request context on the given clock. */
export const ctxOf = (timers, budgetMs = 1000, extra = {}) => new RequestContext({ timers, budgetMs, ...extra });
