/**
 * The worked examples of the README. Each returns plain JSON, written to
 * tests/regression/golden/<name>.json by `make golden` and checked by the
 * golden test, and printed by `make run-all`. Everything runs on a virtual
 * clock with fixed seeds, so the numbers are identical on every machine.
 *
 * @author Animesh Kumar Dubey
 */

import { mappings, orderToDomain, orderToLegacy, parseMoneyFloat } from '../src/acl.js';
import { capacityReport } from '../src/capacity.js';
import { VirtualScheduler, mulberry32 } from '../src/clock.js';
import { cutover, reverseSync } from '../src/cutover.js';
import { DEFAULT_RULES, NO_RULES } from '../src/diff.js';
import { BUCKETS, bucketOf, r2 } from '../src/hash.js';
import { buildWorld, migrate } from '../src/index.js';
import { TENANTS, seedLegacy } from '../src/legacy.js';
import { get, localStack, send } from '../src/local.js';
import { percentile } from '../src/metrics.js';
import { DualWriter, backfill, driftKeys, repair, verifyChecksums } from '../src/migration.js';
import { routeByName } from '../src/routes.js';
import { decide, makeRules } from '../src/rules.js';
import { changeStream, runPartitionedCdc, trafficShareOfUsers } from '../src/scaling.js';
import { Shadower } from '../src/shadow.js';
import { makeRequests, runAll } from '../src/simulation.js';
import { ChangeLogStore } from '../src/store.js';
import { LocalBackend } from '../src/transport.js';

const pct = (a, b) => r2((a / Math.max(1, b)) * 100);

/** A migrated world on a fresh virtual clock. */
async function migrated(o = {}) {
  const timers = new VirtualScheduler(0);
  const world = buildWorld({ timers, ...o });
  await migrate(world, timers);
  return { timers, world };
}

// ---------------------------------------------------------------------------
// 1. Routing: rules, stickiness, skew, instant rollback
// ---------------------------------------------------------------------------
export async function routingScenario() {
  const rules = makeRules({
    routes: {
      orders_get: { mode: 'canary', percent: 10, tenants: { globex: 'legacy', stark: 'new' }, shadowPercent: 20 },
      customers_get: { mode: 'shadow' },
    },
  });
  const firstUser = (inCanary) => {
    for (let i = 0; ; i++) if ((bucketOf(`u${i}`, rules.salts.orders) < 1000) === inCanary) return `u${i}`;
  };
  const uIn = firstUser(true);
  const uOut = firstUser(false);
  const cases = [
    ['orders_get', uIn, 'acme', 'r-1'],
    ['orders_get', uOut, 'acme', 'r-2'],
    ['orders_get', uIn, 'globex', 'r-3'],
    ['orders_get', uOut, 'stark', 'r-4'],
    ['orders_create', uIn, 'acme', 'r-5'],
    ['customers_get', uOut, 'acme', 'r-6'],
  ];
  // The bucket a rule sees is drawn with the salt of the route's own group.
  const bucketFor = (route, userId) => bucketOf(userId, rules.salts[routeByName(route).group]);
  const decisions = cases.map(([route, userId, tenant, requestId]) => ({ route, userId, tenant, bucket: bucketFor(route, userId), ...decide(rules, route, { userId, tenant, requestId }) }));
  const killed = { ...rules, killSwitch: true };
  decisions.push({ route: 'orders_get', userId: uIn, tenant: 'stark', bucket: bucketFor('orders_get', uIn), ...decide(killed, 'orders_get', { userId: uIn, tenant: 'stark', requestId: 'r-7' }), note: 'kill switch on' });

  // Stickiness across stages, 10,000 users.
  const users = Array.from({ length: 10_000 }, (_, i) => `u${i}`);
  const stages = [1, 10, 50, 100];
  const onNew = (salt, p) => new Set(users.filter((u) => bucketOf(u, salt) < p * (BUCKETS / 100)));
  const sticky = [];
  let prevFixed = null;
  let prevResalted = null;
  for (const p of stages) {
    const fixed = onNew('orders:m1', p);
    const resalted = onNew(`orders:m1:stage-${p}`, p); // the bug: a new salt per stage
    sticky.push({
      percent: p,
      usersOnNewPct: pct(fixed.size, users.length),
      keptFromPreviousStagePct: prevFixed ? pct([...prevFixed].filter((u) => fixed.has(u)).length, prevFixed.size) : null,
      keptIfResaltedPct: prevResalted ? pct([...prevResalted].filter((u) => resalted.has(u)).length, prevResalted.size) : null,
    });
    prevFixed = fixed;
    prevResalted = resalted;
  }
  // Math.random per request instead of a hash: users flip between backends.
  const rand = mulberry32(3);
  let flippers = 0;
  for (let i = 0; i < users.length; i++) {
    const seen = new Set(Array.from({ length: 10 }, () => (rand() < 0.1 ? 'new' : 'legacy')));
    if (seen.size > 1) flippers++;
  }

  // 1% of users is not 1% of traffic; one tenant is a big share.
  const traffic = trafficShareOfUsers(makeRequests(), 5000, [1, 10, 50]);
  const store = new ChangeLogStore({ name: 'legacy', timers: { now: () => 0 } });
  seedLegacy(store);
  const byTenant = {};
  for (const k of store.keys('ORD_HDR')) {
    const t = store.get('ORD_HDR', k).value.TENANT_CD.toLowerCase();
    byTenant[t] = (byTenant[t] ?? 0) + 1;
  }
  const tenantShare = TENANTS.map((t) => ({ tenant: t.code.toLowerCase(), currency: t.currency, ordersPct: pct(byTenant[t.code.toLowerCase()] ?? 0, store.size('ORD_HDR')) }));

  // Instant rollback with requests in flight (new answers in 40 ms).
  const { timers, world } = await migrated();
  const s = localStack(world, timers, { routes: { orders_get: { mode: 'canary', percent: 100 } }, latencyMs: { legacy: 15, new: 40 } });
  const results = [];
  for (let i = 0; i < 20; i++) {
    timers.setTimeout(async () => {
      const r = await s.facade.handle(get(`/orders/o-${String(i + 1).padStart(7, '0')}`, { 'x-user-id': `u${i}` }));
      results.push({ sentAtMs: i * 5, backend: r.headers['x-backend'], ruleVersion: Number(r.headers['x-rule-version']), doneAtMs: timers.now() });
    }, i * 5);
  }
  const before = s.rules.current.version;
  timers.setTimeout(() => s.rules.rollback('orders_get', 'manual'), 52);
  await timers.run();
  const sentBefore = results.filter((r) => r.sentAtMs < 52);
  const sentAfter = results.filter((r) => r.sentAtMs >= 52);
  return {
    decisions,
    stickiness: { users: users.length, salt: 'orders:m1', stages: sticky, randomPerRequest: { percent: 10, requestsPerUser: 10, usersWhoSawBothBackendsPct: pct(flippers, users.length) } },
    trafficShare: traffic,
    tenantShare,
    rollback: {
      atMs: 52,
      ruleVersionBefore: before,
      ruleVersionAfter: s.rules.current.version,
      sentBefore: sentBefore.length,
      sentBeforeAnsweredByNew: sentBefore.filter((r) => r.backend === 'new').length,
      sentAfter: sentAfter.length,
      sentAfterAnsweredByLegacy: sentAfter.filter((r) => r.backend === 'legacy').length,
      lastNewAnswerAtMs: Math.max(...sentBefore.map((r) => r.doneAtMs)),
    },
  };
}

// ---------------------------------------------------------------------------
// 2. Shadow traffic: the diff engine, lag, side effects, overload
// ---------------------------------------------------------------------------
async function shadowRun(world, timers, rules, ids, { lagAware = true } = {}) {
  const backend = new LocalBackend({ app: world.orders, timers, latency: () => 3 });
  const sh = new Shadower({ backendFor: () => backend, timers, rules });
  if (!lagAware) {
    // The bug: compare without asking how fresh the new store is.
    const orig = backend.send.bind(backend);
    backend.send = async (...a) => {
      const r = await orig(...a);
      delete r.headers['x-applied-lsn'];
      return r;
    };
  }
  for (const id of ids) {
    const req = get(`/orders/${id}`, { 'x-request-id': `s-${id}` });
    const legacyRes = await world.legacyApp.handle(req);
    await timers.settle(() => sh.mirror({ route: 'orders_get', req, legacyRes, target: 'new' }));
  }
  const s = sh.statsOf('orders_get');
  return { mirrored: s.mirrored, match: s.match, mismatch: s.mismatch, lag: s.lag, mismatchPct: pct(s.mismatch, s.match + s.mismatch), byPath: Object.fromEntries(Object.entries(s.byPath).sort((a, b) => b[1] - a[1]).slice(0, 4)), sample: sh.samples[0]?.diffs ?? [] };
}

export async function shadowScenario() {
  // The first ACL parsed money as floats; that is what was backfilled.
  const floatMap = mappings({ money: parseMoneyFloat });
  const { timers, world } = await migrated({ map: floatMap });
  const ids = world.legacy.keys('ORD_HDR').map((k) => `o-${k}`);
  const naive = await shadowRun(world, timers, { orders_get: NO_RULES }, ids);
  const withRules = await shadowRun(world, timers, DEFAULT_RULES, ids);
  // Fix the ACL, find the damaged keys by checksum through the correct ACL, repair them.
  const fixed = mappings();
  const found = verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', map: fixed });
  const sameAclCheck = verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', map: floatMap });
  const repaired = repair({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', keys: found.keys, map: fixed });
  const afterFix = await shadowRun(world, timers, DEFAULT_RULES, ids);

  // Lag: 100 legacy changes the CDC has not applied yet.
  const lagW = await migrated();
  const cdc = lagW.world.cdc;
  const changed = [];
  for (let i = 1; i <= 100; i++) {
    const k = String(i * 7).padStart(7, '0');
    const row = lagW.world.legacy.get('ORD_HDR', k).value;
    lagW.world.legacy.put('ORD_HDR', k, { ...row, ORD_STAT: row.ORD_STAT === 'O' ? 'S' : 'O' });
    changed.push(`o-${k}`);
  }
  const lagAware = await shadowRun(lagW.world, lagW.timers, DEFAULT_RULES, changed);
  const lagBlind = await shadowRun(lagW.world, lagW.timers, DEFAULT_RULES, changed, { lagAware: false });
  await cdc.drain();
  const caughtUp = await shadowRun(lagW.world, lagW.timers, DEFAULT_RULES, changed);

  // Side effects: 100 orders placed while POST /orders is shadowed.
  const effects = [];
  for (const writes of ['unsafe', 'dry-run', 'off']) {
    const { timers: t, world: w } = await migrated();
    const s = localStack(w, t, { routes: { orders_create: { mode: 'shadow' } }, shadow: { writes } });
    const ordersBefore = w.newStore.size('orders');
    for (let i = 0; i < 100; i++) {
      const body = { customerId: `c-${String(1 + (i % 50)).padStart(5, '0')}`, currency: 'USD', lines: [{ sku: `SKU-${i + 1}`, qty: 1, priceCents: 1999 }] };
      await t.settle(() => s.facade.handle(send('POST', '/orders', body, { 'x-user-id': `u${i}`, 'idempotency-key': `buy-${i}` })));
    }
    const st = s.shadower.statsOf('orders_create');
    effects.push({
      writes,
      ordersPlaced: 100,
      realCharges: w.payments.charges.length,
      doubleCharges: w.payments.doubleCharges(),
      phantomOrdersInNewStore: w.newStore.size('orders') - ordersBefore,
      compared: st.match + st.mismatch,
      mismatches: st.mismatch,
      skipped: st.skipped_write,
    });
  }

  // Overload: the new service slows to 500 ms; shadowing must not slow users.
  const ov = await migrated();
  const s = localStack(ov.world, ov.timers, { routes: { orders_get: { mode: 'shadow' } }, latencyMs: { legacy: 15, new: 500 }, shadow: { maxInFlight: 8 } });
  const lat = [];
  for (let i = 0; i < 200; i++) {
    ov.timers.setTimeout(async () => {
      const t0 = ov.timers.now();
      await s.facade.handle(get(`/orders/o-${String(i + 1).padStart(7, '0')}`));
      lat.push(ov.timers.now() - t0);
    }, i * 10);
  }
  await ov.timers.run();
  const os = s.shadower.statsOf('orders_get');

  return {
    rows: ids.length,
    naiveDiff: naive,
    withRules,
    aclFix: { damagedKeysFoundByChecksum: found.keys.length, foundWithTheSameBuggyAcl: sameAclCheck.keys.length, repaired },
    afterFix,
    lag: { changesNotYetApplied: changed.length, lagAware: { lag: lagAware.lag, mismatch: lagAware.mismatch }, lagBlind: { lag: lagBlind.lag, mismatch: lagBlind.mismatch }, afterCdcCaughtUp: { match: caughtUp.match, mismatch: caughtUp.mismatch } },
    sideEffects: effects,
    overload: { requests: 200, everyMs: 10, newServiceMs: 500, maxInFlight: 8, mirrored: os.mirrored, dropped: os.dropped, userP99Ms: r2(percentile(lat, 99)), userMaxMs: r2(Math.max(...lat)) },
  };
}

// ---------------------------------------------------------------------------
// 3. Data migration: backfill race, CDC replay, dual writes, checksums
// ---------------------------------------------------------------------------
async function backfillRace(guarded) {
  const timers = new VirtualScheduler(0);
  const world = buildWorld({ timers });
  const cdc = world.cdc;
  cdc.pollMs = 10;
  cdc.startAt(world.legacy.headLsn).start();
  const rand = mulberry32(21);
  // 300 status changes while the backfill runs (one every 2 ms).
  for (let i = 0; i < 300; i++) {
    timers.setTimeout(() => {
      const k = String(1 + Math.floor(rand() * 2000)).padStart(7, '0');
      const row = world.legacy.get('ORD_HDR', k).value;
      world.legacy.put('ORD_HDR', k, { ...row, ORD_STAT: row.ORD_STAT === 'S' ? 'X' : 'S' });
    }, i * 2);
  }
  const stats = await timers.settle(async () => {
    const r = await backfill({ source: world.legacy, target: world.newStore, table: 'ORD_HDR', timers, workers: 4, chunk: 100, readMs: 20, writeDelayMs: 30, guarded });
    await timers.sleep(700 - timers.now()); // the last update is at 598 ms
    cdc.stop();
    await cdc.drain();
    return r;
  });
  const v = verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' });
  return { guarded, durationMs: stats.durationMs, applied: stats.applied, skippedAsStale: stats.stale, cdcApplied: cdc.stats.applied, driftKeys: driftKeys({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }), checksumKeysDiffering: v.keys.length };
}

export async function migrationScenario() {
  const races = [await backfillRace(false), await backfillRace(true)];

  // CDC at-least-once: crash after 450 of 1,000 changes with a checkpoint every 100.
  const { world } = await migrated();
  const cdc = world.cdc;
  cdc.checkpointEvery = 100;
  cdc.batch = 50;
  const rand = mulberry32(4);
  for (let i = 0; i < 1000; i++) {
    const k = String(1 + Math.floor(rand() * 2000)).padStart(7, '0');
    const row = world.legacy.get('ORD_HDR', k).value;
    world.legacy.put('ORD_HDR', k, { ...row, ORD_STAT: ['O', 'S', 'X'][i % 3] });
  }
  const start = world.legacy.headLsn - 1000;
  for (let i = 0; i < 9; i++) await cdc.step(); // 450 changes read
  const readBeforeCrash = cdc.position - start;
  const checkpointAtCrash = world.newStore.checkpoint('cdc') - start;
  cdc.crash();
  await cdc.drain();
  const replay = {
    changes: 1000,
    readBeforeCrash,
    checkpointAtCrash,
    readAgainAfterRestart: readBeforeCrash - checkpointAtCrash,
    replayedAsDuplicates: cdc.stats.duplicate,
    applied: cdc.stats.applied,
    driftKeys: driftKeys({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }),
  };

  // Dual writes against CDC: 1,000 updates by 20 concurrent writers on 300 orders.
  const dual = {};
  for (const mode of ['dual-write', 'cdc']) {
    const t2 = new VirtualScheduler(0);
    const w2 = buildWorld({ timers: t2 });
    w2.cdc.startAt(w2.legacy.headLsn);
    await backfill({ source: w2.legacy, target: w2.newStore, table: 'ORD_HDR', timers: t2 });
    const r2nd = mulberry32(9);
    const dw = new DualWriter({ legacy: w2.legacy, target: w2.newStore, timers: t2, rand: r2nd, failRate: 0.02, gapMs: [0, 40] });
    if (mode === 'cdc') w2.cdc.start();
    const pick = mulberry32(10);
    await t2.settle(async () => {
      await Promise.all(Array.from({ length: 20 }, async (_, wkr) => {
        for (let i = 0; i < 50; i++) {
          await t2.sleep(pick() * 20);
          const k = String(1 + Math.floor(pick() * 300)).padStart(7, '0');
          const row = { ...w2.legacy.get('ORD_HDR', k).value, ORD_STAT: ['O', 'S', 'X', 'H'][(wkr + i) % 4] };
          if (mode === 'dual-write') await dw.write('ORD_HDR', k, row);
          else w2.legacy.put('ORD_HDR', k, row);
        }
      }));
      if (mode === 'cdc') {
        w2.cdc.stop();
        await w2.cdc.drain();
      }
    });
    const v = verifyChecksums({ source: w2.legacy, target: w2.newStore, table: 'ORD_HDR', ranges: 16 });
    const fixedKeys = repair({ source: w2.legacy, target: w2.newStore, table: 'ORD_HDR', keys: v.keys });
    const again = verifyChecksums({ source: w2.legacy, target: w2.newStore, table: 'ORD_HDR', ranges: 16 });
    dual[mode] = {
      updates: 1000,
      secondWritesLost: mode === 'dual-write' ? dw.stats.secondWritesLost : 0,
      keysDiffering: v.keys.length,
      checksum: { ranges: v.ranges, mismatchedRanges: v.mismatchedRanges.length, rowsHashed: v.rowsHashed, rowsComparedOneByOne: v.rowsCompared, rows: v.rows },
      repaired: fixedKeys,
      keysDifferingAfterRepair: again.keys.length,
    };
  }
  return { backfillRace: races, cdcReplay: replay, dualWriteVsCdc: dual };
}

// ---------------------------------------------------------------------------
// 4. The ACL and the cutover
// ---------------------------------------------------------------------------
async function cutoverRun(strategy, { withReverseSync = true } = {}) {
  const timers = new VirtualScheduler(0);
  const world = buildWorld({ timers });
  await migrate(world, timers);
  Object.assign(world.cdc, { pollMs: 50, applyMs: 0.5 });
  world.cdc.start();
  const s = localStack(world, timers, { routes: { orders_get: { mode: 'new' } }, latencyMs: { legacy: 15, new: 6 } });
  const writes = [];
  for (let i = 0; i < 300; i++) {
    timers.setTimeout(async () => {
      const t0 = timers.now();
      const body = { customerId: `c-${String(1 + (i % 300)).padStart(5, '0')}`, currency: 'USD', lines: [{ sku: `SKU-${i + 1}`, qty: 1, priceCents: 1000 + i }] };
      const r = await s.facade.handle(send('POST', '/orders', body, { 'x-user-id': `u${i}`, 'idempotency-key': `w-${i}` }));
      writes.push({ status: r.status, ms: timers.now() - t0, backend: r.headers['x-backend'], id: r.body?.id });
    }, i * 10);
  }
  let report;
  timers.setTimeout(async () => {
    report = await cutover({
      strategy, group: 'orders', facade: s.facade, rules: s.rules, legacy: world.legacy, newStore: world.newStore, cdc: world.cdc, timers, withReverseSync,
      ...(strategy === 'read-only' ? { verify: () => verifyChecksums({ source: world.legacy, target: world.newStore, table: 'ORD_HDR' }), verifyMs: 800 } : {}),
    });
  }, 1000);
  await timers.run(5000);
  // After the cutover: 50 orders created on the new side, then a rollback.
  const created = writes.filter((w) => w.backend === 'new' && w.status === 201).map((w) => w.id).slice(0, 50);
  await timers.run(6000);
  world.cdc.stop();
  report.reverse?.stop();
  s.rules.rollback('orders', 'after cutover');
  let foundOnLegacy = 0;
  for (const id of created) {
    const r = await timers.settle(() => s.facade.handle(get(`/orders/${id}`)));
    if (r.status === 200 && r.headers['x-backend'] === 'legacy') foundOnLegacy++;
  }
  const ok = writes.filter((w) => w.status === 201);
  return {
    strategy,
    windowMs: Math.round(report.windowMs),
    writes: writes.length,
    writesOk: ok.length,
    writesRejected503: writes.filter((w) => w.status === 503).length,
    writesToNewAfterCutover: ok.filter((w) => w.backend === 'new').length,
    writeP50Ms: r2(percentile(writes.map((w) => w.ms), 50)),
    writeMaxMs: r2(Math.max(...writes.map((w) => w.ms))),
    verifiedKeysDiffering: report.verifiedKeysDiffering ?? null,
    aborted: Boolean(report.aborted),
    rollbackAfterCutover: { ordersCreatedOnNew: created.length, foundOnLegacy, withReverseSync },
  };
}

export async function cutoverScenario() {
  const store = new ChangeLogStore({ name: 'legacy', timers: { now: () => 0 } });
  seedLegacy(store);
  const k = store.keys('ORD_HDR').find((x) => store.get('ORD_HDR', x).value.ORD_STAT === 'H');
  const row = store.get('ORD_HDR', k).value;
  const domain = orderToDomain(row);
  const aclExample = { legacy: row, domain, roundTripEqual: JSON.stringify(orderToLegacy(domain)) === JSON.stringify(row) };

  // A poison row: an order status the ACL does not know.
  const { world } = await migrated();
  const cdc = world.cdc;
  const bad = { ...world.legacy.get('ORD_HDR', '0000010').value, ORD_STAT: 'Q' };
  world.legacy.put('ORD_HDR', '0000010', bad);
  const good = { ...world.legacy.get('ORD_HDR', '0000011').value, ORD_STAT: 'X' };
  world.legacy.put('ORD_HDR', '0000011', good);
  await cdc.drain();
  const deadLetter = { deadLettered: cdc.stats.deadLettered, entry: cdc.deadLetters[0], nextChangeApplied: world.newStore.get('orders', 'o-0000011').value.status === 'cancelled' };

  return {
    acl: aclExample,
    deadLetter,
    strategies: [await cutoverRun('read-only'), await cutoverRun('zero-downtime'), await cutoverRun('zero-downtime', { withReverseSync: false })],
  };
}

// ---------------------------------------------------------------------------
// 5. Consistency: read-your-writes, and two writers across two systems
// ---------------------------------------------------------------------------
export async function consistencyScenario() {
  const { timers, world } = await migrated();
  Object.assign(world.cdc, { pollMs: 500 });
  world.cdc.start();
  const s = localStack(world, timers, { routes: { customers_get: { mode: 'new' } }, latencyMs: { legacy: 15, new: 6 } });
  const steps = [];
  const read = async (label, token) => {
    const h = { 'x-user-id': 'ana' };
    if (token) h['x-min-lsn'] = token;
    const r = await s.facade.handle(get('/customers/c-00042', h));
    steps.push({ step: label, atMs: Math.round(timers.now()), backend: r.headers['x-backend'], email: r.body.email });
  };
  let token;
  await timers.settle(async () => {
    await timers.sleep(10);
    const w = await s.facade.handle(send('PUT', '/customers/c-00042', { email: 'ana.new@initech.example' }, { 'x-user-id': 'ana' }));
    token = w.headers['x-min-lsn'];
    steps.push({ step: 'ana changes their email (served by legacy)', atMs: Math.round(timers.now()), backend: w.headers['x-backend'], email: w.body.email, token });
    await read('reads at once, no token (anomaly: stale read)');
    await read('reads at once, sends X-Min-Lsn (read-your-writes)', token);
    await timers.sleep(600);
    await read('reads after CDC applied it, sends the token', token);
    world.cdc.stop();
  });

  // Two users of one customer write the email at the same moment, routed to
  // different systems, with CDC forward and reverse sync both running.
  const twoWriters = [];
  for (const routing of ['per-user (they land on different systems)', 'per-tenant (both on the same system)']) {
    const { timers: t, world: w } = await migrated();
    Object.assign(w.cdc, { pollMs: 20 });
    w.cdc.start();
    const rev = reverseSync({ group: 'customers', newStore: w.newStore, legacy: w.legacy, timers: t, pollMs: 20 }).start();
    const st = localStack(w, t, { routes: { customers_update: routing.startsWith('per-user') ? { mode: 'canary', percent: 50 } : { mode: 'canary', percent: 50, tenants: { initech: 'legacy' } } } });
    // Two users, one in the canary and one not.
    const salt = st.rules.current.salts.customers;
    const a = Array.from({ length: 100 }, (_, i) => `admin${i}`).find((u) => bucketOf(u, salt) < 5000);
    const b = Array.from({ length: 100 }, (_, i) => `admin${i}`).find((u) => bucketOf(u, salt) >= 5000);
    const results = await t.settle(async () => {
      const r = await Promise.all([
        st.facade.handle(send('PUT', '/customers/c-00042', { email: 'billing@initech.example' }, { 'x-user-id': a, 'x-tenant-id': 'initech' })),
        (async () => {
          await t.sleep(1);
          return st.facade.handle(send('PUT', '/customers/c-00042', { email: 'finance@initech.example' }, { 'x-user-id': b, 'x-tenant-id': 'initech' }));
        })(),
      ]);
      await t.sleep(200);
      w.cdc.stop();
      rev.stop();
      return r;
    });
    const onLegacy = w.legacy.get('CUST_MST', '00042').value.EMAIL_ADDR;
    const onNew = w.newStore.get('customers', 'c-00042').value.email;
    twoWriters.push({ routing, servedBy: results.map((r) => r.headers['x-backend']), legacyHas: onLegacy, newHas: onNew, diverged: onLegacy !== onNew });
  }
  return { readYourWrites: steps, twoWriters };
}

// ---------------------------------------------------------------------------
// 6. Scaling the pipeline
// ---------------------------------------------------------------------------
export async function scalingScenario() {
  const stream = changeStream();
  const partitions = [];
  for (const [p, keyBy] of [[1, 'order'], [4, 'order'], [16, 'order'], [4, 'customer'], [16, 'customer']]) partitions.push(await runPartitionedCdc({ stream, partitions: p, keyBy }));
  // Slower applies (2.5 ms), so the 4 old partitions have a backlog when the
  // count changes: with none there is nothing to overtake.
  const slowMs = 2.5;
  const repartition = [];
  for (const [barrier, guarded] of [[false, false], [false, true], [true, false]]) {
    const r = await runPartitionedCdc({ stream, partitions: 4, applyMs: slowMs, repartition: { atMs: 5000, partitions: 8, barrier }, guarded });
    repartition.push({ applyMs: slowMs, barrier, guarded, reordered: r.reordered, wrongFinal: r.wrongFinal, barrierPauseMs: r.barrierMs, maxLagMs: r.maxLagMs });
  }
  // Backfill workers against a paced legacy database: 20,000 orders.
  const workers = [];
  for (const n of [1, 4, 16]) {
    const timers = new VirtualScheduler(0);
    const legacy = new ChangeLogStore({ name: 'legacy', timers });
    seedLegacy(legacy, { customers: 2000, orders: 20_000, seed: 11 });
    const target = new ChangeLogStore({ name: 'new', timers });
    const r = await timers.settle(() => backfill({ source: legacy, target, table: 'ORD_HDR', timers, workers: n, chunk: 100, readMs: 50, rowsPerSec: 5000 }));
    workers.push({ workers: n, rows: r.rows, seconds: r2(r.durationMs / 1000), rowsPerSec: Math.round(r.rows / (r.durationMs / 1000)) });
  }
  return {
    stream: { events: stream.length, ratePerSec: 2000, hotCustomerShare: 0.3, applyMs: 1.5 },
    cdcPartitions: partitions,
    repartition,
    backfillWorkers: { perWorkerRowsPerSec: 2000, legacyPaceRowsPerSec: 5000, runs: workers },
  };
}

export async function capacityScenario() {
  return capacityReport();
}

/** Every golden file's content, by name. */
export async function all() {
  return {
    routing: await routingScenario(),
    shadow: await shadowScenario(),
    migration: await migrationScenario(),
    cutover: await cutoverScenario(),
    consistency: await consistencyScenario(),
    scaling: await scalingScenario(),
    capacity: await capacityScenario(),
    load_test: await runAll(),
  };
}


