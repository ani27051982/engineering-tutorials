/**
 * The rules under test in this lesson: the range index, the footprint of a
 * result, and what each strategy clears. The random tests at the end check
 * that no needed invalidation is missed and that almost none is needless.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mulberry32 } from '../../src/clock.js';
import { affects, footprintOf, selectivity } from '../../src/footprint.js';
import { answerText, slowRun, verify } from '../../src/oracle.js';
import { MAX_PRICE, normaliseQuery, visible } from '../../src/query.js';
import { NODES_PER_STAB, RangeIndex, blocks } from '../../src/range-index.js';
import { GroupVersions, InPlace, RangeTags, RowTags, TtlOnly } from '../../src/strategies.js';
import { ProductTable } from '../../src/table.js';
import { SHOES, ids, shoes, world } from '../helpers.js';

const stab = (index, price) => {
  const out = new Set();
  index.stab(price, out);
  return [...out].sort();
};

describe('RangeIndex', () => {
  it('finds exactly the ranges that contain a price, ends included', () => {
    const ix = new RangeIndex();
    ix.add(100, 200, 'a');
    ix.add(200, 300, 'b');
    ix.add(0, MAX_PRICE, 'all');
    ix.add(150, 150, 'point');
    assert.deepEqual(stab(ix, 99), ['all']);
    assert.deepEqual(stab(ix, 100), ['a', 'all']);
    assert.deepEqual(stab(ix, 150), ['a', 'all', 'point']);
    assert.deepEqual(stab(ix, 200), ['a', 'all', 'b']);
    assert.deepEqual(stab(ix, 301), ['all']);
    assert.deepEqual(stab(ix, 0), ['all']);
    assert.deepEqual(stab(ix, MAX_PRICE), ['all']);
  });

  it('agrees with a scan on 300 random ranges and leaves nothing behind when they go', () => {
    const rand = mulberry32(2);
    const ix = new RangeIndex();
    const ranges = Array.from({ length: 300 }, (_, i) => {
      const lo = Math.floor(rand() * 5000);
      return { lo, hi: lo + Math.floor(rand() * 2000), owner: `q${i}` };
    });
    for (const r of ranges) ix.add(r.lo, r.hi, r.owner);
    for (let i = 0; i < 200; i++) {
      const p = Math.floor(rand() * 7500);
      assert.deepEqual(stab(ix, p), ranges.filter((r) => r.lo <= p && p <= r.hi).map((r) => r.owner).sort());
    }
    for (const r of ranges) ix.remove(r.lo, r.hi, r.owner);
    assert.equal(ix.nodes.size, 0);
  });

  it('stores a range in few blocks: the whole domain in one, any range in at most 40', () => {
    assert.equal(NODES_PER_STAB, 21);
    assert.deepEqual(blocks(0, MAX_PRICE), [1]);
    assert.ok(blocks(1, MAX_PRICE - 1).length <= 40);
  });
});

/** The change that a write makes, and whether it can alter the query's answer. */
function check(q, act, products = SHOES) {
  const t = new ProductTable();
  for (const p of products) t.insert(p);
  const before = t.run(q);
  const f = footprintOf(q, before.rows);
  let change;
  t.onCommit((c) => (change = c));
  act(t);
  const after = t.run(q);
  return { says: affects(q, f, change), changed: answerText(before) !== answerText(after), f };
}

describe('footprint of a page', () => {
  const page = shoes({ limit: 3 });

  it('a full page ends at its last row, and the price range shrinks to it', () => {
    const { f } = check(page, (t) => t.remove(8));
    assert.equal(f.boundary.id, 3);
    assert.deepEqual([f.lo, f.hi], [0, 3000]);
    const back = check(shoes({ limit: 3, dir: -1 }), (t) => t.remove(1)).f;
    assert.deepEqual([back.lo, back.hi], [6000, MAX_PRICE]);
    const rated = check(shoes({ limit: 3, sort: 'rating' }), (t) => t.remove(1)).f;
    assert.deepEqual([rated.lo, rated.hi], [0, MAX_PRICE], 'the order by rating says nothing about prices');
  });

  it('a short page has no boundary: the next matching row belongs to it', () => {
    const q = shoes({ limit: 10 });
    const r = check(q, (t) => t.insert({ category: 'shoes', price: 9999 }));
    assert.equal(r.f.boundary, null);
    assert.deepEqual([r.says, r.changed], [true, true]);
  });

  const cases = [
    ['a new row inside the page', page, (t) => t.insert({ category: 'shoes', price: 1500 }), true],
    ['a new row after the page', page, (t) => t.insert({ category: 'shoes', price: 3500 }), false],
    ['a new row that ties with the last one but has a higher id', page, (t) => t.insert({ category: 'shoes', price: 3000 }), false],
    ['a row of the page is deleted', page, (t) => t.remove(2), true],
    ['a row after the page is deleted', page, (t) => t.remove(4), false],
    ['a row jumps into the page', page, (t) => t.update(8, { price: 500 }), true],
    ['a row jumps out of the page', page, (t) => t.update(1, { price: 9000 }), true],
    ['a row of the page changes its rating', page, (t) => t.update(1, { rating: 1 }), true],
    ['a row of the page sells one of many', page, (t) => t.update(1, { stock: 4 }), false],
    ['a row leaves the category', page, (t) => t.update(1, { category: 'bags' }), true],
    ['a row leaves the price range', shoes({ minPrice: 2000, maxPrice: 4000 }), (t) => t.update(3, { price: 4001 }), true],
    ['a row enters the price range', shoes({ minPrice: 2000, maxPrice: 4000 }), (t) => t.update(5, { price: 4000 }), true],
    ['a row sells out of an in-stock list', shoes({ inStock: true }), (t) => t.update(3, { stock: 0 }), true],
    ['another category', page, (t) => t.insert({ category: 'bags', price: 1 }), false],
    ['page 2: rows before it swap places', shoes({ limit: 2, offset: 3 }), (t) => t.update(1, { price: 2500 }), false],
    ['page 2: a row before it is deleted', shoes({ limit: 2, offset: 3 }), (t) => t.remove(1), true],
    ['page 2: a row before it moves behind it', shoes({ limit: 2, offset: 3 }), (t) => t.update(1, { price: 9000 }), true],
    ['a count and a price change inside the range', shoes({ kind: 'count' }), (t) => t.update(1, { price: 1100 }), false],
    ['a count and a row that leaves', shoes({ kind: 'count', maxPrice: 3000 }), (t) => t.update(1, { price: 3100 }), true],
    ['a count and a new row', shoes({ kind: 'count' }), (t) => t.insert({ category: 'shoes', price: 1 }), true],
  ];
  for (const [name, q, act, expected] of cases) {
    it(`${name}: ${expected ? 'clears' : 'keeps'} the entry`, () => {
      const r = check(q, act);
      assert.equal(r.changed, expected, 'the case itself');
      assert.equal(r.says, expected);
    });
  }

  it('selectivity is the share of the price domain', () => {
    assert.equal(selectivity({ lo: 0, hi: MAX_PRICE }), 1);
    assert.equal(selectivity({ lo: 0, hi: 2 ** 18 - 1 }), 0.25);
  });
});

describe('strategies on their own', () => {
  it('ttl: never clears anything', async () => {
    const w = world({ strategy: new TtlOnly() });
    await w.read(shoes({ limit: 3 }));
    w.table.remove(1);
    await w.settle();
    assert.deepEqual(ids(await w.read(shoes({ limit: 3 }))), [1, 2, 3]);
    assert.equal(w.cache.stats.invalidated, 0);
  });

  it('rows: clears by id and forgets the tags of what it cleared', async () => {
    const strategy = new RowTags();
    const w = world({ strategy });
    await w.read(shoes({ limit: 3 }));
    await w.read(shoes({ limit: 2, dir: -1 }));
    assert.equal(strategy.stats.tags, 5);
    w.table.update(2, { price: 2100 });
    await w.settle();
    assert.deepEqual([...w.cache.entries.values()].map((e) => ids(e)), [[8, 7]]);
    assert.equal(strategy.stats.tags, 2);
    assert.deepEqual([...strategy.byRow.keys()], [8, 7]);
  });

  it('groups: a write renews every key of its category and of the front page, and no other', async () => {
    const strategy = new GroupVersions();
    const w = world({ strategy });
    const [front, bags] = [normaliseQuery({}), normaliseQuery({ category: 'bags' })];
    const before = [shoes(), front, bags].map((q) => strategy.keyOf(q));
    w.table.update(8, { price: 8100 });
    await w.settle();
    const after = [shoes(), front, bags].map((q) => strategy.keyOf(q));
    assert.deepEqual(after.map((k, i) => k === before[i]), [false, false, true]);
  });

  it('ranges: the index and the scan find the same entries, the index tests fewer', () => {
    const [byIndex, byScan] = [new RangeTags(), new RangeTags({ matcher: 'scan' })];
    for (let i = 0; i < 50; i++) {
      const q = shoes({ kind: 'count', minPrice: i * 100, maxPrice: i * 100 + 150 });
      for (const s of [byIndex, byScan]) s.add({ query: q, footprint: footprintOf(q, null) });
    }
    const row = Object.freeze({ id: 1, name: 'x', category: 'shoes', price: 1020, rating: 1, stock: 1, inStock: true });
    const change = { lsn: 1, at: 0, op: 'insert', id: 1, old: null, new: row };
    const keys = (s) => s.affected(change).map((e) => e.query.key).sort();
    assert.deepEqual(keys(byIndex), keys(byScan));
    assert.equal(byIndex.stats.entriesTested, 2);
    assert.equal(byScan.stats.entriesTested, 50);
  });
});

describe('in-place updates', () => {
  const page = shoes({ limit: 3 });
  const setup = async (headroom, q = page) => {
    const w = world({ strategy: new InPlace({ headroom }) });
    await w.read(q);
    return { ...w, entry: () => w.cache.entries.get(q.key), again: () => w.read(q) };
  };

  it('keeps headroom, serves only the page, and trims after an insert', async () => {
    const w = await setup(2);
    assert.deepEqual(ids(w.entry()), [1, 2, 3, 4, 5]);
    w.table.insert({ id: 20, category: 'shoes', price: 1500 });
    await w.settle();
    assert.deepEqual(ids(w.entry()), [1, 20, 2, 3, 4]);
    assert.equal(w.entry().footprint.boundary.id, 4);
    const a = await w.again();
    assert.equal(a.source, 'hit');
    assert.deepEqual(ids(a), [1, 20, 2]);
  });

  it('a row that comes after every kept row, inside the boundary, is appended', async () => {
    const w = await setup(2);
    w.table.remove(5); // the boundary row itself; the page stays known up to its position
    w.table.insert({ id: 21, category: 'shoes', price: 4500 });
    w.table.insert({ id: 22, category: 'shoes', price: 6500 }); // beyond the boundary: 6 (60.00) was never read
    await w.settle();
    assert.deepEqual(ids(w.entry()), [1, 2, 3, 4, 21]);
    assert.deepEqual(verify(w.cache).wrong, []);
  });

  it('falls back to the database when rows run out and more may exist', async () => {
    const w = await setup(1);
    w.table.remove(1);
    await w.settle();
    assert.equal((await w.again()).source, 'hit');
    w.table.remove(2);
    await w.settle();
    const a = await w.again();
    assert.equal(a.source, 'miss');
    assert.deepEqual(ids(a), [3, 4, 5]);
    assert.equal(w.cache.strategy.stats.fallbacks, 1);
  });

  it('a short list that is known to be complete never falls back', async () => {
    const q = shoes({ limit: 10 });
    const w = await setup(0, q);
    for (const id of [1, 2, 3, 4, 5, 6, 7, 8]) w.table.remove(id);
    await w.settle();
    const a = await w.again();
    assert.equal(a.source, 'hit');
    assert.deepEqual(a.rows, []);
  });

  it('counts move by one in both directions; pages with an OFFSET are dropped', async () => {
    const count = shoes({ kind: 'count', maxPrice: 4000 });
    const w = await setup(5, count);
    w.table.remove(1);
    w.table.update(8, { price: 100 });
    w.table.update(7, { price: 200 });
    await w.settle();
    assert.equal((await w.again()).count, 5);
    assert.equal(w.db.stats.queries, 1);

    const second = await setup(5, shoes({ limit: 2, offset: 2 }));
    second.table.remove(1);
    await second.settle();
    assert.equal(second.cache.entries.size, 0);
  });
});

describe('the row ids of an entry that is updated in place', () => {
  it('follow the rows of a page and of a count', async () => {
    const w = world({ strategy: new InPlace({ headroom: 1 }) });
    const [list, count] = [shoes({ limit: 3 }), shoes({ kind: 'count', maxPrice: 3000 })];
    await w.read(list);
    await w.read(count);
    w.table.insert({ id: 20, category: 'shoes', price: 1500 });
    w.table.remove(1);
    await w.settle();
    assert.deepEqual(w.cache.entries.get(list.key).ids, [20, 2, 3]);
    assert.deepEqual(w.cache.entries.get(count.key).ids.toSorted((a, b) => a - b), [2, 3, 20]);
  });
});

/** Random products, queries and writes over a tiny domain, where ties and boundaries are common. */
function randomShop(seed) {
  const rand = mulberry32(seed);
  const n = (k) => Math.floor(rand() * k);
  const product = () => ({ category: ['a', 'b', 'c'][n(3)], price: n(40), rating: n(6), stock: n(3) });
  return {
    products: Array.from({ length: 50 }, (_, i) => ({ id: i + 1, ...product() })),
    write(t) {
      const u = rand();
      const id = 1 + n(t.nextId);
      if (u < 0.2) t.insert(product());
      else if (u < 0.35) t.remove(id);
      else t.update(id, Object.fromEntries(Object.entries(product()).filter(() => rand() < 0.5)));
    },
    query() {
      const minPrice = rand() < 0.5 ? 0 : n(40);
      return normaliseQuery({
        kind: rand() < 0.3 ? 'count' : 'list', category: rand() < 0.2 ? null : ['a', 'b', 'c'][n(3)], minPrice, maxPrice: rand() < 0.5 ? MAX_PRICE : minPrice + n(20),
        inStock: rand() < 0.4, sort: rand() < 0.5 ? 'price' : 'rating', dir: rand() < 0.5 ? 1 : -1, limit: 1 + n(5), offset: rand() < 0.3 ? n(6) : 0,
      });
    },
    rand,
  };
}

describe('random shops, checked by the oracle after every write', () => {
  for (const [name, make] of [
    ['ranges, index', () => new RangeTags()], ['ranges, scan', () => new RangeTags({ matcher: 'scan' })], ['groups', () => new GroupVersions()],
    ['in place, no headroom', () => new InPlace({ headroom: 0 })], ['in place, headroom 5', () => new InPlace()],
  ]) {
    it(`${name}: no cached answer is ever wrong`, async () => {
      let checked = 0;
      for (let seed = 1; seed <= 6; seed++) {
        const shop = randomShop(seed);
        const w = world({ strategy: make(), products: shop.products, feedDelayMs: 0 });
        for (let i = 0; i < 250; i++) {
          if (shop.rand() < 0.4) shop.write(w.table);
          else await w.read(shop.query());
          await w.settle();
          const v = verify(w.cache);
          assert.deepEqual(v.wrong, [], `seed ${seed}, step ${i}`);
          checked += v.checked;
        }
      }
      assert.ok(checked > 5_000, `${checked} answers checked`);
    });
  }

  it('row tags do go wrong in the same shops, so the oracle can see a miss', async () => {
    const shop = randomShop(1);
    const w = world({ strategy: new RowTags(), products: shop.products, feedDelayMs: 0 });
    for (let i = 0; i < 250; i++) {
      if (shop.rand() < 0.4) shop.write(w.table);
      else await w.read(shop.query());
      await w.settle();
    }
    assert.ok(verify(w.cache).wrong.length > 0);
  });

  it('range tags clear an entry only when its answer really changed (empty pages aside)', () => {
    let cleared = 0;
    let needless = 0;
    for (let seed = 1; seed <= 40; seed++) {
      const shop = randomShop(seed);
      const t = new ProductTable();
      for (const p of shop.products) t.insert(p);
      const changes = [];
      t.onCommit((c) => changes.push(c));
      for (let i = 0; i < 300; i++) {
        const q = shop.query();
        const before = slowRun(t.rows.values(), q);
        const seen = changes.length;
        shop.write(t);
        if (changes.length === seen) continue;
        const says = affects(q, footprintOf(q, before.rows), changes[seen]);
        const changed = answerText(before) !== answerText(slowRun(t.rows.values(), q));
        assert.ok(says || !changed, `missed: ${q.key}`);
        if (says) cleared++;
        // A page past the end is empty; nothing says how many rows are missing before it.
        if (says && !changed && before.rows?.length !== 0) needless++;
      }
    }
    assert.ok(cleared > 500, `${cleared} cleared`);
    assert.equal(needless, 0);
  });

  it('visible() is what lists return', () => {
    assert.deepEqual(Object.keys(visible({ id: 1, name: 'x', category: 'a', price: 1, rating: 2, stock: 3, inStock: true })), ['id', 'name', 'category', 'price', 'rating', 'inStock']);
  });
});
