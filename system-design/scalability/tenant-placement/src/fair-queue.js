/**
 * The queue in front of a server's workers. It decides who is next, and that is the whole difference between a noisy
 * neighbour and a harmless one.
 *
 *   fifo   first come, first served: who sends most, gets most
 *   fair   the customer who has had the least work done lately is next (stride scheduling)
 *
 * On top of either, a cap per customer: at most `maxRunning` workers at once, at most `maxQueued` requests waiting.
 * The class only takes decisions; `start` is called when a job gets a worker. So the real server uses it with
 * promises and the simulation with millions of events.
 * @module fair-queue
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} Job
 * @property {string} tenant
 * @property {number} cost expected work, any unit, the same for all
 */

/** Workers, one waiting line per customer, and the rule for who is next. */
export class FairQueue {
  /**
   * @param {object} o
   * @param {number} o.workers how many jobs run at once
   * @param {(job: Job) => void} o.start called when a job gets a worker
   * @param {'fair'|'fifo'} [o.order]
   * @param {number} [o.maxRunning] per customer
   * @param {number} [o.maxQueued] per customer
   * @param {number} [o.maxWaiting] all customers together
   */
  constructor({ workers, start, order = 'fair', maxRunning = Infinity, maxQueued = Infinity, maxWaiting = Infinity }) {
    Object.assign(this, { workers, start, order, maxRunning, maxQueued, maxWaiting });
    this.running = 0;
    this.waiting = 0;
    this.seq = 0;
    this.clock = 0; // the share of the customer served last; newcomers start here
    this.lines = new Map(); // tenant -> { running, jobs, head, used }
  }

  /**
   * @param {Job} job
   * @returns {'started'|'waiting'|'tenant_full'|'server_full'}
   */
  offer(job) {
    let line = this.lines.get(job.tenant);
    if (!line) this.lines.set(job.tenant, (line = { running: 0, jobs: [], head: 0, used: 0 }));
    const queued = line.jobs.length - line.head;
    // A customer who was idle does not save up a claim for later, or they could starve everybody afterwards.
    if (queued === 0 && line.running === 0) line.used = Math.max(line.used, this.clock);
    if (this.running < this.workers && line.running < this.maxRunning && queued === 0) {
      this.#run(line, job);
      return 'started';
    }
    if (queued >= this.maxQueued) return 'tenant_full';
    if (this.waiting >= this.maxWaiting) return 'server_full';
    line.jobs.push({ job, seq: this.seq++ });
    this.waiting++;
    return 'waiting';
  }

  /** The job has left its worker; the next one starts. @param {Job} job */
  done(job) {
    this.running--;
    this.lines.get(job.tenant).running--;
    this.#next();
    this.#forget(job.tenant);
  }

  /** Takes a waiting job out, for example because its client has given up. @param {Job} job @returns {boolean} */
  remove(job) {
    const line = this.lines.get(job.tenant);
    const i = line ? line.jobs.findIndex((w, n) => n >= line.head && w.job === job) : -1;
    if (i < 0) return false;
    line.jobs.splice(i, 1);
    this.waiting--;
    this.#forget(job.tenant);
    return true;
  }

  #run(line, job) {
    this.running++;
    line.running++;
    this.clock = Math.max(this.clock, line.used);
    line.used += job.cost;
    this.start(job);
  }

  #next() {
    let best = null;
    for (const [tenant, line] of this.lines) {
      if (this.#idle(line)) this.lines.delete(tenant);
      if (line.head === line.jobs.length || line.running >= this.maxRunning) continue;
      if (best === null || this.#before(line, best)) best = line;
    }
    if (best === null) return;
    const { job } = best.jobs[best.head++];
    this.waiting--;
    if (best.head > 64 && best.head * 2 > best.jobs.length) {
      best.jobs.splice(0, best.head);
      best.head = 0;
    }
    this.#run(best, job);
  }

  #before(a, b) {
    const first = a.jobs[a.head].seq - b.jobs[b.head].seq;
    return this.order === 'fifo' ? first < 0 : a.used < b.used || (a.used === b.used && first < 0);
  }

  /** Nothing waits, nothing runs, and the others have caught up: whoever comes back starts at the clock, line or no line. */
  #idle(line) {
    return line.running === 0 && line.head === line.jobs.length && line.used <= this.clock;
  }

  /**
   * Idle customers are forgotten, or a server keeps a line for everybody who ever lived there. Right after a request
   * its customer is ahead of the clock by that request, so most lines are dropped later, in `#next`.
   */
  #forget(tenant) {
    const line = this.lines.get(tenant);
    if (line && this.#idle(line)) this.lines.delete(tenant);
  }
}
