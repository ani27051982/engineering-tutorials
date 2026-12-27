/**
 * The cache engine on a virtual clock: read paths, the store check, feed
 * gaps and duplicates, bounded staleness, coalescing and caps, errors, and
 * reading your own writes.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DatabaseDown } from '../../src/database.js';
import { Loader } from '../../src/loader.js';
import { verify } from '../../src/oracle.js';
import { InPlace, RangeTags, RowTags } from '../../src/strategies.js';
import { ids, shoes, world } from '../helpers.js';

const page = shoes({ limit: 3 });

describe('reads', () => {
  it('miss, then hit, then expired', async () => {
    const w = world({ ttlMs: 1000 });
    assert.equal((await w.read(page)).source, 'miss');
    assert.equal((await w.read(page, { at: 1009 })).source, 'hit', 'stored at 10 ms, so it lives until 1010');
    assert.equal((await w.read(page, { at: 1010 })).source, 'miss');
    assert.equal(w.cache.stats.expired, 1);
    assert.equal(w.db.stats.queries, 2);
  });

  it('50 readers of one cold key make one query', async () => {
    const w = world();
    const all = await w.timers.settle(() => Promise.all(Array.from({ length: 50 }, () => w.cache.read(page))));
    assert.equal(w.db.stats.queries, 1);
    assert.deepEqual([w.cache.stats.miss, w.cache.stats.coalesced], [1, 49]);
    for (const a of all) assert.deepEqual(ids(a), [1, 2, 3]);
  });

  it('evicts the least recently used entry and removes it from the index', async () => {
    const strategy = new RangeTags();
    const w = world({ strategy, maxEntries: 2 });
    const [a, b, c] = [1, 2, 3].map((limit) => shoes({ limit }));
    await w.read(a);
    await w.read(b);
    await w.read(a); // b is now the oldest
    await w.read(c);
    assert.deepEqual([...w.cache.entries.keys()], [a.key, c.key]);
    assert.equal(strategy.entries.size, 2);
    assert.equal(w.cache.stats.evicted, 1);
  });

  it('a hit never shows the headroom rows', async () => {
    const w = world({ strategy: new InPlace({ headroom: 4 }) });
    assert.equal((await w.read(page)).rows.length, 3);
    assert.equal((await w.read(page)).rows.length, 3);
  });
});

describe('changes', () => {
  it('drops at once when no stale answer is allowed', async () => {
    const w = world();
    await w.read(page);
    w.table.remove(1);
    await w.settle();
    assert.equal(w.cache.entries.size, 0);
    assert.deepEqual(ids(await w.read(page)), [2, 3, 4]);
  });

  it('ignores a change that no result can show', async () => {
    const w = world();
    await w.read(page);
    w.table.update(1, { stock: 4 });
    await w.settle();
    assert.equal(w.cache.stats.invisibleChanges, 1);
    assert.equal((await w.read(page)).source, 'hit');
  });

  it('a delivery that comes twice is applied once', async () => {
    const count = shoes({ kind: 'count' });
    const w = world({ strategy: new InPlace() });
    await w.read(count);
    const change = w.table.remove(1);
    await w.settle();
    w.cache.apply(change);
    assert.equal(w.cache.stats.duplicateChanges, 1);
    assert.equal((await w.read(count)).count, 7);
  });

  it('a lost message is noticed at the next one, and everything is dropped', async () => {
    const w = world();
    await w.read(page);
    await w.read(shoes({ kind: 'count' }));
    w.feed.lose.add(w.table.lsn + 1);
    w.table.remove(1);
    await w.settle();
    assert.equal(verify(w.cache).wrong.length, 2, 'until the next message nobody can know');
    w.table.update(8, { price: 8001 });
    await w.settle();
    assert.equal(w.cache.stats.gaps, 1);
    assert.equal(w.cache.entries.size, 0);
    assert.equal(w.cache.strategy.entries.size, 0);
    assert.deepEqual(ids(await w.read(page)), [2, 3, 4]);
  });

  it('a gap while a read is on its way: the answer is not stored', async () => {
    const w = world({ feedDelayMs: 1 });
    w.timers.setTimeout(() => {
      w.feed.lose.add(w.table.lsn + 1);
      w.table.remove(1);
      w.table.update(8, { price: 8001 });
    }, 2);
    await w.read(page);
    assert.equal(w.cache.stats.storesRejected, 1);
    assert.equal(w.cache.entries.size, 0);
  });

  it('a stalled feed serves old answers for at most the TTL', async () => {
    const w = world({ ttlMs: 1000 });
    await w.read(page);
    w.feed.stall();
    w.table.remove(1);
    assert.deepEqual(ids(await w.read(page, { at: 900 })), [1, 2, 3]);
    assert.deepEqual(ids(await w.read(page, { at: 1100 })), [2, 3, 4]);
    w.feed.resume();
    assert.equal(w.cache.applied, w.table.lsn);
    assert.equal((await w.read(page)).source, 'hit', 'the late change is already in the reloaded answer');
  });
});

describe('the oracle', () => {
  it('skips an entry past its TTL, which no reader would get', async () => {
    const w = world({ ttlMs: 1000 });
    await w.read(page); // stored at 10 ms
    w.feed.stall();
    w.table.remove(1);
    await w.timers.run(1009);
    assert.deepEqual(verify(w.cache), { checked: 1, wrong: [page.key] });
    await w.timers.run(1010);
    assert.deepEqual(verify(w.cache), { checked: 0, wrong: [] });
  });
});

describe('the store check', () => {
  /** A read whose snapshot is taken at 0 ms and arrives at 10 ms; `act` runs at 2 ms and reaches the cache at 3 ms. */
  const overtaken = async (act, options) => {
    const w = world({ feedDelayMs: 1, ...options });
    w.timers.setTimeout(() => act(w.table), 2);
    const answer = await w.read(options?.query ?? page);
    return { w, answer };
  };

  it('does not store an answer that a change overtook, but still gives it to its reader', async () => {
    const { w, answer } = await overtaken((t) => t.remove(1));
    assert.deepEqual(ids(answer), [1, 2, 3]);
    assert.equal(answer.staleMs, 8);
    assert.equal(w.cache.stats.storesRejected, 1);
    assert.deepEqual(ids(await w.read(page)), [2, 3, 4]);
  });

  it('stores it when the changes on the way cannot alter it', async () => {
    const { w } = await overtaken((t) => t.remove(8));
    assert.equal(w.cache.stats.storesRejected, 0);
    assert.equal((await w.read(page)).source, 'hit');
  });

  it('row tags check the rows of the answer', async () => {
    const { w } = await overtaken((t) => t.remove(1), { strategy: new RowTags() });
    assert.equal(w.cache.stats.storesRejected, 1);
  });

  it('in place replays the changes on the answer and stores the result', async () => {
    const { w, answer } = await overtaken((t) => {
      t.remove(1);
      t.insert({ id: 30, category: 'shoes', price: 2500 });
    }, { strategy: new InPlace({ headroom: 2 }) });
    assert.deepEqual(ids(answer), [2, 30, 3]);
    assert.equal(w.cache.stats.storesRejected, 0);
    assert.deepEqual(verify(w.cache), { checked: 1, wrong: [] });
  });

  it('refuses an answer older than the log it keeps', async () => {
    const { w } = await overtaken((t) => {
      for (const id of [5, 6, 7, 8]) t.remove(id); // none of them is on the page
    }, { logSize: 2 });
    assert.equal(w.cache.stats.storesRejected, 1);
    assert.equal(w.cache.entries.size, 0);
  });

  it('with stale answers allowed, keeps it marked with the time it stopped being true', async () => {
    const { w } = await overtaken((t) => t.remove(1), { maxStaleMs: 100 });
    const [entry] = w.cache.entries.values();
    assert.equal(entry.staleSince, 2, 'the commit time, not the time the cache noticed');
  });
});

describe('bounded staleness', () => {
  it('serves the old answer inside the bound, rebuilds behind, and is right after', async () => {
    const w = world({ maxStaleMs: 100 });
    await w.read(page);
    await w.timers.run(20);
    w.table.remove(1);
    const old = await w.read(page, { at: 60 });
    assert.deepEqual([old.source, old.staleMs, ids(old)], ['stale', 40, [1, 2, 3]]);
    const now = await w.read(page);
    assert.deepEqual([now.source, ids(now)], ['hit', [2, 3, 4]]);
  });

  it('past the bound the reader waits for the database', async () => {
    const w = world({ maxStaleMs: 100 });
    await w.read(page);
    await w.timers.run(20);
    w.table.remove(1);
    const a = await w.read(page, { at: 121 });
    assert.deepEqual([a.source, ids(a)], ['miss', [2, 3, 4]]);
  });

  it('a later change does not restart the clock', async () => {
    const w = world({ maxStaleMs: 100, rebuildEveryMs: 1000 });
    await w.read(page);
    await w.timers.run(20);
    w.table.remove(1);
    await w.timers.run(100);
    w.table.remove(2);
    assert.equal((await w.read(page, { at: 121 })).source, 'miss');
  });

  it('rebuilds one key at most once per interval', async () => {
    const w = world({ maxStaleMs: 10_000, rebuildEveryMs: 100 });
    await w.read(page); // stored at 10 ms
    for (let t = 20; t < 420; t += 10) {
      await w.timers.run(t);
      w.table.update(1, { price: 1000 + t });
      await w.timers.run(t + 6);
      w.cache.read(page);
    }
    await w.settle();
    // Loads can start at 110, 220 and 330 ms or later: each one stores 10 ms after it starts.
    assert.equal(w.db.stats.queries, 1 + 3);
  });
});

describe('the loader and the database limit', () => {
  it('never runs more than maxLoads at once, over many keys', async () => {
    const w = world({ maxLoads: 3 });
    await w.timers.settle(() => Promise.all(Array.from({ length: 20 }, (_, i) => w.cache.read(shoes({ limit: i + 1 })))));
    assert.equal(w.db.stats.peakInFlight, 3);
    assert.equal(w.cache.loader.stats.peakQueue, 17);
    assert.equal(w.db.stats.queries, 20);
    assert.equal(w.cache.loader.running, 0);
  });

  it('without coalescing every reader queries and the database queue grows', async () => {
    const w = world({ coalesce: false, maxLoads: Infinity, database: { slots: 2 } });
    await w.timers.settle(() => Promise.all(Array.from({ length: 10 }, () => w.cache.read(page))));
    assert.deepEqual([w.db.stats.queries, w.db.stats.peakInFlight, w.db.stats.peakQueue, w.db.inFlight], [10, 2, 8, 0]);
    assert.equal(w.cache.entries.size, 1);
    assert.equal(w.cache.strategy.entries.size, 1, 'nine replaced entries left the index');
  });

  it('a failed load frees its slot and is not remembered', async () => {
    const loader = new Loader({ maxLoads: 1 });
    await assert.rejects(loader.load('k', async () => {
      throw new Error('no');
    }).result, /no/);
    assert.equal(loader.has('k'), false);
    assert.equal(await loader.load('k', async () => 7).result, 7);
  });
});

describe('the database is down', () => {
  it('hits and stale answers go on; past the bound the error reaches the reader', async () => {
    const w = world({ maxStaleMs: 100 });
    await w.read(page);
    w.db.down = true;
    assert.equal((await w.read(page)).source, 'hit');
    await w.timers.run(20);
    w.table.remove(1);
    assert.equal((await w.read(page, { at: 50 })).source, 'stale');
    assert.equal(w.cache.stats.refreshErrors, 1);
    await assert.rejects(w.read(page, { at: 200 }), DatabaseDown);
    w.db.down = false;
    assert.deepEqual(ids(await w.read(page)), [2, 3, 4]);
    assert.equal(w.db.stats.errors, 2);
  });
});

describe('reading your own writes', () => {
  it('goes round a cache that has not seen the write yet', async () => {
    const w = world({ feedDelayMs: 1000 });
    await w.read(page);
    const { lsn } = w.table.remove(1);
    const mine = await w.timers.run(20).then(() => {
      const p = w.cache.read(page, { minLsn: lsn });
      return w.timers.run(40).then(() => p);
    });
    assert.deepEqual([mine.source, ids(mine)], ['bypass', [2, 3, 4]]);
    const other = w.cache.read(page);
    assert.deepEqual(ids(await other), [1, 2, 3], 'other readers wait for the feed');
  });

  it('is an ordinary hit once the feed has delivered the write', async () => {
    const w = world();
    await w.read(page);
    const { lsn } = w.table.remove(8);
    await w.settle();
    assert.equal((await w.read(page, { minLsn: lsn })).source, 'hit');
  });

  it('refuses a stale answer that lacks the write', async () => {
    const w = world({ maxStaleMs: 10_000 });
    await w.read(page);
    const { lsn } = w.table.remove(1);
    await w.settle();
    assert.deepEqual(ids(await w.read(page, { minLsn: lsn })), [2, 3, 4]);
  });

  it('does not accept a shared load that started before the write', async () => {
    const w = world({ feedDelayMs: 1 });
    const answers = [];
    w.timers.setTimeout(() => w.cache.read(page).then((a) => answers.push(a)), 0);
    w.timers.setTimeout(() => {
      const { lsn } = w.table.remove(1);
      w.cache.read(page, { minLsn: lsn }).then((a) => answers.push(a));
    }, 5);
    await w.settle();
    assert.deepEqual(answers.map((a) => [a.source, ids(a)]), [['miss', [1, 2, 3]], ['bypass', [2, 3, 4]]]);
  });
});
