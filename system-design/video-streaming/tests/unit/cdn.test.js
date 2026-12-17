/**
 * Unit tests for cdn.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ByteLru, CdnNetwork, Origin } from '../../src/cdn.js';
import { VideoError } from '../../src/errors.js';

const obj = (n) => ({ length: n });

describe('ByteLru', () => {
  it('evicts least recently used entries until the new one fits', () => {
    const c = new ByteLru(100);
    c.set('a', obj(40), 40);
    c.set('b', obj(40), 40);
    c.get('a');
    c.set('c', obj(40), 40);
    assert.deepEqual(c.keys(), ['a', 'c']);
    assert.equal(c.bytes, 80);
    assert.equal(c.evictions, 1);
  });

  it('refuses an object larger than the whole cache without evicting anything', () => {
    const c = new ByteLru(100);
    c.set('a', obj(60), 60);
    assert.equal(c.set('huge', obj(101), 101), false);
    assert.deepEqual(c.keys(), ['a']);
  });

  it('replaces an existing key and keeps the byte count right', () => {
    const c = new ByteLru(100);
    c.set('a', obj(60), 60);
    c.set('a', obj(30), 30);
    assert.equal(c.bytes, 30);
    assert.equal(c.size, 1);
  });

  it('counts hits and misses', () => {
    const c = new ByteLru(10);
    c.get('x');
    c.set('x', obj(1), 1);
    c.get('x');
    assert.deepEqual(c.stats(), { hits: 1, misses: 1, evictions: 0, bytes: 1, entries: 1, hitRatio: 0.5 });
    assert.throws(() => new ByteLru(-1), RangeError);
  });
});

describe('CdnNetwork', () => {
  const origin = () => new Origin((key) => (key.startsWith('seg') ? obj(10) : null));

  it('serves edge -> shield -> origin and fills the tiers on the way back', () => {
    const cdn = new CdnNetwork({ origin: origin(), pops: ['eu', 'us'], edgeCapacityBytes: 100, shieldCapacityBytes: 100 });
    assert.equal(cdn.get('seg1', 'eu').servedBy, 'origin');
    assert.equal(cdn.get('seg1', 'eu').servedBy, 'edge');
    assert.equal(cdn.get('seg1', 'us').servedBy, 'shield');
    assert.equal(cdn.stats().origin.requests, 1);
  });

  it('without a shield every edge miss reaches the origin', () => {
    const cdn = new CdnNetwork({ origin: origin(), pops: ['eu', 'us'], edgeCapacityBytes: 100 });
    cdn.get('seg1', 'eu');
    cdn.get('seg1', 'us');
    assert.equal(cdn.stats().origin.requests, 2);
    assert.equal(cdn.stats().shield, null);
  });

  it('returns null for a missing object and does not cache the miss', () => {
    const o = origin();
    const cdn = new CdnNetwork({ origin: o, pops: ['eu'], edgeCapacityBytes: 100, shieldCapacityBytes: 100 });
    assert.equal(cdn.get('nope', 'eu'), null);
    assert.equal(cdn.get('nope', 'eu'), null);
    assert.equal(o.requests, 2);
  });

  it('reports the edge hit ratio and rejects unknown PoPs', () => {
    const cdn = new CdnNetwork({ origin: origin(), pops: ['eu'], edgeCapacityBytes: 100 });
    cdn.get('seg1', 'eu');
    cdn.get('seg1', 'eu');
    cdn.get('seg1', 'eu');
    assert.equal(Math.round(cdn.stats().edgeHitRatio * 100), 67);
    assert.throws(() => cdn.get('seg1', 'mars'), (e) => e instanceof VideoError && e.status === 400);
    assert.throws(() => new CdnNetwork({ origin: origin(), pops: [], edgeCapacityBytes: 1 }), RangeError);
  });
});
