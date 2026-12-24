/**
 * Queries and the table: normalisation, order, index walks, the change
 * record, and a random comparison with a slow scan.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mulberry32 } from '../../src/clock.js';
import { slowRun } from '../../src/oracle.js';
import { InvalidInput, MAX_PRICE, comparePosition, matches, normaliseQuery, sameVisible } from '../../src/query.js';
import { ProductTable } from '../../src/table.js';
import { applyWrite, categoryQueries, frontPageQueries, randomWrite, seedCatalogue, shopTable } from '../../src/workload.js';
import { SHOES, ids, shoes } from '../helpers.js';

const filled = () => {
  const t = new ProductTable();
  for (const p of SHOES) t.insert(p);
  return t;
};

describe('normaliseQuery', () => {
  it('gives two spellings of one query one key', () => {
    assert.equal(normaliseQuery({ category: 'shoes' }).key, normaliseQuery({ category: 'shoes', minPrice: 0, maxPrice: MAX_PRICE, sort: 'price', dir: 1, limit: 10, offset: 0, inStock: false }).key);
  });

  it('gives different questions different keys', () => {
    const variants = [{}, { category: 'shoes' }, { minPrice: 1 }, { maxPrice: 1 }, { inStock: true }, { sort: 'rating' }, { dir: -1 }, { limit: 9 }, { offset: 1 }, { kind: 'count' }];
    assert.equal(new Set(variants.map((v) => normaliseQuery(v).key)).size, variants.length);
  });

  it('drops order and page from the key of a count', () => {
    assert.equal(shoes({ kind: 'count', sort: 'rating', limit: 3 }).key, shoes({ kind: 'count' }).key);
  });

  it('refuses what it cannot answer', () => {
    for (const bad of [{ kind: 'sum' }, { sort: 'name' }, { category: 'Shoes!' }, { category: 7 }, { minPrice: -1 }, { maxPrice: MAX_PRICE + 1 }, { minPrice: 2.5 }, { minPrice: 10, maxPrice: 9 }, { limit: 0 }, { limit: 101 }, { offset: -1 }]) {
      assert.throws(() => normaliseQuery(bad), InvalidInput, JSON.stringify(bad));
    }
  });
});

describe('what a query means', () => {
  const row = { id: 1, name: 'a', category: 'shoes', price: 100, rating: 300, stock: 1, inStock: true };

  it('matches: category, both price ends inclusive, stock', () => {
    assert.ok(matches(shoes({ minPrice: 100, maxPrice: 100 }), row));
    assert.ok(!matches(shoes({ minPrice: 101 }), row));
    assert.ok(!matches(shoes({ maxPrice: 99 }), row));
    assert.ok(!matches(normaliseQuery({ category: 'bags' }), row));
    assert.ok(matches(normaliseQuery({}), row));
    assert.ok(!matches(shoes({ inStock: true }), { ...row, inStock: false }));
  });

  it('comparePosition: the id breaks ties and follows the direction', () => {
    const twin = { ...row, id: 2 };
    assert.ok(comparePosition(shoes(), row, twin) < 0);
    assert.ok(comparePosition(shoes({ dir: -1 }), row, twin) > 0);
    assert.ok(comparePosition(shoes({ sort: 'rating' }), row, { ...twin, rating: 299 }) > 0);
  });

  it('sameVisible ignores the exact stock and nothing else', () => {
    assert.ok(sameVisible(row, { ...row, stock: 99 }));
    for (const change of [{ id: 2 }, { name: 'b' }, { category: 'bags' }, { price: 1 }, { rating: 1 }, { inStock: false }]) assert.ok(!sameVisible(row, { ...row, ...change }), JSON.stringify(change));
  });
});

describe('ProductTable', () => {
  it('walks the index in order and stops when the page is full', () => {
    const t = filled();
    const first = t.run(shoes({ limit: 3 }));
    assert.deepEqual(ids(first), [1, 2, 3]);
    assert.equal(first.examined, 3);
    assert.deepEqual(ids(t.run(shoes({ limit: 2, dir: -1 }))), [8, 7]);
    assert.deepEqual(ids(t.run(shoes({ limit: 2, sort: 'rating', dir: -1 }))), [1, 2]);
    assert.deepEqual(ids(t.run(shoes({ limit: 2, sort: 'rating' }))), [8, 7]);
    const range = t.run(shoes({ minPrice: 2500, maxPrice: 5000 }));
    assert.deepEqual(ids(range), [3, 4, 5]);
    assert.equal(range.examined, 3, 'the price index starts at the range, not at the first row');
  });

  it('OFFSET skips rows but the answer still depends on them', () => {
    const page = filled().run(shoes({ limit: 2, offset: 3 }));
    assert.deepEqual(ids(page), [4, 5]);
    assert.deepEqual(page.ids, [1, 2, 3, 4, 5]);
  });

  it('counts, and an unknown category is empty', () => {
    const t = filled();
    assert.deepEqual(t.run(shoes({ kind: 'count', maxPrice: 3000 })), { lsn: 8, examined: 3, ids: [1, 2, 3], rows: null, count: 3 });
    assert.equal(t.run(normaliseQuery({ kind: 'count', category: 'hats' })).count, 0);
  });

  it('records the old and the new image of every commit', () => {
    const t = new ProductTable({ now: () => 42 });
    const seen = [];
    t.onCommit((c) => seen.push(c));
    t.insert({ category: 'shoes', price: 100, stock: 1 });
    t.update(1, { price: 200 });
    t.remove(1);
    assert.deepEqual(seen.map((c) => [c.lsn, c.at, c.op, c.old?.price, c.new?.price]), [[1, 42, 'insert', undefined, 100], [2, 42, 'update', 100, 200], [3, 42, 'delete', 200, undefined]]);
    assert.equal(seen[0].new.price, 100, 'an update must not reach into an image that was already published');
    assert.equal(t.update(1, { price: 1 }), null);
    assert.equal(t.remove(1), null);
    assert.equal(t.lsn, 3, 'a write that found nothing is not a commit');
  });

  it('refuses bad rows and leaves the table unchanged', () => {
    const t = filled();
    for (const bad of [{ id: 1, category: 'shoes', price: 1 }, { id: 0, category: 'shoes', price: 1 }, { category: 'shoes' }, { category: 'shoes', price: 1.5 }, { price: 1 }, { category: 'shoes', price: 1, stock: -1 }, { category: 'shoes', price: 1, rating: 501 }, { category: 'shoes', price: 1, name: '' }]) {
      assert.throws(() => t.insert(bad), InvalidInput, JSON.stringify(bad));
    }
    assert.throws(() => t.update(1, { price: MAX_PRICE + 1 }), InvalidInput);
    assert.equal(t.lsn, 8);
    assert.equal(t.rows.get(1).price, 1000);
  });

  it('agrees with a slow scan after 400 random writes', () => {
    const rand = mulberry32(21);
    const t = shopTable({ categories: 20, perCategory: 12 });
    const queries = [...categoryQueries('shoes'), ...categoryQueries('phones'), ...frontPageQueries()];
    for (let i = 0; i < 400; i++) {
      applyWrite(t, randomWrite(rand, t));
      const q = queries[i % queries.length];
      const { rows, count } = t.run(q);
      assert.deepEqual({ rows, count }, slowRun(t.rows.values(), q), q.key);
    }
  });
});

describe('the shop', () => {
  it('is the same for the same seed and different for another', () => {
    const rows = (seed) => {
      const t = new ProductTable();
      seedCatalogue(t, { seed, categories: 2, perCategory: 5 });
      return [...t.rows.values()];
    };
    assert.deepEqual(rows(1), rows(1));
    assert.notDeepEqual(rows(1), rows(2));
    assert.equal(rows(1).length, 10);
  });

  it('a write to a category that ran empty is an insert', () => {
    const t = shopTable({ categories: 1, perCategory: 1 });
    t.remove(1);
    assert.equal(randomWrite(() => 0.5, t, { category: 'shoes' }).op, 'insert');
  });
});
