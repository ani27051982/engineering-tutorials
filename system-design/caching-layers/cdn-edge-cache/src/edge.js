/**
 * One caching node: an edge server inside a PoP, or a regional shield. The
 * same class is used at every tier; only its upstream differs (the next
 * tier, or the origin). It is a caching reverse proxy:
 *
 *   request -> [edge function] -> key -> lookup
 *     fresh                         -> HIT
 *     stale, within s-w-r           -> STALE now, one background refresh
 *     missing or too stale          -> one upstream request per key
 *                                      (request collapsing), with
 *                                      If-None-Match when a copy exists
 *        200 storable               -> store, MISS
 *        304                        -> refresh the copy, REVALIDATED
 *        not storable               -> PASS (and remember that for a while)
 *        5xx / timeout / refused    -> stale copy within stale-if-error,
 *                                      otherwise ERROR (the upstream's 5xx,
 *                                      502 or 504)
 *
 * Invalidation: purge one URL (every Vary variant), purge a surrogate key
 * (a tag the origin put on many objects), soft purge (mark stale instead of
 * delete), or purge everything. A purge also reaches the fills that are still
 * on their way, because their answer may be older than the purge.
 *
 * A running node never throws to its caller: every outcome is a response,
 * and `res.cache` says which path produced it (the simulation counts them).
 * A node marked down (`up = false`) throws an UpstreamError, like a
 * refused connection.
 * @module edge
 *
 * @author Animesh Kumar Dubey
 */

import { DEFAULT_IGNORED_PARAMS, DEFAULT_PATH_RULES, normaliseAcceptEncoding, normaliseUrl, variantKey } from './cache-key.js';
import { realTimers } from './clock.js';
import { cachePolicy, classify, parseVary, storability } from './http-cache.js';
import { ByteLru } from './lru.js';

/**
 * Request headers sent upstream; anything else (X-Forwarded-Host, ...) is
 * dropped, so it cannot change a cached answer. These can: the origin must
 * list the ones it uses in Vary, or answer `private`, because they are not
 * part of the key by themselves.
 */
export const FORWARDED_HEADERS = Object.freeze(['accept-encoding', 'authorization', 'cookie', 'x-user', 'x-variant', 'x-client-country', 'x-request-id', 'user-agent']);

/** Response headers never stored (per hop, or recomputed per answer). `Date` is kept: the lifetime of `Expires` is counted from it. */
const NOT_STORED = new Set(['age', 'x-cache', 'x-served-by', 'connection', 'keep-alive', 'transfer-encoding', 'content-length']);

/** Every way a request can end at one node. */
export const RESULTS = Object.freeze(['hit', 'stale', 'collapsed', 'revalidated', 'miss', 'pass', 'error', 'synthetic']);

/** A failed upstream call: timeout, connection refused or reset. */
export class UpstreamError extends Error {
  /** @param {string} message @param {'timeout'|'connect'|'reset'|'protocol'} kind */
  constructor(message, kind) {
    super(message);
    this.name = 'UpstreamError';
    this.kind = kind;
  }
}

const SEP = '\u0000';

/**
 * Keys with a mark that holds for a while (hit-for-pass, error backoff).
 * Any client can invent new URLs, so the number of marks is bounded: every
 * mark of one map lives equally long, so the oldest expires first, and it
 * is also the first to go when the map is full. A lost mark only costs a
 * request that waits, or one more try upstream.
 */
class Marks {
  constructor(max = 10_000) {
    this.max = max;
    this.map = new Map(); // key -> ms until which the mark holds, oldest first
  }

  get size() {
    return this.map.size;
  }

  set(key, until, now) {
    this.map.delete(key);
    this.map.set(key, until);
    for (const [k, t] of this.map) {
      if (t > now && this.map.size <= this.max) break;
      this.map.delete(k);
    }
  }

  /** @returns {boolean} whether the mark of this key still holds */
  holds(key, now) {
    return (this.map.get(key) ?? -1) > now;
  }

  delete(key) {
    this.map.delete(key);
  }
}

/** A byte length that works for Buffers, strings and the simulation's sized bodies. */
export function bodyBytes(body) {
  if (body == null) return 0;
  if (typeof body === 'string') return Buffer.byteLength(body);
  return body.byteLength ?? 0;
}

function headerBytes(headers) {
  let n = 0;
  for (const [k, v] of Object.entries(headers)) n += k.length + String(v).length + 4;
  return n;
}

/** Surrogate-Key: space separated tags (Fastly's spelling; others say Cache-Tag). */
export function parseSurrogateKeys(headers) {
  const v = headers['surrogate-key'] ?? headers['cache-tag'];
  return v ? [...new Set(String(v).split(/[\s,]+/).filter(Boolean))] : [];
}

/** Does an If-None-Match header match this ETag (weak comparison, RFC 9110 13.1.2)? */
export function etagMatches(ifNoneMatch, etag) {
  if (!ifNoneMatch || !etag) return false;
  const strip = (t) => t.trim().replace(/^W\//, '');
  if (ifNoneMatch.trim() === '*') return true;
  return ifNoneMatch.split(',').some((t) => strip(t) === strip(etag));
}

function zeroStats() {
  const s = Object.fromEntries(RESULTS.map((r) => [r, 0]));
  return Object.assign(s, {
    requests: 0, staleWhileRevalidate: 0, staleIfError: 0, upstreamRequests: 0, upstreamErrors: 0,
    upstreamNotModified: 0, fallbackUsed: 0, backgroundRefreshes: 0, clientNotModified: 0,
    bytesServed: 0, bytesFromUpstream: 0, purged: 0, softPurged: 0, refusedTooBig: 0,
  });
}

export class EdgeCache {
  /**
   * @param {object} o
   * @param {string} o.name node id, for example "fra-2" or "shield-eu"
   * @param {string} [o.tier] "edge" or "shield" (a metric label)
   * @param {string} [o.pop] PoP id (a metric label)
   * @param {(req: object, o: {signal: AbortSignal}) => Promise<object>} o.upstream the next tier or the origin; `signal` aborts when this node stops waiting
   * @param {((req: object) => Promise<object>)|null} [o.fallbackUpstream] used when the upstream cannot be reached (shield down: go to the origin)
   * @param {object} [o.timers]
   * @param {number} [o.maxBytes] cache size
   * @param {number} [o.maxObjectBytes] largest object kept
   * @param {boolean} [o.collapsing] one upstream request per key at a time
   * @param {boolean} [o.honourSwr] serve stale-while-revalidate
   * @param {boolean} [o.honourSie] serve stale-if-error
   * @param {number} [o.upstreamTimeoutMs] a tier must give up before the tier in front of it does, or its stale copy never arrives
   * @param {number} [o.passTtlMs] how long a "not storable" answer makes the key pass without waiting (hit-for-pass)
   * @param {number} [o.errorBackoffMs] after an upstream failure for a key, serve its stale copy without asking again for this long
   * @param {string[]} [o.ignoredParams] @param {object[]} [o.pathRules]
   * @param {Record<string, string>} [o.upstreamHeaders] added to every upstream request (origin auth)
   * @param {boolean} [o.stripSurrogateKeys] remove Surrogate-Key before answering (edges do; shields keep it for the edges)
   * @param {{onRequest?: Function, onResponse?: Function}|null} [o.functions] edge compute
   * @param {readonly string[]} [o.forwardHeaders] request headers sent upstream
   */
  constructor({
    name, tier = 'edge', pop = name, upstream, fallbackUpstream = null, timers = realTimers,
    maxBytes = 64 * 1024 * 1024, maxObjectBytes, collapsing = true, honourSwr = true, honourSie = true,
    upstreamTimeoutMs = 10_000, passTtlMs = 5_000, errorBackoffMs = 1_000, ignoredParams = DEFAULT_IGNORED_PARAMS,
    pathRules = DEFAULT_PATH_RULES, upstreamHeaders = {}, stripSurrogateKeys = tier === 'edge', functions = null,
    forwardHeaders = FORWARDED_HEADERS,
  }) {
    Object.assign(this, { name, tier, pop, upstream, fallbackUpstream, timers, collapsing, honourSwr, honourSie, upstreamTimeoutMs, passTtlMs, errorBackoffMs, upstreamHeaders, stripSurrogateKeys, functions, forwardHeaders });
    this.keyOptions = { ignoredParams, pathRules };
    this.store = new ByteLru({ maxBytes, maxObjectBytes, onEvict: (k, entry) => this.#unindex(k, entry) });
    this.primaries = new Map(); // primary key -> {vary: string[], variants: Set<storeKey>}
    this.tags = new Map(); // surrogate key -> Set<storeKey>
    this.flights = new Map(); // storeKey -> Promise<outcome> (request collapsing)
    this.fills = new Set(); // every fill on its way, with the purges that arrived meanwhile
    this.passUntil = new Marks(); // primary key (hit-for-pass)
    this.refreshing = new Set(); // storeKeys with a background refresh running
    this.failedUntil = new Marks(); // storeKey: upstream failed recently, do not hammer it
    this.up = true;
    this.stats = zeroStats();
  }

  /** The primary cache key of a request. */
  keyOf(req) {
    return normaliseUrl(req.host, req.url, this.keyOptions).key;
  }

  /**
   * Answers one request.
   * @param {{method: string, host: string, url: string, headers: Record<string, string>, id?: string}} req
   * @returns {Promise<{status: number, headers: Record<string, string>, body: any, cache: string}>}
   */
  async handle(req, depth = 0) {
    // A crashed node refuses connections: its caller sees an UpstreamError.
    if (!this.up) throw new UpstreamError(`${this.name} is down`, 'connect');
    if (depth === 0) this.stats.requests++;
    if (this.functions?.onRequest && depth === 0) {
      const early = this.functions.onRequest(req, { now: this.timers.now(), node: this });
      if (early) return this.#finish(req, { ...early, cache: 'synthetic' });
    }
    if (req.method !== 'GET' && req.method !== 'HEAD') return this.#pass(req);
    const primary = this.keyOf(req);
    const now = this.timers.now();
    if (this.passUntil.holds(primary, now)) return this.#pass(req);
    const rec = this.primaries.get(primary);
    const variant = variantKey(rec ? rec.vary : [], req.headers);
    const storeKey = primary + SEP + variant;
    const entry = rec ? this.store.get(storeKey) : undefined;
    if (entry) {
      const c = classify(entry, now, this);
      if (c.state === 'fresh') return this.#serve(req, entry, 'hit');
      if (c.ifError && c.state === 'stale' && this.failedUntil.holds(storeKey, now)) {
        // The upstream failed for this key a moment ago: serve stale at once
        // instead of sending every request to a dead origin.
        this.stats.staleIfError++;
        return this.#serve(req, entry, 'stale');
      }
      if (c.state === 'stale-while-revalidate') {
        this.stats.staleWhileRevalidate++;
        this.#refreshInBackground(req, primary, storeKey, entry);
        return this.#serve(req, entry, 'stale');
      }
    }
    return this.#fetchAndServe(req, primary, storeKey, entry, depth);
  }

  async #fetchAndServe(req, primary, storeKey, entry, depth) {
    let flight = this.collapsing ? this.flights.get(storeKey) : undefined;
    const waiter = flight !== undefined;
    if (!waiter) flight = this.#startFill(req, primary, storeKey, entry);
    const out = await flight;
    if (out.kind === 'stored' || out.kind === 'revalidated') {
      if (!waiter) return this.#serve(req, out.entry, out.kind === 'stored' ? 'miss' : 'revalidated', out.upstreamCache);
      // A waiter only shares the answer when it is the same variant, and when
      // no purge arrived meanwhile: it may have come after the purge, and
      // must not get an answer from before it.
      if (!out.purged && variantKey(out.entry.vary, req.headers) === out.entry.variant) return this.#serve(req, out.entry, 'collapsed');
      if (depth < 2) return this.handle(req, depth + 1);
      return this.#pass(req);
    }
    if (out.kind === 'pass') {
      // Never hand one user's private answer to the requests that waited on it.
      if (waiter) return this.#pass(req);
      return this.#finish(req, { ...out.res, cache: 'pass' });
    }
    // Upstream failed: the stale copy, if the response allows it.
    const own = entry ?? this.store.peek(storeKey);
    if (own && classify(own, this.timers.now(), this).ifError) {
      this.stats.staleIfError++;
      return this.#serve(req, own, 'stale');
    }
    return this.#finish(req, { ...this.#errorResponse(out), cache: 'error' });
  }

  #startFill(req, primary, storeKey, entry) {
    const flight = this.#fill(req, primary, entry);
    if (this.collapsing) this.flights.set(storeKey, flight);
    flight.then((out) => {
      if (this.flights.get(storeKey) === flight) this.flights.delete(storeKey);
      if (out.kind === 'error' && this.errorBackoffMs > 0) this.failedUntil.set(storeKey, this.timers.now() + this.errorBackoffMs, this.timers.now());
      else this.failedUntil.delete(storeKey);
    });
    return flight;
  }

  #refreshInBackground(req, primary, storeKey, entry) {
    if (this.refreshing.has(storeKey) || this.flights.has(storeKey)) return;
    if (this.failedUntil.holds(storeKey, this.timers.now())) return; // upstream failing: back off
    this.refreshing.add(storeKey);
    this.stats.backgroundRefreshes++;
    this.#startFill(req, primary, storeKey, entry).then(() => this.refreshing.delete(storeKey));
  }

  /** The request sent upstream: allowed headers only, normalised, with the cache's own validator. */
  #upstreamRequest(req, entry, { conditional }) {
    const headers = { ...this.upstreamHeaders };
    for (const h of this.forwardHeaders) if (req.headers[h] !== undefined) headers[h] = req.headers[h];
    // The origin only ever sees the two encodings the cache keys on.
    headers['accept-encoding'] = normaliseAcceptEncoding(req.headers['accept-encoding']);
    if (conditional && entry?.headers.etag) headers['if-none-match'] = entry.headers.etag;
    if (!conditional && req.headers['if-none-match']) headers['if-none-match'] = req.headers['if-none-match'];
    if (req.method !== 'GET' && req.method !== 'HEAD') {
      // Never cached, so the target goes on as typed and the body keeps its type.
      if (req.headers['content-type'] !== undefined) headers['content-type'] = req.headers['content-type'];
      return { method: req.method, host: req.host, url: req.url, headers, id: req.id, body: req.body };
    }
    // Ask exactly the question the key stands for. With the URL as typed,
    // `/%61rticles/7` (a 404 at the origin) or `?utm_source=<anything>` could
    // put its answer under the key of the clean URL.
    const url = normaliseUrl(req.host, req.url, this.keyOptions).target;
    return { method: 'GET', host: req.host, url, headers, id: req.id, body: req.body };
  }

  async #callUpstream(upReq) {
    this.stats.upstreamRequests++;
    try {
      return await this.#withTimeout((o) => this.upstream(upReq, o));
    } catch (err) {
      // A GET may be sent again. Anything else only when the connection was
      // refused: after a reset the origin may already have done the work.
      const again = upReq.method === 'GET' ? err.kind !== 'timeout' : err.kind === 'connect';
      if (this.fallbackUpstream && err instanceof UpstreamError && again) {
        this.stats.fallbackUsed++;
        return await this.#withTimeout((o) => this.fallbackUpstream(upReq, o));
      }
      throw err;
    }
  }

  /** Waits for an upstream call, but not for ever; a call given up is aborted, so it does not keep its connection. */
  #withTimeout(call) {
    const abort = new AbortController();
    return new Promise((resolve, reject) => {
      const answer = call({ signal: abort.signal });
      const t = this.timers.setTimeout(() => {
        reject(new UpstreamError(`${this.name}: upstream timeout after ${this.upstreamTimeoutMs} ms`, 'timeout'));
        abort.abort();
      }, this.upstreamTimeoutMs);
      answer.then((v) => {
        this.timers.clearTimeout(t);
        resolve(v);
      }, (e) => {
        this.timers.clearTimeout(t);
        reject(e instanceof UpstreamError ? e : new UpstreamError(String(e?.message ?? e), 'protocol'));
      });
    });
  }

  /** One upstream request for a key; resolves to an outcome and never rejects. */
  async #fill(req, primary, entry) {
    const fill = { purges: [] };
    this.fills.add(fill);
    try {
      return await this.#fetchInto(fill, req, primary, entry);
    } finally {
      this.fills.delete(fill);
    }
  }

  async #fetchInto(fill, req, primary, entry) {
    const upReq = this.#upstreamRequest(req, entry, { conditional: true });
    let res;
    try {
      res = await this.#callUpstream(upReq);
    } catch (error) {
      this.stats.upstreamErrors++;
      return { kind: 'error', error };
    }
    this.stats.bytesFromUpstream += bodyBytes(res.body);
    if (res.status >= 500) {
      this.stats.upstreamErrors++;
      return { kind: 'error', res };
    }
    const now = this.timers.now();
    if (res.status === 304 && entry) {
      this.stats.upstreamNotModified++;
      // Keep the body we have; take the new freshness headers (RFC 9111 4.3.4).
      const headers = { ...entry.headers };
      for (const [k, v] of Object.entries(res.headers)) if (!NOT_STORED.has(k)) headers[k] = v;
      const refreshed = { ...entry, headers, storedAt: now, policy: cachePolicy({ headers: { ...headers, age: res.headers.age } }) };
      const purged = this.#storeUnlessPurged(fill, primary, entry.vary, refreshed);
      return { kind: 'revalidated', purged, entry: refreshed, upstreamCache: { cache: res.headers['x-cache'], servedBy: res.headers['x-served-by'] } };
    }
    const s = storability(req, res);
    if (!s.ok) {
      // A response that may not be stored: later requests for this key go
      // straight through instead of queueing behind a collapsed fill.
      this.passUntil.set(primary, now + this.passTtlMs, now);
      this.#drop(primary);
      return { kind: 'pass', res: { ...res, headers: { ...res.headers } } };
    }
    const vary = parseVary(res.headers.vary);
    const headers = {};
    for (const [k, v] of Object.entries(res.headers)) if (!NOT_STORED.has(k)) headers[k] = v;
    const entryNew = {
      primary, vary, variant: variantKey(vary, req.headers), status: res.status, headers, body: res.body,
      storedAt: now, policy: cachePolicy(res), tags: parseSurrogateKeys(res.headers),
    };
    const purged = this.#storeUnlessPurged(fill, primary, vary, entryNew);
    return { kind: 'stored', purged, entry: entryNew, upstreamCache: { cache: res.headers['x-cache'], servedBy: res.headers['x-served-by'] } };
  }

  /**
   * Stores what a fill brought, unless a purge arrived while it was on its
   * way: the origin may have answered before the edit that the purge is
   * about, and nobody would purge that copy again. After a hard purge it is
   * not kept; after a soft one it is kept as a stale copy.
   * @returns {boolean} whether a purge covered it
   */
  #storeUnlessPurged(fill, primary, vary, entry) {
    const purges = fill.purges.filter((p) => p.covers(entry));
    if (purges.some((p) => !p.soft)) return true;
    if (purges.length > 0) {
      const now = this.timers.now();
      const newer = this.store.peek(primary + SEP + entry.variant);
      if (newer && classify(newer, now).state === 'fresh') return true; // fetched after the purge
      this.#expire(entry, now);
    }
    this.#store(primary, vary, entry);
    return purges.length > 0;
  }

  #store(primary, vary, entry) {
    const existing = this.primaries.get(primary);
    if (existing && existing.vary.join(',') !== vary.join(',')) {
      // The Vary header changed: the old variants were keyed on other headers.
      this.#drop(primary);
    }
    const storeKey = primary + SEP + entry.variant;
    const old = this.store.peek(storeKey);
    if (old) {
      // Also when the new copy turns out too big to keep: the old one is outdated.
      this.store.delete(storeKey);
      this.#unindex(storeKey, old);
    }
    entry.size = bodyBytes(entry.body) + headerBytes(entry.headers) + primary.length;
    if (!this.store.set(storeKey, entry, entry.size)) {
      this.stats.refusedTooBig++;
      return;
    }
    // Read the record only now: unindexing the old copy, or an eviction that made room, may have removed it.
    let rec = this.primaries.get(primary);
    if (!rec) {
      rec = { vary, variants: new Set() };
      this.primaries.set(primary, rec);
    }
    rec.variants.add(storeKey);
    for (const t of entry.tags) {
      if (!this.tags.has(t)) this.tags.set(t, new Set());
      this.tags.get(t).add(storeKey);
    }
  }

  #unindex(storeKey, entry) {
    const rec = this.primaries.get(entry.primary);
    if (rec) {
      rec.variants.delete(storeKey);
      if (rec.variants.size === 0) this.primaries.delete(entry.primary);
    }
    for (const t of entry.tags) {
      const set = this.tags.get(t);
      if (!set) continue;
      set.delete(storeKey);
      if (set.size === 0) this.tags.delete(t);
    }
  }

  /** Sends a request upstream without caching it. */
  async #pass(req) {
    let res;
    try {
      res = await this.#callUpstream(this.#upstreamRequest(req, null, { conditional: false }));
    } catch (error) {
      this.stats.upstreamErrors++;
      return this.#finish(req, { ...this.#errorResponse({ error }), cache: 'error' });
    }
    this.stats.bytesFromUpstream += bodyBytes(res.body);
    if (res.status >= 500) this.stats.upstreamErrors++;
    return this.#finish(req, { ...res, headers: { ...res.headers }, cache: res.status >= 500 ? 'error' : 'pass' });
  }

  #errorResponse(out) {
    if (out.res) return { status: out.res.status, headers: { ...out.res.headers }, body: out.res.body };
    const timeout = out.error?.kind === 'timeout';
    const body = `${timeout ? 'upstream timeout' : 'upstream unavailable'}\n`;
    return { status: timeout ? 504 : 502, headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' }, body };
  }

  /** An answer from a stored entry. */
  #serve(req, entry, cache, upstreamCache) {
    const headers = { ...entry.headers, age: String(Math.floor(classify(entry, this.timers.now(), this).ageSec)) };
    if (upstreamCache) {
      headers['x-cache'] = upstreamCache.cache;
      if (upstreamCache.servedBy) headers['x-served-by'] = upstreamCache.servedBy;
    }
    return this.#finish(req, { status: entry.status, headers, body: entry.body, cache, storedAt: entry.storedAt });
  }

  #finish(req, res) {
    this.stats[res.cache]++;
    const headers = res.headers;
    const upstreamCache = headers['x-cache'];
    const own = res.cache.toUpperCase();
    // Fastly-style X-Cache: the deeper tier first, this node last ("HIT, MISS").
    const chained = res.cache === 'miss' || res.cache === 'revalidated' || res.cache === 'pass' || res.cache === 'error';
    headers['x-cache'] = upstreamCache && chained ? `${upstreamCache}, ${own}` : own;
    headers['x-served-by'] = headers['x-served-by'] && chained ? `${headers['x-served-by']}, ${this.name}` : this.name;
    if (this.stripSurrogateKeys) {
      delete headers['surrogate-key'];
      delete headers['cache-tag'];
    }
    let out = { ...res, headers };
    if (this.functions?.onResponse) out = this.functions.onResponse(req, out) ?? out;
    if (out.status === 200 && etagMatches(req.headers['if-none-match'], out.headers.etag) && (req.method === 'GET' || req.method === 'HEAD') && out.cache !== 'pass') {
      this.stats.clientNotModified++;
      out = { ...out, status: 304, body: null };
    } else if (req.method === 'HEAD') {
      out = { ...out, body: null, contentLength: bodyBytes(out.body) }; // the size a GET would have
    }
    this.stats.bytesServed += bodyBytes(out.body);
    return out;
  }

  // -------------------------------------------------------------------------
  // Invalidation
  // -------------------------------------------------------------------------

  /** Removes (or soft-purges) every variant of one primary key. @returns {number} objects affected */
  purgeKey(primary, { soft = false } = {}) {
    this.#tellFills((entry) => entry.primary === primary, soft);
    return this.#drop(primary, soft);
  }

  #drop(primary, soft = false) {
    const rec = this.primaries.get(primary);
    return rec ? this.#purgeStoreKeys([...rec.variants], soft) : 0;
  }

  /** Notes a purge on every fill on its way; only its answer says which tags the object has. */
  #tellFills(covers, soft) {
    for (const f of this.fills) f.purges.push({ covers, soft });
  }

  /** @param {string} host @param {string} url @param {{soft?: boolean}} [o] */
  purgeUrl(host, url, o) {
    return this.purgeKey(normaliseUrl(host, url, this.keyOptions).key, o);
  }

  /** Every object tagged with this surrogate key. */
  purgeTag(tag, { soft = false } = {}) {
    this.#tellFills((entry) => entry.tags.includes(tag), soft);
    const set = this.tags.get(tag);
    return set ? this.#purgeStoreKeys([...set], soft) : 0;
  }

  purgeAll() {
    this.#tellFills(() => true, false);
    return this.#purgeStoreKeys([...this.store.keys()], false);
  }

  /**
   * Soft purge: the copy becomes stale now. It may still be served under
   * stale-while-revalidate / stale-if-error and revalidated with its ETag (a
   * cheap 304 when nothing changed), instead of a full fetch by every PoP.
   * Its Age jumps to the end of its lifetime, so the tier in front, which
   * counts the Age it receives, sees that this copy is not fresh either.
   */
  #expire(entry, now) {
    if (classify(entry, now).staleSec >= 0) return; // stale already: do not start its windows again
    entry.policy = { ...entry.policy, initialAgeSec: entry.policy.lifetimeSec };
    entry.storedAt = now;
  }

  #purgeStoreKeys(keys, soft) {
    let n = 0;
    const now = this.timers.now();
    for (const k of keys) {
      const e = this.store.peek(k);
      if (!e) continue;
      if (soft) {
        this.#expire(e, now);
        this.stats.softPurged++;
      } else {
        this.store.delete(k);
        this.#unindex(k, e);
        this.stats.purged++;
      }
      n++;
    }
    return n;
  }

  /** @returns {{objects: number, bytes: number, evictions: number, maxBytes: number}} */
  usage() {
    return { objects: this.store.size, bytes: this.store.bytes, evictions: this.store.evictions, maxBytes: this.store.maxBytes };
  }
}
