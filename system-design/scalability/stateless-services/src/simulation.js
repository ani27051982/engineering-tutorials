/**
 * The deterministic load test: the real shop instances, the real store,
 * tokens, balancer and shutdown code, driven on a virtual clock by a
 * modelled workload. Same seed, same numbers, every run.
 *
 * Workload (WORKLOAD below): shoppers arrive as a Poisson process whose
 * rate steps 15 -> 60 -> 24 per second. Each one logs in, browses, adds
 * three items (each add is followed 2 ms later by a cart refresh, the way
 * a page updates its cart badge), and checks out (the payment call takes
 * 80 ms); between steps they think for exp(4 s). One scraper bot sends 20
 * product requests a second from one IP, against a limit of 2 a second.
 * The fleet is scaled 2 -> 8 -> 3 instances during the traffic (5 s
 * before the peak, and as it ends).
 *
 * What the client checks: a 401 on a session that worked (logged out),
 * items it added (and got a 200 for) missing from a cart refresh (stale
 * view) or from the checkout (lost items), 5xx and refused connections
 * (errors), latency, and how many of the bot's requests got through. A
 * checkout that got no answer (refused, cut, 503) is settled after the run:
 * items that are neither in an order nor in the cart any more are lost too.
 *
 * `runAll()` runs the scaling configs and the rolling-deploy configs and
 * returns the numbers written to tests/regression/golden/load_test.json.
 * @module simulation
 *
 * Author: Animesh Kumar Dubey
 */

import { cartItems, createShared, idsFrom, ReminderSink, STATEFUL, STATELESS, STATELESS_TOKENS, writeConfig } from './app.js';
import { mulberry32, SimClock } from './clock.js';
import { Cluster } from './cluster.js';
import { percentile } from './metrics.js';
import { KVStore, latencyModel, newCtx, ObjectStore } from './store.js';
import { Keyring } from './tokens.js';

export const WORKLOAD = Object.freeze({
  seed: 42,
  startMs: 1_765_000_000_000,
  durationSec: 300,
  phases: [{ fromSec: 0, usersPerSec: 15 }, { fromSec: 60, usersPerSec: 60 }, { fromSec: 180, usersPerSec: 24 }],
  scale: [{ atSec: 0, instances: 2 }, { atSec: 55, instances: 8 }, { atSec: 180, instances: 3 }],
  steps: ['login', 'browse', 'add', 'view', 'browse', 'add', 'view', 'add', 'view', 'checkout'],
  thinkMeanMs: 4000,
  refreshGapMs: 2,
  bot: { perSec: 20 },
  rateLimit: { limit: 20, windowMs: 10_000 },
  cpu: { baseMs: 1.5, meanExtraMs: 1 },
  storeLatency: { baseMs: 0.25, meanExtraMs: 0.15, tailP: 0.01, tailMinMs: 2, tailMaxMs: 12 },
  objectLatency: { baseMs: 15, meanExtraMs: 10, tailP: 0.01, tailMinMs: 50, tailMaxMs: 200 },
  replicaLag: { baseMs: 0.5, meanExtraMs: 1, tailP: 0.01, tailMinMs: 20, tailMaxMs: 100 },
  paymentMs: 80,
  lb: { hcIntervalMs: 2000, hcOffsetMs: 1300, unhealthyThreshold: 2, preStopMs: 5000, drainTimeoutMs: 30_000, bootMs: 5000 },
  shards: 4,
});

/** The configurations of the scaling table. */
export const CONFIGS = Object.freeze([
  { name: 'stateful, round robin', options: STATEFUL },
  { name: 'stateful, sticky sessions', options: STATEFUL, balancer: 'sticky' },
  { name: 'stateless, session store', options: STATELESS },
  { name: 'stateless, session store, hard kill', options: STATELESS, shutdown: 'hard' },
  { name: 'stateless, replica reads, no read-your-writes', options: { ...STATELESS, cartReads: 'replica' } },
  { name: 'stateless, signed tokens', options: STATELESS_TOKENS },
]);

/** The configurations of the rolling-deploy table (8 instances, steady traffic). */
export const DEPLOY_CONFIGS = Object.freeze([
  { name: 'stateless, hard kill', options: STATELESS, shutdown: 'hard' },
  { name: 'stateless, close listener first', options: STATELESS, shutdown: 'close-first' },
  { name: 'stateless, graceful drain', options: STATELESS, shutdown: 'graceful' },
  { name: 'stateful (sticky), graceful drain', options: STATEFUL, balancer: 'sticky', shutdown: 'graceful' },
]);

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;

/**
 * Builds a fresh world (clock, store, fleet) for one run.
 * @param {object} cfg one of CONFIGS
 * @param {typeof WORKLOAD} w
 */
export function buildWorld(cfg, w = WORKLOAD) {
  const clock = new SimClock(w.startMs);
  const rand = mulberry32(w.seed);
  const store = new KVStore({ clock, shards: w.shards, replicaLagMs: latencyModel(w.replicaLag, mulberry32(w.seed + 5)), latency: latencyModel(w.storeLatency, mulberry32(w.seed + 1)), trackKeys: true });
  writeConfig(store, { rateLimit: w.rateLimit.limit, windowMs: w.rateLimit.windowMs });
  const orders = new Map(); // user -> ordered items (a shopper checks out once)
  const shared = createShared({
    onOrder: ({ user, items }) => orders.set(user, items),
    clock, store, objects: new ObjectStore({ latency: latencyModel(w.objectLatency, mulberry32(w.seed + 2)) }),
    keyring: new Keyring({ seed: 'sim' }), newId: idsFrom(mulberry32(w.seed + 3)), sink: new ReminderSink(), paymentMs: w.paymentMs,
  });
  const cpuRand = mulberry32(w.seed + 4);
  const cluster = new Cluster({
    clock, shared, options: cfg.options, balancer: cfg.balancer ?? 'round-robin', shutdown: cfg.shutdown ?? 'graceful',
    ...w.lb, cpu: () => w.cpu.baseMs - w.cpu.meanExtraMs * Math.log(1 - cpuRand()),
  });
  return { clock, rand, store, shared, cluster, orders };
}

/**
 * Drives shoppers and the bot through a world.
 * @param {ReturnType<typeof buildWorld>} world
 * @param {object} o
 * @param {(sec: number) => number} o.rateAt users per second at a time
 * @param {number} o.durationSec arrivals stop here
 * @param {typeof WORKLOAD} o.w
 * @param {[number, number]} [o.balanceWindowSec] where to measure the spread of load
 */
function drive(world, { rateAt, durationSec, w, balanceWindowSec = [65, 125], window = null }) {
  const { clock, rand, cluster } = world;
  const t0 = w.startMs;
  const sec = () => (clock.now() - t0) / 1000;
  const st = {
    users: 0, requests: 0, errors: 0, refused: 0, cut: 0, loggedOut: 0, failedSteps: 0, views: 0, staleViews: 0,
    checkouts: 0, brokenCheckouts: 0, itemsAdded: 0, itemsLost: 0, hops: 0, primaryReads: 0, replicaReads: 0, fallbacks: 0,
    lat: [], perInstance: new Map(), botAllowed: [], botSent: 0, finished: 0, inWindow: {},
    unanswered: [],
  };
  const exp = (mean) => -mean * Math.log(1 - rand());

  const send = (user, req, cb) => {
    const sent = clock.now();
    const sentSec = (sent - t0) / 1000;
    cluster.submit({ ...req, ip: user.ip, session: user.session, cartVersion: user.cartVersion, lb: user.lb }, (out) => {
      st.requests++;
      const ms = clock.now() - sent;
      if (out.lb) user.lb = out.lb;
      if (out.ctx) {
        st.hops += out.ctx.hops;
        st.primaryReads += out.ctx.primaryReads;
        st.replicaReads += out.ctx.replicaReads;
        st.fallbacks += out.ctx.staleFallbacks;
      }
      if (out.status >= 500) {
        st.errors++;
        if (out.lbError === 'refused') st.refused++;
        if (out.lbError === 'cut') st.cut++;
      } else if (req.path !== '/checkout') st.lat.push(ms); // the payment call would hide the hops
      const s = sec();
      if (window && sentSec >= window[0] && sentSec < window[1]) {
        const k = req.path === '/login' ? 'login' : req.path.startsWith('/products/') ? 'browse' : req.path === '/checkout' ? 'checkout' : 'cart';
        const b = (st.inWindow[k] ??= { sent: 0, ok: 0 });
        b.sent++;
        if (out.status < 400) b.ok++;
      }
      if (out.instance && s >= balanceWindowSec[0] && s < balanceWindowSec[1]) st.perInstance.set(out.instance, (st.perInstance.get(out.instance) ?? 0) + 1);
      cb(out);
    });
  };

  const login = (user, cb) => send(user, { method: 'POST', path: '/login', body: { user: user.name } }, (out) => {
    if (out.status === 200) user.session = out.session;
    cb(out);
  });

  // One step, with one re-login and retry on a 401.
  const step = (user, kind, cb) => {
    const sku = `sku-${user.n.toString(36)}x${user.added.length}`;
    const req = {
      browse: { method: 'GET', path: `/products/sku-${(user.n * 7 + user.k) % 500}` },
      add: { method: 'POST', path: '/cart/items', body: { sku } },
      view: { method: 'GET', path: '/cart' },
      checkout: { method: 'POST', path: '/checkout' },
    }[kind];
    const after = (out) => {
      if (out.status === 200) {
        if (kind === 'add') {
          user.added.push(sku);
          st.itemsAdded++;
          if (out.cartVersion) user.cartVersion = Math.max(user.cartVersion, out.cartVersion);
        } else if (kind === 'view') {
          st.views++;
          if (user.added.some((s) => !out.body.items.includes(s))) st.staleViews++;
        } else if (kind === 'checkout') {
          st.checkouts++;
          const missing = user.added.filter((s) => !out.body.ordered.includes(s)).length;
          st.itemsLost += missing;
          if (missing > 0) st.brokenCheckouts++;
        }
      } else if (kind === 'checkout' && out.status === 409 && user.added.length > 0) {
        st.checkouts++;
        st.brokenCheckouts++;
        st.itemsLost += user.added.length;
      } else {
        st.failedSteps++;
        if (kind === 'checkout' && out.status >= 500) st.unanswered.push(user);
      }
      cb();
    };
    const hadSession = user.session !== null;
    send(user, req, (out) => {
      if (out.status !== 401) {
        after(out);
        return;
      }
      if (hadSession) st.loggedOut++;
      login(user, (lo) => {
        if (lo.status !== 200) {
          st.failedSteps++;
          cb();
          return;
        }
        send(user, req, (again) => {
          if (again.status === 401) st.loggedOut++;
          after(again);
        });
      });
    });
  };

  const run = (user) => {
    const kind = w.steps[user.k];
    const next = () => {
      user.k++;
      if (user.k >= w.steps.length) {
        st.finished++;
        return;
      }
      const gap = w.steps[user.k] === 'view' && w.steps[user.k - 1] === 'add' ? w.refreshGapMs : exp(w.thinkMeanMs);
      clock.after(gap, () => run(user));
    };
    if (kind === 'login') login(user, next);
    else step(user, kind, next);
  };

  // Arrivals: a Poisson process whose rate follows rateAt.
  let n = 0;
  const arrive = () => {
    const s = sec();
    if (s >= durationSec) return;
    const user = { n, name: `u${n.toString(36)}`, ip: `10.${(n >> 16) & 255}.${(n >> 8) & 255}.${n & 255}`, session: null, cartVersion: 0, lb: null, added: [], k: 0 };
    n++;
    st.users++;
    run(user);
    clock.after(exp(1000 / rateAt(s)), arrive);
  };
  clock.after(exp(1000 / rateAt(0)), arrive);

  // The bot: fixed rate, one IP, no session (product pages).
  const bot = { ip: 'bot', session: null, cartVersion: 0, lb: null };
  const botTick = () => {
    if (sec() >= durationSec) return;
    st.botSent++;
    const at = Math.floor(sec());
    cluster.submit({ method: 'GET', path: '/products/sku-1', ip: bot.ip, lb: bot.lb }, (out) => {
      if (out.lb) bot.lb = out.lb;
      if (out.status === 200) st.botAllowed[at] = (st.botAllowed[at] ?? 0) + 1;
    });
    clock.after(1000 / w.bot.perSec, botTick);
  };
  clock.after(0, botTick);
  return st;
}

/** What became of the items of every checkout that got no answer. */
function settle(st, { store, orders }) {
  const db = store.view(newCtx());
  for (const { name, added } of st.unanswered) {
    const kept = [...(orders.get(name) ?? []), ...cartItems(db.get(`cart:${name}`)?.value)];
    const missing = added.filter((s) => !kept.includes(s)).length;
    st.itemsLost += missing;
    if (missing > 0) st.brokenCheckouts++;
  }
}

function summarise(name, st, world, w, extra = {}) {
  const served = [...st.perInstance.values()];
  const mean = served.reduce((a, b) => a + b, 0) / (served.length || 1);
  const botAt = (from, to) => {
    let t = 0;
    for (let s = from; s < to; s++) t += st.botAllowed[s] ?? 0;
    return r1(t / (to - from));
  };
  const lostSessions = world.cluster.stats.lost.sessions;
  return {
    config: name,
    users: st.users,
    requests: st.requests,
    errors: st.errors,
    errorPct: r2((100 * st.errors) / st.requests),
    refused: st.refused,
    cut: st.cut,
    loggedOut: st.loggedOut,
    failedSteps: st.failedSteps,
    staleViews: st.staleViews,
    staleViewPct: r2((100 * st.staleViews) / (st.views || 1)),
    checkouts: st.checkouts,
    unansweredCheckouts: st.unanswered.length,
    brokenCheckouts: st.brokenCheckouts,
    itemsAdded: st.itemsAdded,
    itemsLost: st.itemsLost,
    sessionsDestroyed: lostSessions,
    p50Ms: r2(percentile(st.lat, 50)),
    p95Ms: r2(percentile(st.lat, 95)),
    p99Ms: r2(percentile(st.lat, 99)),
    hopsPerRequest: r2(st.hops / st.requests),
    rywPrimaryPct: r1((100 * st.fallbacks) / (st.replicaReads + st.fallbacks || 1)),
    botAllowedPerSec: w.scale.map((p, i) => botAt(p.atSec + 10, i + 1 < w.scale.length ? w.scale[i + 1].atSec : w.durationSec)),
    loadMaxOverMean: served.length ? r2(Math.max(...served) / mean) : 0,
    notFinished: st.users - st.finished,
    ...extra,
  };
}

/**
 * One run of the scaling scenario (2 -> 8 -> 3 instances).
 * @param {object} cfg
 * @param {typeof WORKLOAD} [w]
 */
export function runScaling(cfg, w = WORKLOAD) {
  const world = buildWorld(cfg, w);
  const { clock, cluster } = world;
  cluster.start(w.scale[0].instances);
  for (const s of w.scale.slice(1)) clock.after(s.atSec * 1000, () => cluster.scaleTo(s.instances));
  const rateAt = (sec) => {
    let r = w.phases[0].usersPerSec;
    for (const p of w.phases) if (sec >= p.fromSec) r = p.usersPerSec;
    return r;
  };
  const st = drive(world, { rateAt, durationSec: w.durationSec, w });
  clock.run(w.startMs + (w.durationSec + 120) * 1000);
  cluster.close();
  clock.run();
  const hot = world.store.hotKeys(3);
  settle(st, world);
  return summarise(cfg.name, st, world, w, {
    hotKeys: hot.map((h) => ({ key: h.key, sharePct: h.sharePct, shard: h.shard })),
  });
}

/**
 * One rolling deploy of 8 instances under steady traffic.
 * @param {object} cfg
 * @param {typeof WORKLOAD} [w]
 */
export function runDeploy(cfg, w = WORKLOAD, { usersPerSec = 50, startSec = 30, durationSec = 150 } = {}) {
  const world = buildWorld(cfg, w);
  const { clock, cluster } = world;
  cluster.start(8);
  let deploy = { startSec, endSec: null };
  clock.after(startSec * 1000, () => cluster.rollingDeploy({ onDone: () => { deploy.endSec = r1((clock.now() - w.startMs) / 1000); } }));
  const st = drive(world, { rateAt: () => usersPerSec, durationSec, w, balanceWindowSec: [0, 0] });
  clock.run(w.startMs + (durationSec + 120) * 1000);
  cluster.close();
  clock.run();
  settle(st, world);
  const s = summarise(cfg.name, st, world, w);
  return {
    config: s.config, requests: s.requests, errors: s.errors, errorPct: s.errorPct, refused: s.refused, cut: s.cut,
    loggedOut: s.loggedOut, unansweredCheckouts: s.unansweredCheckouts, itemsLost: s.itemsLost, brokenCheckouts: s.brokenCheckouts, sessionsDestroyed: s.sessionsDestroyed,
    p99Ms: s.p99Ms, deploySec: deploy.endSec === null ? null : r1(deploy.endSec - deploy.startSec), notFinished: s.notFinished,
  };
}

/** The configurations of the store-outage table. */
export const OUTAGE_CONFIGS = Object.freeze([
  { name: 'session store, no failover', options: STATELESS, failoverAfterMs: null },
  { name: 'signed tokens, no failover', options: STATELESS_TOKENS, failoverAfterMs: null },
  { name: 'session store, replica promoted after 2 s', options: STATELESS, failoverAfterMs: 2000 },
]);

/**
 * The session store is a new single point of failure: every shard's
 * primary goes down for 10 s under steady traffic on 8 instances.
 * @param {object} cfg one of OUTAGE_CONFIGS
 */
export function runOutage(cfg, w = WORKLOAD, { usersPerSec = 50, durationSec = 90, downFromSec = 30, downForSec = 10 } = {}) {
  const world = buildWorld(cfg, w);
  const { clock, cluster, store } = world;
  cluster.start(8);
  let lostWrites = 0;
  let promotedAtSec = null;
  clock.after(downFromSec * 1000, () => {
    if (cfg.failoverAfterMs === null) store.setDown(null, true);
    else {
      lostWrites = store.crash(null);
      clock.after(cfg.failoverAfterMs, () => {
        for (const id of store.shards.keys()) lostWrites += store.failover(id).lostWrites;
        promotedAtSec = r1((clock.now() - w.startMs) / 1000);
      });
    }
    clock.after(downForSec * 1000, () => store.setDown(null, false));
  });
  const st = drive(world, { rateAt: () => usersPerSec, durationSec, w, balanceWindowSec: [0, 0], window: [downFromSec, downFromSec + downForSec] });
  clock.run(w.startMs + (durationSec + 120) * 1000);
  cluster.close();
  clock.run();
  settle(st, world);
  const s = summarise(cfg.name, st, world, w);
  const pct = (b) => (b ? r1((100 * b.ok) / b.sent) : null);
  return {
    config: s.config, requests: s.requests, errors: s.errors, errorPct: s.errorPct, failedSteps: s.failedSteps,
    okDuringOutagePct: { login: pct(st.inWindow.login), browse: pct(st.inWindow.browse), cart: pct(st.inWindow.cart), checkout: pct(st.inWindow.checkout) },
    promotedAtSec, lostWrites, itemsLost: s.itemsLost, brokenCheckouts: s.brokenCheckouts, notFinished: s.notFinished,
  };
}

/** Everything `make load-test` prints and load_test.json holds. */
export function runAll(w = WORKLOAD) {
  return {
    workload: w,
    results: CONFIGS.map((c) => runScaling(c, w)),
    deploy: { usersPerSec: 50, instances: 8, startSec: 30, durationSec: 150, rows: DEPLOY_CONFIGS.map((c) => runDeploy(c, w)) },
    outage: { usersPerSec: 50, instances: 8, downFromSec: 30, downForSec: 10, rows: OUTAGE_CONFIGS.map((c) => runOutage(c, w)) },
  };
}
