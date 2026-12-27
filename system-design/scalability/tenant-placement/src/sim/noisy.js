/**
 * The noisy neighbour: one shared server, twenty quiet customers, and one who suddenly sends far more than the whole
 * server can do. Five ways to run that server.
 * @module sim/noisy
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualClock } from '../clock.js';
import { QueueServer, Seen, customer } from './queue.js';

/** The scene, for the README. Rates are requests a second; one request is 100 ms of work. */
export const NOISY = Object.freeze({ workers: 8, quiet: 20, quietRate: 2, noisyRate: 5, burstRate: 200, burstFrom: 60, burstTo: 120, seconds: 180 });

/** How the server is run. `own`: the noisy one has another server, of the same size. */
export const PROTECTIONS = Object.freeze({
  'no protection': { order: 'fifo' },
  'cap per customer': { order: 'fifo', maxRunning: 3, maxQueued: 30 },
  'fair queue': { order: 'fair' },
  'fair queue and cap': { order: 'fair', maxRunning: 6, maxQueued: 30 },
  'own server': { order: 'fifo', own: true },
});

/**
 * @param {string} name a key of PROTECTIONS
 * @returns {{name: string, quiet: object, noisy: object, busyPct: number}} only requests that were sent during the burst are counted
 */
export function runNoisy(name, seed = 5) {
  const { own = false, ...queue } = PROTECTIONS[name];
  const s = NOISY;
  const clock = new VirtualClock();
  const shared = new QueueServer({ clock, workers: s.workers, queue });
  const other = own ? new QueueServer({ clock, workers: s.workers, queue }) : shared;
  const seen = { quiet: new Seen(), noisy: new Seen() };
  const [from, to] = [s.burstFrom * 1000, s.burstTo * 1000];
  let busyAt = 0;
  clock.after(from, () => (busyAt = shared.busyMs));
  let busy = 0;
  clock.after(to, () => (busy = shared.busyMs - busyAt));
  const send = (server, id, group) => (ms) => {
    const at = clock.now();
    const counts = at >= from && at < to;
    const taken = server.offer(id, ms, (end) => counts && seen[group].answer(end - at));
    if (!taken && counts) seen[group].refused++;
  };
  const until = s.seconds * 1000;
  for (let i = 0; i < s.quiet; i++) customer({ clock, seed: seed * 1000 + i, rate: () => s.quietRate, send: send(shared, `q${i}`, 'quiet'), until });
  customer({ clock, seed: seed * 1000 + 999, rate: (now) => (now >= from && now < to ? s.burstRate : s.noisyRate), send: send(other, 'noisy', 'noisy'), until });
  clock.runSync();
  return { name, quiet: seen.quiet.row(), noisy: seen.noisy.row(), busyPct: Math.round((100 * busy) / (s.workers * (to - from))) };
}
