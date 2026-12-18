/**
 * The function-as-a-service runtime: what a serverless platform does
 * between "a request arrived for function f" and "here is the answer".
 *
 * Scheduler, per function:
 * - **Warm pool.** A finished instance goes back to an idle stack. The next
 *   invocation takes the most recently used idle instance (a warm start),
 *   so after a spike the least used instances stay idle and expire first.
 * - **Cold start.** With no idle instance, a new one is created. It runs
 *   the init phase (runtime start, module load, connections: `initMs` plus
 *   whatever the database strategy adds) and then the handler phase. The
 *   two phases are measured and billed separately, and both count in the
 *   caller's latency.
 * - **Scale to zero.** An idle instance is destroyed after `idleTimeoutMs`
 *   without work. The next request after a quiet period is cold again.
 * - **Concurrency limits.** An invocation needs a free unit of concurrency.
 *   The account has `accountLimit` units. A function with *reserved*
 *   concurrency R gets exactly R units: at most R (a cap) and at least R
 *   (the other functions cannot take them). Functions without a
 *   reservation share what is left (`accountLimit - sum(reserved)`, never
 *   less than `minUnreserved`). No free unit means a **throttle** (HTTP 429
 *   at the gateway): nothing runs and nothing is billed.
 * - **Provisioned concurrency.** P instances are initialised ahead of time,
 *   never scale to zero and are used first, so up to P concurrent requests
 *   never see a cold start. They count against the limits whether busy or
 *   idle, and they are billed for every second they exist.
 * - **Scaling rate.** Optionally, at most `scale.perWindow` new instances
 *   per `scale.windowMs` (platforms limit how fast one function can grow).
 *
 * Per invocation:
 * - **Timeout.** The handler phase is killed at `timeoutMs`; the instance
 *   is discarded (the next request on it would be cold) and the caller gets
 *   a timeout. Side effects the handler already made stay made.
 * - **Memory.** The memory setting is a hard limit (runtime footprint +
 *   what the invocation allocates + anything leaked by earlier invocations
 *   on the same instance). Over it, the instance is killed: out of memory.
 *   Memory also buys CPU: below `FULL_VCPU_MB` the CPU part of the work runs
 *   proportionally slower (the model AWS Lambda documents: about one vCPU
 *   at 1,769 MB).
 *
 * The runtime is callback based so the same code runs on the virtual clock
 * of the load test and on real timers behind HTTP. Handlers are plain
 * synchronous functions (`handler(event, ctx)`); their duration comes from
 * the function's `model(event, rand)` (CPU ms at one vCPU, I/O ms, memory
 * MB), so tests and the simulation are deterministic. `ctx.defer(fn)` runs
 * `fn` when the handler phase completes successfully, which is how a
 * handler expresses "after the slow call returns, record the result".
 * @module platform
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from './clock.js';
import { silentLogger } from './log.js';

/** Memory at which a function gets one full vCPU (AWS Lambda's documented figure). */
export const FULL_VCPU_MB = 1769;

/** How much slower the CPU part of the work runs at a memory size (1 = one full vCPU). */
export function cpuFactor(memoryMb) {
  return Math.max(1, FULL_VCPU_MB / memoryMb);
}

/** The invocation outcomes. */
export const OUTCOME = Object.freeze({ OK: 'ok', ERROR: 'error', TIMEOUT: 'timeout', OOM: 'oom', THROTTLED: 'throttled' });

/** A handler error that a caller should retry (for example "still in progress"). */
export class RetryableError extends Error {
  constructor(message) {
    super(message);
    this.name = 'RetryableError';
  }
}

/** A configuration the platform refuses (reserved over the account, unknown function). */
export class ConfigError extends Error {
  constructor(message) {
    super(message);
    this.name = 'ConfigError';
  }
}

const r2 = (x) => Math.round(x * 100) / 100;

const DEFAULTS = Object.freeze({
  memoryMb: 512, timeoutMs: 3000, idleTimeoutMs: 300_000, baseMemMb: 60, leakMbPerInvocation: 0, usesDb: false,
  initMs: () => 200, model: () => ({ cpuMs: 10, ioMs: 0, memMb: 20 }), handler: () => null,
});

function newStats() {
  return {
    invocations: 0, ok: 0, error: 0, timeout: 0, oom: 0, throttled: 0,
    throttles: { function: 0, account: 0, burst: 0 },
    coldStarts: 0, warmStarts: 0, provisionedStarts: 0, initErrors: 0,
    instancesCreated: 0, destroyed: { idle: 0, timeout: 0, oom: 0, init_error: 0, retired: 0, stop: 0 },
    peakConcurrency: 0, peakInstances: 0, billedMs: 0, initBilledMs: 0, gbSeconds: 0, provisionedGbSeconds: 0, provisionedDurationGbSeconds: 0,
  };
}

/** The serverless runtime. */
export class Platform {
  /**
   * @param {object} o
   * @param {{now(): number, after: Function, cancel: Function}} o.clock
   * @param {() => number} [o.rand] seeded randomness for init and duration models
   * @param {number} [o.accountLimit] concurrent executions in the account (region)
   * @param {number} [o.minUnreserved] concurrency that reservations may never take
   * @param {object|null} [o.db] a database strategy (`DirectPools` or `ConnectionProxy`)
   * @param {boolean} [o.billInit] bill the init phase of cold starts
   * @param {object} [o.services] handed to every handler as `ctx.services`
   * @param {object} [o.logger] gets one REPORT line per invocation
   * @param {(report: object) => void} [o.onReport] called after every invocation (metrics, simulation)
   * @param {() => string} [o.makeId] request ids
   */
  constructor({
    clock, rand = mulberry32(1), accountLimit = 1000, minUnreserved = 100, db = null, billInit = true, services = {},
    logger = silentLogger, onReport = null, makeId = null,
  }) {
    Object.assign(this, { clock, rand, accountLimit, minUnreserved, db, billInit, services, logger, onReport });
    this.fns = new Map();
    this.nextInstance = 1;
    this.nextRequest = 1;
    this.makeId = makeId ?? (() => `req-${String(this.nextRequest++).padStart(6, '0')}`);
    this.running = new Set();
    this.peakAccount = 0;
    this.stopped = false;
  }

  /**
   * Registers a function.
   * @param {object} def name, handler, model, initMs, memoryMb, timeoutMs, idleTimeoutMs, baseMemMb,
   *   leakMbPerInvocation, usesDb, scale {perWindow, windowMs}, reserved, provisioned
   * @returns {object} the function's state
   */
  register(def) {
    if (!/^[a-z][a-z0-9-]{0,63}$/.test(def.name ?? '')) throw new ConfigError(`bad function name: ${def.name}`);
    if (this.fns.has(def.name)) throw new ConfigError(`${def.name} is already registered`);
    const d = { ...DEFAULTS, ...def };
    if (d.memoryMb < 128 || d.memoryMb > 10_240) throw new ConfigError('memoryMb must be 128 to 10,240');
    const fn = {
      name: d.name, def: d, memoryMb: d.memoryMb, timeoutMs: d.timeoutMs, idleTimeoutMs: d.idleTimeoutMs,
      reserved: null, provisioned: 0, instances: new Map(), idle: [], idleProvisioned: [],
      active: 0, provisionedBusy: 0, created: [], createdHead: 0, fault: { errorRate: 0, extraMs: 0 },
      provSince: this.clock.now(), stats: newStats(),
    };
    this.fns.set(d.name, fn);
    if (def.reserved !== undefined || def.provisioned) this.setConcurrency(d.name, { reserved: def.reserved ?? null, provisioned: def.provisioned ?? 0 });
    return fn;
  }

  /** @param {string} name */
  fn(name) {
    const f = this.fns.get(name);
    if (!f) throw new ConfigError(`no such function: ${name}`);
    return f;
  }

  /** Reserved concurrency of every function, summed. */
  reservedTotal(except = null) {
    let t = 0;
    for (const f of this.fns.values()) if (f !== except && f.reserved !== null) t += f.reserved;
    return t;
  }

  /** Concurrency units a function holds now: running on demand plus every provisioned instance. */
  usage(f) {
    return f.active + f.provisioned;
  }

  /** Units held by functions without a reservation. */
  unreservedUsage() {
    let t = 0;
    for (const f of this.fns.values()) if (f.reserved === null) t += this.usage(f);
    return t;
  }

  /** Units held across the account. */
  accountUsage() {
    let t = 0;
    for (const f of this.fns.values()) t += this.usage(f);
    return t;
  }

  /**
   * Sets reserved and provisioned concurrency. Provisioned instances start
   * their init now and serve requests once it is done.
   * @param {string} name
   * @param {{reserved?: number|null, provisioned?: number}} o
   */
  setConcurrency(name, { reserved, provisioned } = {}) {
    const f = this.fn(name);
    const res = reserved === undefined ? f.reserved : reserved;
    const prov = provisioned === undefined ? f.provisioned : provisioned;
    if (res !== null && (!Number.isInteger(res) || res < 0)) throw new ConfigError('reserved must be a whole number or null');
    if (!Number.isInteger(prov) || prov < 0) throw new ConfigError('provisioned must be a whole number');
    if (res !== null && this.reservedTotal(f) + res > this.accountLimit - this.minUnreserved) {
      throw new ConfigError(`reserved ${res} leaves less than ${this.minUnreserved} unreserved (account limit ${this.accountLimit}, already reserved ${this.reservedTotal(f)})`);
    }
    if (res !== null && prov > res) throw new ConfigError('provisioned cannot exceed reserved');
    if (res === null && prov - f.provisioned > this.accountLimit - this.reservedTotal() - this.unreservedUsage()) {
      throw new ConfigError('not enough unreserved concurrency for that much provisioned concurrency');
    }
    this.#accrueProvisioned(f);
    f.reserved = res;
    // Grow: start the init of the new provisioned instances. Shrink: retire idle ones now, busy ones when they finish.
    for (let i = f.provisioned; i < prov; i++) {
      const inst = this.#createInstance(f, true);
      const { ms, error } = this.#initCost(f, inst);
      inst.timer = this.clock.after(ms, () => {
        inst.timer = null;
        if (inst.state === 'dead') return;
        if (error) return this.#destroy(inst, 'init_error');
        inst.state = 'idle';
        inst.lastUsedAt = this.clock.now();
        f.idleProvisioned.push(inst);
      });
    }
    let surplus = f.provisioned - prov;
    for (const inst of [...f.instances.values()]) {
      if (surplus <= 0) break;
      if (!inst.provisioned || inst.retire) continue;
      surplus--;
      if (inst.state === 'busy') inst.retire = true;
      else this.#destroy(inst, 'retired');
    }
    f.provisioned = prov;
    return { reserved: f.reserved, provisioned: f.provisioned };
  }

  /** Makes a function slow or failing (fault injection). @param {string} name @param {{errorRate?: number, extraMs?: number}} fault */
  setFault(name, { errorRate = 0, extraMs = 0 } = {}) {
    this.fn(name).fault = { errorRate, extraMs };
  }

  /**
   * Invokes a function.
   * @param {string} name
   * @param {object} event
   * @param {{requestId?: string, source?: string, attempt?: number, arrivedAt?: number}} [opts]
   * @param {(report: object) => void} [cb] called once with the report (synchronously for a throttle)
   * @returns {string} the request id
   */
  invoke(name, event, opts = {}, cb = () => {}) {
    const f = this.fn(name);
    const now = this.clock.now();
    const inv = {
      requestId: opts.requestId ?? this.makeId(), f, event, source: opts.source ?? 'sync', attempt: opts.attempt ?? 1,
      arrivedAt: opts.arrivedAt ?? now, cb, inst: null, cold: false, initMs: 0, startedAt: null, waitMs: 0,
      timeoutTimer: null, doneTimer: null, cancelAcquire: null, release: null, done: false, deferred: [], value: undefined, error: null,
    };
    f.stats.invocations++;
    // 1. A provisioned instance that is ready: no limit check (it already holds its unit), no cold start.
    let inst = f.idleProvisioned.pop();
    if (inst) {
      f.provisionedBusy++;
      f.stats.provisionedStarts++;
    } else {
      // 2. Otherwise one more on-demand unit is needed.
      const reason = this.#throttleReason(f);
      if (reason) return this.#throttle(inv, reason);
      inst = f.idle.pop();
      if (inst) {
        this.clock.cancel(inst.timer);
        inst.timer = null;
        f.stats.warmStarts++;
      } else {
        if (this.#burstExceeded(f, now)) return this.#throttle(inv, 'burst');
        inst = this.#createInstance(f, false);
        inv.cold = true;
        f.stats.coldStarts++;
      }
      f.active++;
    }
    inv.inst = inst;
    this.#trackPeaks(f);
    this.running.add(inv);
    if (inv.cold) {
      const { ms, error } = this.#initCost(f, inst);
      inv.initMs = ms;
      inst.timer = this.clock.after(ms, () => {
        inst.timer = null;
        if (error) {
          f.stats.initErrors++;
          inv.error = error;
          return this.#finish(inv, OUTCOME.ERROR, 'init_error');
        }
        this.#run(inv);
      });
    } else this.#run(inv);
    return inv.requestId;
  }

  /** Concurrency now, for gauges and the simulation's time series. */
  concurrency() {
    const byFunction = {};
    for (const f of this.fns.values()) {
      const states = { init: 0, idle: 0, busy: 0 };
      for (const i of f.instances.values()) states[i.state]++;
      byFunction[f.name] = { running: f.active + f.provisionedBusy, usage: this.usage(f), instances: f.instances.size, ...states, provisioned: f.provisioned, reserved: f.reserved };
    }
    return { account: this.accountUsage(), limit: this.accountLimit, unreservedPool: this.accountLimit - this.reservedTotal(), byFunction };
  }

  /** A function's counters, with provisioned GB-seconds accrued to now. */
  stats(name) {
    const f = this.fn(name);
    this.#accrueProvisioned(f);
    return { ...f.stats, throttles: { ...f.stats.throttles }, destroyed: { ...f.stats.destroyed }, gbSeconds: r2(f.stats.gbSeconds), provisionedGbSeconds: r2(f.stats.provisionedGbSeconds), provisionedDurationGbSeconds: r2(f.stats.provisionedDurationGbSeconds) };
  }

  /** Every function's public configuration and live instance counts. */
  describe() {
    const c = this.concurrency();
    return [...this.fns.values()].map((f) => ({
      name: f.name, memoryMb: f.memoryMb, timeoutMs: f.timeoutMs, idleTimeoutMs: f.idleTimeoutMs, reserved: f.reserved, provisioned: f.provisioned,
      ...c.byFunction[f.name],
    }));
  }

  /** Destroys every instance and cancels every timer (server shutdown, end of a test). */
  stop() {
    this.stopped = true;
    for (const inv of this.running) {
      this.clock.cancel(inv.timeoutTimer);
      this.clock.cancel(inv.doneTimer);
      inv.cancelAcquire?.();
      inv.done = true;
    }
    this.running.clear();
    for (const f of this.fns.values()) for (const inst of [...f.instances.values()]) this.#destroy(inst, 'stop');
  }

  // -------------------------------------------------------------------------
  #throttleReason(f) {
    if (f.reserved !== null) return this.usage(f) >= f.reserved ? 'function' : null;
    const pool = Math.max(this.minUnreserved, this.accountLimit - this.reservedTotal());
    return this.unreservedUsage() >= pool ? 'account' : null;
  }

  #burstExceeded(f, now) {
    const s = f.def.scale;
    if (!s || !Number.isFinite(s.perWindow)) return false;
    while (f.createdHead < f.created.length && f.created[f.createdHead] <= now - s.windowMs) f.createdHead++;
    if (f.createdHead > 4096) {
      f.created = f.created.slice(f.createdHead);
      f.createdHead = 0;
    }
    if (f.created.length - f.createdHead >= s.perWindow) return true;
    f.created.push(now);
    return false;
  }

  #throttle(inv, reason) {
    const f = inv.f;
    f.stats.throttled++;
    f.stats.throttles[reason]++;
    const report = {
      requestId: inv.requestId, function: f.name, outcome: OUTCOME.THROTTLED, throttleReason: reason, source: inv.source, attempt: inv.attempt,
      coldStart: false, initMs: 0, durationMs: 0, billedMs: 0, initBilledMs: 0, latencyMs: r2(this.clock.now() - inv.arrivedAt), memoryMb: f.memoryMb,
    };
    if (this.logger.enabled) this.logger.warn('THROTTLED', { requestId: inv.requestId, function: f.name, reason, source: inv.source });
    this.onReport?.(report);
    inv.cb(report);
    return inv.requestId;
  }

  #createInstance(f, provisioned) {
    const inst = {
      id: `${f.name}#${this.nextInstance++}`, f, provisioned, state: 'init', createdAt: this.clock.now(), lastUsedAt: null,
      invocations: 0, memMb: f.def.baseMemMb, timer: null, retire: false, conns: [], module: {},
    };
    f.instances.set(inst.id, inst);
    f.stats.instancesCreated++;
    if (f.instances.size > f.stats.peakInstances) f.stats.peakInstances = f.instances.size;
    return inst;
  }

  #initCost(f, inst) {
    let ms = f.def.initMs(this.rand);
    let error = null;
    if (f.def.usesDb && this.db) {
      const r = this.db.onInit(inst);
      ms += r.extraMs;
      error = r.error;
    }
    return { ms: r2(ms), error };
  }

  #trackPeaks(f) {
    const running = f.active + f.provisionedBusy;
    if (running > f.stats.peakConcurrency) f.stats.peakConcurrency = running;
    const acct = this.accountUsage();
    if (acct > this.peakAccount) this.peakAccount = acct;
  }

  #run(inv) {
    if (inv.done) return;
    const { f, inst } = inv;
    inst.state = 'busy';
    inst.invocations++;
    inv.startedAt = this.clock.now();
    inv.timeoutTimer = this.clock.after(f.timeoutMs, () => this.#finish(inv, OUTCOME.TIMEOUT));
    if (f.def.usesDb && this.db) {
      inv.cancelAcquire = this.db.acquire(inst, (err, release, waitMs) => {
        inv.cancelAcquire = null;
        if (inv.done) {
          release?.();
          return;
        }
        inv.waitMs = waitMs;
        if (err) {
          inv.error = err;
          return this.#finish(inv, OUTCOME.ERROR);
        }
        inv.release = release;
        this.#execute(inv);
      });
    } else this.#execute(inv);
  }

  #execute(inv) {
    const { f, inst } = inv;
    const m = f.def.model(inv.event, this.rand);
    let durationMs = m.cpuMs * cpuFactor(f.memoryMb) + m.ioMs + f.fault.extraMs;
    inst.memMb += f.def.leakMbPerInvocation;
    inv.maxMemMb = inst.memMb + (m.memMb ?? 0);
    if (inv.maxMemMb > f.memoryMb) {
      // The allocation that crosses the limit happens part way through the work.
      inv.doneTimer = this.clock.after(durationMs / 2, () => this.#finish(inv, OUTCOME.OOM));
      return;
    }
    if (f.fault.errorRate > 0 && this.rand() < f.fault.errorRate) {
      inv.error = Object.assign(new Error('injected fault: downstream unavailable'), { name: 'InjectedFault' });
    } else {
      const ctx = {
        requestId: inv.requestId, functionName: f.name, memoryMb: f.memoryMb, instanceId: inst.id, coldStart: inv.cold, attempt: inv.attempt,
        source: inv.source, services: this.services, instance: inst.module, now: () => this.clock.now(),
        remainingMs: () => f.timeoutMs - (this.clock.now() - inv.startedAt), defer: (fn) => inv.deferred.push(fn),
      };
      try {
        inv.value = f.def.handler(inv.event, ctx);
      } catch (err) {
        inv.error = err;
        durationMs = Math.min(durationMs, m.cpuMs * cpuFactor(f.memoryMb) + 1); // a thrown error returns early
      }
    }
    inv.doneTimer = this.clock.after(durationMs, () => {
      if (inv.done) return;
      if (!inv.error) {
        try {
          for (const fn of inv.deferred) fn();
        } catch (err) {
          inv.error = err;
        }
      }
      this.#finish(inv, inv.error ? OUTCOME.ERROR : OUTCOME.OK);
    });
  }

  #finish(inv, outcome, destroyReason = null) {
    if (inv.done) return;
    inv.done = true;
    this.running.delete(inv);
    const { f, inst } = inv;
    const now = this.clock.now();
    this.clock.cancel(inv.timeoutTimer);
    this.clock.cancel(inv.doneTimer);
    inv.cancelAcquire?.();
    inv.release?.();
    const durationMs = inv.startedAt === null ? 0 : r2(now - inv.startedAt);
    const billedMs = inv.startedAt === null ? 0 : Math.max(1, Math.ceil(durationMs));
    const initBilledMs = inv.cold && this.billInit ? Math.ceil(inv.initMs) : 0;
    f.stats[outcome]++;
    f.stats.billedMs += billedMs;
    f.stats.initBilledMs += initBilledMs;
    if (!inst.provisioned) f.stats.gbSeconds += ((billedMs + initBilledMs) / 1000) * (f.memoryMb / 1024);
    else f.stats.provisionedDurationGbSeconds += (billedMs / 1000) * (f.memoryMb / 1024);
    // Release the unit and the instance.
    if (inst.provisioned) f.provisionedBusy--;
    else f.active--;
    const reason = destroyReason ?? (outcome === OUTCOME.TIMEOUT ? 'timeout' : outcome === OUTCOME.OOM ? 'oom' : null);
    if (reason) this.#destroy(inst, reason);
    else if (inst.retire) this.#destroy(inst, 'retired');
    else this.#makeIdle(inst);
    const report = {
      requestId: inv.requestId, function: f.name, instanceId: inst.id, provisioned: inst.provisioned, coldStart: inv.cold,
      initMs: inv.cold ? inv.initMs : 0, initBilledMs, durationMs, billedMs, waitMs: r2(inv.waitMs), memoryMb: f.memoryMb,
      maxMemoryUsedMb: Math.round(inv.maxMemMb ?? inst.memMb), outcome, source: inv.source, attempt: inv.attempt,
      latencyMs: r2(now - inv.arrivedAt), at: r2(now),
    };
    if (inv.error) {
      report.errorType = inv.error.name ?? 'Error';
      report.error = inv.error.message;
    }
    if (outcome === OUTCOME.TIMEOUT) report.error = `Task timed out after ${f.timeoutMs} ms`;
    if (outcome === OUTCOME.OOM) report.error = `Runtime exited: memory ${report.maxMemoryUsedMb} MB over the ${f.memoryMb} MB limit`;
    if (this.logger.enabled) {
      const { at, ...fields } = report;
      this.logger.info('REPORT', fields);
    }
    this.onReport?.(report);
    report.value = inv.value;
    inv.cb(report);
  }

  #makeIdle(inst) {
    const f = inst.f;
    inst.state = 'idle';
    inst.lastUsedAt = this.clock.now();
    if (inst.provisioned) {
      f.idleProvisioned.push(inst);
      return;
    }
    f.idle.push(inst);
    if (this.stopped) return;
    inst.timer = this.clock.after(f.idleTimeoutMs, () => {
      inst.timer = null;
      if (inst.state === 'idle') this.#destroy(inst, 'idle');
    });
  }

  #destroy(inst, reason) {
    const f = inst.f;
    if (inst.state === 'dead') return;
    if (inst.state === 'idle') {
      const list = inst.provisioned ? f.idleProvisioned : f.idle;
      const i = list.lastIndexOf(inst);
      if (i >= 0) list.splice(i, 1);
    }
    this.clock.cancel(inst.timer);
    inst.timer = null;
    inst.state = 'dead';
    f.instances.delete(inst.id);
    f.stats.destroyed[reason]++;
    if (f.def.usesDb && this.db) this.db.onDestroy(inst);
    // A provisioned instance that died (timeout, out of memory) is replaced, as a platform would.
    if (inst.provisioned && reason !== 'retired' && reason !== 'stop' && !this.stopped) {
      const repl = this.#createInstance(f, true);
      const { ms } = this.#initCost(f, repl);
      repl.timer = this.clock.after(ms, () => {
        repl.timer = null;
        if (repl.state === 'dead') return;
        repl.state = 'idle';
        repl.lastUsedAt = this.clock.now();
        f.idleProvisioned.push(repl);
      });
    }
  }

  #accrueProvisioned(f) {
    const now = this.clock.now();
    f.stats.provisionedGbSeconds += (f.provisioned * (f.memoryMb / 1024) * (now - f.provSince)) / 1000;
    f.provSince = now;
  }
}
