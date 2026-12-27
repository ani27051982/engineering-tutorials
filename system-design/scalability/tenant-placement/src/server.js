/**
 * One server of the product, with the database of its place. It hosts one customer or many. A request passes three
 * doors: the signature (only the router may ask), the queue (fair between customers, with a cap for each), and the
 * commit, which looks up in the same moment whether the customer lives here.
 * @module server
 *
 * @author Animesh Kumar Dubey
 */

import { Broken, Refused } from './errors.js';
import { FairQueue } from './fair-queue.js';
import { execute, parse } from './invoicing.js';
import { checkCall, checkCommand } from './keys.js';

/** Work of one request in ms of CPU. A report over all rows costs more than one row. */
export const WORK_MS = Object.freeze({ create: 2, move: 3, cancel: 2, read: 1, list: 4, totals: 4, largest: 4 });

/** GB of disk per invoice, with its PDF. Used for the meter only. */
const ROW_GB = 0.0002;

/** A process with workers, a queue, and a database that survives it. */
export class AppServer {
  /**
   * @param {object} o
   * @param {string} o.id
   * @param {import('./database.js').Database} o.db
   * @param {{hop: string, control: string}} o.keys
   * @param {object} o.timers
   * @param {import('./usage.js').UsageMeter} o.meter
   * @param {number} [o.workers]
   * @param {object} [o.queue] options of FairQueue: `order`, `maxRunning`, `maxQueued`, `maxWaiting`
   * @param {Record<string, number>} [o.workMs]
   */
  constructor({ id, db, keys, timers, meter, workers = 8, queue = {}, workMs = WORK_MS }) {
    Object.assign(this, { id, db, keys, timers, meter, workers, workMs });
    this.queueOptions = { maxRunning: Math.max(1, Math.ceil(workers * 0.75)), maxQueued: 40, maxWaiting: 400, ...queue };
    this.up = true;
    this.life = 0; // counts the starts: whoever began in an earlier life must not write any more
    this.#newQueue();
  }

  #newQueue() {
    this.waiting = new Set();
    this.queue = new FairQueue({ workers: this.workers, start: (job) => job.start(), ...this.queueOptions });
    this.refusals = this.refusals ?? { tenant_busy: 0, server_busy: 0 };
  }

  /** Waits for a worker. A customer over the cap is refused at once: a refusal is quicker than a place at the end of a long line. */
  #worker(tenant, unit, cost) {
    return new Promise((resolve, reject) => {
      const job = { tenant, cost, reject };
      job.start = () => {
        this.waiting.delete(job);
        resolve(job);
      };
      const outcome = this.queue.offer(job);
      if (outcome === 'waiting') this.waiting.add(job);
      if (outcome === 'tenant_full') {
        this.refusals.tenant_busy++;
        this.meter.refused(unit, this.timers.now());
        reject(new Refused(429, 'tenant_busy', 'too many requests of yours are waiting', { retryAfter: 1 }));
      }
      if (outcome === 'server_full') {
        this.refusals.server_busy++;
        this.meter.refused(unit, this.timers.now());
        reject(new Refused(503, 'server_busy', 'this server is overloaded', { retryAfter: 1 }));
      }
    });
  }

  /**
   * Serves one signed call. Throws `Refused` (nothing was done) or `Broken` (the process died under it).
   * @param {object} call @returns {Promise<{status: number, body: object}>}
   */
  async handle(call) {
    checkCall(this.keys.hop, call, { server: this.id, now: this.timers.now() });
    const op = parse(call);
    const cpuMs = this.workMs[op.name];
    const { life, queue } = this;
    const job = await this.#worker(call.tenant, call.unit, cpuMs);
    try {
      // It has waited too long. Nobody waits for the answer any more, so the worker is free for somebody who does.
      if (this.timers.now() >= call.deadline) {
        this.meter.refused(call.unit, this.timers.now());
        throw new Refused(504, 'too_late', 'the time was up before the work began');
      }
      await this.timers.sleep(cpuMs);
      if (life !== this.life) throw new Broken(this.id, 'the server died');
      const now = this.timers.now();
      this.meter.request(call.unit, { cpuMs, branch: op.branch }, now);
      // Too late to commit: the client may already be sending it again.
      if (now > call.deadline) throw new Refused(504, 'too_late', 'the time was up before the work was done');
      return this.db.transaction(call, (session) => execute(session, op, { tenant: call.tenant, now, key: call.idempotencyKey }));
    } finally {
      queue.done(job); // the queue of its own life: after a crash there is a new one
    }
  }

  /** A step of a move, sent by the mover. @param {object} command */
  control(command) {
    checkCommand(this.keys.control, command, { server: this.id, now: this.timers.now() });
    return STEPS[command.name](this.db, command.args);
  }

  /** The levels of a unit that this server can measure, for the meter. A real one also knows memory and connections. */
  levels(unit) {
    return { disk: this.db.invoices.get(unit).size * ROW_GB };
  }

  /** The process dies: everything in memory is gone, waiting clients get no answer, the database stays. */
  crash() {
    this.up = false;
    this.life++;
    const { waiting } = this;
    this.#newQueue();
    for (const job of waiting) job.reject(new Broken(this.id, 'the server died'));
  }

  /** The process is started again on the same database. */
  restart() {
    this.up = true;
  }
}

/** What the mover may ask for. A fixed list: a name from the network never becomes a method. */
const STEPS = Object.freeze({
  stage: (db, a) => db.stage(a),
  follow: (db, a) => db.follow(a),
  page: (db, a) => db.page(a),
  changes: (db, a) => db.changes(a),
  import: (db, a) => db.import(a),
  fence: (db, a) => db.fence(a),
  digest: (db, a) => db.digest(a),
  open: (db, a) => db.open(a),
  leave: (db, a) => db.leave(a),
  leftovers: (db) => db.leftovers(),
});
