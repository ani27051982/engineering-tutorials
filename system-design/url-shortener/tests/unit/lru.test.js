/**
 * Unit tests for lru.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { LRUCache } from '../../src/lru.js';

describe('LRUCache', () => {
  it('evicts the least recently used entry', () => {
    const c = new LRUCache(2);
    c.set('a', 1);
    c.set('b', 2);
    c.set('c', 3);
    assert.equal(c.get('a'), undefined);
    assert.deepEqual(c.keys(), ['b', 'c']);
    assert.equal(c.evictions, 1);
  });

  it('get refreshes recency', () => {
    const c = new LRUCache(2);
    c.set('a', 1);
    c.set('b', 2);
    c.get('a');
    c.set('c', 3);
    assert.deepEqual(c.keys(), ['a', 'c']);
  });

  it('set on an existing key replaces it without evicting', () => {
    const c = new LRUCache(2);
    c.set('a', 1);
    c.set('b', 2);
    c.set('a', 10);
    assert.equal(c.size, 2);
    assert.equal(c.evictions, 0);
    assert.deepEqual(c.keys(), ['b', 'a']);
    assert.equal(c.get('a'), 10);
  });

  it('delete and has', () => {
    const c = new LRUCache(1);
    c.set('a', 1);
    assert.ok(c.has('a'));
    assert.ok(c.delete('a'));
    assert.ok(!c.delete('a'));
    assert.equal(c.size, 0);
  });

  it('rejects bad capacities', () => {
    assert.throws(() => new LRUCache(0), RangeError);
    assert.throws(() => new LRUCache(1.5), RangeError);
  });
});
