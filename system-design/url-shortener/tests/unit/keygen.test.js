/**
 * Unit tests for keygen: range allocation (KGS), the Feistel code
 * permutation and hash-and-retry codes.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DurableCounter, FeistelCodec, HashCodes, RangeAllocator, RangeIdSource, collisionProbability } from '../../src/keygen.js';

describe('RangeAllocator and RangeIdSource', () => {
  it('gives each server its own range, so ids never collide', () => {
    const allocator = new RangeAllocator({ rangeSize: 100 });
    const a = new RangeIdSource({ allocator, serverId: 'a' });
    const b = new RangeIdSource({ allocator, serverId: 'b' });
    const seen = new Set();
    for (let i = 0; i < 1000; i++) for (const src of [a, b]) seen.add(src.next());
    assert.equal(seen.size, 2000);
  });

  it('prefetches the next range before the current one runs out', () => {
    const allocator = new RangeAllocator({ rangeSize: 100 });
    const src = new RangeIdSource({ allocator, serverId: 'a', prefetchFraction: 0.1 });
    for (let i = 0; i < 89; i++) src.next();
    assert.equal(src.rangesFetched, 1);
    src.next(); // 10 left: fetch the next range now, in the background in production
    assert.equal(src.rangesFetched, 2);
    for (let i = 0; i < 10; i++) src.next();
    assert.equal(src.next(), 100n, 'continues in the prefetched range');
  });

  it('a server crash wastes the rest of its range but never reuses it', () => {
    const allocator = new RangeAllocator({ rangeSize: 1000 });
    const before = new RangeIdSource({ allocator, serverId: 'a' });
    const used = [];
    for (let i = 0; i < 10; i++) used.push(before.next());
    assert.equal(before.crash(), 990);
    const after = new RangeIdSource({ allocator, serverId: 'a' });
    assert.equal(after.next(), 1000n, 'the restarted server gets a fresh range');
    assert.ok(!used.includes(1000n));
  });

  it('an allocator crash after persisting skips a range instead of handing it out twice', () => {
    const durable = new DurableCounter();
    const first = new RangeAllocator({ rangeSize: 10, durable });
    first.allocate('a'); // [0, 10)
    first.failAfterPersist = 1;
    assert.throws(() => first.allocate('b'), /crashed/); // [10, 20) persisted but lost
    const restarted = new RangeAllocator({ rangeSize: 10, durable }); // same durable counter
    assert.deepEqual(restarted.allocate('b'), { start: 20, end: 30 });
  });

  it('the id source retries a failed allocation', () => {
    const allocator = new RangeAllocator({ rangeSize: 10 });
    allocator.failAfterPersist = 2;
    const src = new RangeIdSource({ allocator, serverId: 'a', maxAttempts: 3 });
    assert.equal(src.next(), 20n);
    allocator.failAfterPersist = 5;
    const unlucky = new RangeIdSource({ allocator, serverId: 'b', maxAttempts: 3 });
    assert.throws(() => unlucky.next(), /crashed/);
  });
});

describe('FeistelCodec', () => {
  it('is a bijection: distinct ids give distinct 7-character codes that decode back', () => {
    const codec = new FeistelCodec({ key: 'k1' });
    const codes = new Set();
    for (let id = 0; id < 2000; id++) {
      const code = codec.encode(id);
      assert.equal(code.length, 7);
      assert.equal(codec.decode(code), id);
      codes.add(code);
    }
    assert.equal(codes.size, 2000);
  });

  it('makes neighbouring ids look unrelated, and depends on the key', () => {
    const a = new FeistelCodec({ key: 'k1' });
    const b = new FeistelCodec({ key: 'k2' });
    assert.notEqual(a.encode(1).slice(0, 4), a.encode(2).slice(0, 4));
    assert.notEqual(a.encode(1), b.encode(1));
  });

  it('covers a small domain exactly (cycle walking stays inside it)', () => {
    const codec = new FeistelCodec({ key: 'k', length: 2 }); // 3,844 codes
    const all = new Set();
    for (let id = 0; id < 62 ** 2; id++) all.add(codec.encode(id));
    assert.equal(all.size, 62 ** 2);
    assert.throws(() => codec.encode(62 ** 2), RangeError);
  });
});

describe('HashCodes', () => {
  it('is deterministic per URL and attempt', () => {
    const h = new HashCodes({ length: 7 });
    assert.equal(h.forUrl('https://e.com/', 0), h.forUrl('https://e.com/', 0));
    assert.notEqual(h.forUrl('https://e.com/', 0), h.forUrl('https://e.com/', 1));
    assert.equal(h.forUrl('https://e.com/', 0).length, 7);
  });

  it('birthday bound: collisions become likely around sqrt(space)', () => {
    assert.ok(collisionProbability(1000, 62 ** 7) < 1e-6);
    const half = collisionProbability(Math.sqrt(2 * Math.log(2) * 62 ** 7), 62 ** 7);
    assert.ok(Math.abs(half - 0.5) < 1e-9);
  });
});
