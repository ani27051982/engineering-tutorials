/**
 * Data migration: the change-log store, backfill, change data capture,
 * dual writes, checksum verification and repair.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { mappings } from '../../src/acl.js';
import { VirtualScheduler, mulberry32 } from '../../src/clock.js';
import { ReadOnlyError } from '../../src/errors.js';
import { buildWorld } from '../../src/index.js';
import { seedLegacy } from '../../src/legacy.js';
import { DualWriter, Pacer, Replicator, backfill, driftKeys, repair, verifyChecksums } from '../../src/migration.js';
import { ChangeLogStore } from '../../src/store.js';
import { migrated } from '../helpers.js';

const fresh = () => {
  const timers = new VirtualScheduler(0);
  return { timers, legacy: new ChangeLogStore({ name: 'legacy', timers }), target: new ChangeLogStore({ name: 'new', timers }) };
};
const flip = (store, k) => {
  const row = store.get('ORD_HDR', k).value;
  return store.put('ORD_HDR', k, { ...row, ORD_STAT: row.ORD_STAT === 'S' ? 'X' : 'S' });
};

describe('ChangeLogStore', () => {
  it('every put is a new version and a log entry with an LSN', () => {
    const { legacy: s } = fresh();
    assert.deepEqual(s.put('T', 'a', { v: 1 }), { version: 1, lsn: 1 });
    assert.deepEqual(s.put('T', 'a', { v: 2 }), { version: 2, lsn: 2 });
    assert.equal(s.headLsn, 2);
    assert.deepEqual(s.changesSince(1).map((c) => c.value.v), [2]);
    const copy = s.get('T', 'a');
    copy.value.v = 99;
    assert.equal(s.get('T', 'a').value.v, 2, 'get returns a copy');
  });
  it('upsertIfNewer: applied, duplicate, stale', () => {
    const { target: s } = fresh();
    assert.equal(s.upsertIfNewer('T', 'a', { v: 3 }, 3, 'cdc'), 'applied');
    assert.equal(s.upsertIfNewer('T', 'a', { v: 3 }, 3, 'cdc'), 'duplicate');
    assert.equal(s.upsertIfNewer('T', 'a', { v: 2 }, 2, 'backfill'), 'stale');
    assert.equal(s.get('T', 'a').value.v, 3);
  });
  it('a read-only table rejects application writes but not replication', () => {
    const { legacy: s } = fresh();
    s.readOnlyTables.add('T');
    assert.throws(() => s.put('T', 'a', {}), ReadOnlyError);
    assert.equal(s.rejectedWrites, 1);
    assert.doesNotThrow(() => s.put('T', 'a', {}, { origin: 'sync', sourceVersion: 1 }));
  });
});

describe('Pacer', () => {
  it('spreads rows over time at the given rate', async () => {
    const timers = new VirtualScheduler(0);
    const p = new Pacer(timers, 1000);
    await timers.settle(async () => {
      for (let i = 0; i < 10; i++) await p.take(100);
    });
    assert.ok(timers.now() >= 900 && timers.now() <= 1000, `${timers.now()} ms`);
  });
});

describe('backfill', () => {
  it('copies every row through the ACL, in parallel key ranges', async () => {
    const { timers, legacy, target } = fresh();
    seedLegacy(legacy, { customers: 50, orders: 500 });
    const r = await timers.settle(() => backfill({ source: legacy, target, table: 'ORD_HDR', timers, workers: 4, chunk: 50 }));
    assert.deepEqual([r.rows, r.applied, r.stale], [500, 500, 0]);
    assert.equal(target.get('orders', 'o-0000001').value.id, 'o-0000001');
    assert.equal(verifyChecksums({ source: legacy, target, table: 'ORD_HDR' }).keys.length, 0);
  });
  it('is idempotent: a second run applies nothing', async () => {
    const { timers, legacy, target } = fresh();
    seedLegacy(legacy, { customers: 20, orders: 100 });
    await timers.settle(() => backfill({ source: legacy, target, table: 'ORD_HDR', timers }));
    const again = await timers.settle(() => backfill({ source: legacy, target, table: 'ORD_HDR', timers }));
    assert.deepEqual([again.applied, again.duplicate], [0, 100]);
  });
  it('a row the ACL cannot translate is counted, not fatal', async () => {
    const { timers, legacy, target } = fresh();
    seedLegacy(legacy, { customers: 5, orders: 10 });
    legacy.put('ORD_HDR', '0000003', { ...legacy.get('ORD_HDR', '0000003').value, ORD_STAT: 'Q' });
    const r = await timers.settle(() => backfill({ source: legacy, target, table: 'ORD_HDR', timers }));
    assert.deepEqual([r.applied, r.deadLettered], [9, 1]);
  });
});

describe('Replicator (CDC)', () => {
  it('applies legacy changes in log order and moves its checkpoint', async () => {
    const { world } = await migrated();
    const head = world.legacy.headLsn;
    flip(world.legacy, '0000005');
    assert.equal(world.cdc.lagEvents(), 1);
    await world.cdc.drain();
    assert.equal(world.cdc.lagEvents(), 0);
    assert.equal(world.newStore.checkpoint('cdc'), head + 1);
    assert.equal(driftKeys({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }), 0);
  });
  it('after a crash it re-reads from the checkpoint and skips what it already applied', async () => {
    const { world } = await migrated();
    const cdc = world.cdc;
    Object.assign(cdc, { checkpointEvery: 10, batch: 5 });
    for (let i = 1; i <= 40; i++) flip(world.legacy, String(i).padStart(7, '0'));
    for (let i = 0; i < 5; i++) await cdc.step(); // 25 read, checkpoint at 20
    cdc.crash();
    await cdc.drain();
    assert.equal(cdc.stats.duplicate, 5);
    assert.equal(driftKeys({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }), 0);
  });
  it('saves the checkpoint every checkpointEvery events, and when it has caught up', async () => {
    const { world } = await migrated();
    const start = world.legacy.headLsn;
    Object.assign(world.cdc, { checkpointEvery: 10, batch: 4 });
    for (let i = 1; i <= 14; i++) flip(world.legacy, String(i).padStart(7, '0'));
    const seen = [];
    while ((await world.cdc.step()) > 0) seen.push(world.newStore.checkpoint('cdc') - start);
    assert.deepEqual(seen, [0, 0, 10, 14]);
  });
  it('ignores changes that replication itself wrote (no ping-pong with reverse sync)', async () => {
    const { world } = await migrated();
    world.legacy.put('ORD_HDR', '0009999', { ...world.legacy.get('ORD_HDR', '0000001').value, ORD_NO: '0009999' }, { origin: 'sync', sourceVersion: 1 });
    await world.cdc.drain();
    assert.equal(world.cdc.stats.skipped, 1);
    assert.equal(world.newStore.get('orders', 'o-0009999'), undefined);
  });
  it('lagMs is the age of the oldest change not yet applied', async () => {
    const { timers, world } = await migrated();
    await timers.settle(() => timers.sleep(1000));
    const t = timers.now();
    flip(world.legacy, '0000002');
    await timers.settle(() => timers.sleep(250));
    assert.equal(world.cdc.lagMs(), timers.now() - t);
    await world.cdc.drain();
    assert.equal(world.cdc.lagMs(), 0);
  });
  it('the forward stream follows only the tables it maps', () => {
    const timers = new VirtualScheduler(0);
    const s = new ChangeLogStore({ name: 'x', timers });
    const r = new Replicator({ source: s, target: s, timers, tables: ['ORD_HDR'], map: mappings() });
    assert.equal(r.tables.has('CUST_MST'), false);
  });
});

describe('dual writes against CDC', () => {
  it('a lost second write leaves the stores different; checksums find it and repair fixes it', async () => {
    const timers = new VirtualScheduler(0);
    const world = buildWorld({ timers });
    await timers.settle(() => backfill({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', timers }));
    const dw = new DualWriter({ legacy: world.legacy, target: world.newStore, timers, rand: mulberry32(1), failRate: 0.2, gapMs: [0, 5] });
    await timers.settle(async () => {
      for (let i = 1; i <= 50; i++) {
        const k = String(i).padStart(7, '0');
        const row = world.legacy.get('ORD_HDR', k).value;
        await dw.write('ORD_HDR', k, { ...row, ORD_STAT: row.ORD_STAT === 'X' ? 'S' : 'X' });
      }
    });
    assert.ok(dw.stats.secondWritesLost > 0);
    const v = verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' });
    assert.equal(v.keys.length, dw.stats.secondWritesLost);
    assert.ok(v.rowsCompared < 200, `bisection compared only ${v.rowsCompared} rows one by one`);
    assert.equal(repair({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', keys: v.keys }), v.keys.length);
    assert.equal(verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }).keys.length, 0);
  });
});

describe('verifyChecksums', () => {
  it('reports missing and extra keys', async () => {
    const { world } = await migrated();
    world.newStore.put('orders', 'o-0009998', { id: 'o-0009998' });
    const rec = world.legacy.get('ORD_HDR', '0000004').value;
    world.legacy.put('ORD_HDR', '0009997', { ...rec, ORD_NO: '0009997' }, { origin: 'sync', sourceVersion: 1 });
    const v = verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' });
    assert.deepEqual(v.extra, ['o-0009998']);
    assert.deepEqual(v.missing, ['o-0009997']);
    assert.equal(v.mismatchedRanges.length >= 1, true);
  });
});
