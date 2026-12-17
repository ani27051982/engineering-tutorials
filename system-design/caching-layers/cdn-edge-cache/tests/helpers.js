/**
 * Test helpers: one cache node (or a chain of two) in front of an origin,
 * all on a virtual clock, plus a scripted upstream for exact control.
 *
 * @author Animesh Kumar Dubey
 */

import { link } from '../src/cdn.js';
import { VirtualScheduler } from '../src/clock.js';
import { EdgeCache } from '../src/edge.js';
import { Origin } from '../src/origin.js';

export const HOST = 'news.example';

/** A GET request object. */
export const get = (url, headers = {}) => ({ method: 'GET', host: HOST, url, headers: { 'accept-encoding': 'gzip', ...headers } });

/**
 * An edge node in front of the real Origin.
 * @param {object} [o] EdgeCache options plus `rttMs`, `origin` options
 */
export function edgeWorld({ rttMs = 10, origin: originOptions = {}, ...edge } = {}) {
  const timers = new VirtualScheduler();
  const origin = new Origin({ timers, materialise: false, authToken: 'secret', ...originOptions });
  let upstreamCalls = 0;
  const up = link(timers, (r) => {
    upstreamCalls++;
    return origin.handle(r);
  }, rttMs);
  const node = new EdgeCache({ name: 'edge-1', timers, upstream: up, upstreamHeaders: { 'x-cdn-auth': 'secret' }, ...edge });
  return {
    timers, origin, node,
    get upstreamCalls() {
      return upstreamCalls;
    },
    /** Runs the clock to `ms`, then sends one request and settles. */
    async at(ms, req) {
      if (ms > timers.now()) await timers.run(ms);
      return timers.settle(() => node.handle(req));
    },
  };
}

/**
 * An upstream that answers from a script: `respond(req, n)` returns a
 * response (or throws); each call takes `ms` on the clock.
 */
export function scripted(timers, respond, ms = 10) {
  const calls = [];
  const fn = async (req) => {
    calls.push(req);
    await timers.sleep(ms);
    return respond(req, calls.length);
  };
  fn.calls = calls;
  return fn;
}

/** A plain 200 answer with a body of `text`. */
export const ok = (text, headers = {}) => ({ status: 200, headers: { 'content-type': 'text/plain', ...headers }, body: Buffer.from(text) });
