/**
 * Cache keys. Two requests that must get the same bytes should map to the
 * same key, or the cache stores the object twice and the hit ratio falls;
 * two requests that may get different bytes must map to different keys,
 * or one user sees another's answer. The key here is
 *
 *   primary key  = host + normalised path + normalised query
 *   variant key  = the request's values of the headers the response Varies on
 *
 * Normalisation:
 * - host lower case, default port dropped, fragment dropped;
 * - percent-encoding made canonical (`%7e` and `~` are one key, `%2f` stays
 *   encoded because it is not the same path as `/`);
 * - query parameters sorted by name then value (`?b=2&a=1` == `?a=1&b=2`);
 * - tracking parameters ignored (`utm_*`, `fbclid`, `gclid`), configurable;
 *   a cache-busting parameter such as `v` must never be on that list;
 * - per-path rules: signed URL parameters (`expires`, `sig`) are checked
 *   by the edge function and then left out of the key, so every holder of a
 *   valid link shares one cached copy;
 * - Vary values normalised too: Accept-Encoding has hundreds of spellings
 *   in the wild, but the origin only makes `gzip` or `identity`, so only
 *   those two variants exist.
 * @module cache-key
 *
 * @author Animesh Kumar Dubey
 */

/** Parameters that never change the response (analytics only). */
export const DEFAULT_IGNORED_PARAMS = Object.freeze(['utm_*', 'fbclid', 'gclid', 'mc_eid']);

/** Per-path parameters dropped after the edge function used them. */
export const DEFAULT_PATH_RULES = Object.freeze([{ prefix: '/private/', drop: ['expires', 'sig'] }]);

const UNRESERVED = /[A-Za-z0-9\-._~]/;

/** Decodes %XX of unreserved characters, upper-cases every other %xx. */
function canonicalPercent(s) {
  return s.replace(/%([0-9a-fA-F]{2})/g, (_, hex) => {
    const ch = String.fromCharCode(parseInt(hex, 16));
    return UNRESERVED.test(ch) ? ch : `%${hex.toUpperCase()}`;
  });
}

/** Encodes a query component the same way whatever the input spelling. */
function encodeComponent(s) {
  return encodeURIComponent(s).replace(/[!'()*]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`);
}

function matches(name, patterns) {
  const n = name.toLowerCase();
  return patterns.some((p) => (p.endsWith('*') ? n.startsWith(p.slice(0, -1).toLowerCase()) : n === p.toLowerCase()));
}

/**
 * Splits a raw query string into [name, value] pairs, decoding `+` and
 * percent-escapes; a malformed escape is kept as typed.
 * @param {string} query without the leading '?'
 */
function queryPairs(query) {
  if (!query) return [];
  const dec = (s) => {
    try {
      return decodeURIComponent(s.replace(/\+/g, ' '));
    } catch {
      return s;
    }
  };
  return query.split('&').filter(Boolean).map((part) => {
    const eq = part.indexOf('=');
    return eq === -1 ? [dec(part), ''] : [dec(part.slice(0, eq)), dec(part.slice(eq + 1))];
  });
}

/**
 * @param {string} host the Host header
 * @param {string} target the request target (path and query)
 * @param {{ignoredParams?: string[], pathRules?: {prefix: string, drop: string[]}[], sortQuery?: boolean}} [options]
 * @returns {{key: string, path: string, query: [string, string][], target: string}} `target` is path and query as the key has them: what a fill asks upstream
 */
export function normaliseUrl(host, target, { ignoredParams = DEFAULT_IGNORED_PARAMS, pathRules = DEFAULT_PATH_RULES, sortQuery = true } = {}) {
  let h = String(host || '').trim().toLowerCase();
  h = h.replace(/:80$/, '');
  let t = String(target || '/');
  const hash = t.indexOf('#');
  if (hash !== -1) t = t.slice(0, hash);
  const q = t.indexOf('?');
  let path = q === -1 ? t : t.slice(0, q);
  const rawQuery = q === -1 ? '' : t.slice(q + 1);
  path = canonicalPercent(path || '/');
  if (!path.startsWith('/')) path = '/' + path;
  const drop = [...ignoredParams];
  for (const r of pathRules) if (path.startsWith(r.prefix)) drop.push(...r.drop);
  let pairs = queryPairs(rawQuery).filter(([name]) => !matches(name, drop));
  if (sortQuery) pairs = pairs.sort((a, b) => (a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : a[1] < b[1] ? -1 : a[1] > b[1] ? 1 : 0));
  const qs = pairs.map(([k, v]) => `${encodeComponent(k)}=${encodeComponent(v)}`).join('&');
  const normalised = `${path}${qs ? '?' + qs : ''}`;
  return { key: `${h}${normalised}`, path, query: pairs, target: normalised };
}

/**
 * Reduces Accept-Encoding to the encodings the origin can produce.
 * `gzip;q=0` means "not gzip", also next to a `*` that would allow it.
 * @param {string|undefined} value
 * @returns {'gzip'|'identity'}
 */
export function normaliseAcceptEncoding(value) {
  if (!value) return 'identity';
  let any = false;
  for (const part of String(value).toLowerCase().split(',')) {
    const [coding, ...params] = part.split(';').map((p) => p.trim());
    if (coding !== 'gzip' && coding !== '*') continue;
    const q = params.find((p) => p.startsWith('q='));
    const wanted = !q || Number(q.slice(2)) > 0;
    if (coding === 'gzip') return wanted ? 'gzip' : 'identity'; // named, so `*` does not cover it
    any = wanted;
  }
  return any ? 'gzip' : 'identity';
}

/** Header value normalisers used for Vary. */
export const VARY_NORMALISERS = Object.freeze({
  'accept-encoding': normaliseAcceptEncoding,
});

/**
 * The secondary key: the request's (normalised) values of the Vary headers.
 * Values are escaped, so a client cannot write a `&` or `=` into one header
 * and land on the copy that belongs to other values.
 * @param {string[]} varyNames lower case, sorted
 * @param {Record<string, string>} headers request headers (lower case)
 * @returns {string} '' when the response does not vary
 */
export function variantKey(varyNames, headers) {
  if (varyNames.length === 0) return '';
  return varyNames.map((n) => `${n}=${encodeComponent((VARY_NORMALISERS[n] ?? ((v) => (v ?? '').trim()))(headers[n]))}`).join('&');
}
