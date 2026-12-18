/**
 * Database connections: per-instance pools against a proxy.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { BorrowTimeout, ConnectionProxy, Database, DirectPools, TooManyConnections } from '../../src/db.js';
import { mulberry32, SimClock } from '../../src/clock.js';
import { Platform } from '../../src/platform.js';
import { fixedFn, simPlatform } from '../helpers.js';

describe('database', () => {
  it('refuses connections past max_connections', () => {
    const db = new Database({ maxConnections: 2 });
    db.open();
    db.open();
    assert.throws(() => db.open(), TooManyConnections);
    assert.equal(db.stats.refused, 1);
  });
});

describe('direct pools', () => {
  it('opens a pool per instance at init and fails the init when the database is full', () => {
    const db = new Database({ maxConnections: 25, connectMs: 10 });
    const w = simPlatform({ db: new DirectPools({ db, poolSize: 10 }) });
    w.platform.register(fixedFn('f', { def: { usesDb: true } }));
    for (let i = 0; i < 3; i++) w.invoke('f');
    w.run();
    assert.deepEqual(w.reports.map((r) => r.outcome).sort(), ['error', 'ok', 'ok']);
    assert.equal(w.reports.find((r) => r.outcome === 'error').errorType, 'TooManyConnections');
    assert.equal(db.stats.peak, 25, 'the failed instance opened 5 before the refusal');
  });

  it('keeps connections open while instances sit idle, until they scale to zero', () => {
    const db = new Database({ maxConnections: 100 });
    const pools = new DirectPools({ db, poolSize: 10 });
    const w = simPlatform({ db: pools });
    w.platform.register(fixedFn('f', { def: { usesDb: true, idleTimeoutMs: 60_000 } }));
    for (let i = 0; i < 4; i++) w.invoke('f');
    w.run(30_000);
    assert.equal(pools.heldByIdle(w.platform.fn('f').instances.values()), 40);
    w.run(60_000);
    assert.equal(db.inUse, 0);
  });
});

describe('connection proxy', () => {
  it('multiplexes many instances onto a few connections; extra borrowers wait in order', () => {
    const db = new Database({ maxConnections: 100 });
    const clock = new SimClock();
    const proxy = new ConnectionProxy({ db, clock, maxConnections: 2, borrowTimeoutMs: 1000 });
    const order = [];
    const releases = [];
    for (let i = 0; i < 4; i++) proxy.acquire({}, (err, release, waited) => {
      order.push([i, waited]);
      releases.push(release);
    });
    assert.deepEqual(order, [[0, 0], [1, 0]]);
    clock.run(100);
    releases[0]();
    releases[1]();
    assert.deepEqual(order.slice(2), [[2, 100], [3, 100]]);
    assert.equal(db.inUse, 2);
    assert.equal(proxy.stats.maxWaitMs, 100);
  });

  it('times out a borrower that waits too long', () => {
    const clock = new SimClock();
    const proxy = new ConnectionProxy({ db: new Database(), clock, maxConnections: 1, borrowTimeoutMs: 500 });
    proxy.acquire({}, () => {});
    let error = null;
    proxy.acquire({}, (err) => (error = err));
    clock.run(600);
    assert.ok(error instanceof BorrowTimeout);
    assert.equal(proxy.stats.timeouts, 1);
  });

  it('keeps the database under its limit with 50 instances running at once', () => {
    const db = new Database({ maxConnections: 100 });
    const clock = new SimClock();
    const proxy = new ConnectionProxy({ db, clock, maxConnections: 10 });
    const platform = new Platform({ clock, rand: mulberry32(1), db: proxy });
    platform.register(fixedFn('f', { def: { usesDb: true } }));
    const out = [];
    for (let i = 0; i < 50; i++) platform.invoke('f', {}, {}, (r) => out.push(r));
    clock.run(60_000);
    assert.equal(out.filter((r) => r.outcome === 'ok').length, 50);
    assert.equal(db.stats.peak, 10);
    assert.ok(out.some((r) => r.waitMs > 0), 'some waited for a connection');
  });
});
