/**
 * Unit tests for the multi-tier CDN (tier path, cache-fill storm with and
 * without request collapsing, popularity-based placement, origin load
 * shedding) and the home feed / up next (time budget and fallback).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { VideoError } from '../../src/errors.js';
import { Catalog, FeedService } from '../../src/feed.js';
import { TieredCdn } from '../../src/tiered-cdn.js';

const regions = { eu: ['eu-1', 'eu-2'], us: ['us-1'] };
const cdn = (opts = {}) => new TieredCdn({ origin: (k) => (k.startsWith('missing') ? null : 1000), regions, edgeBytes: 1e6, regionalBytes: 1e7, shieldBytes: 1e8, ...opts });

describe('TieredCdn', () => {
  it('fills every tier on a miss and serves the next viewer from the nearest copy', () => {
    const c = cdn();
    const first = c.get('v/1', 'eu-1', 0);
    // 10 viewer->edge + 20 + 30 + 100 to origin
    assert.deepEqual(first, { ok: true, servedBy: 'origin', firstByteMs: 160, bytes: 1000 });
    assert.equal(c.get('v/1', 'eu-1', 1000).servedBy, 'edge');
    assert.equal(c.get('v/1', 'eu-2', 1000).servedBy, 'regional', 'same region, other edge');
    assert.equal(c.get('v/1', 'us-1', 1000).servedBy, 'shield', 'other region');
    assert.equal(c.stats().origin.requests, 1);
  });

  it('cache-fill storm: without collapsing every early miss goes to the origin', () => {
    const storm = (collapse) => {
      const c = cdn({ collapse });
      for (let i = 0; i < 60; i++) c.get('viral/0', ['eu-1', 'eu-2', 'us-1'][i % 3], i); // 60 requests in 60 ms
      return c.stats();
    };
    const none = storm('none');
    assert.equal(none.origin.requests, 60, 'the object is still in flight, so nobody finds it');
    const shield = storm('shield');
    assert.equal(shield.origin.requests, 1);
    assert.equal(shield.shield.collapsed, 59);
    const all = storm('all');
    assert.equal(all.origin.requests, 1);
    assert.ok(all.edge.collapsed > 0, 'edges collapse too, so fewer requests even reach the shield');
    assert.ok(all.shield.requests < shield.shield.requests);
  });

  it('a collapsed request waits for the fetch already in flight, not for a new one', () => {
    const c = cdn({ collapse: 'shield' });
    c.get('x', 'eu-1', 0); // reaches the shield at t=0, arrives there at t=100
    const r = c.get('x', 'us-1', 40);
    assert.equal(r.servedBy, 'shield');
    // ready at the shield at 100, +30 to regional, +20 to edge, +10 to viewer, minus now
    assert.equal(r.firstByteMs, 100 + 30 + 20 + 10 - 40);
  });

  it('popularity-based placement keeps one-off videos out of the small edge', () => {
    const c = cdn({ edgeAdmitAfter: 2 });
    c.get('tail', 'eu-1', 0);
    assert.equal(c.get('tail', 'eu-1', 1000).servedBy, 'regional', 'first request was not admitted at the edge');
    assert.equal(c.get('tail', 'eu-1', 2000).servedBy, 'edge', 'second request admitted it');
    assert.equal(c.stats().edge.notAdmitted, 1);
  });

  it('the origin sheds load beyond its concurrency with 503', () => {
    const c = cdn({ originConcurrency: 2 });
    assert.equal(c.get('a', 'eu-1', 0).ok, true);
    assert.equal(c.get('b', 'eu-1', 0).ok, true);
    assert.deepEqual(c.get('c', 'eu-1', 0), { ok: false, status: 503 });
    assert.equal(c.get('c', 'eu-1', 100).ok, true, 'the first two fetches finished at 100 ms');
    assert.equal(c.stats().origin.refused, 1);
  });

  it('reports 404 for unknown objects, 400 for unknown PoPs and resets counters', () => {
    const c = cdn();
    assert.deepEqual(c.get('missing/1', 'eu-1', 0), { ok: false, status: 404 });
    assert.throws(() => c.get('v', 'mars-1', 0), (e) => e instanceof VideoError && e.status === 400);
    assert.throws(() => cdn({ collapse: 'maybe' }), RangeError);
    c.get('v', 'eu-1', 0);
    c.resetStats();
    assert.deepEqual(c.stats().origin, { requests: 0, bytes: 0, refused: 0 });
    assert.equal(c.get('v', 'eu-1', 500).servedBy, 'edge', 'the cache survives a reset of the counters');
    assert.deepEqual(c.pops(), ['eu-1', 'eu-2', 'us-1']);
  });
});

describe('FeedService', () => {
  const NOW = 1_000_000_000;
  const setup = (latency = () => 10, blocked = new Set()) => {
    const catalog = new Catalog();
    const views = new Map();
    const add = (id, channel, category, hoursAgo, v) => {
      catalog.add({ videoId: id, title: id, channel, category, publishedAt: NOW - hoursAgo * 3_600_000 });
      views.set(id, v);
    };
    add('a1', 'alpha', 'food', 3, 10); // uploaded oldest first
    add('a2', 'alpha', 'food', 2, 20);
    add('a3', 'alpha', 'food', 1, 30);
    add('b1', 'beta', 'music', 1, 5000);
    add('b2', 'beta', 'music', 9, 9000);
    add('g1', 'gamma', 'food', 4, 7000);
    const feed = new FeedService({ catalog, clock: new ManualClock(NOW), views: (id) => views.get(id) ?? 0, visible: (id) => !blocked.has(id), budgetMs: 80, size: 4, latency });
    return feed;
  };

  it('mixes subscriptions with popular and skips what was watched', () => {
    const f = setup();
    f.subscribe('u', 'alpha');
    f.watched('u', 'a1');
    const r = f.home('u');
    assert.deepEqual(r.items.map((i) => `${i.videoId}:${i.reason}`), ['a3:subscription', 'a2:subscription', 'b2:popular', 'g1:popular']);
    assert.equal(r.degraded, false);
  });

  it('a slow source is dropped at the budget and the feed is filled from fallback', () => {
    const f = setup((s) => (s === 'subscriptions' ? 500 : 10));
    f.subscribe('u', 'alpha');
    const r = f.home('u');
    assert.equal(r.degraded, true);
    assert.deepEqual(r.sources.subscriptions, { ok: false, ms: 80 });
    assert.equal(r.elapsedMs, 80, 'we never wait longer than the budget');
    assert.equal(r.items.length, 4);
    assert.equal(f.stats.timeouts.subscriptions, 1);
  });

  it('never returns an empty page when every source times out', () => {
    const f = setup(() => 1000);
    const r = f.home('u');
    assert.equal(r.items.length, 4);
    assert.ok(r.items.every((i) => i.reason === 'fallback'));
    assert.equal(r.fallbackItems, 4);
  });

  it('hides blocked videos everywhere', () => {
    const f = setup(() => 10, new Set(['b2']));
    assert.ok(!f.popular().includes('b2'));
    assert.ok(!f.home('u').items.some((i) => i.videoId === 'b2'));
  });

  it('up next prefers the same channel, then popular in the category', () => {
    const f = setup();
    const r = f.upNext('a1', 'u');
    assert.deepEqual(r.items.map((i) => `${i.videoId}:${i.reason}`), ['a3:same_channel', 'a2:same_channel', 'g1:popular_in_category', 'b2:fallback']);
    assert.throws(() => f.upNext('zzz', 'u'), (e) => e.status === 404);
    assert.throws(() => f.home(''), (e) => e.status === 400);
  });
});
