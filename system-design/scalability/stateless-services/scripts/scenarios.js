/**
 * The worked examples of the README. Each returns plain JSON, written to
 * tests/regression/golden/<name>.json by `make golden` and checked by
 * tests/regression/golden.test.js. Everything runs on a virtual clock with
 * fixed seeds.
 *
 *   steps          the stateful shop made stateless one piece at a time,
 *                  with a probe for every bug (logged out, cart items
 *                  vanishing, rate limit x N, upload 404, cron x N,
 *                  missed notifications, stale cache, config drift,
 *                  restart), plus a zombie leader with and without fencing
 *   sessions       store sessions against signed tokens: hop latency,
 *                  token size, key rotation, revocation and the deny list
 *   consistency    read-your-writes on a lagging replica, and what a
 *                  failover loses
 *   store_scaling  sharding by session id, rebalancing, hot keys
 *   shutdown       one instance leaving a fleet: hard kill, close first,
 *                  graceful drain, and a pre-stop delay that is too short
 *   capacity       the plan at 1x, 10x, 100x
 *
 * Author: Animesh Kumar Dubey
 */

import { createShared, idsFrom, ReminderSink, ShopInstance, STATEFUL, STATELESS, STATELESS_TOKENS, writeConfig } from '../src/app.js';
import { capacityPlan } from '../src/capacity.js';
import { mulberry32, SimClock } from '../src/clock.js';
import { Cluster } from '../src/cluster.js';
import { HashRing, ModuloRouter, movedKeys } from '../src/hash.js';
import { percentile } from '../src/metrics.js';
import { WORKLOAD } from '../src/simulation.js';
import { KVStore, latencyModel, newCtx, ObjectStore } from '../src/store.js';
import { Keyring, signToken, tokenSize, verifyToken } from '../src/tokens.js';

const T0 = 1_765_000_000_000;
const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;

/**
 * A small world: clock, store, shared pieces and a round-robin fleet with
 * no health-check loop (the examples call it directly).
 */
export function world(options, { instances = 4, seed = 7, replicaLagMs = 0, pubsubDelayMs = 0, latency = null, fencing = true, cluster = {}, store = {}, shared = {} } = {}) {
  const clock = new SimClock(T0);
  const kv = new KVStore({ clock, replicaLagMs, pubsubDelayMs, latency, ...store });
  writeConfig(kv, {});
  const sh = createShared({ clock, store: kv, objects: new ObjectStore(), keyring: new Keyring({ seed: 'examples' }), newId: idsFrom(mulberry32(seed)), sink: new ReminderSink({ fencing }), ...shared });
  const c = new Cluster({ clock, shared: sh, options, hcIntervalMs: 0, bootMs: 0, ...cluster });
  c.start(instances);
  let ip = 0;
  const call = (req) => c.call({ ip: `10.0.0.${++ip}`, ...req });
  return { clock, store: kv, shared: sh, cluster: c, call };
}

/** A client: logs in again and retries once on a 401, like a browser after a redirect to /login. */
function client(w, user) {
  let session = w.call({ method: 'POST', path: '/login', body: { user } }).session;
  let relogins = 0;
  const send = (req) => {
    let out = w.call({ ...req, session });
    if (out.status === 401) {
      relogins++;
      session = w.call({ method: 'POST', path: '/login', body: { user } }).session;
      out = w.call({ ...req, session });
    }
    return out;
  };
  return { send, get relogins() { return relogins; }, get session() { return session; } };
}

// ---------------------------------------------------------------------------
// 1. steps
// ---------------------------------------------------------------------------
export const STEPS = Object.freeze([
  ['0. everything in the process (stateful)', {}],
  ['1. sessions in the session store', { sessions: 'store' }],
  ['2. + cart in the store', { cart: 'store', cartReads: 'primary' }],
  ['3. + shared rate limiter', { rateLimit: 'shared' }],
  ['4. + uploads in object storage', { uploads: 'object' }],
  ['5. + leader-elected cron (lease)', { jobs: 'leader' }],
  ['6. + pub/sub fan-out', { fanout: 'pubsub' }],
  ['7. + cache invalidation by pub/sub', { cache: 'invalidate' }],
  ['8. + external config', { config: 'external' }],
]);

/** Every probe against one set of options (4 instances, round robin). */
export function probe(options) {
  const out = {};
  {
    const w = world(options);
    const s = w.call({ method: 'POST', path: '/login', body: { user: 'ann' } }).session;
    let n401 = 0;
    for (let i = 0; i < 8; i++) if (w.call({ method: 'GET', path: '/whoami', session: s }).status === 401) n401++;
    out.loggedOutOf8 = n401;
  }
  {
    const w = world(options);
    const c = client(w, 'bob');
    for (let i = 0; i < 8; i++) c.send({ method: 'POST', path: '/cart/items', body: { sku: `sku-${i}` } });
    const ck = c.send({ method: 'POST', path: '/checkout' });
    out.checkoutItemsOf8 = ck.status === 200 ? ck.body.ordered.length : 0;
    out.relogins = c.relogins;
  }
  {
    const w = world(options);
    let ok = 0;
    for (let i = 0; i < 100; i++) if (w.cluster.call({ method: 'GET', path: '/products/sku-1', ip: '203.0.113.9' }).status === 200) ok++;
    out.botAllowedOf100 = ok; // limit 20 per 10 s
  }
  {
    const w = world(options);
    const c = client(w, 'cat');
    const up = c.send({ method: 'POST', path: '/uploads', body: { name: 'avatar.png', content: 'iVBORw0KGgo' } });
    let failed = 0;
    for (let i = 0; i < 4; i++) if (c.send({ method: 'GET', path: `/uploads/${up.body.id}` }).status !== 200) failed++;
    out.uploadReadsFailedOf4 = failed; // 404 once logins work, 401 before
  }
  {
    const w = world(options);
    for (let t = 1; t <= 10; t++) {
      w.clock.run(w.clock.now() + 60_000);
      w.cluster.cronTick(t);
    }
    out.cronRunsFor10Ticks = w.shared.sink.total;
  }
  {
    const w = world(options);
    const c = client(w, 'dan');
    const conns = w.cluster.alive().map((m) => m.inst.connect('dan')); // phone, laptop, tablet, watch
    for (let i = 0; i < 4; i++) c.send({ method: 'POST', path: '/cart/items', body: { sku: `sku-${i}` } });
    out.notificationsOf16 = conns.reduce((t, x) => t + x.received.length, 0);
  }
  {
    const w = world(options);
    for (let i = 0; i < 4; i++) w.call({ method: 'GET', path: '/products/sku-9' });
    w.call({ method: 'PUT', path: '/products/sku-9', body: { price: 4999 }, admin: true });
    let stale = 0;
    for (let i = 0; i < 4; i++) if (w.call({ method: 'GET', path: '/products/sku-9' }).body.price !== 4999) stale++;
    out.stalePriceOf4 = stale;
  }
  {
    const w = world(options);
    writeConfig(w.store, { version: 2, rateLimit: 10 });
    w.clock.run(w.clock.now() + 10_000);
    for (let i = 0; i < 4; i++) w.call({ method: 'GET', path: '/products/sku-1' });
    out.instancesOnOldConfigOf4 = w.cluster.alive().filter((m) => m.inst.cfg.version !== 2).length;
  }
  {
    const w = world(options, { cluster: { hcIntervalMs: 100, hcOffsetMs: 50, unhealthyThreshold: 1, bootMs: 1000, preStopMs: 300 } });
    // Log in and add two items through one instance (a sticky client), so
    // the stateful version has something to lose, then redeploy them all.
    const first = w.cluster.alive()[0].inst;
    const live = first.handle({ method: 'POST', path: '/login', body: { user: 'eve' }, ip: 'y' }).session;
    for (const sku of ['sku-c', 'sku-d']) first.handle({ method: 'POST', path: '/cart/items', body: { sku }, session: live, ip: 'y' });
    w.cluster.rollingDeploy({});
    w.clock.run(w.clock.now() + 60_000);
    w.cluster.close();
    const after = w.call({ method: 'GET', path: '/cart', session: live });
    out.sessionSurvivesDeploy = after.status === 200;
    out.cartItemsAfterDeployOf2 = after.status === 200 ? after.body.items.length : 0;
  }
  return out;
}

/** A leader that pauses longer than its lease (a GC pause, a frozen VM). */
export function zombieLeader(fencing) {
  const w = world({ ...STATELESS, jobs: 'leader' }, { instances: 2, fencing });
  const [a, b] = w.cluster.alive().map((m) => m.inst);
  a.cronRun(1, a.cronCheck(1)); // a: leader, token 1
  const stale = a.cronCheck(2); // a decides to run tick 2 ... then freezes
  w.clock.run(w.clock.now() + w.shared.leaseMs + 30_000); // the lease expires
  const fresh = b.cronCheck(2); // b takes over: token 2
  b.cronRun(2, fresh);
  a.cronRun(2, stale); // a wakes up and runs what it decided before the pause
  return { fencing, tokens: { a: stale.token, b: fresh.token }, runsOfTick2: (w.shared.sink.runs.get(2) ?? []).length, rejected: w.shared.sink.rejected };
}

export function steps() {
  let o = { ...STATEFUL };
  const rows = STEPS.map(([step, change]) => {
    o = { ...o, ...change };
    return { step, ...probe(o) };
  });
  return {
    setup: '4 instances behind a round-robin balancer; rate limit 20 per 10 s per IP; each step keeps the changes before it',
    rows,
    tokens: { step: '8b. sessions as signed tokens instead', ...probe(STATELESS_TOKENS) },
    leader: { withoutFencing: zombieLeader(false), withFencing: zombieLeader(true) },
    onceMode: (() => {
      const w = world({ ...STATELESS, jobs: 'once' });
      for (let t = 1; t <= 10; t++) w.cluster.cronTick(t);
      return { cronRunsFor10Ticks: w.shared.sink.total };
    })(),
  };
}

// ---------------------------------------------------------------------------
// 2. sessions
// ---------------------------------------------------------------------------
const AUTH_ROWS = [
  ['in-process memory (sticky)', { sessions: 'memory' }],
  ['session store', { sessions: 'store' }],
  ['signed token, no deny list', { sessions: 'token', denyList: 'none' }],
  ['signed token + deny list in the store', { sessions: 'token', denyList: 'store' }],
  ['signed token + deny list pushed by pub/sub', { sessions: 'token', denyList: 'pushed' }],
];

function hopLatency(options, path, n = 20_000) {
  const clock = new SimClock(T0);
  const store = new KVStore({ clock, latency: latencyModel(WORKLOAD.storeLatency, mulberry32(11)), trackKeys: false });
  writeConfig(store, {});
  const shared = createShared({ clock, store, objects: new ObjectStore(), keyring: new Keyring({ seed: 'hops' }), newId: idsFrom(mulberry32(12)) });
  const inst = new ShopInstance('i-1', shared, { ...STATELESS, rateLimit: 'local', config: 'baked', cartReads: 'primary', ...options }).start();
  const session = inst.handle({ method: 'POST', path: '/login', body: { user: 'ann' }, ip: 'a' }).session;
  inst.handle({ method: 'POST', path: '/cart/items', body: { sku: 'sku-1' }, session, ip: 'a' });
  const ms = [];
  let hops = 0;
  for (let i = 0; i < n; i++) {
    clock.run(clock.now() + 1);
    const out = inst.handle({ method: 'GET', path, session, ip: `c${i}` });
    if (out.status !== 200) throw new Error(`${path}: ${out.status}`);
    ms.push(out.ctx.storeMs);
    hops += out.ctx.hops;
  }
  return { hops: r2(hops / n), p50Ms: r2(percentile(ms, 50)), p95Ms: r2(percentile(ms, 95)), p99Ms: r2(percentile(ms, 99)) };
}

export function rotation(retireAfterMin) {
  const ring = new Keyring({ seed: 'rotation' });
  const lifetimeSec = 900;
  const tokens = [];
  let rejectedEarly = 0;
  let retired = false;
  for (let t = 0; t <= 40 * 60; t += 10) {
    if (t === 10 * 60) ring.rotate('k2');
    if (!retired && t === (10 + retireAfterMin) * 60) {
      ring.retire('k1');
      retired = true;
      // Every token k1 signed that has not expired yet now fails.
      for (const tok of tokens) {
        const v = verifyToken(tok.token, ring, (T0 / 1000 + t) * 1000);
        if (!v.ok && v.reason === 'retired-kid' && tok.exp > T0 / 1000 + t) rejectedEarly++;
      }
    }
    const iat = T0 / 1000 + t;
    tokens.push({ token: signToken({ sub: `u${t}`, jti: `j${t}`, iat, exp: iat + lifetimeSec }, ring), exp: iat + lifetimeSec });
  }
  return { rotateAtMin: 10, retireAtMin: 10 + retireAfterMin, tokensIssued: tokens.length, loggedOutEarly: rejectedEarly };
}

export function revocation(denyList) {
  const w = world({ ...STATELESS_TOKENS, denyList }, { store: { pubsubDelayMs: 50 } });
  const login = w.call({ method: 'POST', path: '/login', body: { user: 'fay' } });
  const token = login.session;
  w.call({ method: 'POST', path: '/logout', session: token });
  let within50ms = 0;
  for (let i = 0; i < 4; i++) if (w.call({ method: 'GET', path: '/whoami', session: token }).status === 200) within50ms++;
  let later = 0;
  let replays = 0;
  for (let t = 30_000; t <= 16 * 60_000; t += 30_000) {
    w.clock.run(T0 + t);
    replays++;
    if (w.call({ method: 'GET', path: '/whoami', session: token }).status === 200) later++;
  }
  return { denyList, acceptedRightAfterLogoutOf4: within50ms, acceptedLaterOf: replays, acceptedLater: later };
}

export function sessions() {
  const k = new Keyring({ seed: 'size' });
  const sizes = [0, 10, 40].map((cartItems) => ({ cartItems, ...tokenSize(k, { cartItems }) }));
  return {
    hops: {
      whoami: AUTH_ROWS.map(([how, o]) => ({ how, ...hopLatency(o, '/whoami') })),
      cart: AUTH_ROWS.slice(0, 3).map(([how, o]) => ({ how, ...hopLatency({ ...o, cart: o.sessions === 'memory' ? 'memory' : 'store' }, '/cart') })),
    },
    size: { rows: sizes, cookieLimitBytes: 4096, overheadMBpsAt10kRps: r2((sizes[0].overhead * 10_000) / 1e6) },
    rotation: { lifetimeMin: 15, retireTooEarly: rotation(5), retireAfterOneLifetime: rotation(15) },
    revocation: ['none', 'store', 'pushed'].map(revocation),
  };
}

// ---------------------------------------------------------------------------
// 3. consistency
// ---------------------------------------------------------------------------
export function rywRun(lagMs, cartReads, users = 1000) {
  const lag = lagMs === 'model' ? latencyModel(WORKLOAD.replicaLag, mulberry32(21)) : lagMs;
  const w = world({ ...STATELESS, cartReads }, { replicaLagMs: lag });
  let stale = 0;
  let fallbacks = 0;
  let replica = 0;
  for (let u = 0; u < users; u++) {
    const s = w.call({ method: 'POST', path: '/login', body: { user: `u${u}` } }).session;
    w.clock.run(w.clock.now() + 1);
    const add = w.call({ method: 'POST', path: '/cart/items', body: { sku: 'sku-1' }, session: s });
    w.clock.run(w.clock.now() + 2); // the page refreshes its cart badge 2 ms later, on another instance
    const view = w.call({ method: 'GET', path: '/cart', session: s, cartVersion: add.cartVersion });
    if (!view.body.items.includes('sku-1')) stale++;
    fallbacks += view.ctx.staleFallbacks;
    replica += view.ctx.replicaReads;
    w.clock.run(w.clock.now() + 2);
  }
  return { lagMs, cartReads, stalePct: r1((100 * stale) / users), primaryPct: cartReads === 'primary' ? 100 : r1((100 * fallbacks) / (fallbacks + replica)) };
}

export function consistency() {
  const rows = [];
  for (const lag of [0, 1, 5, 20, 100, 'model']) for (const mode of ['replica', 'replica-ryw', 'primary']) rows.push(rywRun(lag, mode));
  // What an asynchronous replica loses when the primary dies.
  const w = world(STATELESS, { replicaLagMs: 100 });
  const sessions = [];
  for (let u = 0; u < 200; u++) sessions.push(w.call({ method: 'POST', path: '/login', body: { user: `v${u}` } }).session);
  w.clock.run(w.clock.now() + 1000);
  for (let i = 0; i < 1000; i++) {
    w.call({ method: 'POST', path: '/cart/items', body: { sku: `sku-${i}` }, session: sessions[i % 200] });
    w.clock.run(w.clock.now() + 1);
  }
  const lostWrites = w.store.crash(null);
  for (const id of w.store.shards.keys()) w.store.failover(id);
  let items = 0;
  for (const s of sessions) {
    const c = w.call({ method: 'GET', path: '/cart', session: s });
    items += c.status === 200 ? c.body.items.length : 0;
  }
  return {
    setup: 'login, add an item, refresh the cart 2 ms later through the round-robin balancer (another instance); 1,000 users per row',
    rows,
    // Each add writes twice: the cart and the shopper's rate-limit window.
    failover: { replicaLagMs: 100, cartAddsPerSec: 1000, storeWritesPerSec: 2000, lostWrites, itemsAcked: 1000, itemsAfterFailover: items, itemsLost: 1000 - items },
  };
}

// ---------------------------------------------------------------------------
// 4. store_scaling
// ---------------------------------------------------------------------------
export function rebalance(router, copy) {
  const w = world(STATELESS, { store: { router } });
  const ids = idsFrom(mulberry32(99));
  const keys = [];
  const db = w.store.view(newCtx());
  for (let i = 0; i < 100_000; i++) {
    const k = `sess:${ids()}`;
    keys.push(k);
    db.set(k, { user: `u${i}` }, { ttlMs: 900_000 });
  }
  const before = Object.values(w.store.keysPerShard());
  const moved = w.store.addShard('s4', { copy });
  let found = 0;
  for (const k of keys) if (db.get(k)) found++;
  const after = Object.values(w.store.keysPerShard());
  const mm = (xs) => r2(Math.max(...xs) / (xs.reduce((a, b) => a + b, 0) / xs.length));
  return { router, copy, keys: keys.length, movedPct: moved.movedPct, sessionsFoundPct: r1((100 * found) / keys.length), maxOverMeanBefore: mm(before), maxOverMeanAfter: mm(after) };
}

export function hotKeys(config) {
  const w = world({ ...STATELESS, config }, { instances: 8 });
  const sessionsByUser = [];
  for (let u = 0; u < 2000; u++) sessionsByUser.push(w.call({ method: 'POST', path: '/login', body: { user: `h${u}` } }).session);
  w.store.keyOps.clear();
  w.store.stats.ops = 0;
  for (const s of w.store.shards.values()) s.ops = 0;
  const rand = mulberry32(5);
  for (let i = 0; i < 40_000; i++) {
    w.clock.run(w.clock.now() + 0.25); // 4,000 requests/s for 10 s
    const x = rand();
    const u = Math.floor(rand() * 2000);
    if (x < 0.1) w.cluster.call({ method: 'GET', path: '/products/sku-1', ip: '203.0.113.9' });
    else if (x < 0.55) w.cluster.call({ method: 'GET', path: `/products/sku-${u % 500}`, ip: `10.1.${u >> 8}.${u & 255}` });
    else if (x < 0.8) w.cluster.call({ method: 'POST', path: '/cart/items', body: { sku: `sku-${i % 97}` }, session: sessionsByUser[u], ip: `10.1.${u >> 8}.${u & 255}` });
    else w.cluster.call({ method: 'GET', path: '/cart', session: sessionsByUser[u], ip: `10.1.${u >> 8}.${u & 255}` });
  }
  const ops = Object.values(w.store.opsPerShard());
  const mean = ops.reduce((a, b) => a + b, 0) / ops.length;
  return {
    config, opsPerSec: Math.round(w.store.stats.ops / 10), top: w.store.hotKeys(3).map((h) => ({ key: h.key, opsPerSec: Math.round(h.ops / 10), sharePct: h.sharePct, shard: h.shard })),
    busiestShardOverMean: r2(Math.max(...ops) / mean),
  };
}

export function storeScaling() {
  const keys = Array.from({ length: 100_000 }, (_, i) => `sess:${i.toString(36)}`);
  const four = ['s0', 's1', 's2', 's3'];
  return {
    addOneShard: {
      ring: movedKeys(() => new HashRing(four), (r) => r.add('s4'), keys),
      modulo: movedKeys(() => new ModuloRouter(four), (r) => r.add('s4'), keys),
    },
    rebalance: [rebalance('ring', false), rebalance('modulo', false), rebalance('ring', true)],
    hotKeys: [hotKeys('external-nocache'), hotKeys('external')],
  };
}

// ---------------------------------------------------------------------------
// 5. shutdown
// ---------------------------------------------------------------------------
export function shutdownRun(mode, preStopMs) {
  const cpuRand = mulberry32(4);
  const w = world(STATELESS, { cluster: { hcIntervalMs: 2000, hcOffsetMs: 1300, unhealthyThreshold: 2, preStopMs, drainTimeoutMs: 30_000, cpu: () => 1.5 - Math.log(1 - cpuRand()) } });
  // Uploads are slow (object storage: 40 ms + exp(40 ms)), so some are always in flight.
  w.shared.objects.latency = latencyModel({ baseMs: 40, meanExtraMs: 40, tailP: 0.01, tailMinMs: 100, tailMaxMs: 400 }, mulberry32(3));
  const db = w.store.view(newCtx());
  for (let u = 0; u < 100; u++) db.set(`sess:s${u}`, { user: `u${u}` }, { ttlMs: 3_600_000 });
  const rand = mulberry32(17);
  const st = { sent: 0, ok: 0, refused: 0, cut: 0 };
  const target = 'i-2';
  let left = null;
  let stopAt = null;
  const t0 = w.clock.now();
  const send = () => {
    const i = st.sent++;
    const req = rand() < 0.2
      ? { method: 'POST', path: '/uploads', body: { name: 'a.txt', content: 'x' }, session: `s${i % 100}`, ip: `10.2.0.${i % 250}` }
      : { method: 'GET', path: `/products/sku-${i % 300}`, ip: `10.2.0.${i % 250}` };
    w.cluster.submit(req, (out) => {
      if (out.status < 400) st.ok++;
      else if (out.lbError === 'refused') st.refused++;
      else if (out.lbError === 'cut') st.cut++;
    });
    if (w.clock.now() - t0 < 30_000) w.clock.after(2.5, send); // 400 requests/s
  };
  const probe = () => {
    if (left === null && stopAt !== null && !w.cluster.rotation.includes(target)) left = w.clock.now();
    if (w.clock.now() - t0 < 30_000) w.clock.after(10, probe);
  };
  w.clock.after(0, send);
  w.clock.after(0, probe);
  w.clock.after(10_000, () => {
    stopAt = w.clock.now();
    w.cluster.remove(target, mode);
  });
  w.clock.run(t0 + 60_000);
  w.cluster.close();
  const ev = Object.fromEntries(w.cluster.events.filter((e) => e.id === target).map((e) => [e.event.startsWith('stop-') ? 'sigterm' : e.event, r2((e.at - stopAt) / 1000)]));
  const stopped = w.cluster.events.find((e) => e.id === target && e.event === 'stopped');
  return {
    mode, preStopMs, requests: st.sent, ok: st.ok, refused: st.refused, cut: st.cut,
    leftRotationAfterSec: left === null ? null : r2((left - stopAt) / 1000), exitedAfterSec: ev.stopped ?? null, inFlightAtExit: stopped?.inflight ?? null,
  };
}

export function shutdown() {
  return {
    setup: '4 instances, 400 requests/s (20% uploads to object storage, 40 ms + exp(40 ms)), health check every 2 s, out after 2 failures; SIGTERM to one instance at 10 s',
    rows: [shutdownRun('hard', 0), shutdownRun('close-first', 0), shutdownRun('graceful', 1000), shutdownRun('graceful', 5000)],
  };
}

// ---------------------------------------------------------------------------
export const SCENARIOS = {
  steps,
  sessions,
  consistency,
  store_scaling: storeScaling,
  shutdown,
  capacity: () => capacityPlan(),
};
