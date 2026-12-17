/**
 * HTTP caching rules for a SHARED cache (a CDN node), after RFC 9111
 * (HTTP Caching) and RFC 5861 (stale-while-revalidate, stale-if-error):
 *
 * - `parseCacheControl`: the Cache-Control header as an object.
 * - `storability`: may a shared cache keep this response at all?
 *   (`no-store`, `private`, `Vary: *`, `Authorization`, status codes).
 * - `freshnessLifetime`: how long it is fresh for a shared cache:
 *   `s-maxage` wins over `max-age`, which wins over `Expires`.
 * - `classify`: given a stored entry and the time now, is it fresh, stale
 *   but servable while a background revalidation runs, or must the cache
 *   ask upstream first (and may it fall back to the stale copy on error)?
 *
 * No heuristic freshness: a response without an explicit lifetime is only
 * stored when it has an ETag, and then it is revalidated on every use.
 * @module http-cache
 *
 * @author Animesh Kumar Dubey
 */

/** Directives whose value is a number of seconds. */
const DELTA = new Set(['max-age', 's-maxage', 'stale-while-revalidate', 'stale-if-error', 'min-fresh', 'max-stale']);

/**
 * @param {string|undefined} value the Cache-Control header
 * @returns {Record<string, number|true>} lower-case directive names; a
 *   number for the delta-seconds directives (an invalid number reads as 0,
 *   which makes the response stale at once: the safe reading)
 */
export function parseCacheControl(value) {
  const out = {};
  if (!value) return out;
  for (const part of String(value).split(',')) {
    const eq = part.indexOf('=');
    const name = (eq === -1 ? part : part.slice(0, eq)).trim().toLowerCase();
    if (!name) continue;
    if (name in out) continue; // the first occurrence wins
    if (DELTA.has(name)) {
      const raw = eq === -1 ? '' : part.slice(eq + 1).trim().replace(/^"|"$/g, '');
      out[name] = /^\d{1,10}$/.test(raw) ? Number(raw) : 0;
    } else {
      out[name] = true;
    }
  }
  return out;
}

/** Status codes a cache may store when the response says how long (RFC 9110 section 15.1 "heuristically cacheable" plus 302/307 with explicit freshness). */
export const CACHEABLE_STATUS = new Set([200, 203, 204, 300, 301, 302, 307, 308, 404, 405, 410, 414, 501]);

/**
 * Lower-case header names listed in Vary.
 * @param {string|undefined} value
 * @returns {string[]} sorted, without duplicates; ['*'] for Vary: *
 */
export function parseVary(value) {
  if (!value) return [];
  const names = [...new Set(String(value).split(',').map((s) => s.trim().toLowerCase()).filter(Boolean))].sort();
  return names.includes('*') ? ['*'] : names;
}

/**
 * Freshness lifetime for a shared cache, in seconds.
 * @param {Record<string, number|true>} cc parsed Cache-Control
 * @param {Record<string, string>} headers response headers (lower case)
 * @returns {number}
 */
export function freshnessLifetime(cc, headers = {}) {
  if (typeof cc['s-maxage'] === 'number') return cc['s-maxage'];
  if (typeof cc['max-age'] === 'number') return cc['max-age'];
  if (headers.expires) {
    const exp = Date.parse(headers.expires);
    const date = headers.date ? Date.parse(headers.date) : NaN;
    if (Number.isNaN(exp)) return 0; // an invalid Expires means "already expired"
    if (!Number.isNaN(date)) return Math.max(0, Math.floor((exp - date) / 1000));
  }
  return 0;
}

/**
 * Has the response an explicit lifetime at all?
 * @param {Record<string, number|true>} cc @param {Record<string, string>} headers
 */
export function hasExplicitFreshness(cc, headers = {}) {
  return typeof cc['s-maxage'] === 'number' || typeof cc['max-age'] === 'number' || Boolean(headers.expires);
}

/**
 * May a shared cache store this response?
 * @param {{method: string, headers: Record<string, string>}} req
 * @param {{status: number, headers: Record<string, string>}} res
 * @returns {{ok: boolean, reason: string}}
 */
export function storability(req, res) {
  if (req.method !== 'GET' && req.method !== 'HEAD') return { ok: false, reason: 'method' };
  if (!CACHEABLE_STATUS.has(res.status)) return { ok: false, reason: `status ${res.status}` };
  const cc = parseCacheControl(res.headers['cache-control']);
  if (cc['no-store']) return { ok: false, reason: 'no-store' };
  // `private` is for the browser's own cache only: a shared cache must never keep it.
  if (cc.private) return { ok: false, reason: 'private' };
  if (parseVary(res.headers.vary)[0] === '*') return { ok: false, reason: 'vary *' };
  // RFC 9111 lets a shared cache store a response with Set-Cookie, but then every
  // visitor gets that one user's cookie (a session leak). Like Varnish, never store it.
  if (res.headers['set-cookie']) return { ok: false, reason: 'set-cookie' };
  // A request with credentials may only be stored when the response says so explicitly.
  if (req.headers.authorization && !(cc.public || cc['must-revalidate'] || typeof cc['s-maxage'] === 'number')) {
    return { ok: false, reason: 'authorization' };
  }
  if (!hasExplicitFreshness(cc, res.headers) && !res.headers.etag) return { ok: false, reason: 'no lifetime' };
  return { ok: true, reason: 'ok' };
}

/**
 * The caching facts of a response, computed once when it is stored.
 * @param {{headers: Record<string, string>}} res
 * @returns {{lifetimeSec: number, swrSec: number, sieSec: number, noCache: boolean, mustRevalidate: boolean, immutable: boolean, initialAgeSec: number}}
 */
export function cachePolicy(res) {
  const cc = parseCacheControl(res.headers['cache-control']);
  const age = Number(res.headers.age);
  return {
    lifetimeSec: freshnessLifetime(cc, res.headers),
    swrSec: typeof cc['stale-while-revalidate'] === 'number' ? cc['stale-while-revalidate'] : 0,
    sieSec: typeof cc['stale-if-error'] === 'number' ? cc['stale-if-error'] : 0,
    noCache: Boolean(cc['no-cache']),
    // must-revalidate and proxy-revalidate forbid serving stale for any reason.
    mustRevalidate: Boolean(cc['must-revalidate'] || cc['proxy-revalidate']),
    immutable: Boolean(cc.immutable),
    initialAgeSec: Number.isFinite(age) && age > 0 ? Math.floor(age) : 0,
  };
}

/**
 * Current age of a stored entry, in seconds (RFC 9111 section 4.2.3,
 * simplified: the Age the upstream sent plus the time resident here).
 * @param {{storedAt: number, policy: {initialAgeSec: number}}} entry
 * @param {number} nowMs
 */
export function ageOf(entry, nowMs) {
  return entry.policy.initialAgeSec + Math.max(0, nowMs - entry.storedAt) / 1000;
}

/**
 * What may be done with a stored entry now.
 * @param {{storedAt: number, policy: object}} entry
 * @param {number} nowMs
 * @param {{honourSwr?: boolean, honourSie?: boolean}} [options]
 * @returns {{state: 'fresh'|'stale-while-revalidate'|'stale', ageSec: number, staleSec: number, ifError: boolean}}
 *   `ifError` says whether the stale copy may be served if the upstream fails
 */
export function classify(entry, nowMs, { honourSwr = true, honourSie = true } = {}) {
  const p = entry.policy;
  const ageSec = ageOf(entry, nowMs);
  const staleSec = ageSec - p.lifetimeSec;
  if (staleSec < 0 && !p.noCache) return { state: 'fresh', ageSec, staleSec, ifError: false };
  const mayServeStale = !p.mustRevalidate && !p.noCache;
  const ifError = mayServeStale && honourSie && staleSec <= p.sieSec;
  if (mayServeStale && honourSwr && staleSec <= p.swrSec) return { state: 'stale-while-revalidate', ageSec, staleSec, ifError };
  return { state: 'stale', ageSec, staleSec, ifError };
}
