/**
 * The supporting parts: clock, metrics, logs, node placement, the capacity
 * plan, the truth history of the simulation and a small simulation run.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { planAt } from '../../src/capacity.js';
import { VirtualScheduler, mulberry32, realTimers, zipf } from '../../src/clock.js';
import { jsonLogger, requestId } from '../../src/log.js';
import { Metrics } from '../../src/metrics.js';
import { Placement } from '../../src/placement.js';
import { normaliseQuery } from '../../src/query.js';
import { WORKLOAD, makePlan, outOfDateMs, percentile, simulate, truthHistory } from '../../src/simulation.js';
import { RangeTags, TtlOnly } from '../../src/strategies.js';
import { CATEGORIES, categoryQueries } from '../../src/workload.js';

describe('clock', () => {
  it('runs events in time order, ties in the order they were scheduled', async () => {
    const t = new VirtualScheduler();
    const rand = mulberry32(1);
    const want = [];
    const got = [];
    for (let i = 0; i < 200; i++) {
      const at = Math.floor(rand() * 50);
      want.push([at, i]);
      t.setTimeout(() => got.push([t.now(), i]), at);
    }
    await t.run();
    assert.deepEqual(got, want.sort((a, b) => a[0] - b[0] || a[1] - b[1]));
  });

  it('run(until) stops there and moves the clock', async () => {
    const t = new VirtualScheduler();
    let late = false;
    t.setTimeout(() => (late = true), 100);
    await t.run(99);
    assert.deepEqual([t.now(), late], [99, false]);
    await t.run(100);
    assert.equal(late, true);
  });

  it('settle passes a failure on', async () => {
    const t = new VirtualScheduler();
    await assert.rejects(t.settle(async () => {
      await t.sleep(5);
      throw new Error('late');
    }), /late/);
    assert.equal(t.now(), 5);
  });

  it('real timers wait', async () => {
    const start = realTimers.now();
    await realTimers.sleep(5);
    await new Promise((resolve) => realTimers.setTimeout(resolve, 1));
    assert.ok(realTimers.now() - start >= 5);
  });

  it('zipf stays in range and prefers the first items', () => {
    const pick = zipf(5, 1);
    const rand = mulberry32(3);
    const seen = [0, 0, 0, 0, 0];
    for (let i = 0; i < 5000; i++) seen[pick(rand())]++;
    assert.ok(seen[0] > 1.7 * seen[1] && seen[1] > seen[3], seen.join());
    assert.deepEqual([pick(0), pick(0.999999)], [0, 4]);
  });
});

describe('metrics and logs', () => {
  it('renders counters, scrape-time values and cumulative histogram buckets', () => {
    const m = new Metrics();
    let entries = 1;
    m.observeAtScrape('entries', 'gauge', 'Held.', () => [[{}, entries]]);
    m.count('answers_total', 'Answers.', { status: 200 });
    m.count('answers_total', 'Answers.', { status: 200 });
    m.time('duration_seconds', 'Time.', { source: 'hit' }, 0.002);
    m.time('duration_seconds', 'Time.', { source: 'hit' }, 9);
    entries = 5;
    const lines = m.render().split('\n');
    for (const line of [
      '# TYPE entries gauge', 'entries 5', '# HELP answers_total Answers.', 'answers_total{status="200"} 2', '# TYPE duration_seconds histogram',
      'duration_seconds_bucket{source="hit",le="0.001"} 0', 'duration_seconds_bucket{source="hit",le="0.0025"} 1', 'duration_seconds_bucket{source="hit",le="2.5"} 1',
      'duration_seconds_bucket{source="hit",le="+Inf"} 2', 'duration_seconds_sum{source="hit"} 9.002', 'duration_seconds_count{source="hit"} 2',
    ]) assert.ok(lines.includes(line), line);
  });

  it('keeps a well-formed request id and replaces anything else', () => {
    assert.equal(requestId('trace-1.2'), 'trace-1.2');
    for (const bad of [undefined, '', 'a b', 'x\n{"level":"error"}', 'x'.repeat(65)]) assert.match(requestId(bad), /^[0-9a-f-]{36}$/);
  });

  it('writes one JSON object per line', () => {
    const lines = [];
    jsonLogger((l) => lines.push(l), () => 0)('request', { status: 200 });
    assert.deepEqual(lines.map((l) => JSON.parse(l)), [{ ts: '1970-01-01T00:00:00.000Z', service: 'query-result-caching', msg: 'request', status: 200 }]);
  });
});

describe('placement', () => {
  const nodes = ['a', 'b', 'c', 'd'];
  const row = (category) => ({ category });

  it('by category: the owner of a query always hears of the changes that matter to it', () => {
    const p = new Placement({ nodes, by: 'category' });
    for (const from of CATEGORIES) {
      for (const to of CATEGORIES) {
        const told = p.nodesForChange({ old: row(from), new: row(to) });
        for (const q of [...categoryQueries(from), ...categoryQueries(to), normaliseQuery({})]) assert.ok(told.includes(p.nodeFor(q)), `${from} -> ${to}: ${q.key}`);
        assert.ok(told.length <= 3);
      }
    }
    assert.ok(p.nodesForChange({ old: null, new: row('shoes') }).length <= 2);
  });

  it('by query: every node must be told', () => {
    assert.deepEqual(new Placement({ nodes, by: 'query' }).nodesForChange({ old: null, new: row('shoes') }), nodes);
  });

  it('removing a node moves only the queries it owned', () => {
    const four = new Placement({ nodes, by: 'query' });
    const three = new Placement({ nodes: ['a', 'b', 'c'], by: 'query' });
    const queries = CATEGORIES.flatMap(categoryQueries);
    assert.ok(queries.some((q) => four.nodeFor(q) === 'd'));
    for (const q of queries) if (four.nodeFor(q) !== 'd') assert.equal(three.nodeFor(q), four.nodeFor(q));
  });
});

describe('capacity', () => {
  it('range tags need fewer database replicas than group versions, and placement by category fewer messages', () => {
    const p = planAt(100);
    assert.ok(p.dbReplicas.rangeTags < p.dbReplicas.groupVersions && p.dbReplicas.groupVersions < p.dbReplicas.noCache);
    assert.ok(p.feedMessagesPerSec.byCategory < p.feedMessagesPerSec.byQuery / 10);
  });

  it('never plans fewer than two cache nodes', () => {
    assert.equal(planAt(0.01).cacheNodes, 2);
  });
});

describe('the simulation', () => {
  const small = { ...WORKLOAD, durationMs: 4_000, perCategory: 40, categories: 20, ttlMs: 60_000, writesPerSec: 100 };

  it('percentile is nearest rank', () => {
    assert.equal(percentile([], 99), 0);
    assert.equal(percentile([4, 1, 3, 2], 50), 2);
    assert.equal(percentile([4, 1, 3, 2], 99), 4);
  });

  it('outOfDateMs tells how long ago an answer stopped being right', () => {
    const known = [{ from: 0, text: 'a' }, { from: 100, text: 'b' }, { from: 150, text: 'c' }];
    assert.equal(outOfDateMs(known, 'c', 200), 0);
    assert.equal(outOfDateMs(known, 'b', 200), 50);
    assert.equal(outOfDateMs(known, 'a', 200), 100);
    assert.equal(outOfDateMs(known, 'a', 60), 0, 'later truths do not count yet');
    assert.equal(outOfDateMs(known, 'never', 200), Infinity);
  });

  it('range tags give no wrong answer where a TTL gives many, with fewer queries than no cache', async () => {
    const plan = makePlan(small);
    const history = truthHistory(plan, small);
    const [none, ttl, ranges] = [
      await simulate({ name: 'none', strategy: null }, plan, history, small),
      await simulate({ name: 'ttl', strategy: new TtlOnly() }, plan, history, small),
      await simulate({ name: 'ranges', strategy: new RangeTags() }, plan, history, small),
    ];
    assert.equal(ranges.wrongAnswers, 0);
    assert.equal(none.wrongAnswers, 0);
    assert.ok(ttl.wrongAnswers > 100);
    assert.ok(ranges.dbQueries < none.dbQueries / 2);
    assert.ok(ranges.worstOutOfDateMs < small.lagBoundMs);
  });
});
