/**
 * A fleet of shop instances behind a load balancer, on a clock: the code
 * the worked examples and the load test drive.
 *
 * The balancer only knows what its health checks told it. Every
 * `hcIntervalMs` it probes each instance's readiness, and it takes an
 * instance out of its rotation after `unhealthyThreshold` failed probes in
 * a row (in a ready instance after one good probe), so an instance that
 * stops (or stops being ready) keeps receiving new requests for up to
 * `unhealthyThreshold x hcIntervalMs`. That window is why the way an
 * instance shuts down matters:
 *
 * - `hard`: SIGKILL. In-flight requests are cut, and requests the balancer
 *   still sends before its next check are refused.
 * - `close-first`: SIGTERM handled by closing the listener at once. In-flight
 *   requests finish, but new ones are refused until the balancer notices.
 * - `graceful`: SIGTERM turns readiness false first and keeps serving for
 *   `preStopMs`, then stops accepting, finishes in-flight requests (up to
 *   `drainTimeoutMs`) and exits. Nothing is refused as long as `preStopMs`
 *   covers the whole window above, and nothing is cut as long as every
 *   request ends within `drainTimeoutMs`.
 *
 * Balancers: `round-robin` over the rotation, or `sticky` (a balancer
 * cookie pins a client to an instance until that instance leaves the
 * rotation).
 *
 * Each instance runs requests one at a time on its CPU (a Node process) and
 * overlaps the I/O (store hops, object store, payment), so the latency of
 * a request is CPU queueing + CPU + I/O.
 * @module cluster
 *
 * Author: Animesh Kumar Dubey
 */

import { ShopInstance } from './app.js';

const SHUTDOWN = ['graceful', 'close-first', 'hard'];

export class Cluster {
  /**
   * @param {object} o
   * @param {import('./clock.js').SimClock} o.clock
   * @param {ReturnType<import('./app.js').createShared>} o.shared
   * @param {object} o.options ShopInstance options
   * @param {'round-robin'|'sticky'} [o.balancer]
   * @param {number} [o.hcIntervalMs] health-check interval of the balancer
   * @param {number} [o.hcOffsetMs] when the first check runs (checks are not aligned with anything else)
   * @param {number} [o.unhealthyThreshold] failed probes in a row before an instance leaves the rotation
   * @param {'graceful'|'close-first'|'hard'} [o.shutdown]
   * @param {number} [o.preStopMs] graceful: how long to keep serving after readiness goes false
   * @param {number} [o.drainTimeoutMs] the longest a stopping instance waits for in-flight requests
   * @param {number} [o.bootMs] start to ready
   * @param {(() => number)|null} [o.cpu] CPU time of one request (null: 0)
   * @param {number} [o.connectMs] what a refused connection costs the client
   */
  constructor({ clock, shared, options, balancer = 'round-robin', hcIntervalMs = 2000, hcOffsetMs = 1300, unhealthyThreshold = 2, shutdown = 'graceful', preStopMs = 5000, drainTimeoutMs = 30_000, bootMs = 5000, cpu = null, connectMs = 0.5 }) {
    if (!SHUTDOWN.includes(shutdown)) throw new RangeError(`shutdown: ${SHUTDOWN.join(', ')}`);
    Object.assign(this, { clock, shared, options, balancer, hcIntervalMs, hcOffsetMs, unhealthyThreshold, shutdown, preStopMs, drainTimeoutMs, bootMs, cpu, connectMs });
    this.members = new Map(); // id -> member
    this.rotation = [];
    this.rr = 0;
    this.seq = 0;
    this.hcHandle = null;
    this.stats = { refused: 0, cut: 0, noInstance: 0, served: 0, stopped: 0, lost: { sessions: 0, carts: 0, files: 0, connections: 0 }, killedInFlight: 0 };
    this.events = [];
  }

  /** Starts `n` instances, ready and in rotation at once, and the health checks. */
  start(n) {
    for (let i = 0; i < n; i++) {
      const m = this.#member();
      m.inst.start();
      m.ready = m.accepting = true;
    }
    this.rotation = [...this.members.values()].filter((m) => m.ready).map((m) => m.id);
    if (this.hcIntervalMs > 0 && this.hcHandle === null) this.#loop(this.hcOffsetMs);
    return this;
  }

  /** Stops the health-check loop (end of a simulation). */
  close() {
    if (this.hcHandle) this.clock.cancel(this.hcHandle);
    this.hcHandle = null;
  }

  #member() {
    const id = `i-${++this.seq}`;
    const m = { id, inst: new ShopInstance(id, this.shared, this.options), ready: false, accepting: false, alive: true, stopping: false, inflight: 0, cpuFreeAt: 0, served: 0, fails: 0, startedAt: this.clock.now() };
    this.members.set(id, m);
    return m;
  }

  #loop(ms = this.hcIntervalMs) {
    this.hcHandle = this.clock.after(ms, () => {
      this.#check();
      this.#loop();
    });
  }

  /**
   * One round of health checks. A ready instance joins (or stays); one that
   * fails its probe (not ready, or dead: connection refused) leaves after
   * `unhealthyThreshold` failures in a row.
   */
  #check() {
    const inRotation = new Set(this.rotation);
    const next = [];
    for (const m of this.members.values()) {
      if (m.alive && m.ready) {
        m.fails = 0;
        next.push(m.id);
      } else if (inRotation.has(m.id) && ++m.fails < this.unhealthyThreshold) next.push(m.id);
    }
    this.rotation = next;
  }

  /** Instances alive (booting, serving or draining). */
  get size() {
    let n = 0;
    for (const m of this.members.values()) if (m.alive && !m.stopping) n++;
    return n;
  }

  /** @returns {object[]} the members still alive */
  alive() {
    return [...this.members.values()].filter((m) => m.alive);
  }

  /**
   * Boots one more instance; it becomes ready after bootMs and joins the
   * rotation at the next health check.
   * @returns {string} id
   */
  add() {
    const m = this.#member();
    this.events.push({ at: this.clock.now(), event: 'boot', id: m.id });
    this.clock.after(this.bootMs, () => {
      if (!m.alive) return;
      m.inst.start();
      m.ready = m.accepting = true;
      this.events.push({ at: this.clock.now(), event: 'ready', id: m.id });
    });
    return m.id;
  }

  /**
   * Stops one instance the way `mode` says.
   * @param {string} id
   * @param {'graceful'|'close-first'|'hard'} [mode]
   * @param {() => void} [onStopped]
   */
  remove(id, mode = this.shutdown, onStopped = () => {}) {
    const m = this.members.get(id);
    if (!m || !m.alive || m.stopping) return;
    m.stopping = true;
    m.onStopped = onStopped;
    this.events.push({ at: this.clock.now(), event: `stop-${mode}`, id });
    // An instance that is still booting has no traffic to drain.
    if (mode === 'hard' || !m.accepting) {
      this.#kill(m);
      return;
    }
    m.ready = false; // the readiness probe fails from now on
    const stopAccepting = () => {
      m.accepting = false;
      if (m.inflight === 0) this.#exit(m);
      else m.drainHandle = this.clock.after(this.drainTimeoutMs, () => this.#exit(m));
    };
    if (mode === 'close-first') stopAccepting();
    else this.clock.after(this.preStopMs, stopAccepting);
  }

  /** The end of a drain: the process can still tidy up before it goes. */
  #exit(m) {
    if (m.alive) m.inst.releaseLease();
    this.#kill(m);
  }

  #kill(m) {
    if (!m.alive) return;
    if (m.drainHandle) this.clock.cancel(m.drainHandle);
    m.alive = false;
    m.ready = false;
    m.accepting = false;
    this.stats.killedInFlight += m.inflight;
    const lost = m.inst.stop();
    for (const k of Object.keys(lost)) this.stats.lost[k] += lost[k];
    this.stats.stopped++;
    this.events.push({ at: this.clock.now(), event: 'stopped', id: m.id, inflight: m.inflight });
    m.onStopped?.();
  }

  /**
   * Scales to `n` instances: boots new ones, or stops the newest ones.
   * @param {number} n
   * @param {'graceful'|'close-first'|'hard'} [mode]
   */
  scaleTo(n, mode = this.shutdown) {
    const live = [...this.members.values()].filter((m) => m.alive && !m.stopping);
    for (let i = live.length; i < n; i++) this.add();
    for (const m of live.slice(n).reverse()) this.remove(m.id, mode);
  }

  /**
   * Replaces every live instance, one at a time: boot a new one, wait
   * until the balancer has it, stop an old one, wait until it is gone.
   * @param {{mode?: string, onDone?: () => void}} [o]
   */
  rollingDeploy({ mode = this.shutdown, onDone = () => {} } = {}) {
    const old = [...this.members.values()].filter((m) => m.alive && !m.stopping).map((m) => m.id);
    const step = (i) => {
      if (i >= old.length) {
        onDone();
        return;
      }
      const fresh = this.add();
      const waitForRotation = () => {
        if (this.rotation.includes(fresh)) this.remove(old[i], mode, () => step(i + 1));
        else this.clock.after(100, waitForRotation);
      };
      this.clock.after(this.bootMs, waitForRotation);
    };
    step(0);
  }

  /** The balancer's choice for a request. */
  #pick(req) {
    const r = this.rotation;
    if (r.length === 0) return null;
    if (this.balancer === 'sticky' && req.lb && r.includes(req.lb)) return req.lb;
    const id = r[this.rr % r.length];
    this.rr = (this.rr + 1) % 1_000_000_007;
    return id;
  }

  /**
   * Sends a request through the balancer on the clock; `done` gets the
   * response (or a 502 / 503 from the balancer) when it completes.
   * @param {object} req
   * @param {(res: object) => void} done
   */
  submit(req, done) {
    const id = this.#pick(req);
    if (id === null) {
      this.stats.noInstance++;
      this.clock.after(this.connectMs, () => done({ status: 503, body: { error: 'no healthy instance' }, instance: null, lbError: 'none' }));
      return;
    }
    const m = this.members.get(id);
    if (!m.alive || !m.accepting) {
      this.stats.refused++;
      this.clock.after(this.connectMs, () => done({ status: 502, body: { error: 'connection refused' }, instance: id, lbError: 'refused' }));
      return;
    }
    m.inflight++;
    const now = this.clock.now();
    const start = Math.max(now, m.cpuFreeAt);
    const cpu = this.cpu ? this.cpu() : 0;
    m.cpuFreeAt = start + cpu;
    const finish = (out) => {
      m.inflight--;
      if (!m.alive && out.status !== 502) out = { status: 502, body: { error: 'connection reset' }, instance: id, lbError: 'cut' };
      if (out.lbError === 'cut') this.stats.cut++;
      else {
        this.stats.served++;
        m.served++;
      }
      if (m.alive && !m.accepting && m.stopping && m.inflight === 0) this.#exit(m);
      done(out);
    };
    this.clock.after(start - now, () => {
      if (!m.alive) {
        finish({ status: 502, body: { error: 'connection reset' }, instance: id, lbError: 'cut' });
        return;
      }
      const out = m.inst.handle(req);
      const io = out.ctx.storeMs + out.ctx.objectMs + out.waitMs;
      if (this.balancer === 'sticky') out.lb = id;
      this.clock.after(cpu + io, () => {
        // The second half of a checkout, unless the instance died meanwhile.
        if (!out.complete || !m.alive) {
          finish(out);
          return;
        }
        const before = out.ctx.storeMs;
        const last = { ...out.complete(), lb: out.lb };
        this.clock.after(last.ctx.storeMs - before, () => finish(last));
      });
    });
  }

  /**
   * Sends a request at once, no clock involved (the worked examples).
   * @param {object} req
   * @returns {object} the response
   */
  call(req) {
    const id = this.#pick(req);
    if (id === null) return { status: 503, body: { error: 'no healthy instance' }, instance: null };
    const m = this.members.get(id);
    if (!m.alive || !m.accepting) {
      this.stats.refused++;
      return { status: 502, body: { error: 'connection refused' }, instance: id };
    }
    let out = m.inst.handle(req);
    if (out.complete) out = out.complete();
    m.served++;
    if (this.balancer === 'sticky') out.lb = id;
    return out;
  }

  /** Runs one cron tick on every live instance. */
  cronTick(tick) {
    for (const m of this.members.values()) if (m.alive && m.inst.up) m.inst.cronTick(tick);
  }
}
