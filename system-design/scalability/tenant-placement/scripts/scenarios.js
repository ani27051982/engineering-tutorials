/**
 * The worked examples. Each returns plain data; `run-scenarios.js` prints it, the golden files keep it, and the README and
 * the images read it from there. Examples 1, 6 and 8 run the real service on a virtual clock. The others run the real
 * planner, packing and queue on invented customers.
 * @module scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { Random, VirtualClock } from '../src/clock.js';
import { signCall, signLogin } from '../src/keys.js';
import { MoverDied } from '../src/mover.js';
import { MemoryNet } from '../src/net.js';
import { lowerBound, optimum, pack, RULES_OF_THUMB } from '../src/packing.js';
import { LIMITS, Planner, spreadBranches } from '../src/planner.js';
import { RESOURCES, SIZES, none, plus, times } from '../src/resources.js';
import { percentile } from '../src/sizer.js';
import { capacityPlan } from '../src/sim/capacity.js';
import { DAY, MODELS, runDay } from '../src/sim/day.js';
import { Fleet } from '../src/sim/fleet.js';
import { asTheyCame, describe, oneDoublingAway, place, shareOf } from '../src/sim/models.js';
import { NIGHT, NIGHTS, runNight } from '../src/sim/night.js';
import { NOISY, PROTECTIONS, runNoisy } from '../src/sim/noisy.js';
import { runRepack } from '../src/sim/repack.js';
import { WAYS, tryWay } from '../src/sim/sizing.js';
import { spareForOwn, spareRoom, survivors } from '../src/sim/spare.js';
import { makeTenants } from '../src/sim/tenants.js';
import { Judge } from './judge.js';
import { TEST_KEYS, world } from './world.js';

const pct = (share) => Math.round(share * 1000) / 10;
const short = (body) => JSON.stringify(body);

/** Example 1. Requests through the whole chain, good and bad ones. */
export async function oneRequest() {
  const w = await world({ gateway: { plans: { starter: { shared: { rate: 5, burst: 20 }, own: { rate: 5, burst: 20 } }, enterprise: { shared: { rate: 60, burst: 240 }, own: { rate: 2000, burst: 8000 } } } } });
  const { platform, ask, go, timers, gateway } = w;
  const own = await go(() => platform.startServer({ zone: 'b', kind: 'own', size: 'L' }));
  platform.signUp('bolt', { server: 's1', copy: 's2' });
  platform.signUp('corner', { server: 's1', copy: 's2' });
  platform.signUp('acme', { plan: 'enterprise', server: own, copy: 's4' });
  await go(() => gateway.router.refresh());
  let storeCalls = 0;
  const { fetchMap } = gateway.router;
  gateway.router.fetchMap = () => {
    storeCalls++;
    return fetchMap();
  };
  const last = [];
  const { call } = platform.net;
  platform.net.call = (id, c, ms) => {
    last.push(`${id} as ${c.tenant}, epoch ${c.epoch}`);
    return call.call(platform.net, id, c, ms);
  };
  const rows = [];
  const step = async (who, what, method, path, o) => {
    last.length = 0;
    const at = timers.now();
    const a = await go(() => ask(who, method, path, o));
    rows.push({ who, what, status: a.status, answer: a.status < 300 ? short(a.body) : a.body.error, sentTo: last.join(', then '), ms: timers.now() - at });
    return a;
  };
  const invoice = (customer, cents) => ({ body: { branch: 'main', customer, cents } });
  await step('bolt', 'a new invoice, from a shared server', 'POST', '/invoices', { ...invoice('Mia', 1200), key: 'k1' });
  await step('bolt', 'the same again, with the same key', 'POST', '/invoices', { ...invoice('Mia', 1200), key: 'k1' });
  await step('acme', 'a new invoice, from a server of their own', 'POST', '/invoices', { ...invoice('Noor', 99000), key: 'k1' });
  await step('corner', 'a new invoice, on the same server as bolt', 'POST', '/invoices', invoice('Omar', 500));
  await step('bolt', 'a header that claims to be corner', 'GET', '/totals', { headers: { 'x-tenant': 'corner', 'x-tenant-id': 'corner' } });
  await step('bolt', 'a body that claims to be corner', 'POST', '/invoices', { body: { branch: 'main', customer: 'Mia', cents: 1, tenant: 'corner' } });
  await step('bolt', 'a report whose query has forgotten the customer', 'GET', '/reports/largest');
  await step('bolt', 'a login that has ended', 'GET', '/totals', { token: platform.login('bolt', -1) });
  const [, signature] = platform.login('bolt').split('.');
  const changed = Buffer.from(JSON.stringify({ sub: 'corner', aud: 'customer', exp: timers.now() + 1e6 })).toString('base64url');
  await step('bolt', 'a login in which the name was changed', 'GET', '/totals', { token: `${changed}.${signature}` });
  await step('bolt', "an operator's login", 'GET', '/totals', { token: platform.adminLogin('oscar', 'operator') });

  await go(() => platform.carryOut({ start: [], unit: 'bolt', targets: [{ unit: 'bolt', server: 's2', copy: 's3', need: platform.store.map.units.bolt.need, gb: 1 }], branches: null, reason: 'example' }));
  await step('bolt', 'after a move; the router has the old map', 'GET', '/totals');
  await step('bolt', 'the next one', 'GET', '/totals');
  const burst = await go(() => Promise.all(Array.from({ length: 30 }, () => ask('bolt', 'GET', '/totals'))));
  const refused = burst.filter((a) => a.status === 429);
  rows.push({ who: 'bolt', what: '30 at once', status: 429, answer: `${burst.length - refused.length} answered, ${refused.length} refused: ${refused[0].body.error}, retry after ${refused[0].headers['retry-after']} s`, sentTo: 's2', ms: 0 });

  const direct = async (what, id, c) => {
    const answer = await go(() => platform.net.call(id, c, 1000));
    rows.push({ who: 'somebody', what, status: answer.status, answer: answer.body.error, sentTo: id, ms: 2 });
  };
  const recorded = signCall(TEST_KEYS.hop, { server: 's1', time: timers.now(), deadline: timers.now() + 2000, requestId: 'x', tenant: 'corner', unit: 'corner', epoch: 1, method: 'GET', path: '/totals', query: '', body: '' });
  await direct('straight to a server, without a signature', 's1', { ...recorded, signature: undefined });
  await direct("corner's signed call, changed to bolt", 's1', { ...recorded, tenant: 'bolt', unit: 'bolt' });
  await direct("corner's signed call, sent to another server", 's2', recorded);

  const leaky = await world({ database: { rowSecurity: false } });
  for (const t of ['bolt', 'corner']) leaky.platform.signUp(t, { server: 's1' });
  await leaky.go(() => leaky.ask('corner', 'POST', '/invoices', invoice('Omar', 500)));
  const leak = await leaky.go(() => leaky.ask('bolt', 'GET', '/reports/largest'));
  return { rows, storeCalls, redirects: gateway.router.stats.redirects, withoutRowSecurity: short(leak.body) };
}

const tenants = makeTenants();

/** Example 2. Shared, own, or mixed. */
export function threeModels() {
  const models = Object.entries({ 'all shared': Infinity, 'one server each': 0, mixed: LIMITS.ownFrom }).map(([name, line]) => ({ name, ...describe(place(tenants, line)) }));
  const line = [0.01, 0.02, 0.05, 0.1, 0.15, 0.2, 0.25, 0.3, 0.4, 0.5, 0.6].map((l) => {
    const servers = place(tenants, l);
    const { own, shared, monthly } = describe(servers);
    return { linePct: pct(l), own, shared, monthly, oneDoublingAway: oneDoublingAway(servers) };
  });
  const top = tenants.slice(0, 3).map((t) => ({ id: t.id, sharePct: pct(shareOf(t)) }));
  const cores = tenants.reduce((s, t) => s + t.cores, 0);
  return { customers: tenants.length, top, topTenOfWorkPct: pct(tenants.slice(0, 10).reduce((s, t) => s + t.cores, 0) / cores), prices: Object.fromEntries(Object.entries(SIZES).map(([k, v]) => [k, v.price])), models, line };
}

const loadsOf = (bins, capacity) => bins.map((b) => Object.fromEntries(RESOURCES.map((r) => [r, Math.round((100 * b.load[r]) / capacity[r])])));

/** Twelve customers, each of whom mostly needs one thing: computing, storing, or holding connections. */
function lopsided(seed) {
  const random = new Random(seed);
  return Array.from({ length: 12 }, (_, i) => {
    const main = [0, 2, 3][i % 3];
    return { id: `c${String(i + 1).padStart(2, '0')}`, need: Object.fromEntries(RESOURCES.map((r, k) => [r, SIZES.L[r] * (k === main ? 0.2 + 0.05 * random.int(8) : 0.05 * (1 + random.int(3)))])) };
  });
}

/** Example 3. Packing by size. */
export function packing() {
  const items = tenants.map(({ id, need }) => ({ id, need }));
  const orders = { 'as they came': asTheyCame(items), 'sorted by size': items };
  const rules = Object.keys(RULES_OF_THUMB).map((rule) => ({
    rule, ...Object.fromEntries(Object.entries(orders).map(([name, list]) => [name, pack(list, SIZES.L, { rule }).length])),
  }));
  // Small cases, where every way can be tried: the one that is shown, and a hundred others to count.
  const names = Object.keys(RULES_OF_THUMB);
  const trial = (seed) => {
    const twelve = lopsided(seed);
    const { servers, tried } = optimum(twelve, SIZES.L);
    return { lowerBound: lowerBound(twelve, SIZES.L), optimum: servers, waysTried: tried, rules: names.map((rule) => ({ rule, servers: pack(twelve, SIZES.L, { rule }).length })) };
  };
  const trials = Array.from({ length: 100 }, (_, i) => trial(i + 1));
  const small = {
    customers: 12, shown: trial(1145), cases: trials.length, optimumInAll: trials.reduce((sum, t) => sum + t.optimum, 0),
    rules: names.map((rule, k) => ({ rule, foundTheOptimum: trials.filter((t) => t.rules[k].servers === t.optimum).length, serversInAll: trials.reduce((sum, t) => sum + t.rules[k].servers, 0) })),
  };
  // Only CPU: the other three are found out later.
  const blind = pack(items, SIZES.L, { rule: 'best fit', resources: ['cpu'] });
  const blindLoads = loadsOf(blind, SIZES.L);
  const worst = [...blindLoads].sort((a, b) => b.connections - a.connections)[0];
  // Somebody holds connections: four customers with an integration that keeps 150 open each.
  const holders = Array.from({ length: 4 }, (_, i) => ({ id: `h${i}`, need: { cpu: 0.05, memory: 0.5, disk: 4, connections: 140 } }));
  const full = holders.reduce((s, h) => plus(s, h.need), none());
  return {
    customers: items.length, lowerBound: lowerBound(items, SIZES.L), rules, small,
    onlyCpu: { servers: blind.length, over100PctInAnother: blindLoads.filter((l) => Math.max(l.memory, l.disk, l.connections) > 100).length, worst },
    fullOnConnections: { customers: holders.length, ...Object.fromEntries(RESOURCES.map((r) => [r, Math.round((100 * full[r]) / SIZES.L[r])])) },
    servers: { 'match the free room': loadsOf(pack(items, SIZES.L), SIZES.L), 'first fit, big ones first': loadsOf(pack(items, SIZES.L, { rule: 'first fit, big ones first' }), SIZES.L) },
    picture: pack(items, SIZES.L, { rule: 'match the free room' }).map((b) => b.items.map((i) => Math.round((1000 * i.need.cpu) / SIZES.L.cpu) / 10).sort((x, y) => y - x).slice(0, 12)),
  };
}

/** Example 4. What size to plan for. */
export function sizing() {
  const only = (t) => t.filter((x) => shareOf(x) < LIMITS.ownFrom);
  const run = (sameZone) => Object.keys(WAYS).map((way) => tryWay(only(makeTenants({ sameZone })), way));
  const [e, a] = ['Europe', 'Asia'].map((region) => tenants.find((t) => t.region === region && t.cores < 0.8));
  const pair = { europe: e.profile.map((v) => Math.round(v * 100) / 100), asia: a.profile.map((v) => Math.round(v * 100) / 100) };
  const sum = pair.europe.map((v, h) => v + pair.asia[h]);
  return {
    hours: 336, sameZone: run(true), threeZones: run(false),
    pair: { ...pair, sumOfPeaks: Math.round((Math.max(...pair.europe) + Math.max(...pair.asia)) * 100) / 100, peakOfSum: Math.round(Math.max(...sum) * 100) / 100 },
  };
}

/** Example 5. The noisy neighbour. */
export function noisyNeighbour() {
  return { scene: NOISY, runs: Object.keys(PROTECTIONS).map((name) => runNoisy(name)) };
}

/**
 * Three shared servers with a busy day and a quiet night, for two weeks. The planner may start a server when one is
 * too full, and close one when its customers fit elsewhere. Now and then one server has a bad hour.
 */
function backAndForth(limits) {
  const clock = new VirtualClock();
  const need = (share) => times({ cpu: SIZES.L.cpu, memory: 1, disk: 1, connections: 1 }, share);
  const servers = [0, 1, 2].map((s) => ({ id: `s${s + 1}`, kind: 'shared', size: 'L', tenants: Array.from({ length: 10 }, (_, i) => ({ id: `t${s * 10 + i}`, need: need(0.06), gb: 4 })) }));
  const fleet = new Fleet({ clock, servers, limits: { ownFrom: Infinity, maxMoves: 5, ...limits } });
  const random = new Random(4);
  const moved = new Map();
  let [opened, closed] = [0, 0];
  const carryOut = (proposals) => {
    const names = {};
    for (const p of proposals) {
      opened += p.start.length;
      fleet.finish(fleet.begin(p, names));
      moved.set(p.unit, (moved.get(p.unit) ?? 0) + 1);
    }
  };
  for (let hour = 1; hour <= 14 * 24; hour++) {
    clock.runSync(hour * 3_600_000);
    const wave = 1 + 0.2 * Math.sin((2 * Math.PI * hour) / 24);
    const bad = random.chance(0.02) ? random.pick(Object.keys(fleet.store.map.servers)) : null;
    const { units } = fleet.store.map;
    fleet.store.book(Object.fromEntries(Object.entries(units).map(([name, u]) => [name, { need: need(0.06 * wave * (u.server === bad ? 1.4 : 1)), gb: 4 }])));
    const { proposals } = fleet.plan();
    carryOut(proposals);
    if (proposals.length > 0) continue;
    const plan = fleet.planner.closing(fleet.store.read(), [], { now: clock.now(), maxGb: 100 });
    if (plan === null) continue;
    closed++;
    carryOut(plan.proposals);
  }
  return { opened, closed, moves: fleet.moves, gb: Math.round(fleet.gb), oneCustomerAtMost: Math.max(0, ...moved.values()) };
}

/** One server that is too full, and what it costs to help it with one big customer or with several small ones. */
function whom(bigGb) {
  const mk = (id, share, gb) => ({ id, need: times(SIZES.L, share), gb });
  const full = [mk('big', 0.2, bigGb), ...Array.from({ length: 14 }, (_, i) => mk(`small-${i + 1}`, 0.05, 3))];
  const servers = [{ id: 's1', kind: 'shared', size: 'L', tenants: full }, { id: 's2', kind: 'shared', size: 'L', tenants: [mk('other', 0.3, 20)] }, { id: 's3', kind: 'shared', size: 'L', tenants: [mk('another', 0.3, 20)] }];
  const fleet = new Fleet({ clock: new VirtualClock(), servers, limits: { confirm: 1, maxMoves: 20 } });
  const { proposals } = fleet.plan();
  return {
    bigGb, options: [{ who: 'the big one', moves: 1, gb: bigGb, cost: bigGb + LIMITS.moveCostGb }, { who: 'four small ones', moves: 4, gb: 12, cost: 12 + 4 * LIMITS.moveCostGb }],
    planner: proposals.map((p) => `${p.unit} to ${p.targets[0].server}`),
  };
}

/** acme with invoices on s1, and clients that go on writing until they are stopped. */
async function busyCustomer({ rows, clients = 6, after = () => {}, ...options }) {
  const open = { rate: 1e6, burst: 1e6 }; // no limit here: this is about the move
  const w = await world({ mover: { pageSize: 500, after }, store: { leaseMs: 1000 }, gateway: { plans: { starter: { shared: open, own: open }, enterprise: { shared: open, own: open } } }, ...options });
  const { platform, gateway, ask, go, timers } = w;
  platform.signUp('acme', { plan: 'enterprise', server: 's1', copy: 's2' });
  platform.signUp('bolt', { server: 's1', copy: 's2' });
  await go(() => gateway.router.refresh());
  const judge = new Judge();
  const db = platform.servers.get('s1').db;
  const random = new Random(8);
  const branches = ['berlin', 'paris', 'madrid'];
  db.transaction({ unit: 'acme', tenant: 'acme', epoch: 1 }, (s) => {
    for (let i = 0; i < rows; i++) {
      const row = { tenant: 'acme', id: `${branches[i % 3]}-${Math.floor(i / 3) + 1}`, branch: branches[i % 3], customer: `old ${i}`, cents: 100 + i, state: 'open', at: 0 };
      s.put(row);
      judge.sent('acme', row);
      judge.acknowledged('acme', row.customer);
    }
  });
  const seen = { refused: 0, slowest: 0, waited: [] };
  let on = true;
  let n = 0;
  const client = async () => {
    while (on) {
      const invoice = { branch: random.pick(branches), customer: `new ${n++}`, cents: 1 + random.int(5000) };
      judge.sent('acme', invoice);
      const at = timers.now();
      const a = await ask('acme', 'POST', '/invoices', { body: invoice, key: `k${n}` });
      seen.slowest = Math.max(seen.slowest, timers.now() - at);
      if (a.status === 201) judge.acknowledged('acme', invoice.customer);
      else seen.refused++;
      await timers.sleep(5 + random.int(20));
    }
  };
  const running = Array.from({ length: clients }, client);
  const stop = async () => {
    on = false;
    await Promise.all(running);
  };
  const move = { start: [], unit: 'acme', targets: [{ unit: 'acme', server: 's3', copy: 's2', need: platform.store.map.units.acme.need, gb: 1 }], branches: null, reason: 'example' };
  return { ...w, judge, seen, stop, move };
}

const WHAT = {
  claim: 'the move is in the journal', stage: '1. copy: room is made', follow: '1. copy: the snapshot is taken', 'journal: switching': '2. caught up: time to switch',
  fence: '3. the old server is fenced', switch: '3. the map has changed', open: '3. the new server is open', leave: '4. the old server forwards', 'journal: done': 'done',
};

/** Example 6. Moving somebody who has outgrown their place. */
export async function moving() {
  const steps = [];
  let w = null;
  let imported = false;
  const after = (step) => {
    if (step === 'import' && !imported) {
      imported = true;
      record('import');
    } else if (WHAT[step]) record(step);
  };
  const record = (step) => {
    const [from, to] = ['s1', 's3'].map((id) => w.platform.servers.get(id).db);
    const accepts = [from, to].filter((db) => db.stateOf('acme') === 'open').map((db) => db.name);
    const rows = (db) => db.invoices.get('acme')?.size ?? 0;
    steps.push({ ms: Math.round((w.timers.now() - w.began) * 10) / 10, step, what: WHAT[step] ?? '1. copy: the first page has arrived', map: w.platform.store.map.units.acme.server, rowsOld: rows(from), rowsNew: rows(to), accepts: accepts[0] ?? 'nobody', acknowledged: w.judge.count - w.before });
  };
  w = await busyCustomer({ rows: 5000, clients: 20, after });
  w.began = 0;
  const result = await w.go(async () => {
    await w.timers.sleep(200);
    const calm = w.seen.slowest;
    w.began = w.timers.now();
    w.before = w.judge.count;
    const { outcome } = await w.platform.carryOut(w.move);
    const during = w.seen.slowest;
    await w.timers.sleep(200);
    await w.stop();
    return { outcome, slowestBefore: calm, slowestDuring: during };
  });
  const at = (step) => steps.find((s) => s.step === step).ms;
  const verdict = w.judge.verdict(w.platform);

  // The mover dies after its 1st, 2nd, ... step; another one finds the journal.
  const crashes = [];
  for (let k = 1; ; k++) {
    let count = 0;
    let died = null;
    const c = await busyCustomer({
      rows: 600, clients: 3,
      after: (step) => {
        if (died === null && ++count === k) {
          died = step;
          throw new MoverDied(step);
        }
      },
    });
    const row = await c.go(async () => {
      await c.platform.carryOut(c.move).catch(() => {});
      const found = c.platform.store.unfinished()[0]?.state ?? 'finished';
      for (let i = 0; i < 20 && c.platform.store.unfinished().length > 0; i++) {
        await c.timers.sleep(200);
        await c.platform.sweep();
      }
      await c.stop();
      return { died, journal: found, ends: c.platform.store.moves.get(1).state, livesOn: c.platform.store.map.units.acme.server, slowest: c.seen.slowest, refused: c.seen.refused, ...c.judge.verdict(c.platform) };
    });
    if (died === null) break;
    crashes.push(row);
  }
  const groups = [];
  for (const c of crashes) {
    const g = groups.find((x) => x.journal === c.journal && x.ends === c.ends);
    if (g) Object.assign(g, { deaths: g.deaths + 1, slowest: Math.max(g.slowest, c.slowest), refused: g.refused + c.refused, lost: g.lost + c.lost, doubled: g.doubled + c.doubled, owners: g.owners + c.owners, after: g.after.includes(c.died) ? g.after : `${g.after}, ${c.died}` });
    else groups.push({ journal: c.journal, after: c.died, deaths: 1, ends: c.ends, livesOn: c.livesOn, slowest: c.slowest, refused: c.refused, lost: c.lost, doubled: c.doubled, owners: c.owners });
  }
  return {
    when: [
      { rule: 'act above 70%, fill up to 70%', ...backAndForth({ act: 0.7, calm: 0.7, confirm: 1, coolDownMs: 0 }) },
      { rule: 'act above 85%, fill up to 70%', ...backAndForth({ act: 0.85, calm: 0.7, confirm: 1, coolDownMs: 0 }) },
      { rule: 'the same, but only after two rounds in a row, and then a day of rest', ...backAndForth({ act: 0.85, calm: 0.7, confirm: 2 }) },
    ],
    whom: [whom(10), whom(60)],
    move: { rows: 5000, steps, ...result, pauseMs: at('open') - at('fence'), refused: w.seen.refused, acknowledged: w.judge.count - 5000, ...verdict },
    crashes: { deaths: crashes.length, leaseMs: 1000, groups },
  };
}

/** Example 7. A new plan for everybody, or a few good moves. */
export function repacking() {
  return { copyMbPerSecond: NIGHT.copyMbPerSecond, runs: [0.1, 0.2, 0.35].map((leave) => runRepack(tenants, leave)) };
}

const BRANCHES = { berlin: 0.3, paris: 0.18, madrid: 0.14, rome: 0.11, vienna: 0.09, oslo: 0.08, lisbon: 0.06, prague: 0.04 };

/** acme in one place or cut into parts, with 2,000 invoices, behind a network whose delays vary. */
async function cutCustomer(parts) {
  const random = new Random(31);
  const delay = () => 0.5 + random.exponential(1) + (random.chance(0.01) ? 30 : 0); // one message in a hundred is slow
  const w = await world({ net: (p) => new MemoryNet({ servers: p.servers, timers: p.timers, controlKey: p.keys.control, delay }) });
  const { platform, gateway, go } = w;
  platform.signUp('acme', { plan: 'enterprise', server: 's1' });
  await go(() => gateway.router.refresh());
  const pattern = Object.entries(BRANCHES).flatMap(([b, share]) => Array(Math.round(share * 100)).fill(b));
  const counts = {};
  platform.servers.get('s1').db.transaction({ unit: 'acme', tenant: 'acme', epoch: 1 }, (s) => {
    for (let i = 0; i < 2000; i++) {
      const branch = pattern[(i * 37) % 100];
      counts[branch] = (counts[branch] ?? 0) + 1;
      s.put({ tenant: 'acme', id: `${branch}-${counts[branch]}`, branch, customer: `c${i}`, cents: 100, state: 'open', at: i });
    }
  });
  const { branches, loads } = spreadBranches(BRANCHES, parts);
  const need = platform.store.map.units.acme.need;
  await go(() => platform.carryOut({
    start: loads.map((_, i) => ({ server: `n${i}`, zone: 'abc'[i % 3], kind: 'own', size: 'M' })), unit: 'acme', reason: 'example', branches: parts === 1 ? null : branches,
    targets: loads.map((share, i) => ({ unit: parts === 1 ? 'acme' : `acme/${i + 1}`, server: `n${i}`, copy: null, need: times(need, share), gb: share })),
  }));
  await go(() => gateway.router.refresh());
  return { ...w, largestPartPct: Math.round(100 * Math.max(...loads)) };
}

/** Example 8. One customer who is too big for any server. */
export async function tooBig() {
  const cuts = [];
  for (const parts of [1, 2, 4, 8]) {
    const { ask, go, timers, platform, largestPartPct } = await cutCustomer(parts);
    const time = async (n, method, path) => {
      const ms = [];
      const calls = platform.net.calls;
      for (let i = 0; i < n; i++) {
        const at = timers.now();
        await go(() => ask('acme', method, path));
        ms.push(timers.now() - at);
      }
      const r1 = (x) => Math.round(x * 10) / 10;
      return { calls: (platform.net.calls - calls) / n, p50: r1(percentile(ms, 0.5)), p95: r1(percentile(ms, 0.95)), p99: r1(percentile(ms, 0.99)) };
    };
    const one = await time(500, 'GET', '/invoices/berlin-1');
    const total = await time(500, 'GET', '/totals');
    const list = await time(100, 'GET', '/invoices?limit=20');
    const near = await go(() => ask('acme', 'POST', '/invoices/berlin-1/move', { body: { branch: 'berlin' } }));
    const far = await go(() => ask('acme', 'POST', '/invoices/paris-1/move', { body: { branch: 'berlin' } }));

    // Somebody moves 100 invoices from paris to berlin while somebody else reads the total, which never changes.
    let wrong = 0;
    let reads = 0;
    await go(async () => {
      let on = true;
      const reader = (async () => {
        while (on) {
          const { body } = await ask('acme', 'GET', '/totals');
          reads++;
          if (body.invoices !== 2000) wrong++;
        }
      })();
      for (let i = 2; i <= 101; i++) {
        const a = await ask('acme', 'POST', `/invoices/paris-${i}/move`, { body: { branch: 'berlin' }, key: `m${i}` });
        if (a.status === 409) {
          await ask('acme', 'POST', '/invoices', { body: { branch: 'berlin', customer: `c${i}`, cents: 100 }, key: `n${i}` });
          await ask('acme', 'POST', `/invoices/paris-${i}/cancel`, { key: `c${i}` });
        }
      }
      on = false;
      await reader;
    });
    cuts.push({ parts, largestPartPct, timesTheWork: Math.round((1000 / largestPartPct)) / 10, one, total, list, sameBranchMove: near.status, otherBranchMove: far.status === 409 ? far.body.error : far.status, totalsRead: reads, totalsWrong: wrong });
  }
  // Read copies: every write runs on every copy, reads are divided.
  const copies = [0.05, 0.3].flatMap((writes) => [1, 2, 4, 8].map((n) => ({ writesPct: pct(writes), copies: n, timesTheWork: Math.round(100 / (writes + (1 - writes) / n)) / 100 })));
  return { branches: BRANCHES, cuts, copies, planner: planSplit() };
}

/** What the planner does with a customer of 20 cores. */
function planSplit() {
  const need = { cpu: 20, memory: 40, disk: 400, connections: 300 };
  const map = {
    version: 1, servers: Object.fromEntries(['a', 'b', 'c'].map((zone, i) => [`s${i + 1}`, { zone, kind: 'shared', size: 'L' }])),
    tenants: { acme: { plan: 'enterprise', units: ['acme'], branches: null } }, units: { acme: { tenant: 'acme', server: 's1', epoch: 1, copy: null, need, gb: 400, movedAt: 0 } },
  };
  const { proposals: [p] } = new Planner({ confirm: 1, copies: false }).round(map, [], { now: 0, shares: () => BRANCHES });
  return { cores: need.cpu, parts: p.targets.map((t, i) => ({ unit: t.unit, size: p.start[i].size, cores: Math.round(t.need.cpu * 10) / 10, branches: Object.keys(p.branches).filter((b) => p.branches[b] === i) })) };
}

/** Example 9. Room for the customers of a server that dies. */
export function spareRooms() {
  const shared = asTheyCame(tenants).filter((t) => shareOf(t) < LIMITS.ownFrom);
  // Filled to 70%, and nothing kept free on purpose: with few servers, one death is too much for the rest.
  const counts = [2, 3, 4, 6, 11];
  const after = survivors(counts.map((n) => (0.7 * n) / (n - 1))).map((s, i) => ({ servers: counts[i], ...s }));
  return { customers: shared.length, limitPct: pct(LIMITS.emergency), ways: spareRoom(shared), own: { mixed: spareForOwn(place(tenants, LIMITS.ownFrom)), oneEach: spareForOwn(place(tenants, 0)) }, filledPct: 70, after };
}

/** The simulated day. */
export function day() {
  const runs = Object.keys(MODELS).flatMap((name) => [false, true].map((planner) => runDay(tenants, name, { planner })));
  return { scene: { ...DAY, customers: tenants.length }, runs };
}

/** The night of the tenfold growth. */
export function night() {
  const [big] = tenants;
  return { scene: { ...NIGHT, customer: big.id, coresBefore: Math.round(big.cores * 100) / 100, gb: Math.round(big.gb) }, runs: Object.keys(NIGHTS).map((name) => runNight(tenants, name)) };
}

/** The capacity plan. */
export const capacity = () => capacityPlan(tenants);

/** Name of the golden file -> the function that computes it. */
export const SCENARIOS = Object.freeze({
  one_request: oneRequest, three_models: threeModels, packing, sizing, noisy_neighbour: noisyNeighbour, moving, repacking, too_big: tooBig, spare_room: spareRooms, day, night, capacity,
});

