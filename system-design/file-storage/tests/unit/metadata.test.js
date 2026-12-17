/**
 * Unit tests: namespace routing on a consistent-hash ring, moves and
 * rebalancing, followers and read-your-writes (src/metadata.js).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BlockStore } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { HashRing, MetadataCluster, fnv1a32 } from '../../src/metadata.js';
import { ROOT } from '../../src/namespace.js';

const cluster = (options = {}) => {
  const clock = new ManualClock(0);
  return new MetadataCluster({ clock, blocks: new BlockStore({ clock }), ...options });
};
const fill = (c, n) => {
  for (let i = 0; i < n; i++) c.create(`u.user${i}`, { kind: 'user', owner: `user${i}` });
};

describe('HashRing', () => {
  it('is deterministic and spreads keys over every node', () => {
    const ring = new HashRing({ nodes: ['a', 'b', 'c', 'd'] });
    const counts = {};
    for (let i = 0; i < 4000; i++) counts[ring.owner(`k${i}`)] = (counts[ring.owner(`k${i}`)] ?? 0) + 1;
    assert.deepEqual(Object.keys(counts).sort(), ['a', 'b', 'c', 'd']);
    for (const n of Object.values(counts)) assert.ok(n > 600 && n < 1400, `uneven: ${n}`);
    assert.equal(new HashRing({ nodes: ['d', 'c', 'b', 'a'] }).owner('k1'), ring.owner('k1'));
  });

  it('fnv1a32 is a 32-bit unsigned hash', () => {
    const h = fnv1a32('hello');
    assert.ok(Number.isInteger(h) && h >= 0 && h < 2 ** 32);
  });
});

describe('MetadataCluster routing', () => {
  it('every namespace lives on exactly one shard', () => {
    const c = cluster({ shards: 4 });
    fill(c, 200);
    const total = [...c.shards.values()].reduce((s, x) => s + x.namespaces.size, 0);
    assert.equal(total, 200);
    for (const ns of c.namespaceIds()) assert.ok(c.shards.get(c.shardFor(ns)).namespaces.has(ns));
  });

  it('refuses to create a namespace twice (409) and 404s an unknown one', () => {
    const c = cluster();
    c.create('u.ana', { kind: 'user', owner: 'ana' });
    assert.throws(() => c.create('u.ana', { kind: 'user', owner: 'ana' }), { status: 409 });
    assert.throws(() => c.get('u.nobody'), { status: 404 });
  });

  it('adding a shard moves about 1/(n+1) of the namespaces, all to the new shard', () => {
    const c = cluster({ shards: 8 });
    fill(c, 2000);
    const before = new Map(c.namespaceIds().map((ns) => [ns, c.shardFor(ns)]));
    const moved = c.addShard('m8');
    let changed = 0;
    for (const [ns, s] of before) {
      if (c.shardFor(ns) !== s) {
        changed++;
        assert.equal(c.shardFor(ns), 'm8');
      }
    }
    assert.equal(changed, moved);
    assert.ok(moved > 2000 / 9 * 0.6 && moved < 2000 / 9 * 1.4, `moved ${moved}`);
  });

  it('a namespace being moved refuses writes with 503, then works on its new shard', () => {
    const c = cluster({ shards: 2 });
    c.create('u.ana', { kind: 'user', owner: 'ana' });
    const from = c.shardFor('u.ana');
    const to = from === 'm0' ? 'm1' : 'm0';
    c.beginMove('u.ana');
    assert.throws(() => c.write('u.ana', (n) => n.mkdir(ROOT, 'x', { by: 'ana' })), { status: 503 });
    c.finishMove('u.ana', to);
    assert.equal(c.shardFor('u.ana'), to);
    c.write('u.ana', (n) => n.mkdir(ROOT, 'x', { by: 'ana' }));
    assert.equal(c.get('u.ana').seq, 1);
  });
});

describe('MetadataCluster rebalancing', () => {
  it('moves load from the hottest shard until max/mean is under the target', () => {
    const c = cluster({ shards: 4 });
    fill(c, 400);
    const load = new Map(c.namespaceIds().map((ns, i) => [ns, i < 40 ? 50 : 1]));
    const mean = (m) => [...m.values()].reduce((a, b) => a + b, 0) / m.size;
    const before = c.shardLoad(load);
    for (const m of c.planRebalance({ load, maxOverMean: 1.1, maxMoves: 1000 })) c.moveNamespace(m.ns, m.to);
    const after = c.shardLoad(load);
    assert.ok(Math.max(...after.values()) <= Math.max(...before.values()));
    assert.ok(Math.max(...after.values()) / mean(after) <= 1.1 + 1e-9);
  });

  it('a hot namespace cannot be split by moving it: the best plan isolates it', () => {
    const c = cluster({ shards: 4 });
    fill(c, 100);
    const load = new Map(c.namespaceIds().map((ns) => [ns, 1]));
    load.set('u.user0', 1000);
    for (const m of c.planRebalance({ load, maxMoves: 1000 })) c.moveNamespace(m.ns, m.to);
    const hot = c.shardFor('u.user0');
    assert.equal(c.shardLoad(load).get(hot), 1000);
    assert.equal(c.shards.get(hot).namespaces.size, 1);
  });

  it('a balanced cluster plans no moves', () => {
    const c = cluster({ shards: 4 });
    fill(c, 4);
    assert.deepEqual(c.planRebalance({ load: new Map() }), []);
  });
});

describe('followers and read-your-writes', () => {
  const setup = () => {
    const c = cluster({ shards: 1, followers: 2, replication: 'manual' });
    c.create('u.ana', { kind: 'user', owner: 'ana' });
    c.write('u.ana', (n) => n.mkdir(ROOT, 'a', { by: 'ana' }));
    return c;
  };

  it('policy "any" may read a stale follower: the write is missing (the anomaly)', () => {
    const c = setup();
    const page = c.readJournal('u.ana', 0, { policy: 'any' });
    assert.match(page.servedBy, /\/f\d$/);
    assert.equal(page.entries.length, 0);
  });

  it('with minSeq the read falls back to the primary and sees the write', () => {
    const c = setup();
    const page = c.readJournal('u.ana', 0, { minSeq: 1 });
    assert.equal(page.servedBy, 'm0/p');
    assert.equal(page.entries.length, 1);
    assert.equal(c.primaryFallbacks, 1);
  });

  it('after replication, followers serve it and the primary is spared', () => {
    const c = setup();
    assert.equal(c.lag('u.ana'), 1);
    c.replicate();
    assert.equal(c.lag('u.ana'), 0);
    const page = c.readJournal('u.ana', 0, { minSeq: 1 });
    assert.match(page.servedBy, /\/f\d$/);
    assert.equal(page.entries.length, 1);
  });

  it('a follower behind the cursor answers "nothing new", never older entries', () => {
    const c = setup();
    const f = c.shards.get('m0').followers[0].id;
    assert.deepEqual(c.readJournalFrom(f, 'u.ana', 1).entries, []);
  });

  it('counts operations per node and per namespace (for hot-spot detection)', () => {
    const c = setup();
    c.readJournal('u.ana', 0, { policy: 'primary' });
    assert.equal(c.nodeOps.get('m0/p'), 2);
    assert.equal(c.namespaceOps.get('u.ana'), 2);
  });
});
