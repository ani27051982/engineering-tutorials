/**
 * Key routing: the hash, the consistent hash ring and hash mod N.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { hash32, HashRing, ModuloRouter, movedKeys } from '../../src/hash.js';

const keys = Array.from({ length: 20_000 }, (_, i) => `sess:${i}`);

describe('hash32', () => {
  it('is deterministic and unsigned 32-bit', () => {
    assert.equal(hash32('sess:abc'), hash32('sess:abc'));
    assert.notEqual(hash32('sess:abc'), hash32('sess:abd'));
    for (const k of keys.slice(0, 100)) assert.ok(hash32(k) >= 0 && hash32(k) < 2 ** 32);
  });
});

describe('HashRing', () => {
  it('spreads keys over the nodes within 25% of the mean', () => {
    const ring = new HashRing(['s0', 's1', 's2', 's3']);
    const count = {};
    for (const k of keys) count[ring.nodeFor(k)] = (count[ring.nodeFor(k)] ?? 0) + 1;
    for (const n of Object.values(count)) assert.ok(Math.abs(n - 5000) < 1250, JSON.stringify(count));
  });

  it('adding a fifth node moves about a fifth of the keys, all of them to the new node', () => {
    const before = new HashRing(['s0', 's1', 's2', 's3']);
    const after = new HashRing(['s0', 's1', 's2', 's3', 's4']);
    let moved = 0;
    for (const k of keys) {
      if (before.nodeFor(k) !== after.nodeFor(k)) {
        moved++;
        assert.equal(after.nodeFor(k), 's4');
      }
    }
    assert.ok(moved / keys.length > 0.12 && moved / keys.length < 0.3);
  });

  it('remove gives the node\'s keys back to the others; an empty ring throws', () => {
    const ring = new HashRing(['a', 'b']);
    ring.remove('a');
    for (const k of keys.slice(0, 50)) assert.equal(ring.nodeFor(k), 'b');
    ring.remove('b');
    assert.throws(() => ring.nodeFor('x'));
  });
});

describe('ModuloRouter', () => {
  it('moves most keys when a node is added (the reason not to use it for a session store)', () => {
    const r = movedKeys(() => new ModuloRouter(['s0', 's1', 's2', 's3']), (x) => x.add('s4'), keys);
    assert.ok(r.movedPct > 70, `${r.movedPct}`);
    const ring = movedKeys(() => new HashRing(['s0', 's1', 's2', 's3']), (x) => x.add('s4'), keys);
    assert.ok(ring.movedPct < 30);
  });
});
