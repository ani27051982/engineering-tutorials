/**
 * Queues of requests on a virtual clock, with callbacks only, so that millions of events take seconds. The queue
 * (`FairQueue`), the limit (`Limiter`) and the clock are the ones of the real service. The work itself is not done:
 * a request is an amount of time on a worker.
 * @module sim/queue
 *
 * @author Animesh Kumar Dubey
 */

import { Random } from '../clock.js';
import { FairQueue } from '../fair-queue.js';
import { percentile } from '../sizer.js';
import { WORK } from './tenants.js';

/** A server in the simulation: workers and a queue. */
export class QueueServer {
  /** @param {{clock: import('../clock.js').VirtualClock, workers: number, queue?: object}} o `queue`: options of FairQueue */
  constructor({ clock, workers, queue = {} }) {
    this.clock = clock;
    this.busyMs = 0;
    this.queue = new FairQueue({
      workers, ...queue,
      start: (job) => {
        clock.after(job.ms, () => {
          this.busyMs += job.ms;
          this.queue.done(job);
          job.end(clock.now());
        });
      },
    });
  }

  /** @param {string} tenant @param {number} ms of work @param {(at: number) => void} end @returns {boolean} false if it was refused */
  offer(tenant, ms, end) {
    // The queue does not know how long a request will take. It counts every one with the mean.
    const outcome = this.queue.offer({ tenant, cost: WORK, ms, end });
    return outcome === 'started' || outcome === 'waiting';
  }
}

/** What a group of customers has seen: latencies and refusals. */
export class Seen {
  /** @param {number} [giveUpMs] an answer after this time is a failure: nobody waits for it any more */
  constructor(giveUpMs = Infinity) {
    this.giveUpMs = giveUpMs;
    this.ms = [];
    this.refused = 0;
    this.late = 0;
  }

  /** @param {number} ms */
  answer(ms) {
    if (ms > this.giveUpMs) this.late++;
    this.ms.push(Math.min(ms, this.giveUpMs));
  }

  /** @param {number} p @returns {number} ms, rounded */
  at(p) {
    return Math.round(percentile(this.ms, p));
  }

  /** The row that goes into tables. */
  row() {
    const sent = this.ms.length + this.refused;
    const pct = (n) => Math.round((1000 * n) / Math.max(1, sent)) / 10;
    return { sent, refused: this.refused, refusedPct: pct(this.refused), failedPct: pct(this.refused + this.late), p50: this.at(0.5), p95: this.at(0.95), p99: this.at(0.99) };
  }
}

/** Work of one request: never zero, often short, sometimes several times the mean. */
export const workOf = (random) => (WORK / 2) * (random.exponential(1) + random.exponential(1));

/**
 * One customer who sends requests at random moments.
 * @param {object} o
 * @param {import('../clock.js').VirtualClock} o.clock
 * @param {number} o.seed
 * @param {(now: number) => number} o.rate requests a second at a moment
 * @param {(ms: number) => void} o.send one request with its work
 * @param {number} o.until
 */
export function customer({ clock, seed, rate, send, until }) {
  const random = new Random(seed);
  const next = () => {
    const r = rate(clock.now());
    // Without memory, so that a rate which changes needs no correction. A quiet customer looks again after a second.
    const wait = r > 0 ? random.exponential(1000 / r) : Infinity;
    clock.after(Math.min(wait, 1000), () => {
      if (clock.now() >= until) return;
      if (wait <= 1000) send(workOf(random));
      next();
    });
  };
  next();
}
