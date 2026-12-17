/**
 * Named bug regressions. Each test is named after a bug a real CDN
 * configuration (or an early version of this code) had, and proves the
 * fixed behaviour. Where the bug is a configuration choice, the test also
 * shows the broken setting, so the difference is visible.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { normaliseUrl } from '../../src/cache-key.js';
import { buildCdn } from '../../src/cdn.js';
import { VirtualScheduler } from '../../src/clock.js';
import { EdgeCache } from '../../src/edge.js';
import { abBucket, createEdgeFunctions, signUrl } from '../../src/edge-compute.js';
import { PurgeBus } from '../../src/invalidation.js';
import { Origin } from '../../src/origin.js';
import { HashRing } from '../../src/pop.js';
import { edgeWorld, get, HOST, ok, scripted } from '../helpers.js';

/** One node in front of a scripted upstream. */
function scriptedNode(respond, o = {}) {
  const timers = new VirtualScheduler();
  const up = scripted(timers, respond, o.ms ?? 10);
  const node = new EdgeCache({ name: 'edge', timers, upstream: up, ...o });
  const at = async (ms, req) => {
    if (ms > timers.now()) await timers.run(ms);
    return timers.settle(() => node.handle(req));
  };
  return { timers, up, node, at };
}

const regions = [
  { name: 'eu', country: 'DE', shieldToOriginMs: 85, pops: [{ id: 'fra', clientMs: 8, shieldMs: 6 }, { id: 'ams', clientMs: 8, shieldMs: 8 }] },
];

describe('HTTP caching rules', () => {
  it('bug_private_response_stored_in_shared_cache', async () => {
    const w = scriptedNode((req) => ok(`hello ${req.headers['x-user']}`, { 'cache-control': 'private, max-age=600' }), { forwardHeaders: ['x-user'] });
    await w.at(0, get('/account', { 'x-user': 'ana' }));
    const bob = await w.at(100, get('/account', { 'x-user': 'bob' }));
    assert.equal(String(bob.body), 'hello bob');
    assert.equal(w.node.store.size, 0);
  });

  it('bug_set_cookie_response_cached_and_replayed_to_everyone', async () => {
    let n = 0;
    const w = scriptedNode(() => ok('page', { 'cache-control': 'public, max-age=600', 'set-cookie': `sid=${++n}` }));
    const a = await w.at(0, get('/page'));
    const b = await w.at(100, get('/page'));
    assert.equal(a.headers['set-cookie'], 'sid=1');
    assert.equal(b.headers['set-cookie'], 'sid=2', 'the second visitor does not get the first one\'s session');
    assert.equal(w.node.store.size, 0);
  });

  it('bug_collapsed_waiters_get_another_users_private_answer', async () => {
    const w = edgeWorld({ rttMs: 50, origin: { materialise: true } });
    const users = ['ana', 'bob', 'cy', 'dee', 'eve'];
    const answers = await w.timers.settle(() => Promise.all(users.map((u) => w.node.handle(get('/api/me', { 'x-user': u })))));
    assert.deepEqual(answers.map((a) => JSON.parse(a.body).user), users);
  });

  it('bug_s_maxage_ignored_edge_uses_browser_max_age', async () => {
    const w = scriptedNode(() => ok('v', { 'cache-control': 'public, max-age=1, s-maxage=60' }));
    await w.at(0, get('/x'));
    const r = await w.at(30_000, get('/x'));
    assert.equal(r.cache, 'hit');
    assert.equal(r.headers['cache-control'], 'public, max-age=1, s-maxage=60', 'browsers still get max-age=1');
  });

  it('bug_vary_ignored_serves_gzip_to_client_without_gzip', async () => {
    const w = edgeWorld();
    await w.at(0, get('/articles/4', { 'accept-encoding': 'gzip' }));
    const plain = await w.at(10, get('/articles/4', { 'accept-encoding': '' }));
    assert.equal(plain.headers['content-encoding'], undefined);
    assert.equal(plain.cache, 'miss');
  });

  it('bug_304_revalidation_replaced_body_with_empty', async () => {
    const w = edgeWorld();
    const first = await w.at(0, get('/images/5.jpg'));
    w.node.purgeTag('image-5', { soft: true });
    await w.at(1_000, get('/images/5.jpg'));
    const r = await w.at(2_000, get('/images/5.jpg'));
    assert.equal(w.origin.stats.notModified, 1);
    assert.equal(r.body.byteLength, first.body.byteLength);
    assert.ok(r.body.byteLength > 0);
  });

  it('bug_revalidated_copy_lost_from_index_after_304', async () => {
    const w = edgeWorld();
    await w.at(0, get('/images/5.jpg'));
    w.node.purgeTag('image-5', { soft: true });
    await w.at(1_000, get('/images/5.jpg'));
    assert.ok(w.node.primaries.has(`${HOST}/images/5.jpg`), 'still indexed after the 304');
    assert.equal((await w.at(2_000, get('/images/5.jpg'))).cache, 'hit');
    assert.equal(w.node.purgeTag('image-5'), 1, 'and still reachable by tag');
  });

  it('bug_stale_if_error_served_beyond_its_window', async () => {
    let down = false;
    const w = scriptedNode(() => (down ? { status: 503, headers: {}, body: 'down' } : ok('v', { 'cache-control': 's-maxage=1, stale-if-error=5' })), { errorBackoffMs: 0 });
    await w.at(0, get('/x'));
    down = true;
    assert.equal((await w.at(3_000, get('/x'))).cache, 'stale', '2 s stale: inside the 5 s window');
    const late = await w.at(10_000, get('/x'));
    assert.equal(late.status, 503, '9 s stale: past the window, the error goes through');
  });

  it('bug_must_revalidate_response_served_stale_on_error', async () => {
    let down = false;
    const w = scriptedNode(() => (down ? { status: 503, headers: {}, body: 'down' } : ok('balance', { 'cache-control': 's-maxage=1, must-revalidate, stale-if-error=600' })));
    await w.at(0, get('/x'));
    down = true;
    const r = await w.at(5_000, get('/x'));
    assert.ok(r.status >= 500);
    assert.notEqual(String(r.body), 'balance');
  });

  it('bug_oversized_object_flushes_whole_cache', async () => {
    const w = scriptedNode((req) => ok(req.url === '/huge' ? 'x'.repeat(5_000) : 'small', { 'cache-control': 'max-age=600' }), { maxBytes: 10_000, maxObjectBytes: 2_000 });
    for (let i = 0; i < 20; i++) await w.at(0, get(`/s${i}`));
    const before = w.node.store.size;
    const huge = await w.at(10, get('/huge'));
    assert.equal(huge.status, 200);
    assert.equal(w.node.store.size, before, 'nothing evicted for an object that cannot be kept');
    assert.equal(w.node.store.evictions, 0);
  });
});

describe('cache keys', () => {
  it('bug_query_param_order_splits_cache_key', () => {
    assert.equal(normaliseUrl(HOST, '/search?b=2&a=1').key, normaliseUrl(HOST, '/search?a=1&b=2').key);
    assert.equal(normaliseUrl('News.Example:80', '/search?a=%7e1').key, normaliseUrl(HOST, '/search?a=~1').key);
  });

  it('bug_cache_buster_param_stripped_from_key_serves_old_asset', () => {
    assert.notEqual(normaliseUrl(HOST, '/static/app.js?v=2').key, normaliseUrl(HOST, '/static/app.js?v=1').key);
    assert.equal(normaliseUrl(HOST, '/static/app.js?v=2&utm_source=x').key, normaliseUrl(HOST, '/static/app.js?v=2').key, 'only tracking parameters are dropped');
  });

  it('bug_signature_params_in_cache_key_destroy_hit_ratio', async () => {
    const fx = createEdgeFunctions({ secret: 's', clock: { now: () => 0 } });
    const w = edgeWorld({ functions: fx });
    for (let i = 0; i < 10; i++) await w.at(i * 10, get(signUrl('/private/r.pdf', 1_000 + i, 's')));
    assert.equal(w.origin.stats.requests, 1, '10 users, 10 signatures, one cached copy');
  });

  it('bug_unkeyed_forwarded_host_header_poisons_cache', async () => {
    const attack = async (o) => {
      const w = edgeWorld({ ...o, origin: { materialise: true } });
      await w.at(0, get('/promo', { 'x-forwarded-host': 'evil.example' }));
      return String((await w.at(1_000, get('/promo'))).body);
    };
    assert.doesNotMatch(await attack({}), /evil/, 'default: the header is not forwarded');
    assert.match(await attack({ forwardHeaders: ['accept-encoding', 'x-forwarded-host'] }), /evil/, 'forwarding an unkeyed header poisons every later visitor');
  });
});

describe('tiers, invalidation and edge compute', () => {
  it('bug_edge_purged_before_shield_refills_old_copy', async () => {
    const run = async (order) => {
      const timers = new VirtualScheduler();
      const origin = new Origin({ timers, materialise: false });
      const cdn = buildCdn({ timers, origin, regions, serversPerPop: 1 });
      await timers.settle(() => cdn.request('fra', get('/articles/5')));
      await timers.settle(() => cdn.request('ams', get('/articles/5')));
      origin.bump('/articles/5');
      const bus = new PurgeBus({ timers, order, delayMs: (t) => (t.tier === 'shield' ? 300 : 100) });
      const done = bus.purge({ shields: [...cdn.shields.values()], pops: cdn.pops }, { tag: 'article-5' });
      // A reader on fra every 50 ms through the purge window.
      const reads = Array.from({ length: 16 }, (_, i) => timers.sleep(i * 50).then(() => cdn.request('fra', get('/articles/5'))));
      await timers.settle(() => Promise.all([done, ...reads]));
      const r = await timers.settle(() => cdn.request('fra', get('/articles/5')));
      return { final: r.headers['x-version'] };
    };
    const inner = await run('inner-first');
    assert.equal(inner.final, '2');
    const parallel = await run('parallel');
    assert.equal(parallel.final, '1', 'the edge refilled the old copy from the shield before the shield was purged');
  });

  it('bug_purge_by_url_leaves_other_vary_variants', async () => {
    const w = edgeWorld();
    for (const enc of ['gzip', 'identity']) await w.at(0, get('/articles/4', { 'accept-encoding': enc }));
    assert.equal(w.node.purgeUrl(HOST, '/articles/4'), 2);
    assert.equal((await w.at(10, get('/articles/4', { 'accept-encoding': 'identity' }))).cache, 'miss');
  });

  it('bug_expired_signed_url_served_from_cache', async () => {
    let nowMs = 0;
    const fx = createEdgeFunctions({ secret: 's', clock: { now: () => nowMs } });
    const w = edgeWorld({ functions: fx });
    const link = signUrl('/private/r.pdf', 60, 's');
    assert.equal((await w.at(0, get(link))).status, 200);
    nowMs = 61_000;
    const r = await w.at(10, get(link));
    assert.equal(r.status, 403, 'the copy is still cached, but the check runs before the lookup');
  });

  it('bug_dead_origin_hammered_by_every_stale_request', async () => {
    const w = edgeWorld();
    await w.at(0, get('/articles/3'));
    w.origin.down = '503';
    await w.timers.run(20_000);
    const before = w.origin.stats.requests;
    for (let i = 0; i < 100; i++) {
      const r = await w.at(20_000 + i * 9, get('/articles/3'));
      assert.equal(r.status, 200);
    }
    assert.ok(w.origin.stats.requests - before <= 2, `origin got ${w.origin.stats.requests - before} requests in 0.9 s`);
  });

  it('bug_client_chosen_ab_variant_header_trusted', async () => {
    const fx = createEdgeFunctions({ clock: { now: () => 0 } });
    const w = edgeWorld({ functions: fx, origin: { materialise: true } });
    const user = ['u1', 'u2', 'u3', 'u4', 'u5'].find((u) => abBucket(u) >= 50);
    const r = await w.at(0, get('/landing', { cookie: `uid=${user}`, 'x-variant': 'B' }));
    assert.equal(r.headers['x-variant'], 'A');
    assert.match(String(r.body), /variant A/);
  });

  it('bug_age_from_shield_ignored_object_lives_twice_its_ttl', async () => {
    const timers = new VirtualScheduler();
    const up = scripted(timers, () => ok('v', { 'cache-control': 'max-age=10' }));
    const shield = new EdgeCache({ name: 'shield', tier: 'shield', timers, upstream: up });
    const edge = new EdgeCache({ name: 'edge', timers, upstream: (r) => shield.handle(r) });
    await timers.settle(() => shield.handle(get('/x')));
    await timers.run(9_000);
    await timers.settle(() => edge.handle(get('/x')));
    await timers.run(12_000);
    const r = await timers.settle(() => edge.handle(get('/x')));
    assert.notEqual(r.cache, 'hit', 'the copy is 12 s old in total');
    assert.equal(up.calls.length, 2);
  });

  it('bug_hash_mod_n_moves_most_keys_when_a_server_is_added', () => {
    const keys = Array.from({ length: 10_000 }, (_, i) => `k${i}`);
    const modN = (k, n) => Number.parseInt(k.slice(1), 10) % n;
    const movedMod = keys.filter((k) => modN(k, 4) !== modN(k, 5)).length / keys.length;
    const ring = new HashRing(['a', 'b', 'c', 'd']);
    const before = keys.map((k) => ring.nodeFor(k));
    ring.add('e');
    const movedRing = keys.filter((k, i) => ring.nodeFor(k) !== before[i]).length / keys.length;
    assert.ok(movedMod > 0.75);
    assert.ok(movedRing < 0.25);
  });
});
