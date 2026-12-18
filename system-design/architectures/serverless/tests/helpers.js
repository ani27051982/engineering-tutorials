/**
 * Test helpers: a platform on a virtual clock, a small function definition,
 * and a way to collect invocation reports.
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32, SimClock } from '../src/clock.js';
import { createLogger, LogStore } from '../src/log.js';
import { Platform } from '../src/platform.js';

/**
 * A platform on a virtual clock.
 * @param {object} [o] Platform options plus `logs` (log into a LogStore)
 */
export function simPlatform({ logs = false, seed = 1, ...o } = {}) {
  const clock = new SimClock();
  const store = new LogStore({ max: 100_000 });
  const platform = new Platform({ clock, rand: mulberry32(seed), ...(logs ? { logger: createLogger({ sink: store.sink, clock }) } : {}), ...o });
  const reports = [];
  /** Invokes now (or at `atMs`) and records the report. */
  const invoke = (name, event = {}, opts = {}, atMs = null) => {
    const go = () => platform.invoke(name, event, opts, (r) => reports.push(r));
    if (atMs === null) go();
    else clock.after(atMs - clock.now(), go);
  };
  return { clock, platform, store, reports, invoke, run: (ms = 60_000) => clock.run(clock.now() + ms) };
}

/**
 * A function with fixed costs: init `initMs`, then `cpuMs` of CPU at a
 * full vCPU (1,769 MB) plus `ioMs` of waiting.
 */
export const fixedFn = (name, o = {}) => ({
  name, memoryMb: 1769, timeoutMs: 3000, initMs: () => o.initMs ?? 200, model: () => ({ cpuMs: o.cpuMs ?? 10, ioMs: o.ioMs ?? 40, memMb: o.memMb ?? 20 }),
  handler: o.handler ?? ((e) => ({ statusCode: 200, body: { echo: e } })), ...o.def,
});
