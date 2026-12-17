/**
 * Unit tests of the tiers: the consistent-hash ring inside a PoP, hot-key
 * spreading, server failover, the shield (with and without collapsing),
 * purge propagation and its consistency anomaly (a stale read from a PoP
 * the purge has not reached yet), and versioned URLs that avoid it.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { buildCdn } from '../../src/cdn.js';
import { mulberry32, VirtualScheduler } from '../../src/clock.js';
import { EdgeCache, UpstreamError } from '../../src/edge.js';
import { PurgeBus, defaultPurgeDelay, purgeDelays, shieldPurgeDelay } from '../../src/invalidation.js';
import { Origin } from '../../src/origin.js';
import { fnv1a32, HashRing, HotKeyDetector, Pop } from '../../src/pop.js';
import { get, ok, scripted } from '../helpers.js';

describe('consistent hashing inside a PoP', () => {
  it('fnv1a32 is deterministic, unsigned 32-bit and avalanches on one character', () => {
    assert.equal(fnv1a32('news.example/articles/1'), fnv1a32('news.example/articles/1'));
    const a = fnv1a32('key-1');
    const b = fnv1a32('key-2');
    assert.ok(a >= 0 && a < 2 ** 32 && Number.isInteger(a));
    let bits = 0;
    for (let x = (a ^ b) >>> 0; x; x >>>= 1) bits += x & 1;
    assert.ok(bits >= 8, `only ${bits} bits differ`);
  });

  it('keys spread evenly and adding a server moves about 1/(N+1) of them', () => {
    const ring = new HashRing(['s1', 's2', 's3', 's4']);
    const keys = Array.from({ length: 20_000 }, (_, i) => `news.example/articles/${i}`);
    const before = keys.map((k) => ring.nodeFor(k));
    const per = new Map();
    for (const n of before) per.set(n, (per.get(n) ?? 0) + 1);
    for (const n of per.values()) assert.ok(n > 4_000 && n < 6_000, `uneven: ${n}`);
    ring.add('s5');
    const moved = keys.filter((k, i) => ring.nodeFor(k) !== before[i]).length / keys.length;
    assert.ok(moved > 0.15 && moved < 0.25, `moved ${moved}`);
    assert.ok(keys.every((k, i) => ring.nodeFor(k) === before[i] || ring.nodeFor(k) === 's5'), 'keys only move to the new server');
  });

  it('nodesFor returns distinct servers in ring order', () => {
    const ring = new HashRing(['a', 'b', 'c']);
    const owners = ring.nodesFor('k', 2);
    assert.equal(owners.length, 2);
    assert.notEqual(owners[0], owners[1]);
    assert.equal(owners[0], ring.nodeFor('k'));
  });

  it('a key becomes hot after a window where it had at least `share` of the requests', async () => {
    const timers = new VirtualScheduler();
    const hot = new HotKeyDetector(timers, { windowMs: 1000, share: 0.2, minRequests: 10 });
    for (let i = 0; i < 50; i++) hot.record(i % 2 ? 'hot' : `cold-${i}`);
    assert.equal(hot.record('hot'), false, 'not hot inside the first window');
    await timers.run(1_000);
    assert.equal(hot.record('hot'), true);
    assert.equal(hot.record('cold-2'), false);
  });

  it('a hot key is spread over two servers; a crashed server is taken out of the ring', async () => {
    const timers = new VirtualScheduler();
    const up = scripted(timers, () => ok('v', { 'cache-control': 'max-age=600' }));
    const pop = new Pop({ id: 'fra', region: 'eu', timers, servers: 4, hotKeys: { share: 0.1, minRequests: 10, replicas: 2 }, makeServer: (id) => new EdgeCache({ name: id, timers, upstream: up }) });
    for (let i = 0; i < 40; i++) await timers.settle(() => pop.handle(get('/hot')));
    await timers.run(1_000);
    for (let i = 0; i < 40; i++) await timers.settle(() => pop.handle(get('/hot')));
    const busy = [...pop.served.values()].filter((n) => n > 0);
    assert.equal(busy.length, 2);
    const owner = pop.ring.nodeFor(pop.servers.values().next().value.keyOf(get('/x')));
    pop.servers.get(owner).up = false;
    const r = await timers.settle(() => pop.handle(get('/x')));
    assert.equal(r.status, 200);
    assert.equal(pop.failovers, 1);
    assert.equal(pop.ring.nodes.has(owner), false);
  });

  it('a non-upstream error is not hidden by failover', async () => {
    const timers = new VirtualScheduler();
    const pop = new Pop({ id: 'p', region: 'eu', timers, servers: 2, makeServer: (id) => ({ name: id, keyOf: (r) => r.url, handle: async () => {
      throw new TypeError('bug');
    } }) });
    await assert.rejects(() => pop.handle(get('/x')), TypeError);
    assert.ok(new UpstreamError('x', 'timeout') instanceof Error);
  });
});

/** A small CDN: one region (fra, ams) plus one far region (syd). */
function smallCdn(o = {}) {
  const timers = new VirtualScheduler();
  const origin = new Origin({ timers, materialise: false, authToken: 's' });
  const regions = [
    { name: 'eu', country: 'DE', shieldToOriginMs: 85, pops: [{ id: 'fra', clientMs: 8, shieldMs: 6 }, { id: 'ams', clientMs: 8, shieldMs: 8 }] },
    { name: 'ap', country: 'JP', shieldToOriginMs: 160, pops: [{ id: 'syd', clientMs: 10, shieldMs: 40 }] },
  ];
  const cdn = buildCdn({ timers, origin, regions, serversPerPop: 2, upstreamHeaders: { 'x-cdn-auth': 's' }, ...o });
  const at = async (ms, pop, req) => {
    if (ms > timers.now()) await timers.run(ms);
    return timers.settle(() => cdn.request(pop, req));
  };
  /** Like `at`, but only runs the clock `budgetMs` further, so later events (a purge still on its way) stay pending. */
  const within = async (ms, pop, req, budgetMs = 500) => {
    if (ms > timers.now()) await timers.run(ms);
    const p = cdn.request(pop, req);
    await timers.run(timers.now() + budgetMs);
    return p;
  };
  return { timers, origin, cdn, at, within };
}

describe('tiers', () => {
  it('the regional shield turns misses from many PoPs into one origin request', async () => {
    const without = smallCdn({ shield: 'none' });
    const withShield = smallCdn({ shield: 'regional' });
    for (const w of [without, withShield]) {
      await w.at(0, 'fra', get('/articles/3'));
      await w.at(1_000, 'ams', get('/articles/3'));
    }
    assert.equal(without.origin.stats.requests, 2);
    assert.equal(withShield.origin.stats.requests, 1);
    const r = await withShield.at(2_000, 'ams', get('/articles/3'));
    assert.equal(r.headers['x-cache'], 'HIT');
  });

  it('Age from the shield counts against the edge TTL (no double lifetime)', async () => {
    const w = smallCdn();
    await w.at(0, 'fra', get('/articles/3'));
    const late = await w.at(8_000, 'ams', get('/articles/3'));
    assert.equal(late.headers['x-cache'], 'HIT, MISS', 'Fastly order: the shield first, then the edge');
    assert.ok(Number(late.headers.age) >= 7);
    const r = await w.at(12_000, 'ams', get('/articles/3'));
    assert.notEqual(r.cache, 'hit', 'counting the Age it arrived with, the ams copy is over 10 s old (s-maxage=10)');
  });

  it('collapsing at both tiers: a flash crowd over 3 PoPs costs the origin 2 requests (one per shield)', async () => {
    const w = smallCdn();
    const all = await w.timers.settle(() => Promise.all(['fra', 'ams', 'syd'].flatMap((p) => Array.from({ length: 50 }, () => w.cdn.request(p, get('/articles/77'))))));
    assert.ok(all.every((r) => r.status === 200));
    assert.equal(w.origin.stats.requests, 2);
  });

  it('when the shield is down the edges fall back to the origin', async () => {
    const w = smallCdn();
    w.cdn.shields.get('eu').up = false;
    const r = await w.at(0, 'fra', get('/articles/3'));
    assert.equal(r.status, 200);
    assert.equal(w.cdn.popsById.get('fra').stats().fallbackUsed, 1);
  });
});

describe('purge propagation', () => {
  it('delays: far regions later, one slow PoP per region, shields after their nearest PoP', () => {
    assert.equal(defaultPurgeDelay('na', 0), 60);
    assert.equal(defaultPurgeDelay('ap', 3), 260 + 135 + 900);
    assert.equal(shieldPurgeDelay('eu'), 340);
    const d = purgeDelays([{ name: 'eu', pops: [{ id: 'fra' }, { id: 'ams' }] }]);
    assert.equal(d({ id: 'ams' }), 185);
    assert.equal(d({ tier: 'shield', name: 'shield-eu' }), 340);
  });

  it('lost deliveries are retried until acknowledged', async () => {
    const timers = new VirtualScheduler();
    const target = { id: 'p', purgeTag: () => 1 };
    const bus = new PurgeBus({ timers, delayMs: () => 100, lossRate: 0.5, retryMs: 500, rand: mulberry32(3) });
    const result = await timers.settle(() => bus.purge({ shields: [], pops: Array.from({ length: 20 }, (_, i) => ({ ...target, id: `p${i}` })) }, { tag: 't' }));
    assert.equal(result.removed, 20);
    assert.ok(result.deliveries.some((d) => d.attempts > 1));
    assert.ok(result.deliveries.every((d) => d.atMs === 100 + (d.attempts - 1) * 500));
  });

  // The consistency model: eventual. A purge is not atomic across PoPs, so for
  // a while two clients see two versions; a far PoP keeps serving the old one
  // until its own purge arrives. Versioned URLs do not have the window.
  it('anomaly: after an edit plus purge, a PoP the purge has not reached still serves the old version', async () => {
    const w = smallCdn();
    const bus = new PurgeBus({ timers: w.timers, delayMs: (t) => (t.tier === 'shield' ? 50 : { fra: 100, ams: 100, syd: 1_500 }[t.id]) });
    for (const p of ['fra', 'syd']) await w.at(0, p, get('/articles/5'));
    await w.timers.run(1_000);
    w.origin.bump('/articles/5');
    const done = bus.purge({ shields: [...w.cdn.shields.values()], pops: w.cdn.pops }, { tag: 'article-5' });
    const fra = await w.within(1_400, 'fra', get('/articles/5'));
    const syd = await w.within(1_400, 'syd', get('/articles/5'));
    assert.ok(w.timers.now() < 2_500, 'the syd purge is still on its way');
    assert.equal(fra.headers['x-version'], '2', 'fra got the purge and refetched');
    assert.equal(syd.headers['x-version'], '1', 'syd has not: a stale read after the edit');
    await w.timers.settle(() => done);
    const later = await w.at(3_000, 'syd', get('/articles/5'));
    assert.equal(later.headers['x-version'], '2', 'converged once the purge arrived');
  });

  it('versioned URLs: a new release is a new key, so every PoP serves it at once with no purge', async () => {
    const w = smallCdn();
    const old = `/static/app.${w.origin.release}.js`;
    for (const p of ['fra', 'syd']) await w.at(0, p, get(old));
    const next = w.origin.deploy('r9');
    for (const p of ['fra', 'syd']) {
      const r = await w.at(1_000, p, get(next));
      assert.equal(r.headers['x-release'], 'r9');
    }
    assert.equal((await w.at(2_000, 'syd', get(old))).cache, 'hit', 'old pages keep their old asset');
  });

  it('parallel purge order lets an edge refill from a shield that still has the old copy', async () => {
    const w = smallCdn();
    const bus = new PurgeBus({ timers: w.timers, order: 'parallel', delayMs: (t) => (t.tier === 'shield' ? 500 : 100) });
    await w.at(0, 'fra', get('/articles/5'));
    w.origin.bump('/articles/5');
    const done = bus.purge({ shields: [...w.cdn.shields.values()], pops: w.cdn.pops }, { tag: 'article-5' });
    const r = await w.at(200, 'fra', get('/articles/5'));
    assert.equal(r.headers['x-version'], '1', 'refilled from the unpurged shield');
    await w.timers.settle(() => done);
    assert.equal(w.cdn.popsById.get('fra').stats().purged, 1, 'and the edge copy was purged before that');
  });
});
