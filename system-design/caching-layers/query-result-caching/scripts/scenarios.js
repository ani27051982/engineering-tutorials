/**
 * The worked examples. Each returns plain JSON that `make golden` writes to
 * tests/regression/golden/<name>.json, the regression tests compare,
 * `make run-all` prints and docs/*.png draws. Everything runs on a virtual
 * clock with seeded randomness.
 *
 *   1. row_tags        tag each result with the rows it read
 *   2. missing_row     the changes row tags cannot see
 *   3. range_tags      predicate and page boundary, old and new image
 *   4. group_versions  a counter per category: simple, clears too much
 *   5. in_place        counts and top-N updated without a query, and the fallback
 *   6. store_race      an old read stored after its invalidation
 *   7. write_burst     a burst of writes to one popular category
 *   8. scaling         matching cost by index and by scan; placing results on nodes
 *   9. capacity        the back-of-the-envelope plan at 1x, 10x and 100x
 *
 * @author Animesh Kumar Dubey
 */

import { capacityPlan } from '../src/capacity.js';
import { VirtualScheduler, mulberry32, zipf } from '../src/clock.js';
import { Database } from '../src/database.js';
import { ChangeFeed } from '../src/feed.js';
import { answerText, slowRun, verify } from '../src/oracle.js';
import { Placement } from '../src/placement.js';
import { MAX_PRICE, normaliseQuery } from '../src/query.js';
import { QueryCache } from '../src/query-cache.js';
import { outOfDateMs, percentile, truthHistory } from '../src/simulation.js';
import { GroupVersions, InPlace, RangeTags, RowTags } from '../src/strategies.js';
import { ProductTable } from '../src/table.js';
import { CATEGORIES, applyWrite, categoryQueries, queryMix, randomWrite, shopTable } from '../src/workload.js';

const r1 = (x) => Math.round(x * 10) / 10;

/** Twelve products, small enough to follow by hand. */
export const SMALL_SHOP = [
  [1, 'shoes', 2000, 410, 5], [2, 'shoes', 3500, 380, 0], [3, 'shoes', 4200, 450, 9], [4, 'shoes', 5600, 300, 3],
  [5, 'shoes', 7000, 490, 7], [6, 'shoes', 9900, 220, 1], [7, 'bags', 1500, 330, 4], [8, 'bags', 4000, 470, 2],
  [9, 'bags', 8000, 290, 6], [10, 'mugs', 700, 360, 8], [11, 'mugs', 900, 440, 0], [12, 'mugs', 1200, 200, 5],
];

/** A small shop behind a cache whose feed delivers at once. */
export function smallWorld(strategy, options = {}) {
  const timers = new VirtualScheduler();
  const table = new ProductTable({ now: () => timers.now() });
  for (const [id, category, price, rating, stock] of SMALL_SHOP) table.insert({ id, category, price, rating, stock });
  const db = new Database({ table, timers });
  const cache = new QueryCache({ db, strategy, timers, ...options });
  table.onCommit((c) => cache.apply(c));
  return { timers, table, db, cache, read: (q, o) => timers.settle(() => cache.read(q, o)) };
}

/** The four results the first three examples cache. */
export const NAMED_QUERIES = {
  'shoes, 3 cheapest': normaliseQuery({ category: 'shoes', limit: 3 }),
  'shoes, 40.00 to 80.00': normaliseQuery({ category: 'shoes', minPrice: 4000, maxPrice: 8000 }),
  'shoes, count in stock': normaliseQuery({ kind: 'count', category: 'shoes', inStock: true }),
  'bags, best rated 2': normaliseQuery({ category: 'bags', sort: 'rating', dir: -1, limit: 2 }),
};

const brief = (a) => (a.rows ? a.rows.map((r) => `${r.id}:${r.price}`) : a.count);

/**
 * Caches the named queries, then makes one write at a time. After each write
 * it lists which entries were cleared or updated, checks every cached answer against a
 * fresh run (the oracle), and reads all four again.
 */
async function walk(strategy, writes) {
  const w = smallWorld(strategy);
  const names = Object.entries(NAMED_QUERIES);
  const tags = {};
  for (const [name, q] of names) {
    await w.read(q);
    const e = w.cache.entries.get(w.cache.strategy.keyOf(q));
    tags[name] = { answer: brief(e), rowIds: e.ids, priceRange: [e.footprint.lo, e.footprint.hi], boundary: e.footprint.boundary?.id ?? null };
  }
  const steps = [];
  for (const [write, act] of writes) {
    const before = new Map(names.map(([name, q]) => [name, w.cache.entries.get(w.cache.strategy.keyOf(q))]));
    act(w.table);
    const cleared = names.filter(([name, q]) => before.get(name) && !w.cache.entries.has(w.cache.strategy.keyOf(q))).map(([name]) => name);
    const wrongKeys = verify(w.cache).wrong;
    const wrong = names.filter(([, q]) => wrongKeys.includes(q.key)).map(([name, q]) => ({
      query: name, cached: brief(w.cache.entries.get(q.key)), right: brief(slowRun(w.table.rows.values(), q)),
    }));
    for (const [, q] of names) await w.read(q);
    steps.push({ write, cleared, wrong });
  }
  return { tags, steps, dbQueries: w.db.stats.queries };
}

/** 1. Row tags clear exactly the results that contain the changed row. */
export function rowTagsScenario() {
  return walk(new RowTags(), [
    ['product 1: price 20.00 -> 21.00', (t) => t.update(1, { price: 2100 })],
    ['product 4: rating 300 -> 310', (t) => t.update(4, { rating: 310 })],
    ['product 8: rating 470 -> 480', (t) => t.update(8, { rating: 480 })],
    ['product 5: deleted', (t) => t.remove(5)],
    ['product 3: stock 9 -> 8 (no result shows it)', (t) => t.update(3, { stock: 8 })],
    ['product 12 (mugs, nobody cached it): price 12.00 -> 13.00', (t) => t.update(12, { price: 1300 })],
  ]);
}

/** The writes that put a row into a result that never read it. */
const ARRIVALS = [
  ['new product 13: shoes, 25.00, in stock', (t) => t.insert({ id: 13, category: 'shoes', price: 2500, rating: 400, stock: 3 })],
  ['product 6: price 99.00 -> 60.00, enters 40.00 to 80.00', (t) => t.update(6, { price: 6000 })],
  ['product 7: rating 330 -> 495, enters the best rated bags', (t) => t.update(7, { rating: 495 })],
  ['product 10: moves from mugs to shoes', (t) => t.update(10, { category: 'shoes' })],
];

/** 2. The same cache after rows arrive: every wrong answer is one that row tags missed. */
export function missingRowScenario() {
  return walk(new RowTags(), ARRIVALS);
}

/** 3. Range tags: the same writes with no wrong answer, then rows that leave and page boundaries. */
export async function rangeTagsScenario() {
  const arrivals = await walk(new RangeTags(), ARRIVALS);
  const leaving = await walk(new RangeTags(), [
    ['product 4: price 56.00 -> 95.00, leaves 40.00 to 80.00', (t) => t.update(4, { price: 9500 })],
    ['product 1: deleted, the 4th cheapest moves up', (t) => t.remove(1)],
    ['product 6: price 99.00 -> 98.00, after the boundary of the 3 cheapest', (t) => t.update(6, { price: 9800 })],
    ['product 5: moves from shoes to bags', (t) => t.update(5, { category: 'bags' })],
  ]);
  // What goes wrong when the engine looks at only one image of the row.
  const halfBlind = [];
  for (const [images, blind] of [['new image only', (c) => ({ ...c, old: null })], ['old image only', (c) => ({ ...c, new: null })], ['both images', (c) => c]]) {
    const rand = mulberry32(3);
    const table = shopTable({ categories: 20, perCategory: 20 });
    const timers = new VirtualScheduler();
    const db = new Database({ table, timers });
    const cache = new QueryCache({ db, strategy: new RangeTags(), timers });
    table.onCommit((c) => cache.apply(blind(c)));
    let wrong = 0;
    for (let i = 0; i < 200; i++) {
      for (const q of categoryQueries('shoes')) await timers.settle(() => cache.read(q));
      applyWrite(table, randomWrite(rand, table, { category: 'shoes' }));
      wrong += verify(cache).wrong.length;
    }
    halfBlind.push({ images, writes: 200, wrongAnswers: wrong });
  }
  return { arrivals, leaving, halfBlind };
}

/** 4. One counter per category against range tags: what the simple way costs. */
export async function groupVersionsScenario() {
  const small = smallWorld(new GroupVersions());
  const q = NAMED_QUERIES['shoes, 3 cheapest'];
  const trace = [];
  const step = async (what, act) => {
    act?.(small.table);
    const a = await small.read(q);
    trace.push({ step: what, key: small.cache.strategy.keyOf(q), source: a.source, answer: brief(a) });
  };
  await step('first read');
  await step('second read');
  await step('product 6 (the dearest shoe): price 99.00 -> 98.00', (t) => t.update(6, { price: 9800 }));
  await step('product 7 (a bag): price 15.00 -> 16.00', (t) => t.update(7, { price: 1600 }));
  await step('product 10: moves from mugs to shoes', (t) => t.update(10, { category: 'shoes' }));

  // The hit ratio as writes become more frequent, both with zero wrong answers.
  const byWriteShare = [];
  for (const readsPerWrite of [1000, 100, 25, 10]) {
    const row = { readsPerWrite };
    for (const [name, strategy] of [['groups', new GroupVersions()], ['ranges', new RangeTags()]]) {
      const rand = mulberry32(5);
      const timers = new VirtualScheduler();
      const table = shopTable();
      const cache = new QueryCache({ db: new Database({ table, timers }), strategy, timers });
      table.onCommit((c) => cache.apply(c));
      const next = queryMix();
      const category = zipf(20, 1.0);
      const reads = 6000;
      for (let i = 0; i < reads; i++) {
        if (i % readsPerWrite === readsPerWrite - 1) applyWrite(table, randomWrite(rand, table, { category: CATEGORIES[category(rand())] }));
        const query = next(rand);
        await timers.settle(() => cache.read(query));
      }
      row[name] = { hitPct: r1((100 * cache.stats.hit) / reads), entriesKept: cache.entries.size, wrong: verify(cache).wrong.length };
    }
    byWriteShare.push(row);
  }
  return { trace, byWriteShare };
}

/** 5. Updating the cached answer, and the case that needs the database. */
export async function inPlaceScenario() {
  const traces = [];
  for (const headroom of [0, 2]) {
    const w = smallWorld(new InPlace({ headroom }));
    const top = NAMED_QUERIES['shoes, 3 cheapest'];
    const count = NAMED_QUERIES['shoes, count in stock'];
    await w.read(top);
    await w.read(count);
    const steps = [];
    const step = async (write, act) => {
      act(w.table);
      const entry = w.cache.entries.get(top.key);
      const kept = entry ? entry.rows.map((r) => r.id) : null;
      const wrong = verify(w.cache).wrong.length;
      const page = await w.read(top);
      const total = await w.read(count);
      steps.push({ write, keptRows: kept, page: brief(page), pageFrom: page.source, count: total.count, countFrom: total.source, wrong });
    };
    await step('new product 13 at 25.00: goes into the page', (t) => t.insert({ id: 13, category: 'shoes', price: 2500, rating: 400, stock: 3 }));
    await step('product 2: back in stock, only the count moves', (t) => t.update(2, { stock: 4 }));
    await step('product 1 deleted: one row short', (t) => t.remove(1));
    await step('product 13: price 25.00 -> 90.00, leaves the page', (t) => t.update(13, { price: 9000 }));
    await step('product 2 deleted: short again', (t) => t.remove(2));
    traces.push({ headroom, steps, dbQueries: w.db.stats.queries, fallbacks: w.cache.strategy.stats.fallbacks });
  }
  // How much headroom is enough: one busy category, a read of every page after each write.
  const headroomSweep = [];
  for (const headroom of [0, 1, 2, 5, 10, 20]) {
    const rand = mulberry32(8);
    const timers = new VirtualScheduler();
    const table = shopTable({ categories: 20, perCategory: 100 });
    const db = new Database({ table, timers });
    const cache = new QueryCache({ db, strategy: new InPlace({ headroom }), timers });
    table.onCommit((c) => cache.apply(c));
    const pages = categoryQueries('shoes').filter((q) => q.kind === 'list' && q.offset === 0);
    let wrong = 0;
    for (let i = 0; i < 1000; i++) {
      for (const q of pages) await timers.settle(() => cache.read(q));
      applyWrite(table, randomWrite(rand, table, { category: 'shoes' }));
      wrong += verify(cache).wrong.length;
    }
    headroomSweep.push({ headroom, writes: 1000, pages: pages.length, updatedInPlace: cache.stats.updatedInPlace, requeries: cache.strategy.stats.fallbacks, rowsKept: [...cache.entries.values()].reduce((n, e) => n + e.rows.length, 0), wrong });
  }
  return { traces, headroomSweep };
}

/** 6. An answer computed from an old read, stored after its invalidation. */
export async function storeRaceScenario() {
  const q = NAMED_QUERIES['shoes, 3 cheapest'];
  const runs = [];
  for (const [name, strategy, options] of [
    ['range tags, no store check', new RangeTags(), { storeCheck: false }],
    ['range tags, store check', new RangeTags(), {}],
    ['in place, store check replays the change', new InPlace({ headroom: 2 }), {}],
    ['group versions (key fixed before the read)', new GroupVersions(), {}],
  ]) {
    const w = smallWorld(strategy, { ttlMs: 60_000, ...options });
    const timeline = [];
    w.timers.setTimeout(() => {
      w.cache.read(q).then((a) => timeline.push({ atMs: r1(w.timers.now()), event: 'the slow read arrives', answer: brief(a), snapshot: a.lsn }));
      timeline.push({ atMs: w.timers.now(), event: 'read starts: miss, database snapshot taken', snapshot: w.table.lsn });
    }, 0);
    w.timers.setTimeout(() => {
      const c = w.table.update(1, { price: 9500 });
      timeline.push({ atMs: w.timers.now(), event: 'product 1: price 20.00 -> 95.00, the change is applied to the cache', snapshot: c.lsn });
    }, 2);
    await w.timers.run(100);
    const later = await w.read(q);
    timeline.push({ atMs: 100, event: 'next reader', answer: brief(later), source: later.source, snapshot: later.lsn });
    const right = brief(slowRun(w.table.rows.values(), q));
    await w.timers.run(59_000);
    const last = await w.read(q);
    runs.push({ name, timeline, right, nextReaderWrong: answerText(later) !== answerText(slowRun(w.table.rows.values(), q)), wrongAfter59s: String(brief(last)) !== String(right), storesRejected: w.cache.stats.storesRejected });
  }
  return { runs };
}

/** The numbers of the burst, shared with the integration test. */
export const BURST = Object.freeze({
  seed: 11, readsPerSec: 2_000, writesPerSec: 400, startMs: 1_000, endMs: 3_000, durationMs: 4_000,
  category: 'shoes', dbSlots: 8, dbBaseMs: 10, feedDelayMs: 5, maxLoads: 4, maxStaleMs: 250, rebuildEveryMs: 100,
});

/** The three ways to meet the burst. */
export function burstConfigurations(b = BURST) {
  return [
    { name: 'drop at once, every reader queries', maxStaleMs: 0, coalesce: false, maxLoads: Infinity },
    { name: 'drop at once, coalesced and capped', maxStaleMs: 0, maxLoads: b.maxLoads },
    { name: 'serve stale 250 ms, coalesced and capped', maxStaleMs: b.maxStaleMs, rebuildEveryMs: b.rebuildEveryMs, maxLoads: b.maxLoads },
  ];
}

/** 7. A sale starts: 400 writes a second to one category that everyone is reading. */
export async function writeBurstScenario(b = BURST) {
  const queries = categoryQueries(b.category);
  const rand = mulberry32(b.seed);
  const scratch = shopTable();
  const writes = [];
  for (let at = b.startMs; at < b.endMs; at += 1000 / b.writesPerSec) {
    const write = randomWrite(rand, scratch, { category: b.category });
    applyWrite(scratch, write);
    writes.push({ at, write });
  }
  const page = zipf(queries.length, 0.8);
  const reads = Array.from({ length: (b.durationMs / 1000) * b.readsPerSec }, (_, i) => ({ at: (i * 1000) / b.readsPerSec, query: queries[page(rand())] }));
  const history = truthHistory({ writes, queries }, {});
  const results = [];
  for (const { name, ...options } of burstConfigurations(b)) {
    const timers = new VirtualScheduler();
    const table = shopTable({ now: () => timers.now() });
    const db = new Database({ table, timers, slots: b.dbSlots, baseMs: b.dbBaseMs });
    const cache = new QueryCache({ db, strategy: new RangeTags(), timers, ...options });
    new ChangeFeed({ table, timers, deliver: (c) => cache.apply(c), delayMs: b.feedDelayMs });
    const latency = [];
    let worst = 0;
    for (const { at, write } of writes) timers.setTimeout(() => applyWrite(table, write), at);
    for (const { at, query } of reads) {
      timers.setTimeout(async () => {
        const a = await cache.read(query);
        if (at >= b.startMs && at < b.endMs) latency.push(timers.now() - at);
        worst = Math.max(worst, outOfDateMs(history.get(query.key), answerText(a), timers.now()));
      }, at);
    }
    await timers.run(b.startMs);
    const before = db.stats.queries;
    await timers.run(b.endMs);
    const during = db.stats.queries - before;
    await timers.run();
    // One second after the burst: ask every query once more and compare with the table.
    let wrongAfter = 0;
    for (const q of queries) {
      const a = await timers.settle(() => cache.read(q));
      if (answerText(a) !== answerText(slowRun(table.rows.values(), q))) wrongAfter++;
    }
    results.push({
      config: name, reads: latency.length, writes: writes.length, dbQueriesDuringBurst: during,
      dbPeakInFlight: db.stats.peakInFlight, dbPeakQueue: db.stats.peakQueue, loadPeakQueue: cache.loader.stats.peakQueue,
      p50Ms: r1(percentile(latency, 50)), p99Ms: r1(percentile(latency, 99)), staleAnswers: cache.stats.stale,
      worstOutOfDateMs: r1(worst), wrongAfterBurst: wrongAfter,
    });
  }
  return { burst: b, results };
}

/** 8. What matching costs as the cache grows, and where results live on several nodes. */
export async function scalingScenario() {
  const matching = [];
  for (const cached of [100, 1_000, 10_000, 50_000]) {
    const row = { cachedQueries: cached };
    const entries = narrowQueries(cached);
    for (const matcher of ['index', 'scan']) {
      const strategy = new RangeTags({ matcher });
      for (const e of entries) strategy.add({ ...e });
      const table = shopTable();
      const rand = mulberry32(6);
      const changes = [];
      table.onCommit((c) => changes.push(c));
      for (let i = 0; i < 200; i++) applyWrite(table, randomWrite(rand, table));
      let found = 0;
      for (const c of changes) found += strategy.affected(c).length;
      row[matcher] = { nodesPerWrite: r1(strategy.stats.nodesRead / 200), testedPerWrite: r1(strategy.stats.entriesTested / 200), affectedPerWrite: r1(found / 200) };
    }
    matching.push(row);
  }

  const nodes = Array.from({ length: 8 }, (_, i) => `cache-${i + 1}`);
  const placement = [];
  for (const by of ['query', 'category']) {
    const p = new Placement({ nodes, by });
    const rand = mulberry32(9);
    const next = queryMix();
    const reads = new Map(nodes.map((n) => [n, 0]));
    for (let i = 0; i < 20_000; i++) {
      const n = p.nodeFor(next(rand));
      reads.set(n, reads.get(n) + 1);
    }
    const table = shopTable();
    let messages = 0;
    table.onCommit((c) => (messages += p.nodesForChange(c).length));
    const category = zipf(20, 1.0);
    for (let i = 0; i < 2_000; i++) applyWrite(table, randomWrite(rand, table, { category: CATEGORIES[category(rand())] }));
    const all = [...reads.values()];
    placement.push({ by, readsPerNodePct: all.map((n) => r1(n / 200)), busiestNodePct: r1(Math.max(...all) / 200), messagesPerWrite: r1(messages / 2_000) });
  }
  return { matching, nodes: nodes.length, placement };
}

/** Synthetic cache entries: narrow price filters over 20 categories, as a search page with sliders makes. */
function narrowQueries(n) {
  const rand = mulberry32(4);
  return Array.from({ length: n }, (_, i) => {
    const minPrice = Math.floor(rand() * 50_000);
    const maxPrice = Math.min(MAX_PRICE, minPrice + 200 + Math.floor(rand() * 1_000));
    const query = normaliseQuery({ kind: 'count', category: CATEGORIES[i % 20], minPrice, maxPrice });
    return { query, footprint: { boundary: null, first: null, lo: minPrice, hi: maxPrice } };
  });
}

/** 9. The plan. */
export function capacityScenario() {
  return capacityPlan();
}

/** Every example by golden file name. */
export const SCENARIOS = {
  row_tags: rowTagsScenario,
  missing_row: missingRowScenario,
  range_tags: rangeTagsScenario,
  group_versions: groupVersionsScenario,
  in_place: inPlaceScenario,
  store_race: storeRaceScenario,
  write_burst: writeBurstScenario,
  scaling: scalingScenario,
  capacity: capacityScenario,
};
