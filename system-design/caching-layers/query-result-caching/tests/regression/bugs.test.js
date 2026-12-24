/**
 * Named bug regressions: mistakes that are easy to make in a query cache.
 * The test name says which bug it guards against. Where the bug is a
 * setting, the test also shows the broken setting.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { affects, footprintOf } from '../../src/footprint.js';
import { verify } from '../../src/oracle.js';
import { normaliseQuery } from '../../src/query.js';
import { GroupVersions, InPlace, RangeTags, RowTags } from '../../src/strategies.js';
import { ids, shoes, world } from '../helpers.js';

const page = shoes({ limit: 3 });

describe('which results a write touches', () => {
  it('bug_new_row_missing_from_cached_list', async () => {
    const act = async (strategy) => {
      const w = world({ strategy });
      await w.read(page);
      w.table.insert({ id: 50, category: 'shoes', price: 1500 });
      await w.settle();
      return ids(await w.read(page));
    };
    assert.deepEqual(await act(new RowTags()), [1, 2, 3], 'the bug: no tag names a row that did not exist');
    assert.deepEqual(await act(new RangeTags()), [1, 50, 2]);
  });

  it('bug_only_new_image_matched_so_a_leaving_row_stays_cached', async () => {
    const w = world();
    const q = shoes({ maxPrice: 3000 });
    await w.read(q);
    w.table.update(3, { price: 9000 }); // the new image matches nothing that is cached
    await w.settle();
    assert.deepEqual(ids(await w.read(q)), [1, 2]);
  });

  it('bug_only_old_image_matched_so_a_category_move_is_missed', async () => {
    const w = world({ products: [{ id: 1, category: 'shoes', price: 100 }, { id: 2, category: 'bags', price: 100 }] });
    await w.read(shoes());
    await w.read(normaliseQuery({ category: 'bags' }));
    w.table.update(2, { category: 'shoes' });
    await w.settle();
    assert.deepEqual(ids(await w.read(shoes())), [1, 2]);
    assert.deepEqual(ids(await w.read(normaliseQuery({ category: 'bags' }))), []);
  });

  it('bug_short_page_treated_as_having_a_boundary', async () => {
    const w = world({ products: [{ id: 1, category: 'shoes', price: 100 }] });
    await w.read(page);
    w.table.insert({ id: 2, category: 'shoes', price: 500 }); // after the last row, but the page has room
    await w.settle();
    assert.deepEqual(ids(await w.read(page)), [1, 2]);
  });

  it('bug_tie_at_the_page_boundary_ignored', async () => {
    const w = world({ products: [{ id: 5, category: 'shoes', price: 100 }, { id: 6, category: 'shoes', price: 100 }] });
    const q = shoes({ limit: 2 });
    await w.read(q);
    w.table.insert({ id: 1, category: 'shoes', price: 100 }); // same price as the boundary, lower id: it goes first
    await w.settle();
    assert.deepEqual(ids(await w.read(q)), [1, 5]);
  });

  it('bug_row_before_an_offset_page_ignored', async () => {
    const w = world();
    const second = shoes({ limit: 3, offset: 3 });
    await w.read(second);
    w.table.remove(1); // not on page 2, but everything on page 2 moves up
    await w.settle();
    assert.deepEqual(ids(await w.read(second)), [5, 6, 7]);
  });

  it('bug_count_cleared_by_every_price_change', () => {
    const q = shoes({ kind: 'count' });
    const row = { id: 1, name: 'x', category: 'shoes', price: 100, rating: 1, stock: 1, inStock: true };
    assert.equal(affects(q, footprintOf(q, null), { old: row, new: { ...row, price: 200 } }), false);
  });

  it('bug_front_page_forgotten_by_group_versions', async () => {
    const w = world({ strategy: new GroupVersions() });
    const front = normaliseQuery({ limit: 2 }); // no category, so no category counter covers it
    await w.read(front);
    w.table.insert({ id: 70, category: 'mugs', price: 1 });
    await w.settle();
    assert.deepEqual(ids(await w.read(front)), [70, 1]);
  });
});

describe('order of events', () => {
  it('bug_old_read_stored_after_its_invalidation', async () => {
    const act = async (options) => {
      const w = world({ feedDelayMs: 1, ...options });
      w.timers.setTimeout(() => w.table.remove(1), 2); // the read left at 0 ms and arrives at 10 ms
      await w.read(page);
      return ids(await w.read(page, { at: 30_000 }));
    };
    assert.deepEqual(await act({ storeCheck: false }), [1, 2, 3], 'the bug: wrong half a minute later');
    assert.deepEqual(await act({}), [2, 3, 4]);
  });

  it('bug_group_version_read_after_the_database', async () => {
    const strategy = new GroupVersions();
    const w = world({ strategy, feedDelayMs: 1 });
    const keyBefore = strategy.keyOf(page);
    w.timers.setTimeout(() => w.table.remove(1), 2);
    await w.read(page);
    assert.deepEqual([...w.cache.entries.keys()], [keyBefore], 'filed under the version from before the read');
    assert.deepEqual(ids(await w.read(page)), [2, 3, 4]);
  });

  it('bug_change_already_in_the_answer_counted_twice', async () => {
    const count = shoes({ kind: 'count' });
    const w = world({ strategy: new InPlace(), feedDelayMs: 50 });
    w.table.remove(1); // committed at 0 ms, reaches the cache at 50 ms
    const p = w.cache.read(count); // sees 7
    await w.settle();
    assert.equal((await p).count, 7);
    assert.equal((await w.read(count)).count, 7, 'the late change must not make it 6');
  });

  it('bug_staleness_measured_from_delivery_instead_of_commit', async () => {
    const w = world({ maxStaleMs: 100, feedDelayMs: 80 });
    await w.read(page);
    await w.timers.run(20);
    w.table.remove(1); // true until 20 ms, noticed at 100 ms
    assert.equal((await w.read(page, { at: 121 })).source, 'miss', '101 ms old, although noticed only 21 ms ago');
  });
});

describe('in-place updates', () => {
  it('bug_top_n_served_one_row_short_after_a_delete', async () => {
    const w = world({ strategy: new InPlace({ headroom: 0 }) });
    await w.read(page);
    w.table.remove(2);
    await w.settle();
    assert.deepEqual(ids(await w.read(page)), [1, 3, 4]);
  });

  it('bug_row_past_the_known_part_appended_to_top_n', async () => {
    const w = world({ strategy: new InPlace({ headroom: 1 }) });
    await w.read(page); // knows rows 1 to 4
    w.table.remove(4);
    w.table.insert({ id: 90, category: 'shoes', price: 5500 }); // row 5 at 50.00 comes first, and the cache never read it
    w.table.remove(1);
    await w.settle();
    assert.deepEqual(ids(await w.read(page)), [2, 3, 5]);
  });
});

describe('bookkeeping', () => {
  it('bug_evicted_entry_left_in_the_range_index', async () => {
    const strategy = new RangeTags();
    const w = world({ strategy, maxEntries: 5 });
    for (let i = 0; i < 40; i++) await w.read(shoes({ minPrice: i, maxPrice: 5000 + i }));
    assert.equal(strategy.entries.size, 5);
    w.cache.clear();
    assert.deepEqual([...strategy.groups.values()].map((g) => g.nodes.size), [0], 'or matching slows down for ever');
  });

  it('bug_result_keyed_by_raw_parameters_so_one_query_has_many_entries', async () => {
    const w = world();
    await w.read(normaliseQuery({ category: 'shoes', limit: 10 }));
    assert.equal((await w.read(normaliseQuery({ sort: 'price', category: 'shoes', offset: 0 }))).source, 'hit');
  });

  it('bug_mutating_a_row_changes_the_cached_answer_and_the_old_image', async () => {
    const w = world();
    const a = await w.read(page);
    assert.throws(() => (w.table.rows.get(1).price = 1), TypeError);
    a.rows.pop(); // a caller that edits its answer edits a copy
    assert.equal((await w.read(page)).rows.length, 3);
    assert.deepEqual(verify(w.cache).wrong, []);
  });
});
