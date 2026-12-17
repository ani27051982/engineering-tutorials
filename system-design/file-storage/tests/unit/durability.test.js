/**
 * Unit tests: erasure coding over GF(256), replication, placement across
 * racks, failures, bit rot, scrub and repair (src/durability.js).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { sha256 } from '../../src/blockstore.js';
import { DurableBlockStore, ErasureCode, Replication, durabilityMath, gfInv, gfMul, placeFragments } from '../../src/durability.js';
import { randomBytes } from '../../src/errors.js';

const rackList = (n) => Array.from({ length: n }, (_, i) => ({ id: `r${i}`, nodes: [{ id: `r${i}n0`, alive: true }, { id: `r${i}n1`, alive: true }] }));
const racks = rackList(12);

describe('GF(256) arithmetic', () => {
  it('every non-zero element has an inverse', () => {
    for (let a = 1; a < 256; a++) assert.equal(gfMul(a, gfInv(a)), 1);
  });

  it('multiplication is commutative and 0 absorbs', () => {
    for (const [a, b] of [[3, 7], [200, 17], [255, 255]]) assert.equal(gfMul(a, b), gfMul(b, a));
    assert.equal(gfMul(0, 99), 0);
  });
});

describe('ErasureCode 6+3', () => {
  const ec = new ErasureCode({ k: 6, m: 3 });
  const data = randomBytes(10_000, 1);

  it('is systematic: the first k fragments are the data', () => {
    const frags = ec.encode(data);
    assert.equal(frags.length, 9);
    assert.deepEqual(Buffer.concat(frags.slice(0, 6)).subarray(0, data.length), data);
  });

  it('decodes from any 6 of the 9 fragments (all 84 ways to lose 3)', () => {
    const frags = ec.encode(data);
    let combos = 0;
    for (let a = 0; a < 9; a++) for (let b = a + 1; b < 9; b++) for (let c = b + 1; c < 9; c++) {
      const some = frags.map((f, i) => ([a, b, c].includes(i) ? null : f));
      assert.deepEqual(ec.decode(some, data.length), data);
      combos++;
    }
    assert.equal(combos, 84);
  });

  it('fails with fewer than k fragments', () => {
    const frags = ec.encode(data).map((f, i) => (i < 4 ? null : f));
    assert.throws(() => ec.decode(frags, data.length));
  });

  it('rebuilds a single lost fragment exactly', () => {
    const frags = ec.encode(data);
    const lost = frags.map((f, i) => (i === 7 ? null : f));
    assert.deepEqual(ec.rebuild(lost, data.length, 7), frags[7]);
  });
});

describe('Replication', () => {
  it('any one copy is enough', () => {
    const r = new Replication({ copies: 3 });
    const data = randomBytes(100, 2);
    assert.deepEqual(r.decode([null, null, r.encode(data)[2]], data.length), data);
  });
});

describe('placeFragments', () => {
  it('puts every fragment on a different rack, deterministically', () => {
    const hash = sha256(Buffer.from('x'));
    const p = placeFragments(hash, racks, 9);
    assert.equal(new Set(p.map((n) => n.split('n')[0])).size, 9);
    assert.deepEqual(placeFragments(hash, racks, 9), p);
  });

  it('refuses when there are not enough racks (503)', () => {
    assert.throws(() => placeFragments(sha256(Buffer.from('x')), rackList(5), 9), { status: 503 });
  });
});

describe('DurableBlockStore', () => {
  for (const scheme of ['ec', 'replication']) {
    it(`${scheme}: survives a rack failure and repair restores full redundancy`, () => {
      const store = new DurableBlockStore({ scheme, racks: 12 });
      const blocks = Array.from({ length: 40 }, (_, i) => randomBytes(3000, 10 + i));
      const hashes = blocks.map((b) => store.put(b).hash);
      store.failRack('r5');
      hashes.forEach((h, i) => assert.deepEqual(store.get(h), blocks[i]));
      const r = store.repair();
      assert.equal(r.unrecoverable, 0);
      assert.ok(r.fragmentsRepaired > 0);
      assert.equal(store.repair().fragmentsRepaired, 0, 'nothing left to repair');
      // After repair a second and third rack failure are still fine.
      store.failRack('r1');
      if (scheme === 'ec') store.failRack('r9');
      hashes.forEach((h, i) => assert.deepEqual(store.get(h), blocks[i]));
    });
  }

  it('erasure coding stores 1.5x, replication 3x', () => {
    const ec = new DurableBlockStore({ scheme: 'ec' });
    const rep = new DurableBlockStore({ scheme: 'replication' });
    for (let i = 0; i < 10; i++) {
      ec.put(randomBytes(6000, i));
      rep.put(randomBytes(6000, i));
    }
    assert.equal(ec.stats().overhead, 1.5);
    assert.equal(rep.stats().overhead, 3);
  });

  it('erasure coding repair reads k times what it writes', () => {
    const store = new DurableBlockStore({ scheme: 'ec' });
    for (let i = 0; i < 30; i++) store.put(randomBytes(6000, i));
    store.failRack('r0');
    const r = store.repair();
    assert.equal(r.repairBytesRead, 6 * r.repairBytesWritten);
  });

  it('blocks shorter than k bytes still encode and decode', () => {
    const store = new DurableBlockStore({ scheme: 'ec' });
    for (const text of ['', 'a', 'abc', 'abcdefg']) {
      const { hash } = store.put(Buffer.from(text));
      assert.equal(store.get(hash).toString(), text);
    }
  });

  it('a corrupted fragment is detected by its checksum, skipped, and fixed by the scrub', () => {
    const store = new DurableBlockStore({ scheme: 'ec' });
    const data = randomBytes(6000, 3);
    const { hash } = store.put(data);
    store.corrupt(hash, 0);
    assert.deepEqual(store.get(hash), data);
    assert.ok(store.corruptFragmentsSeen >= 1);
    assert.equal(store.repair().fragmentsRepaired, 1);
  });

  it('keeps the BlockStore contract: refcounts and grace-period collection', () => {
    const store = new DurableBlockStore({ scheme: 'ec' });
    const { hash } = store.put(Buffer.from('abc'));
    store.retain(hash);
    store.release(hash);
    assert.equal(store.refs(hash), 0);
    assert.equal(store.collectGarbage({ graceMs: 60_000 }), 0, 'still inside the grace period');
    assert.equal(store.has(hash), true);
    assert.equal(store.collectGarbage(), 1);
    assert.equal(store.has(hash), false);
  });

  it('losing more racks than the code tolerates loses blocks', () => {
    const store = new DurableBlockStore({ scheme: 'ec' });
    const hashes = Array.from({ length: 60 }, (_, i) => store.put(randomBytes(600, i)).hash);
    for (const r of ['r0', 'r1', 'r2', 'r3']) store.failRack(r);
    assert.ok(hashes.some((h) => store.get(h) === null));
  });
});

describe('durabilityMath', () => {
  it('erasure coding: half the overhead, one more failure tolerated, six times the repair reads', () => {
    const m = durabilityMath({ diskTB: 16 });
    assert.equal(m.replication.overhead, 3);
    assert.equal(m.erasure.overhead, 1.5);
    assert.equal(m.erasure.toleratesFailures, m.replication.toleratesFailures + 1);
    assert.equal(m.erasure.repairReadTBPerDisk, 6 * m.replication.repairReadTBPerDisk);
  });
});
