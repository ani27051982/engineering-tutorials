/**
 * The failure test of this lesson, over real HTTP: a burst of writes to one
 * popular category while everyone reads it.
 *
 * Rebuilds must be coalesced and capped, readers must get answers that are
 * stale by no more than the bound, the database must stay under its limit,
 * and after the burst every answer must be right. Nothing here depends on
 * the speed of the machine: limits on the number of queries are computed
 * from the time the burst really took.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { mulberry32 } from '../../src/clock.js';
import { startServer } from '../../src/index.js';
import { answerText, slowRun } from '../../src/oracle.js';
import { applyWrite, categoryQueries, randomWrite } from '../../src/workload.js';
import { replayAndCheck, urlOf } from '../../scripts/http-load.js';

it('a burst of writes to one category: capped rebuilds, bounded staleness, right afterwards', async () => {
  const shop = { categories: 20, perCategory: 50 };
  const [maxStaleMs, rebuildEveryMs, maxLoads] = [250, 100, 2];
  const s = await startServer({ shop, database: { slots: 8, baseMs: 10 }, cache: { maxStaleMs, rebuildEveryMs, maxLoads } });
  try {
    const queries = categoryQueries('shoes');
    const get = async (q) => {
      const res = await fetch(s.url + urlOf(q));
      const body = await res.json();
      return { query: q, status: res.status, source: res.headers.get('x-cache'), lsn: Number(res.headers.get('x-lsn')), staleMs: Number(res.headers.get('x-stale-ms')), text: answerText({ rows: body.products ?? null, count: body.count ?? null }) };
    };
    for (const q of queries) await get(q); // a warm cache

    const writes = [];
    s.table.onCommit((c) => writes.push({ lsn: c.lsn, id: c.id, product: c.new }));
    const answers = [];
    const queriesBefore = s.db.stats.queries;
    const started = performance.now();
    let burst = true;
    const reader = async (seed) => {
      const rand = mulberry32(seed);
      while (burst) answers.push(await get(queries[Math.floor(rand() * queries.length)]));
    };
    const writer = async () => {
      const rand = mulberry32(99);
      while (writes.length < 300) {
        for (let i = 0; i < 3; i++) applyWrite(s.table, randomWrite(rand, s.table, { category: 'shoes' }));
        await new Promise((r) => setTimeout(r, 5));
      }
      burst = false;
    };
    await Promise.all([writer(), ...Array.from({ length: 12 }, (_, i) => reader(i + 1))]);
    const tookMs = performance.now() - started;
    const loads = s.db.stats.queries - queriesBefore;

    assert.ok(answers.every((a) => a.status === 200));
    // Capped: the database saw at most `maxLoads` queries at once, far below its 8 connections.
    assert.ok(s.db.stats.peakInFlight <= maxLoads, `${s.db.stats.peakInFlight} at once`);
    assert.equal(s.db.stats.peakQueue, 0);
    // Coalesced: one key is rebuilt at most once per interval.
    assert.ok(loads <= queries.length * (tookMs / rebuildEveryMs + 2), `${loads} loads in ${Math.round(tookMs)} ms`);
    assert.ok(loads < answers.length, `${loads} loads for ${answers.length} answers`);
    // Bounded: stale answers were used, and none past the bound (the header is rounded up).
    const stale = answers.filter((a) => a.source === 'stale');
    assert.ok(stale.length > 20, `${stale.length} stale answers`);
    assert.ok(Math.max(...stale.map((a) => a.staleMs)) <= maxStaleMs + 1);
    // Honest: every answer was the right one at the snapshot it names.
    assert.deepEqual(replayAndCheck(writes, answers, shop), []);

    // After the burst: once the bound has passed, every answer is the current truth.
    await new Promise((r) => setTimeout(r, maxStaleMs + 50));
    for (const q of queries) {
      const a = await get(q);
      assert.equal(a.text, answerText(slowRun(s.table.rows.values(), q)), q.key);
    }
  } finally {
    await s.close();
  }
});
