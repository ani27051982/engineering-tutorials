/**
 * The load simulation: one seeded mix of reads and writes, replayed against
 * every strategy on a virtual clock. It drives the real cache, database and
 * feed code; only time is simulated.
 *
 * Every answer is checked. `truthHistory` applies the writes to a separate
 * table first and records when the right answer of each query changed. An
 * answer that is not the current truth is looked up in that history, which
 * tells for how long it had been wrong. A cache fed by a delayed stream is
 * always a little behind, and so is a plain database read that is still
 * travelling. So an answer counts as WRONG only when it had been out of date
 * for longer than `lagBoundMs`.
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualScheduler, mulberry32, zipf } from './clock.js';
import { Database } from './database.js';
import { ChangeFeed } from './feed.js';
import { answerText } from './oracle.js';
import { ANY } from './query.js';
import { QueryCache } from './query-cache.js';
import { GroupVersions, InPlace, RangeTags, RowTags, TtlOnly } from './strategies.js';
import { CATEGORIES, applyWrite, queryMix, randomWrite, shopTable } from './workload.js';

/** The workload of `make load-test`. */
export const WORKLOAD = Object.freeze({
  seed: 7, durationMs: 30_000, readsPerSec: 1_000, writesPerSec: 40, categories: 20, perCategory: 200,
  feedDelayMs: 20, lagBoundMs: 100, ttlMs: 10_000, dbSlots: 16,
});

const r1 = (x) => Math.round(x * 10) / 10;

/** Nearest-rank percentile; 0 for an empty list. */
export function percentile(values, p) {
  if (values.length === 0) return 0;
  const sorted = Float64Array.from(values).sort();
  return sorted[Math.max(1, Math.ceil((p / 100) * sorted.length)) - 1];
}

/** Draws every arrival up front, so all strategies face the same reads and writes. */
export function makePlan(w = WORKLOAD) {
  const rand = mulberry32(w.seed);
  const table = shopTable(w);
  const category = zipf(w.categories, 1.0);
  const writes = [];
  const reads = [];
  // Poisson arrivals: exponential gaps between events.
  const arrivals = (perSec, add) => {
    for (let t = -Math.log(1 - rand()) * (1000 / perSec); t < w.durationMs; t -= Math.log(1 - rand()) * (1000 / perSec)) add(t);
  };
  arrivals(w.writesPerSec, (at) => {
    const write = randomWrite(rand, table, { category: CATEGORIES[category(rand())] });
    applyWrite(table, write); // later writes must be valid after this one
    writes.push({ at, write });
  });
  const next = queryMix(w);
  arrivals(w.readsPerSec, (at) => reads.push({ at, query: next(rand) }));
  return { reads, writes, queries: [...new Map(reads.map((r) => [r.query.key, r.query])).values()] };
}

/**
 * When the right answer of each query changed.
 * @returns {Map<string, {from: number, text: string}[]>} per query key, oldest first
 */
export function truthHistory(plan, w = WORKLOAD) {
  const table = shopTable(w);
  const byGroup = new Map();
  const history = new Map();
  for (const q of plan.queries) {
    const group = q.category ?? ANY;
    byGroup.set(group, [...(byGroup.get(group) ?? []), q]);
    history.set(q.key, [{ from: 0, text: answerText(table.run(q)) }]);
  }
  for (const { at, write } of plan.writes) {
    const change = applyWrite(table, write);
    // A write can only alter queries of the categories it touched. This uses
    // nothing of the footprint rules under test.
    for (const group of new Set([ANY, change.old?.category, change.new?.category])) {
      for (const q of byGroup.get(group) ?? []) {
        const text = answerText(table.run(q));
        const known = history.get(q.key);
        if (known[known.length - 1].text !== text) known.push({ from: at, text });
      }
    }
  }
  return history;
}

/** @returns {number} for how long `text` has not been the right answer at time `now`; Infinity if it never was */
export function outOfDateMs(known, text, now) {
  let end = now;
  for (let i = known.length - 1; i >= 0; i--) {
    if (known[i].from > now) continue;
    if (known[i].text === text) return now - end;
    end = known[i].from;
  }
  return Infinity;
}

/**
 * Replays the plan against one cache configuration.
 * @param {object} config `name`, `strategy` (null for no cache) and QueryCache options
 */
export async function simulate(config, plan, history, w = WORKLOAD) {
  const { name, strategy, ...options } = config;
  const timers = new VirtualScheduler();
  const table = shopTable({ ...w, now: () => timers.now() });
  const db = new Database({ table, timers, slots: w.dbSlots });
  const cache = strategy && new QueryCache({ db, strategy, timers, ttlMs: w.ttlMs, maxLoads: w.dbSlots, ...options });
  if (cache) new ChangeFeed({ table, timers, deliver: (c) => cache.apply(c), delayMs: w.feedDelayMs });

  const latency = [];
  const lastLoaded = new Map();
  let needless = 0;
  let late = 0;
  let wrong = 0;
  let worst = 0;
  for (const { at, write } of plan.writes) timers.setTimeout(() => applyWrite(table, write), at);
  for (const { at, query } of plan.reads) {
    timers.setTimeout(async () => {
      const a = cache ? await cache.read(query) : { source: 'miss', ...(await db.query(query)) };
      const now = timers.now();
      latency.push(now - at);
      const text = answerText(a);
      if (a.source === 'miss') {
        if (lastLoaded.get(query.key) === text) needless++;
        lastLoaded.set(query.key, text);
      }
      const age = outOfDateMs(history.get(query.key), text, now);
      if (age > 0) late++;
      if (age > w.lagBoundMs) wrong++;
      worst = Math.max(worst, age);
    }, at);
  }
  await timers.run();

  const s = cache?.stats;
  const m = cache?.strategy.stats;
  return {
    config: name,
    reads: plan.reads.length,
    writes: plan.writes.length,
    hitPct: s ? r1((100 * s.hit) / plan.reads.length) : 0,
    wrongAnswers: wrong,
    outOfDateAnswers: late,
    worstOutOfDateMs: r1(worst),
    dbQueries: db.stats.queries,
    dbRowsWalked: db.stats.examined,
    dbPeakInFlight: db.stats.peakInFlight,
    needlessReloads: needless,
    p95Ms: r1(percentile(latency, 95)),
    p99Ms: r1(percentile(latency, 99)),
    invalidated: s?.invalidated ?? 0,
    updatedInPlace: s?.updatedInPlace ?? 0,
    storesRejected: s?.storesRejected ?? 0,
    entriesAtEnd: cache?.entries.size ?? 0,
    tagsAtEnd: m?.tags ?? 0,
    testedPerWrite: m ? r1(m.entriesTested / plan.writes.length) : 0,
    nodesPerWrite: m ? r1(m.nodesRead / plan.writes.length) : 0,
  };
}

/** The configurations of the README table. Each call makes fresh strategies. */
export function configurations() {
  return [
    { name: 'no cache', strategy: null },
    { name: 'TTL only, 10 s', strategy: new TtlOnly() },
    { name: 'TTL only, 1 s', strategy: new TtlOnly(), ttlMs: 1_000 },
    { name: 'row tags', strategy: new RowTags() },
    { name: 'group versions', strategy: new GroupVersions() },
    { name: 'range tags, scan', strategy: new RangeTags({ matcher: 'scan' }) },
    { name: 'range tags, index', strategy: new RangeTags() },
    { name: 'range tags, no TTL', strategy: new RangeTags(), ttlMs: Infinity },
    { name: 'range tags, no store check', strategy: new RangeTags(), storeCheck: false },
    { name: 'in place, headroom 0', strategy: new InPlace({ headroom: 0 }) },
    { name: 'in place, headroom 5', strategy: new InPlace({ headroom: 5 }) },
  ];
}

/** Runs every configuration on one plan. */
export async function runAll(w = WORKLOAD) {
  const plan = makePlan(w);
  const history = truthHistory(plan, w);
  const results = [];
  for (const config of configurations()) results.push(await simulate(config, plan, history, w));
  return { workload: w, distinctQueries: plan.queries.length, answerChanges: [...history.values()].reduce((n, h) => n + h.length - 1, 0), results };
}
