/**
 * Deterministic scenarios for the "running it at scale" part of the lesson.
 * scenarios.js adds them to `all()`, so they are written to
 * tests/regression/golden by `make golden` and re-checked by the golden
 * regression test. Fixed clocks, fixed seeds, no wall-clock time.
 * @module scaled-scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { ClickAnalytics } from '../src/analytics.js';
import { scaleEstimate } from '../src/capacity.js';
import { ClickBroker, ClickConsumer, ClickProducer } from '../src/clicks.js';
import { ManualClock } from '../src/clock.js';
import { CODE_SPACE_7, DurableCounter, FeistelCodec, HashCodes, RangeAllocator, RangeIdSource, collisionProbability, rangeCodes } from '../src/keygen.js';
import { Registry } from '../src/metrics.js';
import { TieredReadCache } from '../src/readcache.js';
import { UrlShortener } from '../src/service.js';
import { HashRing, ShardedStore, movedWithModulo } from '../src/sharding.js';
import { mulberry32, runAll } from '../src/simulation.js';
import { DEFAULT_EPOCH_MS, SnowflakeGenerator } from '../src/snowflake.js';
import * as base62 from '../src/base62.js';

const START = Date.UTC(2026, 6, 1);

function appWith({ codes, ids, clock, db }) {
  return new UrlShortener({
    store: new TieredReadCache(db ?? new ShardedStore({ shards: 4, followers: 1, replication: 'sync', clock }), { clock }),
    codes,
    ids,
    analytics: new ClickAnalytics({ clock }),
    clock,
    metrics: new Registry(),
  });
}

function lengths(codes) {
  const ls = codes.map((c) => c.length);
  return { min: Math.min(...ls), max: Math.max(...ls) };
}

/**
 * The three code strategies on 3 app servers creating 3,000 links, with
 * one server crash (KGS) and one allocator crash.
 */
export async function idStrategies() {
  const out = [];

  // 1. KGS ranges + Feistel.
  {
    const clock = new ManualClock(START);
    const durable = new DurableCounter();
    const allocator = new RangeAllocator({ rangeSize: 1000, durable });
    const db = new ShardedStore({ shards: 4, followers: 1, replication: 'sync', clock });
    const codec = new FeistelCodec({ key: 'golden' });
    let sources = ['A', 'B', 'C'].map((id) => new RangeIdSource({ allocator, serverId: id }));
    const apps = sources.map((src) => appWith({ codes: rangeCodes(src, codec), clock, db }));
    const codes = [];
    let wasted = 0;
    for (let i = 0; i < 3000; i++) {
      if (i === 1500) {
        wasted += sources[1].crash(); // server B dies; it restarts with a fresh source
        sources[1] = new RangeIdSource({ allocator, serverId: 'B2' });
        apps[1] = appWith({ codes: rangeCodes(sources[1], codec), clock, db });
        allocator.failAfterPersist = 1; // and the allocator crashes once mid-request
      }
      codes.push((await apps[i % 3].shorten({ url: `https://example.com/${i}` })).code);
    }
    // The range lost when the allocator crashed after persisting is also a gap.
    const issued = allocator.issued.reduce((t, r) => t + (r.end - r.start), 0);
    out.push({
      strategy: 'kgs-ranges',
      links: codes.length,
      duplicates: codes.length - new Set(codes).size,
      coordinationCalls: durable.writes,
      rangesIssued: allocator.issued.length,
      idsLostToCrashes: wasted + (durable.value - issued),
      idsReservedNotYetUsed: durable.value - codes.length - wasted - (durable.value - issued),
      codeLength: lengths(codes),
      firstCodes: codes.slice(0, 3),
      collisionRetries: 0,
    });
  }

  // 2. Snowflake.
  {
    const clock = new ManualClock(DEFAULT_EPOCH_MS + 86_400_000);
    const db = new ShardedStore({ shards: 4, followers: 1, replication: 'sync', clock });
    const apps = [1, 2, 3].map((workerId) => appWith({ ids: new SnowflakeGenerator({ workerId, clock }), clock, db }));
    const codes = [];
    for (let i = 0; i < 3000; i++) {
      if (i % 30 === 0) clock.advance(1);
      codes.push((await apps[i % 3].shorten({ url: `https://example.com/${i}` })).code);
    }
    out.push({ strategy: 'snowflake', links: codes.length, duplicates: codes.length - new Set(codes).size, coordinationCalls: 0, codeLength: lengths(codes), firstCodes: codes.slice(0, 3), collisionRetries: 0 });
  }

  // 3. Hash and retry, with 7 characters and with a tiny 3-character space
  // (238,328 codes) so collisions actually happen. Every 10th URL repeats.
  for (const length of [7, 3]) {
    const clock = new ManualClock(START);
    const hash = new HashCodes({ length, maxAttempts: 8 });
    const app = appWith({ codes: hash, clock });
    const codes = [];
    let deduplicated = 0;
    for (let i = 0; i < 3000; i++) {
      const url = `https://example.com/${i % 10 === 9 ? i - 1 : i}`;
      const r = await app.shorten({ url });
      if (r.deduplicated) deduplicated++;
      else codes.push(r.code);
    }
    out.push({
      strategy: `hash-${length}`,
      links: codes.length,
      duplicates: codes.length - new Set(codes).size,
      coordinationCalls: 0,
      codeLength: lengths(codes),
      firstCodes: codes.slice(0, 3),
      collisionRetries: app.metrics.counter('code_collision_retries_total', '').total(),
      deduplicated,
      birthdayCollisionChancePct: Math.round(collisionProbability(2700, 62 ** length) * 1000) / 10,
    });
  }
  return out;
}

/** Key spread over the ring, and how many keys move when a shard is added. */
export function shardingScenario() {
  const rand = mulberry32(7);
  const unique = new Set();
  while (unique.size < 20_000) unique.add(base62.encode(Math.floor(rand() * CODE_SPACE_7)).padStart(7, '0'));
  const keys = [...unique];
  const spread = (vnodes) => {
    const ring = new HashRing({ nodes: Array.from({ length: 8 }, (_, i) => `s${i}`), vnodes });
    const counts = {};
    for (const k of keys) counts[ring.owner(k)] = (counts[ring.owner(k)] ?? 0) + 1;
    const values = Object.values(counts);
    const mean = keys.length / 8;
    return { vnodes, min: Math.min(...values), max: Math.max(...values), maxOverMeanPct: Math.round((100 * Math.max(...values)) / mean) };
  };
  const store = new ShardedStore({ shards: 8, followers: 1, replication: 'sync' });
  for (const k of keys) store.insert({ code: k, url: 'https://e.com' });
  const before = store.distribution();
  const { moved, total } = store.addShard('s8');
  return {
    keys: keys.length,
    spread: [spread(1), spread(16), spread(64), spread(256)],
    before,
    after: store.distribution(),
    addShard: { moved, total, movedPct: Math.round((1000 * moved) / total) / 10, idealPct: Math.round(1000 / 9) / 10 },
    moduloMovedPct: Math.round((1000 * movedWithModulo(keys, 8)) / keys.length) / 10,
  };
}

/** 9,000 reads of one viral link, with and without hot-link replication. */
export async function hotLinkScenario() {
  const run = async (hot) => {
    const clock = new ManualClock(START);
    const store = new ShardedStore({ shards: 8, followers: 2, replication: 'sync', hot, clock });
    await store.insert({ code: 'viral01', url: 'https://example.com/viral' });
    for (let i = 0; i < 9000; i++) {
      clock.advance(0.1); // 10,000 reads/s
      await store.get('viral01');
    }
    const reads = Object.fromEntries([...store.nodeReads].sort(([a], [b]) => (a < b ? -1 : 1)));
    return { nodesServing: Object.keys(reads).length, maxNodeReads: Math.max(...Object.values(reads)), reads };
  };
  return { reads: 9000, withoutReplication: await run(null), withReplication: await run({ threshold: 500, windowMs: 1000, fanout: 2 }) };
}

/** Clicks through the pipeline with broker outages, a lost ack and a consumer crash. */
export function clickPipelineScenario() {
  const clock = new ManualClock(Date.UTC(2026, 5, 30, 23, 59, 50));
  const broker = new ClickBroker();
  const analytics = new ClickAnalytics({ clock });
  const producer = new ClickProducer({ broker, clock, instanceId: 'web-1', batchSize: 50, flushIntervalMs: 1000, maxBuffer: 10_000, rand: mulberry32(11) });
  const consumer = new ClickConsumer({ broker, analytics });
  const timeline = [];
  for (let i = 0; i < 1000; i++) {
    clock.advance(20); // 50 clicks/s for 20 s, crossing midnight UTC
    if (i === 200) broker.failNext = 3; // broker down for 3 sends
    if (i === 500) broker.loseAckNext = 1; // written, but the ack is lost: the batch is sent twice
    producer.record(i % 3 === 0 ? 'abc1234' : 'xyz5678', { referrer: i % 2 ? 'https://news.example/a' : null });
    producer.tick();
    if (i % 100 === 99) {
      consumer.poll({ crashBeforeCommit: i === 699 }); // crash: the same events are read again next time
      timeline.push({ atClick: i + 1, buffered: producer.buffer.length, brokerLog: broker.log.length, committed: consumer.offset, processed: consumer.processed, duplicates: consumer.duplicates });
    }
  }
  clock.advance(60_000);
  producer.flush();
  consumer.poll();
  return {
    clicks: 1000,
    sent: producer.sent,
    sendErrors: producer.sendErrors,
    brokerLog: broker.log.length,
    processed: consumer.processed,
    duplicatesSkipped: consumer.duplicates,
    totals: { abc1234: analytics.summary('abc1234').total, xyz5678: analytics.summary('xyz5678').total },
    byDay: analytics.summary('xyz5678').byDay,
    timeline,
  };
}

/** Reading a just-created link under the three read policies. */
export async function consistencyScenario() {
  const rows = [];
  for (const policy of ['replica', 'replica-fallback', 'primary']) {
    const store = new ShardedStore({ shards: 4, followers: 2, readPolicy: policy, replication: 'manual' });
    await store.insert({ code: 'new0001', url: 'https://example.com/new' });
    const beforeReplication = Boolean(await store.get('new0001'));
    const lagBefore = store.lag();
    store.replicate();
    const afterReplication = Boolean(await store.get('new0001'));
    const reads = {};
    for (const [n, c] of store.nodeReads) {
      const role = n.endsWith('/p') ? 'primary' : 'follower';
      reads[role] = (reads[role] ?? 0) + c;
    }
    rows.push({ policy, lagBefore, foundBeforeReplication: beforeReplication, foundAfterReplication: afterReplication, primaryFallbacks: store.primaryFallbacks, nodeReads: reads });
  }
  return rows;
}

/** Everything in this module: golden name -> value. */
export async function scaledAll() {
  return {
    id_strategies: await idStrategies(),
    sharding: shardingScenario(),
    hot_link: await hotLinkScenario(),
    click_pipeline: clickPipelineScenario(),
    consistency: await consistencyScenario(),
    load_test: await runAll(),
    capacity_at_scale: [1, 10, 100].map((factor) => ({ factor, ...scaleEstimate({ newUrlsPerMonth: 1e9 * factor }) })),
  };
}

