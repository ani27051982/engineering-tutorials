/**
 * Unit tests: Cache-Control parsing, storability, freshness and the stale
 * windows (http-cache.js); cache keys and Vary normalisation (cache-key.js);
 * the byte LRU (lru.js).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { normaliseAcceptEncoding, normaliseUrl, variantKey } from '../../src/cache-key.js';
import { cachePolicy, classify, freshnessLifetime, parseCacheControl, parseVary, storability } from '../../src/http-cache.js';
import { ByteLru } from '../../src/lru.js';

const res = (cc, extra = {}, status = 200) => ({ status, headers: { 'cache-control': cc, ...extra } });
const GET = { method: 'GET', headers: {} };

describe('Cache-Control', () => {
  it('parses directives, case-insensitive, quoted values, first one wins', () => {
    const cc = parseCacheControl('Public, MAX-AGE="60", s-maxage=300, max-age=5, no-transform');
    assert.deepEqual(cc, { public: true, 'max-age': 60, 's-maxage': 300, 'no-transform': true });
  });

  it('reads an invalid delta as 0 (stale at once, the safe reading)', () => {
    assert.equal(parseCacheControl('max-age=soon')['max-age'], 0);
    assert.equal(parseCacheControl('s-maxage=-1')['s-maxage'], 0);
  });

  it('s-maxage wins over max-age, which wins over Expires', () => {
    assert.equal(freshnessLifetime(parseCacheControl('max-age=5, s-maxage=10')), 10);
    assert.equal(freshnessLifetime(parseCacheControl('max-age=5'), { expires: 'Thu, 01 Jan 2026 00:10:00 GMT', date: 'Thu, 01 Jan 2026 00:00:00 GMT' }), 5);
    assert.equal(freshnessLifetime({}, { expires: 'Thu, 01 Jan 2026 00:10:00 GMT', date: 'Thu, 01 Jan 2026 00:00:00 GMT' }), 600);
    assert.equal(freshnessLifetime({}, { expires: 'not a date' }), 0);
  });

  it('a shared cache refuses private, no-store, Vary: *, Set-Cookie without public, and credentials without permission', () => {
    assert.deepEqual(storability(GET, res('private, max-age=60')), { ok: false, reason: 'private' });
    assert.deepEqual(storability(GET, res('no-store')), { ok: false, reason: 'no-store' });
    assert.equal(storability(GET, res('max-age=60', { vary: 'Accept, *' })).reason, 'vary *');
    assert.equal(storability(GET, res('max-age=60', { 'set-cookie': 'a=1' })).reason, 'set-cookie');
    assert.equal(storability({ method: 'GET', headers: { authorization: 'Bearer x' } }, res('max-age=60')).reason, 'authorization');
    assert.equal(storability({ method: 'GET', headers: { authorization: 'Bearer x' } }, res('public, max-age=60')).ok, true);
    assert.equal(storability({ method: 'POST', headers: {} }, res('max-age=60')).reason, 'method');
    assert.equal(storability(GET, res('max-age=60', {}, 500)).reason, 'status 500');
    assert.equal(storability(GET, res('')).reason, 'no lifetime');
    assert.equal(storability(GET, res('no-cache', { etag: '"x"' })).ok, true, 'no-cache is storable: revalidate on every use');
    assert.equal(storability(GET, res('public, max-age=30', {}, 404)).ok, true, '404 is cacheable (negative caching)');
  });

  it('Vary names are lower case, sorted and deduplicated', () => {
    assert.deepEqual(parseVary('Accept-Encoding, X-Variant, accept-encoding'), ['accept-encoding', 'x-variant']);
    assert.deepEqual(parseVary('*'), ['*']);
  });
});

describe('classify: fresh, stale-while-revalidate, stale-if-error', () => {
  const entry = (cc, storedAt = 0, age) => ({ storedAt, policy: cachePolicy({ headers: { 'cache-control': cc, ...(age ? { age: String(age) } : {}) } }) });

  it('fresh until the lifetime, then inside s-w-r, then stale', () => {
    const e = entry('s-maxage=10, stale-while-revalidate=5, stale-if-error=60');
    assert.equal(classify(e, 9_999).state, 'fresh');
    assert.equal(classify(e, 12_000).state, 'stale-while-revalidate');
    const late = classify(e, 16_000);
    assert.equal(late.state, 'stale');
    assert.equal(late.ifError, true);
    assert.equal(classify(e, 71_000).ifError, false);
  });

  it('the Age from upstream counts: a copy 7 s old has 3 s left', () => {
    const e = entry('s-maxage=10', 0, 7);
    assert.equal(classify(e, 2_900).state, 'fresh');
    assert.equal(classify(e, 3_100).state, 'stale');
  });

  it('without a stale window a copy is not served stale, not even at the instant it expires', () => {
    assert.deepEqual([classify(entry('max-age=10'), 10_000).state, classify(entry('max-age=10'), 10_000).ifError], ['stale', false]);
  });

  it('must-revalidate and no-cache never serve stale; honourSwr / honourSie can switch the windows off', () => {
    assert.equal(classify(entry('max-age=1, must-revalidate, stale-if-error=60'), 2_000).ifError, false);
    assert.equal(classify(entry('no-cache, max-age=60'), 0).state, 'stale');
    const e = entry('s-maxage=1, stale-while-revalidate=5, stale-if-error=60');
    assert.equal(classify(e, 2_000, { honourSwr: false }).state, 'stale');
    assert.equal(classify(e, 2_000, { honourSie: false }).ifError, false);
  });
});

describe('cache keys', () => {
  const key = (host, target, o) => normaliseUrl(host, target, o).key;

  it('sorts parameters, drops tracking ones, the fragment and the default port; host lower case', () => {
    assert.equal(key('News.Example:80', '/a?b=2&a=1&utm_medium=x#top'), 'news.example/a?a=1&b=2');
    assert.equal(key('news.example', '/a?a=1&b=2&fbclid=z&gclid=q'), 'news.example/a?a=1&b=2');
  });

  it('percent-encoding is canonical but an encoded slash stays a different path', () => {
    assert.equal(key('h', '/%7euser'), 'h/~user');
    assert.equal(key('h', '/a%2fb'), 'h/a%2Fb');
    assert.notEqual(key('h', '/a%2fb'), key('h', '/a/b'));
  });

  it('keeps cache-busting parameters and decodes + and %20 alike', () => {
    assert.notEqual(key('h', '/app.js?v=2'), key('h', '/app.js?v=3'));
    assert.equal(key('h', '/s?q=a+b'), key('h', '/s?q=a%20b'));
  });

  it('drops signed URL parameters only under /private/', () => {
    assert.equal(key('h', '/private/x.pdf?sig=1&expires=2'), 'h/private/x.pdf');
    assert.equal(key('h', '/public/x.pdf?sig=1'), 'h/public/x.pdf?sig=1');
  });

  it('Accept-Encoding has two variants, honouring q=0', () => {
    assert.equal(normaliseAcceptEncoding('gzip, deflate, br'), 'gzip');
    assert.equal(normaliseAcceptEncoding('br'), 'identity');
    assert.equal(normaliseAcceptEncoding('gzip;q=0, br'), 'identity');
    assert.equal(normaliseAcceptEncoding('*'), 'gzip');
    assert.equal(normaliseAcceptEncoding('gzip;q=0, *'), 'identity', 'gzip is named, so * does not bring it back');
    assert.equal(normaliseAcceptEncoding('*;q=0, gzip'), 'gzip');
    assert.equal(normaliseAcceptEncoding(undefined), 'identity');
    assert.equal(variantKey(['accept-encoding', 'x-variant'], { 'accept-encoding': 'GZIP;q=0.5', 'x-variant': 'B' }), 'accept-encoding=gzip&x-variant=B');
    assert.equal(variantKey([], { 'accept-encoding': 'gzip' }), '');
  });
});

describe('ByteLru', () => {
  it('evicts least recently used bytes, not entries', () => {
    const evicted = [];
    const lru = new ByteLru({ maxBytes: 100, maxObjectBytes: 60, onEvict: (k) => evicted.push(k) });
    lru.set('a', 1, 30);
    lru.set('b', 2, 30);
    lru.set('c', 3, 30);
    lru.get('a'); // a is now the most recent
    lru.set('d', 4, 50);
    assert.deepEqual(evicted, ['b', 'c']);
    assert.equal(lru.bytes, 80);
    assert.deepEqual([...lru.keys()], ['a', 'd']);
  });

  it('refuses an object bigger than maxObjectBytes without evicting anything', () => {
    const lru = new ByteLru({ maxBytes: 100, maxObjectBytes: 40 });
    lru.set('a', 1, 30);
    assert.equal(lru.set('huge', 2, 90), false);
    assert.equal(lru.refused, 1);
    assert.equal(lru.has('a'), true);
  });

  it('replacing a key adjusts the byte count', () => {
    const lru = new ByteLru({ maxBytes: 100 });
    lru.set('a', 1, 10);
    lru.set('a', 2, 12);
    assert.equal(lru.bytes, 12);
    assert.equal(lru.peek('a'), 2);
    assert.equal(lru.delete('a'), true);
    assert.equal(lru.bytes, 0);
  });
});
