/**
 * The origin: the application servers behind the CDN, as an in-process
 * object (the simulation calls it on the virtual clock) that the HTTP
 * server in http.js also serves. It decides how cacheable each
 * answer is, because only the origin knows:
 *
 *   path                    Cache-Control                                       Vary              Surrogate-Key
 *   /articles/:n            public, max-age=5, s-maxage=10,                     Accept-Encoding   article-n articles
 *                           stale-while-revalidate=5, stale-if-error=300
 *   /images/:n.jpg          public, max-age=86400                                                 image-n images
 *   /static/app.<rel>.js    public, max-age=31536000, immutable                                   static release-<rel>
 *   /static/app.js          public, max-age=300 (changed in place: the anti-pattern)              static app-js
 *   /live/manifest.m3u8     public, max-age=1                                                     live
 *   /, /en/, /fr/, /de/     public, max-age=30, s-maxage=60, s-w-r=30                             home
 *   /landing                public, max-age=0, s-maxage=60                      X-Variant         landing
 *   /private/:file          public, max-age=3600 (only with the CDN's secret)                     private
 *   /api/me                 private, no-store (per user)
 *   /promo                  public, s-maxage=60 (builds a link from X-Forwarded-Host: the poisoning trap)   promo
 *   anything else           404 with public, max-age=30 (negative caching)
 *
 * Every object has a version (`bump` makes a new one: the newsroom edits
 * an article) and a strong ETag per version and encoding, so a cache can
 * revalidate with If-None-Match and get a 304 without the body.
 *
 * Capacity is modelled: `workers` requests at a time, a bounded queue, and
 * a service time; beyond that the origin answers 503. `down` makes it
 * answer 503 (or refuse connections) to model an outage.
 * @module origin
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { gzipSync } from 'node:zlib';
import { realTimers } from './clock.js';
import { UpstreamError, etagMatches } from './edge.js';

export const CACHE_CONTROL = Object.freeze({
  article: 'public, max-age=5, s-maxage=10, stale-while-revalidate=5, stale-if-error=300',
  image: 'public, max-age=86400',
  static: 'public, max-age=31536000, immutable',
  inPlace: 'public, max-age=300',
  live: 'public, max-age=1',
  home: 'public, max-age=30, s-maxage=60, stale-while-revalidate=30',
  landing: 'public, max-age=0, s-maxage=60',
  private: 'public, max-age=3600',
  api: 'private, no-store',
  notFound: 'public, max-age=30',
  promo: 'public, s-maxage=60',
});

/** A body that only has a size: the simulation moves terabytes without allocating them. */
export class SizedBody {
  /** @param {number} byteLength @param {string} label what it stands for (path and version) */
  constructor(byteLength, label) {
    this.byteLength = byteLength;
    this.label = label;
  }

  toString() {
    return this.label;
  }
}

/** A deterministic number in [0, 1) per string. */
function unit(s) {
  return createHash('sha256').update(s).digest().readUInt32BE(0) / 4294967296;
}

const shortHash = (s) => createHash('sha256').update(s).digest('hex').slice(0, 10);

/** Default content: how many of each kind exist. */
export const DEFAULT_CATALOG = Object.freeze({ articles: 2000, images: 4000, releases: ['r1a2b3'] });

/**
 * Describes a path, or null for a 404.
 * @param {string} path
 * @param {{articles: number, images: number}} catalog
 * @param {string[]} releases
 */
export function describePath(path, catalog, releases) {
  let m;
  if ((m = /^\/articles\/(\d+)$/.exec(path)) && +m[1] >= 1 && +m[1] <= catalog.articles) {
    return { kind: 'article', id: +m[1], cc: CACHE_CONTROL.article, vary: 'Accept-Encoding', tags: [`article-${+m[1]}`, 'articles'], bytes: 8_000 + Math.floor(unit(path) * 32_000) };
  }
  if ((m = /^\/images\/(\d+)\.jpg$/.exec(path)) && +m[1] >= 1 && +m[1] <= catalog.images) {
    return { kind: 'image', id: +m[1], cc: CACHE_CONTROL.image, tags: [`image-${+m[1]}`, 'images'], bytes: 20_000 + Math.floor(unit(path) ** 2 * 280_000) };
  }
  if ((m = /^\/static\/app\.([a-z0-9]+)\.js$/.exec(path)) && releases.includes(m[1])) {
    return { kind: 'static', cc: CACHE_CONTROL.static, tags: ['static', `release-${m[1]}`], bytes: 180_000 + Math.floor(unit(path) * 40_000) };
  }
  // The anti-pattern next to the versioned bundle: one name, changed in place on every deploy.
  if (path === '/static/app.js') return { kind: 'static-inplace', cc: CACHE_CONTROL.inPlace, tags: ['static', 'app-js'], bytes: 180_000 };
  if (path === '/live/manifest.m3u8') return { kind: 'live', cc: CACHE_CONTROL.live, tags: ['live'], bytes: 600 };
  if (path === '/' || path === '/en/' || path === '/fr/' || path === '/de/') return { kind: 'home', cc: CACHE_CONTROL.home, tags: ['home'], bytes: 30_000 };
  if (path === '/landing') return { kind: 'landing', cc: CACHE_CONTROL.landing, vary: 'X-Variant', tags: ['landing'], bytes: 12_000 };
  if ((m = /^\/private\/([a-z0-9-]+\.pdf)$/.exec(path))) return { kind: 'private', cc: CACHE_CONTROL.private, tags: ['private'], bytes: 50_000 + Math.floor(unit(path) * 50_000) };
  if (path === '/api/me') return { kind: 'api', cc: CACHE_CONTROL.api, bytes: 200 };
  if (path === '/promo') return { kind: 'promo', cc: CACHE_CONTROL.promo, tags: ['promo'], bytes: 2_000 };
  return null;
}

export class Origin {
  /**
   * @param {object} [o]
   * @param {object} [o.timers]
   * @param {{articles: number, images: number, releases?: string[]}} [o.catalog]
   * @param {number} [o.workers] requests served at once
   * @param {number} [o.queueLimit] requests waiting beyond that (more: 503)
   * @param {(desc: object|null, bytes: number) => number} [o.serviceMs] time to build one answer
   * @param {boolean} [o.materialise] real Buffers (HTTP) or SizedBody (simulation)
   * @param {string|null} [o.authToken] secret the CDN must send (X-CDN-Auth) for /private/
   */
  constructor({ timers = realTimers, catalog = DEFAULT_CATALOG, workers = Infinity, queueLimit = Infinity, serviceMs = () => 0, materialise = true, authToken = null } = {}) {
    Object.assign(this, { timers, workers, queueLimit, serviceMs, materialise, authToken });
    this.catalog = { articles: catalog.articles, images: catalog.images };
    this.releases = [...(catalog.releases ?? DEFAULT_CATALOG.releases)];
    this.versions = new Map(); // path -> version (default 1)
    this.down = false; // false | '503' | 'refuse'
    this.active = 0;
    this.queue = [];
    this.stats = { requests: 0, ok: 0, notModified: 0, notFound: 0, forbidden: 0, overloaded: 0, unavailable: 0, bytesOut: 0, peakActive: 0, peakQueue: 0, perSecond: new Map() };
  }

  /** The current release: home pages link to /static/app.<release>.js. */
  get release() {
    return this.releases[this.releases.length - 1];
  }

  /** Deploys a new front-end release; old asset URLs keep working (immutable). */
  deploy(release) {
    this.releases.push(release);
    return `/static/app.${release}.js`;
  }

  /** A newsroom edit: a new version of the object. @returns {number} */
  bump(path) {
    const v = (this.versions.get(path) ?? 1) + 1;
    this.versions.set(path, v);
    return v;
  }

  version(path) {
    return this.versions.get(path) ?? 1;
  }

  async #slot() {
    if (this.active < this.workers) {
      this.active++;
      this.stats.peakActive = Math.max(this.stats.peakActive, this.active);
      return true;
    }
    if (this.queue.length >= this.queueLimit) return false;
    await new Promise((resolve) => this.queue.push(resolve));
    this.stats.peakQueue = Math.max(this.stats.peakQueue, this.queue.length + 1);
    return true; // the releasing request handed its slot over
  }

  #release() {
    const next = this.queue.shift();
    if (next) next();
    else this.active--;
  }

  /**
   * @param {{method: string, host?: string, url: string, headers: Record<string, string>}} req
   * @returns {Promise<{status: number, headers: Record<string, string>, body: any}>}
   */
  async handle(req) {
    if (this.down === 'refuse') throw new UpstreamError('origin refused the connection', 'connect');
    this.stats.requests++;
    const sec = Math.floor(this.timers.now() / 1000);
    this.stats.perSecond.set(sec, (this.stats.perSecond.get(sec) ?? 0) + 1);
    if (this.down) {
      this.stats.unavailable++;
      return { status: 503, headers: { 'content-type': 'text/plain', 'cache-control': 'no-store', 'retry-after': '5' }, body: this.#body('origin unavailable\n') };
    }
    if (!(await this.#slot())) {
      this.stats.overloaded++;
      return { status: 503, headers: { 'content-type': 'text/plain', 'cache-control': 'no-store' }, body: this.#body('origin overloaded\n') };
    }
    try {
      const path = req.url.split('?')[0];
      const desc = describePath(path, this.catalog, this.releases);
      const ms = this.serviceMs(desc, desc?.bytes ?? 0);
      if (ms > 0) await this.timers.sleep(ms);
      if (this.down) {
        this.stats.unavailable++;
        return { status: 503, headers: { 'content-type': 'text/plain', 'cache-control': 'no-store' }, body: this.#body('origin unavailable\n') };
      }
      return this.#answer(req, path, desc);
    } finally {
      this.#release();
    }
  }

  #body(text) {
    return this.materialise ? Buffer.from(text) : new SizedBody(Buffer.byteLength(text), text.trim());
  }

  #answer(req, path, desc) {
    if (!desc) {
      this.stats.notFound++;
      return { status: 404, headers: { 'content-type': 'text/plain', 'cache-control': CACHE_CONTROL.notFound }, body: this.#body('not found\n') };
    }
    if (desc.kind === 'private' && this.authToken && req.headers['x-cdn-auth'] !== this.authToken) {
      this.stats.forbidden++;
      return { status: 403, headers: { 'content-type': 'text/plain', 'cache-control': 'no-store' }, body: this.#body('forbidden: fetch through the CDN with a signed URL\n') };
    }
    const version = desc.kind === 'live' ? Math.floor(this.timers.now() / 1000) : desc.kind === 'static-inplace' || desc.kind === 'home' ? this.releases.length + this.version(path) - 1 : this.version(path);
    const variant = desc.kind === 'landing' ? (req.headers['x-variant'] === 'B' ? 'B' : 'A') : undefined;
    const gzip = desc.vary === 'Accept-Encoding' && req.headers['accept-encoding'] === 'gzip';
    const headers = {
      'content-type': desc.kind === 'image' ? 'image/jpeg' : desc.kind === 'static' || desc.kind === 'static-inplace' ? 'text/javascript' : desc.kind === 'live' ? 'application/vnd.apple.mpegurl' : desc.kind === 'private' ? 'application/pdf' : 'text/html; charset=utf-8',
      'cache-control': desc.cc,
      'x-version': String(version),
    };
    if (desc.vary) headers.vary = desc.vary;
    if (desc.tags) headers['surrogate-key'] = desc.tags.join(' ');
    if (variant) headers['x-variant'] = variant;
    if (gzip) headers['content-encoding'] = 'gzip';
    let user;
    if (desc.kind === 'home' || desc.kind === 'static-inplace') headers['x-release'] = this.release;
    if (desc.kind === 'static') headers['x-release'] = /app\.([a-z0-9]+)\.js$/.exec(path)[1];
    if (desc.kind === 'api') {
      user = /^[A-Za-z0-9_-]{1,32}$/.test(req.headers['x-user'] ?? '') ? req.headers['x-user'] : 'anonymous';
    } else {
      headers.etag = `"${shortHash(path)}-v${version}${variant ? '-' + variant : ''}${gzip ? '-gz' : ''}"`;
      if (etagMatches(req.headers['if-none-match'], headers.etag)) {
        this.stats.notModified++;
        return { status: 304, headers: { etag: headers.etag, 'cache-control': desc.cc, 'x-version': String(version) }, body: null };
      }
    }
    this.stats.ok++;
    const body = this.#render(desc, path, version, { variant, gzip, user, host: req.headers['x-forwarded-host'] ?? req.host, release: this.release });
    this.stats.bytesOut += body.byteLength;
    return { status: 200, headers, body };
  }

  #render(desc, path, version, { variant, gzip, user, host, release }) {
    const raw = desc.bytes;
    if (!this.materialise) {
      // Text compresses to about a quarter; the label says which version this copy is.
      return new SizedBody(gzip ? Math.ceil(raw / 4) : raw, `${path} v${version}${variant ? ' ' + variant : ''}`);
    }
    let text;
    if (desc.kind === 'api') text = JSON.stringify({ user, cart: 0 });
    else if (desc.kind === 'live') text = `#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:${version}\n#EXTINF:1.0,\nseg${version}.ts\n`;
    else if (desc.kind === 'promo') text = `<a href="https://${host}/landing">promo</a> v${version}\n`;
    else if (desc.kind === 'home') text = `<html><!-- ${path} v${version} --><script src="/static/app.${release}.js"></script></html>\n`;
    else text = `${path} v${version}${variant ? ' variant ' + variant : ''}\n`;
    let buf = Buffer.from(text);
    if (desc.kind !== 'api' && desc.kind !== 'live' && desc.kind !== 'promo' && desc.kind !== 'home') {
      // Padding up to the object's size, deterministic and compressible like text.
      const pad = Buffer.alloc(Math.max(0, Math.min(raw, 64_000) - buf.length), `lorem ipsum ${path} `);
      buf = Buffer.concat([buf, pad]);
    }
    return gzip ? gzipSync(buf) : buf;
  }

  /** Highest number of origin requests in any one second. */
  peakPerSecond() {
    let m = 0;
    for (const v of this.stats.perSecond.values()) m = Math.max(m, v);
    return m;
  }
}
