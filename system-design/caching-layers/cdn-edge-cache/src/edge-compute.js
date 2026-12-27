/**
 * Edge compute: a small function that runs on every request at the edge
 * tier, before the cache lookup (like Cloudflare Workers, Fastly Compute,
 * CloudFront Functions or Lambda@Edge). It must be fast and must not call
 * the origin; here it does three things:
 *
 * 1. Geo redirect. `GET /` answers `302 Location: /fr/` (or /de/, /en/)
 *    from the client's country, at the PoP, without an origin round trip.
 *    The country comes from `X-Client-Country`, which a real edge sets from
 *    the client IP (the HTTP demo lets curl send it).
 * 2. A/B split. For experiment paths it puts the user in bucket A or B
 *    (a stable hash of the user id, so a user always sees one variant),
 *    sets `X-Variant` on the request, and the origin answers with
 *    `Vary: X-Variant`: the cache keeps exactly two copies and every user
 *    still gets a cached answer. A client-sent X-Variant is overwritten,
 *    so nobody picks their own bucket.
 * 3. Signed URLs for private content: `/private/report.pdf?expires=<unix
 *    seconds>&sig=<HMAC-SHA256>`. The function checks the signature and the
 *    expiry BEFORE the cache lookup (a cached copy must not outlive the
 *    link's permission), then the cache key drops `expires` and `sig`, so
 *    every valid link shares one cached copy.
 *
 * Every path test uses the normalised path of the cache key. On the path as
 * typed, `/%70rivate/report.pdf` would not look private here and still find
 * the copy of `/private/report.pdf` in the cache.
 * @module edge-compute
 *
 * @author Animesh Kumar Dubey
 */

import { createHash, createHmac, timingSafeEqual } from 'node:crypto';
import { normaliseUrl } from './cache-key.js';
import { systemClock } from './clock.js';

/** Country -> locale of the home page. */
export const LOCALES = Object.freeze({ FR: 'fr', BE: 'fr', LU: 'fr', DE: 'de', AT: 'de', CH: 'de' });

/** @param {string|undefined} country ISO 3166 code @returns {string} */
export function localeFor(country) {
  return LOCALES[String(country ?? '').toUpperCase()] ?? 'en';
}

/** Stable bucket 0..99 of a user in one experiment. */
export function abBucket(userId, experiment = 'landing-2026') {
  return createHash('sha256').update(`${experiment}:${userId}`).digest().readUInt32BE(0) % 100;
}

/** The path as the cache key has it, whatever its spelling. */
const canonicalPath = (target) => normaliseUrl('', target).path;

function signature(path, expires, secret) {
  return createHmac('sha256', secret).update(`${canonicalPath(path)}\n${expires}`).digest('base64url');
}

/**
 * @param {string} path for example /private/report-7.pdf
 * @param {number} expiresAtSec Unix seconds
 * @param {string} secret shared by the signer (the app) and the edge
 * @returns {string} path?expires=..&sig=..
 */
export function signUrl(path, expiresAtSec, secret) {
  return `${path}?expires=${expiresAtSec}&sig=${signature(path, expiresAtSec, secret)}`;
}

/**
 * @param {string} target path and query
 * @param {number} nowSec Unix seconds
 * @param {string} secret
 * @returns {{ok: boolean, reason: 'ok'|'missing'|'expired'|'bad-signature'}}
 */
export function verifySignedUrl(target, nowSec, secret) {
  const q = target.indexOf('?');
  const path = q === -1 ? target : target.slice(0, q);
  const params = new URLSearchParams(q === -1 ? '' : target.slice(q + 1));
  const expires = params.get('expires');
  const sig = params.get('sig');
  if (!expires || !sig || !/^\d{1,12}$/.test(expires)) return { ok: false, reason: 'missing' };
  // Compare in constant time: a byte-by-byte early exit leaks how much of a guess was right.
  const want = Buffer.from(signature(path, Number(expires), secret));
  const got = Buffer.from(sig);
  if (want.length !== got.length || !timingSafeEqual(want, got)) return { ok: false, reason: 'bad-signature' };
  if (Number(expires) <= nowSec) return { ok: false, reason: 'expired' };
  return { ok: true, reason: 'ok' };
}

const text = (status, body, headers = {}) => ({ status, headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store', ...headers }, body: `${body}\n` });

function cookie(header, name) {
  for (const part of String(header ?? '').split(';')) {
    const [k, ...v] = part.trim().split('=');
    if (k === name) return v.join('=');
  }
  return undefined;
}

/**
 * Builds the per-request function of the edge tier.
 * @param {object} [o]
 * @param {string} [o.secret] signed URL key
 * @param {number} [o.abSplitPct] share of users in variant B
 * @param {string[]} [o.experimentPaths]
 * @param {{now(): number}} [o.clock] wall clock in ms (signed URL expiry)
 * @returns {{onRequest: Function, onResponse: Function, counts: object}}
 */
export function createEdgeFunctions({ secret = 'dev-signing-secret', abSplitPct = 50, experimentPaths = ['/landing'], clock = systemClock } = {}) {
  const counts = { geoRedirects: 0, variantA: 0, variantB: 0, signedOk: 0, signedRejected: { missing: 0, expired: 0, 'bad-signature': 0 } };
  return {
    counts,
    onRequest(req) {
      const path = canonicalPath(req.url);
      delete req.headers['x-variant'];
      if (path === '/' && (req.method === 'GET' || req.method === 'HEAD')) {
        counts.geoRedirects++;
        const to = `/${localeFor(req.headers['x-client-country'])}/`;
        return { status: 302, headers: { location: to, 'cache-control': 'private, max-age=300', 'content-type': 'text/plain; charset=utf-8' }, body: `see ${to}\n` };
      }
      if (experimentPaths.includes(path)) {
        const user = cookie(req.headers.cookie, 'uid') ?? req.headers['x-user'] ?? 'anonymous';
        const v = abBucket(user) < abSplitPct ? 'B' : 'A';
        req.headers['x-variant'] = v;
        counts[`variant${v}`]++;
      }
      if (path.startsWith('/private/')) {
        const r = verifySignedUrl(req.url, Math.floor(clock.now() / 1000), secret);
        if (!r.ok) {
          counts.signedRejected[r.reason]++;
          return text(403, `forbidden: ${r.reason} signed URL`);
        }
        counts.signedOk++;
      }
      return undefined;
    },
    onResponse(req, res) {
      if (req.headers['x-variant']) res.headers['x-variant'] = req.headers['x-variant'];
      return res;
    },
  };
}
