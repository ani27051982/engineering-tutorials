/**
 * A downstream relational database with a hard connection limit, and the
 * two ways a function fleet can reach it:
 *
 * - `DirectPools`: every function instance opens its own pool of
 *   `poolSize` connections in its init phase and keeps them while it is
 *   warm, idle included. That is the habit of a long-running server, and
 *   it is what breaks when a spike creates hundreds of instances: 1,000
 *   instances x 10 connections is 10,000 connections against a database
 *   that accepts a few hundred. The surplus inits fail with "too many
 *   clients" (the PostgreSQL wording) and idle instances keep holding
 *   connections nobody uses.
 * - `ConnectionProxy`: instances talk to a proxy (the role RDS Proxy or
 *   PgBouncer play) that holds at most `maxConnections` real connections
 *   and lends one for the duration of an invocation. When all are lent,
 *   borrowers wait in a FIFO queue up to `borrowTimeoutMs`. The database
 *   never sees more than the cap; overload turns into waiting (latency),
 *   not errors.
 *
 * Both implement the interface the platform calls:
 *   onInit(instance) -> { extraMs, error }   at cold start
 *   acquire(instance, cb(err, release, waitMs)) -> cancel()   before the handler
 *   onDestroy(instance)                       when the instance dies
 * @module db
 *
 * @author Animesh Kumar Dubey
 */

/** The database refused a new connection. */
export class TooManyConnections extends Error {
  constructor() {
    super('FATAL: sorry, too many clients already');
    this.name = 'TooManyConnections';
  }
}

/** The proxy could not lend a connection before the borrow timeout. */
export class BorrowTimeout extends Error {
  constructor(ms) {
    super(`no database connection within ${ms} ms`);
    this.name = 'BorrowTimeout';
  }
}

/** The database: counts open connections against a hard limit. */
export class Database {
  /** @param {{maxConnections?: number, connectMs?: number}} [o] */
  constructor({ maxConnections = 100, connectMs = 25 } = {}) {
    this.maxConnections = maxConnections;
    this.connectMs = connectMs;
    this.inUse = 0;
    this.stats = { opened: 0, closed: 0, refused: 0, peak: 0 };
    this.nextId = 1;
  }

  /** @returns {{id: number}} a connection @throws {TooManyConnections} */
  open() {
    if (this.inUse >= this.maxConnections) {
      this.stats.refused++;
      throw new TooManyConnections();
    }
    this.inUse++;
    this.stats.opened++;
    if (this.inUse > this.stats.peak) this.stats.peak = this.inUse;
    return { id: this.nextId++, open: true };
  }

  /** @param {{open: boolean}} conn */
  close(conn) {
    if (!conn.open) return;
    conn.open = false;
    this.inUse--;
    this.stats.closed++;
  }
}

/** Every instance opens its own pool at init and keeps it while warm. */
export class DirectPools {
  /** @param {{db: Database, poolSize?: number}} o */
  constructor({ db, poolSize = 10 }) {
    this.db = db;
    this.poolSize = poolSize;
    this.kind = `direct pool of ${poolSize}`;
    this.stats = { initFailures: 0, borrows: 0 };
  }

  onInit(inst) {
    inst.conns = [];
    try {
      for (let i = 0; i < this.poolSize; i++) inst.conns.push(this.db.open());
    } catch (error) {
      for (const c of inst.conns) this.db.close(c);
      inst.conns = [];
      this.stats.initFailures++;
      return { extraMs: this.db.connectMs, error };
    }
    // The connections are opened in parallel: one round trip of connect time.
    return { extraMs: this.db.connectMs, error: null };
  }

  acquire(_inst, cb) {
    this.stats.borrows++;
    cb(null, () => {}, 0); // the instance runs one invocation at a time: its pool is always free
    return () => {};
  }

  onDestroy(inst) {
    for (const c of inst.conns ?? []) this.db.close(c);
    inst.conns = [];
  }

  /** Connections held right now by instances that are not running anything. */
  heldByIdle(instances) {
    let n = 0;
    for (const i of instances) if (i.state === 'idle') n += i.conns?.length ?? 0;
    return n;
  }
}

/** A proxy that multiplexes many instances onto a few real connections. */
export class ConnectionProxy {
  /**
   * @param {object} o
   * @param {Database} o.db
   * @param {{now(): number, after: Function, cancel: Function}} o.clock
   * @param {number} [o.maxConnections] real connections the proxy may open
   * @param {number} [o.borrowTimeoutMs]
   * @param {number} [o.proxyConnectMs] the instance's connect to the proxy (cheap, kept warm)
   */
  constructor({ db, clock, maxConnections = 50, borrowTimeoutMs = 2000, proxyConnectMs = 2 }) {
    Object.assign(this, { db, clock, maxConnections, borrowTimeoutMs, proxyConnectMs });
    this.kind = `proxy, ${maxConnections} connections`;
    this.free = [];
    this.open = 0;
    this.lent = 0;
    this.waiters = [];
    this.waitHead = 0;
    this.stats = { borrows: 0, waited: 0, waitMsTotal: 0, maxWaitMs: 0, timeouts: 0, maxQueue: 0 };
  }

  onInit(inst) {
    inst.conns = [];
    return { extraMs: this.proxyConnectMs, error: null };
  }

  acquire(_inst, cb) {
    this.stats.borrows++;
    const conn = this.#take();
    if (conn) {
      this.lent++;
      cb(null, () => this.#release(conn), 0);
      return () => {};
    }
    const w = { cb, at: this.clock.now(), done: false, timer: null };
    w.timer = this.clock.after(this.borrowTimeoutMs, () => {
      if (w.done) return;
      w.done = true;
      this.stats.timeouts++;
      cb(new BorrowTimeout(this.borrowTimeoutMs), null, this.borrowTimeoutMs);
    });
    this.waiters.push(w);
    const queued = this.waiters.length - this.waitHead;
    if (queued > this.stats.maxQueue) this.stats.maxQueue = queued;
    return () => {
      if (w.done) return;
      w.done = true;
      this.clock.cancel(w.timer);
    };
  }

  onDestroy(inst) {
    inst.conns = [];
  }

  /** @returns {number} waiters still queued */
  get queued() {
    let n = 0;
    for (let i = this.waitHead; i < this.waiters.length; i++) if (!this.waiters[i].done) n++;
    return n;
  }

  #take() {
    if (this.free.length > 0) return this.free.pop();
    if (this.open < this.maxConnections) {
      try {
        const c = this.db.open();
        this.open++;
        return c;
      } catch {
        return null; // the database is full (someone else holds connections): wait like everyone else
      }
    }
    return null;
  }

  #release(conn) {
    while (this.waitHead < this.waiters.length) {
      const w = this.waiters[this.waitHead++];
      if (w.done) continue;
      w.done = true;
      this.clock.cancel(w.timer);
      const waited = this.clock.now() - w.at;
      this.stats.waited++;
      this.stats.waitMsTotal += waited;
      if (waited > this.stats.maxWaitMs) this.stats.maxWaitMs = waited;
      if (this.waitHead > 1024) {
        this.waiters = this.waiters.slice(this.waitHead);
        this.waitHead = 0;
      }
      w.cb(null, () => this.#release(conn), waited);
      return;
    }
    this.lent--;
    this.free.push(conn);
  }
}
