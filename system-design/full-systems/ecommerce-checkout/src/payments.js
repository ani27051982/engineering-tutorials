/**
 * Payments: two fake card processors and the gateway that talks to them.
 *
 * A `PaymentProvider` keeps authorizations by idempotency key, like real
 * processors do (Stripe, Adyen and others accept an idempotency key or a
 * merchant reference and return the first result on a retry):
 *
 *   authorize(key, amount)   hold money on the card; same key, same auth
 *   capture(authId, capKey, amount)  take (part of) the held money; one
 *                            capture per shipment, idempotent by capKey
 *   void(key)                release what is not captured; for a key with
 *                            no auth yet it leaves a tombstone, so a late
 *                            authorize with that key is refused
 *   status(key)              what happened to that key
 *
 * Faults are injected per call by a `faults(now, op)` function: `ok`,
 * `slow` (extra latency), `lost-response` (the processor did it, the
 * answer never arrives: the dangerous one), `lost-request` (it never got
 * there) and `error` (a fast 503: definitely not done).
 *
 * The `PaymentGateway` is the checkout's side:
 * - every call has a timeout;
 * - after a timeout it **queries the status** by idempotency key before
 *   doing anything else: authorized means done; not found means the
 *   first processor is **fenced** (a void by key leaves a tombstone) and
 *   only then is the request retried or sent to the second processor;
 *   still unknown means give up, and void by key so a late auth cannot
 *   leave a hold on the card;
 * - a **circuit breaker** per processor sends new checkouts straight to
 *   the second processor while the first is failing;
 * - captures and voids are retried with backoff until they succeed (they
 *   are idempotent).
 * The switches (`statusQuery`, `fallback`, `voidOnGiveUp`, `breaker`)
 * turn each piece off for the comparisons; a blind retry on the second
 * processor after a timeout is how a shopper gets charged twice.
 * @module payments
 *
 * Author: Animesh Kumar Dubey
 */

export class PaymentProvider {
  /**
   * @param {object} o
   * @param {string} o.name
   * @param {{now(): number, after(ms: number, fn: Function): any}} o.clock
   * @param {() => number} [o.latencyMs] round-trip time of one call
   * @param {(now: number, op: string) => {mode: string, extraMs?: number}} [o.faults]
   * @param {number} [o.authTtlMs] an uncaptured authorization lapses after this (7 days)
   */
  constructor({ name, clock, latencyMs = () => 1, faults = () => ({ mode: 'ok' }), authTtlMs = 7 * 24 * 3600_000 }) {
    Object.assign(this, { name, clock, latencyMs, faults, authTtlMs });
    this.auths = new Map(); // key -> auth
    this.byId = new Map();
    this.tombstones = new Set();
    this.captures = new Map(); // capKey -> amount
    this.seq = 0;
    this.stats = { calls: 0, authorized: 0, declined: 0, refused: 0, captures: 0, voids: 0, lostResponses: 0, lostRequests: 0, errors: 0 };
  }

  /** Runs `op` at the processor after half the round trip, answers after the rest. */
  #call(opName, op, cb) {
    this.stats.calls++;
    const f = this.faults(this.clock.now(), opName) ?? { mode: 'ok' };
    const rtt = this.latencyMs() + (f.extraMs ?? 0);
    if (f.mode === 'error') {
      this.stats.errors++;
      this.clock.after(Math.min(rtt, 20), () => cb(Object.assign(new Error('503 from processor'), { code: 'PROVIDER_ERROR' })));
      return;
    }
    if (f.mode === 'lost-request') {
      this.stats.lostRequests++;
      return; // never executed, never answered: the caller's timeout fires
    }
    this.clock.after(rtt / 2, () => {
      const out = op();
      if (f.mode === 'lost-response') {
        this.stats.lostResponses++;
        return; // executed, but the answer is lost
      }
      this.clock.after(rtt / 2, () => cb(null, out));
    });
  }

  authorize({ key, amountCents, card = 'ok' }, cb) {
    this.#call('authorize', () => {
      const existing = this.auths.get(key);
      if (existing) return { ...existing, replay: true };
      if (this.tombstones.has(key)) {
        this.stats.refused++;
        return { status: 'voided', key };
      }
      if (card === 'declined') {
        this.stats.declined++;
        const d = { status: 'declined', key };
        this.auths.set(key, d);
        return { ...d };
      }
      const auth = { authId: `${this.name}-auth-${++this.seq}`, key, provider: this.name, amountCents, capturedCents: 0, voidedCents: 0, status: 'authorized', at: this.clock.now() };
      this.auths.set(key, auth);
      this.byId.set(auth.authId, auth);
      this.stats.authorized++;
      return { ...auth };
    }, cb);
  }

  capture({ authId, captureKey, amountCents }, cb) {
    this.#call('capture', () => {
      if (this.captures.has(captureKey)) return { status: 'captured', replay: true, amountCents: this.captures.get(captureKey) };
      const a = this.byId.get(authId);
      if (!a || a.status === 'voided' || a.status === 'expired') return { status: 'refused', reason: a ? a.status : 'unknown auth' };
      const left = a.amountCents - a.capturedCents - a.voidedCents;
      if (amountCents > left) return { status: 'refused', reason: 'more than authorized' };
      a.capturedCents += amountCents;
      if (a.capturedCents + a.voidedCents === a.amountCents) a.status = a.voidedCents ? 'partially_voided' : 'captured';
      else a.status = 'partially_captured';
      this.captures.set(captureKey, amountCents);
      this.stats.captures++;
      return { status: 'captured', amountCents };
    }, cb);
  }

  void({ key }, cb) {
    this.#call('void', () => {
      const a = this.auths.get(key);
      if (!a) {
        this.tombstones.add(key);
        return { status: 'tombstoned' };
      }
      if (a.status === 'declined') return { status: 'declined' };
      const left = a.amountCents - a.capturedCents - a.voidedCents;
      if (left > 0) {
        a.voidedCents += left;
        a.status = a.capturedCents ? 'partially_voided' : 'voided';
        this.stats.voids++;
      }
      return { status: a.status };
    }, cb);
  }

  status({ key }, cb) {
    this.#call('status', () => {
      const a = this.auths.get(key);
      if (a) return { ...a };
      return { status: this.tombstones.has(key) ? 'voided' : 'not_found', key };
    }, cb);
  }

  /** Lapses authorizations older than authTtlMs (the issuer releases the hold). */
  expireAuths() {
    const now = this.clock.now();
    let n = 0;
    for (const a of this.byId.values()) {
      if ((a.status === 'authorized' || a.status === 'partially_captured') && now - a.at >= this.authTtlMs) {
        a.status = 'expired';
        n++;
      }
    }
    return n;
  }

  /**
   * Money still held on cards: authorized, neither captured nor voided.
   * @returns {{count: number, cents: number}}
   */
  openHolds() {
    let count = 0;
    let cents = 0;
    for (const a of this.byId.values()) {
      const left = a.amountCents - a.capturedCents - a.voidedCents;
      if (left > 0 && a.status !== 'expired') {
        count++;
        cents += left;
      }
    }
    return { count, cents };
  }
}

/** A count-based circuit breaker over the last `window` calls. */
export class CircuitBreaker {
  constructor({ clock, window = 20, minCalls = 10, failureRatio = 0.5, openMs = 10_000 }) {
    Object.assign(this, { clock, window, minCalls, failureRatio, openMs });
    this.results = [];
    this.openedAt = null;
    this.trips = 0;
    this.probing = false;
  }

  get state() {
    if (this.openedAt === null) return 'closed';
    return this.clock.now() - this.openedAt >= this.openMs ? 'half-open' : 'open';
  }

  /** @returns {boolean} may a call go through now */
  allow() {
    const s = this.state;
    if (s === 'closed') return true;
    if (s === 'half-open' && !this.probing) {
      this.probing = true;
      return true;
    }
    return false;
  }

  record(ok) {
    if (this.state !== 'closed') {
      this.probing = false;
      if (ok) {
        this.openedAt = null;
        this.results = [];
      } else this.openedAt = this.clock.now();
      return;
    }
    this.results.push(ok);
    if (this.results.length > this.window) this.results.shift();
    const fails = this.results.filter((x) => !x).length;
    if (this.results.length >= this.minCalls && fails / this.results.length >= this.failureRatio) {
      this.openedAt = this.clock.now();
      this.trips++;
    }
  }
}

export class PaymentGateway {
  /**
   * @param {object} o
   * @param {PaymentProvider[]} o.providers primary first
   * @param {{now(): number, after(ms: number, fn: Function): any, cancel(h: any): void}} o.clock
   * @param {number} [o.timeoutMs] per call
   * @param {boolean} [o.statusQuery] after a timeout, ask before retrying
   * @param {boolean} [o.fallback] use the second processor
   * @param {boolean} [o.voidOnGiveUp] void by key when the outcome stays unknown
   * @param {boolean} [o.breaker]
   * @param {(event: object) => void} [o.log]
   */
  constructor({ providers, clock, timeoutMs = 2000, statusQuery = true, fallback = true, voidOnGiveUp = true, breaker = true, log = () => {} }) {
    Object.assign(this, { providers, clock, timeoutMs, statusQuery, fallback, voidOnGiveUp, log });
    this.breakers = new Map(providers.map((p) => [p.name, breaker ? new CircuitBreaker({ clock }) : null]));
    this.stats = { attempts: 0, timeouts: 0, statusQueries: 0, fallbacks: 0, fenced: 0, unknown: 0, unavailable: 0, declined: 0, authorized: 0, captures: 0, captureRetries: 0, voids: 0, voidRetries: 0, byProvider: {} };
    for (const p of providers) this.stats.byProvider[p.name] = { authorize: { ok: 0, timeout: 0, error: 0 } };
  }

  /** One call with a timeout; `cb(err, result)`, err.code 'TIMEOUT' on timeout. */
  #timed(provider, op, args, cb) {
    let done = false;
    const timer = this.clock.after(this.timeoutMs, () => {
      if (done) return;
      done = true;
      cb(Object.assign(new Error(`${provider.name} ${op} timed out`), { code: 'TIMEOUT' }));
    });
    provider[op](args, (err, r) => {
      if (done) return; // the answer came after we gave up on it
      done = true;
      this.clock.cancel(timer);
      cb(err, r);
    });
  }

  #pick(exclude) {
    const usable = this.providers.filter((p) => !exclude.includes(p.name));
    if (usable.length === 0) return null;
    if (!this.fallback) return exclude.length === 0 ? this.providers[0] : null;
    const healthy = usable.find((p) => this.breakers.get(p.name)?.allow() ?? true);
    return healthy ?? usable[0];
  }

  #record(p, ok) {
    this.breakers.get(p.name)?.record(ok);
  }

  /**
   * Authorizes `amountCents` for a checkout.
   * @param {{key: string, amountCents: number, card?: string, requestId?: string}} req
   * @param {(err: Error|null, auth?: {provider: string, authId: string, key: string, amountCents: number}) => void} cb
   *   err.code: DECLINED, PAYMENT_UNAVAILABLE (nothing held) or PAYMENT_UNKNOWN (voided by key)
   */
  authorize(req, cb) {
    const tried = [];
    let sameRetries = 0;
    const fail = (code, msg) => cb(Object.assign(new Error(msg ?? code), { code }));
    const attempt = (p, key) => {
      this.stats.attempts++;
      const ps = this.stats.byProvider[p.name].authorize;
      this.#timed(p, 'authorize', { key, amountCents: req.amountCents, card: req.card }, (err, r) => {
        if (!err) {
          ps.ok++;
          this.#record(p, true);
          if (r.status === 'authorized') {
            this.stats.authorized++;
            return cb(null, { provider: p.name, authId: r.authId, key, amountCents: r.amountCents });
          }
          if (r.status === 'declined') {
            this.stats.declined++;
            return fail('DECLINED', 'card declined');
          }
          return next(p, 'refused');
        }
        if (err.code === 'TIMEOUT') {
          ps.timeout++;
          this.stats.timeouts++;
          this.#record(p, false);
          if (!this.statusQuery) {
            // Blind retry: on the other processor with a new key (double
            // charge if the first one went through), or the same one.
            if (this.fallback && this.#pick([...tried, p.name])) return next(p, 'timeout', true);
            if (sameRetries++ < 1) return attempt(p, key);
            return giveUp(p, key);
          }
          return query(p, key, 0);
        }
        ps.error++;
        this.#record(p, false);
        next(p, 'error');
      });
    };
    const query = (p, key, n) => {
      this.stats.statusQueries++;
      this.#timed(p, 'status', { key }, (err, s) => {
        if (err) return n < 1 ? this.clock.after(100, () => query(p, key, n + 1)) : giveUp(p, key);
        if (s.status === 'authorized') {
          this.stats.authorized++;
          return cb(null, { provider: p.name, authId: s.authId, key, amountCents: s.amountCents });
        }
        if (s.status === 'declined') {
          this.stats.declined++;
          return fail('DECLINED', 'card declined');
        }
        // Not found: fence this processor before trying anything else, so
        // a request still in flight cannot authorize later.
        this.stats.fenced++;
        this.#timed(p, 'void', { key }, () => next(p, 'not_found'));
      });
    };
    const next = (p, why, blind = false) => {
      tried.push(p.name);
      const q = this.#pick(tried);
      if (q) {
        this.stats.fallbacks++;
        this.log({ msg: 'payment fallback', from: p.name, to: q.name, why, blind });
        return attempt(q, `${req.key}@${q.name}`);
      }
      // Not found (and fenced) or a fast error: nothing is held at p, so
      // one retry there with a fresh key is safe.
      if ((why === 'not_found' || why === 'error') && sameRetries++ < 1) return this.clock.after(200, () => attempt(p, `${req.key}@${p.name}.r`));
      this.stats.unavailable++;
      fail('PAYMENT_UNAVAILABLE', `no processor authorized (${why})`);
    };
    const giveUp = (p, key) => {
      this.stats.unknown++;
      if (this.voidOnGiveUp) this.#voidUntilDone(p, key);
      fail('PAYMENT_UNKNOWN', 'payment outcome unknown; voided by key');
    };
    const first = this.#pick([]);
    if (!first) return fail('PAYMENT_UNAVAILABLE', 'no processor');
    attempt(first, `${req.key}@${first.name}`);
  }

  /** Retries `op` with exponential backoff until it answers (idempotent ops only). */
  #untilDone(p, op, args, onRetry, cb, attempt = 0) {
    this.#timed(p, op, args, (err, r) => {
      if (!err) return cb(null, r);
      onRetry();
      const wait = Math.min(30_000, 200 * 2 ** attempt);
      this.clock.after(wait, () => this.#untilDone(p, op, args, onRetry, cb, attempt + 1));
    });
  }

  #voidUntilDone(p, key, cb = () => {}) {
    this.stats.voids++;
    this.#untilDone(p, 'void', { key }, () => this.stats.voidRetries++, cb);
  }

  /** Voids what is left of an authorization (compensation). */
  void(auth, cb) {
    const p = this.providers.find((x) => x.name === auth.provider);
    this.#voidUntilDone(p, auth.key, cb);
  }

  /** Captures part of an authorization (one shipment). */
  capture(auth, captureKey, amountCents, cb) {
    const p = this.providers.find((x) => x.name === auth.provider);
    this.stats.captures++;
    this.#untilDone(p, 'capture', { authId: auth.authId, captureKey, amountCents }, () => this.stats.captureRetries++, cb);
  }

  /** Open holds over every processor. */
  openHolds() {
    const t = { count: 0, cents: 0 };
    for (const p of this.providers) {
      const h = p.openHolds();
      t.count += h.count;
      t.cents += h.cents;
    }
    return t;
  }
}

/**
 * A fault schedule for a processor: `windows` of [fromMs, toMs, {lostResponse, lostRequest, error, slowMs}]
 * with probabilities, drawn from `rng`.
 * @param {() => number} rng
 * @param {[number, number, {lostResponse?: number, lostRequest?: number, error?: number, slowMs?: number}][]} windows
 */
export function faultSchedule(rng, windows) {
  return (now) => {
    for (const [from, to, f] of windows) {
      if (now < from || now >= to) continue;
      const u = rng();
      let acc = f.lostResponse ?? 0;
      if (u < acc) return { mode: 'lost-response', extraMs: f.slowMs ?? 0 };
      acc += f.lostRequest ?? 0;
      if (u < acc) return { mode: 'lost-request' };
      acc += f.error ?? 0;
      if (u < acc) return { mode: 'error' };
      return { mode: f.slowMs ? 'slow' : 'ok', extraMs: f.slowMs ?? 0 };
    }
    return { mode: 'ok' };
  };
}
