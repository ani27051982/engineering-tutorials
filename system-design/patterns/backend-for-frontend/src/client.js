/**
 * `ServiceClient`: how a BFF calls ONE downstream service. Every call goes
 * through the same pipeline, and each step can be switched off to show
 * what it buys (the load test compares "naive" and "full"):
 *
 *   per-request cache  same key twice in one request -> one promise
 *   shared cache       short TTL per operation, version-aware for read-your-writes
 *   coalescing         identical calls in flight across requests share one call
 *   batching           keys asked for in the same tick -> one batch call (DataLoader)
 *   deadline           min(operation deadline, request budget left)
 *   limiter            at most N calls in flight to this downstream (bulkhead)
 *   breaker            stop calling while the downstream keeps failing
 *   contract           the answer must have the fields this BFF reads
 *   retry              transient failures only, with jitter, if budget and time allow
 *
 * Batch answers are mapped back BY ID, never by position: the services
 * answer sorted by id and leave unknown ids out.
 * @module client
 *
 * @author Animesh Kumar Dubey
 */

import { checkContract } from './contracts.js';
import { DownstreamError } from './errors.js';
import { CircuitBreaker, ConcurrencyLimiter, RetryBudget, Singleflight, TtlCache, fullJitter, withDeadline } from './resilience.js';
import { OPS } from './services.js';

/** Stable text for arguments, so {a:1,b:2} and {b:2,a:1} coalesce. */
export function argsKey(args) {
  return Object.keys(args).sort().map((k) => `${k}=${Array.isArray(args[k]) ? args[k].join(',') : args[k]}`).join('&');
}

/** Default options of the "full" client (every technique on). */
export const FULL = Object.freeze({
  batching: true,
  coalescing: true,
  sharedCache: true,
  cacheTtlMs: {},
  maxBatch: 100,
  limiter: { maxInFlight: 64, maxQueue: 64 },
  breaker: { window: 20, minCalls: 10, failureRatio: 0.5, openMs: 2000 },
  retry: { attempts: 1, baseMs: 10, capMs: 50, minUsefulMs: 20, ratio: 0.1, max: 10 },
  checkContracts: true,
});

/** Every technique off: per-key calls (N+1), no sharing, no cache. */
export const NAIVE = Object.freeze({ ...FULL, batching: false, coalescing: false, sharedCache: false, cacheTtlMs: {} });

export class ServiceClient {
  /**
   * @param {object} o
   * @param {string} o.service
   * @param {{request: Function}} o.transport
   * @param {object} o.timers
   * @param {Record<string, number>} o.deadlines per operation, ms
   * @param {object} [o.options] see FULL
   * @param {object} [o.metrics] from bffMetrics()
   * @param {string} [o.bff] label value
   * @param {() => number} [o.rand] for backoff jitter
   */
  constructor({ service, transport, timers, deadlines, options = FULL, metrics = null, bff = 'bff', rand = Math.random }) {
    Object.assign(this, { service, transport, timers, deadlines, metrics, bff, rand });
    this.options = { ...FULL, ...options };
    const o = this.options;
    this.cache = new TtlCache(timers, { maxEntries: 20_000 });
    this.flight = new Singleflight();
    this.keyInflight = new Map();
    this.limiter = o.limiter ? new ConcurrencyLimiter(o.limiter) : null;
    this.breaker = o.breaker ? new CircuitBreaker(timers, o.breaker) : null;
    this.retryBudget = o.retry ? new RetryBudget(o.retry) : null;
    this.stats = { calls: 0, retries: 0, keys: { request_cache: 0, shared_cache: 0, coalesced: 0, fetched: 0 } };
    this.inFlight = 0;
  }

  /** @param {string} op @returns {number} the operation's own deadline in ms */
  deadline(op) {
    return this.deadlines[op] ?? this.deadlines.default ?? 300;
  }

  #key(ctx, source, n = 1) {
    this.stats.keys[source] += n;
    ctx.stats.keys[source] += n;
    this.metrics?.keys.inc({ bff: this.bff, downstream: this.service, source }, n);
  }

  // ---------------------------------------------------------------- single calls

  /**
   * A non-batch operation (list, reviews of one product, recommendations).
   * @param {import('./context.js').RequestContext} ctx
   * @param {string} op @param {object} args
   * @returns {Promise<object>} the decoded answer
   */
  call(ctx, op, args) {
    const key = `${op}?${argsKey(args)}`;
    const reqKey = `${this.service}/${key}`;
    if (ctx.requestCache.has(reqKey)) {
      this.#key(ctx, 'request_cache');
      return ctx.requestCache.get(reqKey);
    }
    const own = this.deadline(op);
    const min = args.productId === undefined ? undefined : ctx.minVersion(this.service, args.productId);
    const p = (async () => {
      const ttl = this.options.cacheTtlMs[op];
      if (ttl) {
        const hit = this.cache.get(key);
        if (hit && (min === undefined || (hit.version ?? 0) >= min)) {
          this.#key(ctx, 'shared_cache');
          return hit.value;
        }
      }
      let work;
      if (this.options.coalescing && min === undefined) {
        // The shared call runs on the operation's own deadline: one impatient
        // caller must not cut it short for everyone else who joined it.
        const { promise, shared } = this.flight.do(key, () => this.#fetch(ctx, op, args, own));
        this.#key(ctx, shared ? 'coalesced' : 'fetched');
        work = promise;
      } else {
        this.#key(ctx, 'fetched');
        work = this.#fetch(ctx, op, args, ctx.budget.deadlineFor(own));
      }
      const body = await withDeadline(work, ctx.budget.deadlineFor(own), this.timers, `${this.service}.${op}`);
      return body;
    })();
    p.catch(() => {});
    ctx.requestCache.set(reqKey, p);
    return p;
  }

  /**
   * A write (POST): never cached or coalesced. It may be retried only
   * because it carries an idempotency key the service deduplicates on.
   * @param {import('./context.js').RequestContext} ctx
   * @param {string} op @param {object} args
   * @returns {Promise<object>}
   */
  write(ctx, op, args) {
    this.#key(ctx, 'fetched');
    const ms = ctx.budget.deadlineFor(this.deadline(op));
    return withDeadline(this.#fetch(ctx, op, args, ms), ms, this.timers, `${this.service}.${op}`);
  }

  /**
   * After a write: drops this instance's cached copy of one batch key if it
   * is older than `version` (other instances keep theirs).
   * @param {string} op @param {string} id @param {number} version the version the write produced
   */
  invalidate(op, id, version) {
    this.cache.invalidate(`${op}#${id}`, version, this.options.cacheTtlMs[op]);
  }

  /** The same for the answer of a non-batch operation. @param {string} op @param {object} args @param {number} version */
  invalidateCall(op, args, version) {
    this.cache.invalidate(`${op}?${argsKey(args)}`, version, this.options.cacheTtlMs[op]);
  }

  // ---------------------------------------------------------------- batched keys

  /**
   * Loads many keys of a batch operation (catalog.getMany, pricing.getMany,
   * reviews.summaries). Unknown ids come back as null.
   * @param {import('./context.js').RequestContext} ctx
   * @param {string} op @param {string[]} ids
   * @returns {Promise<Array<object|null>>} aligned with ids
   */
  loadMany(ctx, op, ids) {
    return Promise.all(ids.map((id) => this.load(ctx, op, id)));
  }

  /**
   * @param {import('./context.js').RequestContext} ctx
   * @param {string} op @param {string} id
   * @returns {Promise<object|null>}
   */
  load(ctx, op, id) {
    const reqKey = `${this.service}/${op}#${id}`;
    if (ctx.requestCache.has(reqKey)) {
      this.#key(ctx, 'request_cache');
      return ctx.requestCache.get(reqKey);
    }
    const p = this.#loadKey(ctx, op, id);
    p.catch(() => {});
    ctx.requestCache.set(reqKey, p);
    return p;
  }

  #loadKey(ctx, op, id) {
    const key = `${op}#${id}`;
    const own = this.deadline(op);
    const min = ctx.minVersion(this.service, id);
    if (this.options.cacheTtlMs[op]) {
      const hit = this.cache.get(key);
      // A read-your-writes token newer than the cached copy bypasses the cache.
      if (hit && (min === undefined || (hit.version ?? 0) >= min)) {
        this.#key(ctx, 'shared_cache');
        return Promise.resolve(hit.value);
      }
    }
    let p;
    if (this.options.coalescing && min === undefined && this.keyInflight.has(key)) {
      this.#key(ctx, 'coalesced');
      p = this.keyInflight.get(key);
    } else {
      this.#key(ctx, 'fetched');
      p = this.#enqueue(ctx, op, id);
    }
    return withDeadline(p, ctx.budget.deadlineFor(own), this.timers, `${this.service}.${op}`);
  }

  #enqueue(ctx, op, id) {
    let resolve;
    let reject;
    const promise = new Promise((res, rej) => {
      resolve = res;
      reject = rej;
    });
    promise.catch(() => {});
    const key = `${op}#${id}`;
    const deferred = { resolve, reject, promise };
    if (this.options.coalescing) this.keyInflight.set(key, promise);
    if (!this.options.batching) {
      this.#fetchBatch(ctx, op, [id], new Map([[id, deferred]]));
      return promise;
    }
    // DataLoader: collect every key asked for in this tick, flush once.
    const batchKey = `${this.service}/${op}`;
    let batch = ctx.pending.get(batchKey);
    if (!batch) {
      batch = new Map();
      ctx.pending.set(batchKey, batch);
      this.timers.defer(() => {
        ctx.pending.delete(batchKey);
        const ids = [...batch.keys()];
        for (let i = 0; i < ids.length; i += this.options.maxBatch) {
          const chunk = ids.slice(i, i + this.options.maxBatch);
          this.#fetchBatch(ctx, op, chunk, new Map(chunk.map((k) => [k, batch.get(k)])));
        }
      });
    }
    batch.set(id, deferred);
    return promise;
  }

  #fetchBatch(ctx, op, ids, deferreds) {
    const field = OPS[this.service][op].batch;
    const own = this.deadline(op);
    const ttl = this.options.cacheTtlMs[op];
    const deadline = this.options.coalescing ? own : ctx.budget.deadlineFor(own);
    const forget = (id) => {
      const key = `${op}#${id}`;
      if (this.keyInflight.get(key) === deferreds.get(id).promise) this.keyInflight.delete(key);
    };
    this.#fetch(ctx, op, { [field]: ids }, deadline).then((body) => {
      // By id, not by position: the answer is sorted and skips unknown ids.
      const byId = new Map(body.items.map((item) => [item.productId ?? item.id, item]));
      for (const id of ids) {
        const value = byId.get(id) ?? null;
        if (ttl && value) this.cache.set(`${op}#${id}`, value, ttl, value.version);
        forget(id);
        deferreds.get(id).resolve(value);
      }
    }, (err) => {
      for (const id of ids) {
        forget(id);
        deferreds.get(id).reject(err);
      }
    });
  }

  // ---------------------------------------------------------------- the wire

  async #fetch(ctx, op, args, deadlineMs) {
    const end = this.timers.now() + deadlineMs;
    const retry = this.options.retry;
    this.retryBudget?.deposit();
    for (let attempt = 0; ; attempt++) {
      try {
        const body = await this.#attempt(ctx, op, args, end - this.timers.now());
        const ttl = this.options.cacheTtlMs[op];
        if (ttl && !OPS[this.service][op].batch) this.cache.set(`${op}?${argsKey(args)}`, body, ttl, body.version);
        return body;
      } catch (err) {
        if (!(err instanceof DownstreamError) || !err.retryable || !retry || attempt >= retry.attempts) throw err;
        const backoff = fullJitter(attempt, this.rand, retry);
        // A retry that cannot finish inside the deadline only adds load.
        if (end - this.timers.now() < backoff + retry.minUsefulMs) {
          this.metrics?.retries.inc({ bff: this.bff, downstream: this.service, result: 'no_time' });
          throw err;
        }
        if (!this.retryBudget.withdraw()) {
          this.metrics?.retries.inc({ bff: this.bff, downstream: this.service, result: 'budget_exhausted' });
          throw err;
        }
        this.metrics?.retries.inc({ bff: this.bff, downstream: this.service, result: 'retried' });
        this.stats.retries++;
        ctx.stats.retries++;
        await this.timers.sleep(backoff);
      }
    }
  }

  async #attempt(ctx, op, args, ms) {
    const labels = { bff: this.bff, downstream: this.service };
    if (!(ms > 0)) throw new DownstreamError('deadline', `${this.service}.${op}: no time left`, { service: this.service });
    const started = this.timers.now();
    const ac = new AbortController();
    let release = null;
    if (this.limiter) {
      try {
        release = await withDeadline(this.limiter.acquire(ac.signal), ms, this.timers, `${this.service} slot`);
      } catch (err) {
        ac.abort();
        if (err.code === 'overloaded') this.metrics?.rejected.inc({ ...labels, reason: 'limit' });
        throw err;
      }
    }
    if (this.breaker && !this.breaker.allow()) {
      release?.();
      this.metrics?.rejected.inc({ ...labels, reason: 'circuit_open' });
      throw new DownstreamError('circuit_open', `${this.service}: circuit open`, { service: this.service });
    }
    const generation = this.breaker?.generation;
    this.stats.calls++;
    ctx.stats.calls++;
    this.inFlight++;
    let result = 'ok';
    let failure = false;
    try {
      const left = ms - (this.timers.now() - started);
      const { body } = await withDeadline(
        this.transport.request(this.service, op, args, { signal: ac.signal, headers: { 'x-request-id': ctx.requestId } }),
        left, this.timers, `${this.service}.${op}`);
      if (this.options.checkContracts) {
        const broken = checkContract(`${this.service}.${op}`, body);
        if (broken.length > 0) {
          this.metrics?.contract.inc({ ...labels, op });
          throw new DownstreamError('contract', `${this.service}.${op} broke its contract: ${broken.join('; ')}`, { service: this.service });
        }
      }
      return body;
    } catch (err) {
      ac.abort();
      const e = err instanceof DownstreamError ? err : new DownstreamError('bad_status', String(err?.message ?? err), { service: this.service });
      result = e.code;
      failure = e.countsAsFailure;
      throw e;
    } finally {
      this.inFlight--;
      release?.();
      this.breaker?.record(!failure, generation);
      this.metrics?.calls.inc({ ...labels, op, result });
      this.metrics?.latency.observe(labels, (this.timers.now() - started) / 1000);
    }
  }
}

/**
 * One ServiceClient per downstream, for one BFF instance (caches,
 * singleflight maps, limiters and breakers are per instance).
 * @param {object} o
 * @param {{request: Function}} o.transport
 * @param {object} o.timers
 * @param {string} o.bff label: mobile, web, gateway
 * @param {Record<string, Record<string, number>>} o.deadlines service -> op -> ms
 * @param {object} [o.options] FULL or NAIVE, plus cacheTtlMs: service -> op -> ms
 * @param {object} [o.metrics]
 * @param {() => number} [o.rand]
 * @returns {Record<string, ServiceClient>}
 */
export function createClients({ transport, timers, bff, deadlines, options = FULL, metrics = null, rand = Math.random }) {
  const { cacheTtlMs = {}, ...rest } = options;
  return Object.fromEntries(Object.keys(OPS).map((service) => [service, new ServiceClient({
    service, transport, timers, bff, metrics, rand,
    deadlines: deadlines[service] ?? {},
    options: { ...rest, cacheTtlMs: cacheTtlMs[service] ?? {} },
  })]));
}
