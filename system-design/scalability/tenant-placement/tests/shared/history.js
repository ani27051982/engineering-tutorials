/**
 * One random history: customers write all the time, grow, shrink, arrive and leave; two planners look at the same map
 * and both carry out what they think; movers die after any step; servers die and come back. After every single change
 * the promises are checked, and at the end the judge compares what clients were told with the rows that are there.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { MoverDied } from '../../src/mover.js';
import { MemoryNet } from '../../src/net.js';
import { Ledger } from '../../src/placement-map.js';
import { Planner } from '../../src/planner.js';
import { SIZES, fits, times } from '../../src/resources.js';
import { Random } from '../../src/clock.js';
import { CLEAN, Judge, shareOf, world } from '../helpers.js';

const open = { rate: 1e6, burst: 1e6 };
const BRANCHES = ['berlin', 'paris', 'rome', 'oslo', 'lima'];

/** Who is open where. Two places that both take writes of one customer are the worst thing that can happen. */
function checkOwners(servers) {
  const at = new Map(); // customer -> units that are open somewhere
  for (const { db } of servers.values()) {
    for (const u of db.units.values()) if (u.state === 'open') at.set(u.tenant, [...(at.get(u.tenant) ?? []), u.name]);
  }
  for (const [tenant, units] of at) {
    assert.equal(new Set(units).size, units.length, `two owners of ${tenant}: ${units}`);
    assert.ok(!units.includes(tenant) || units.length === 1, `${tenant} is open as a whole and in parts`);
  }
}

/** Every new place has room, and every copy is apart from its original. `before` holds the places that were known. */
function checkPlaces(map, moves, before) {
  const ledger = new Ledger(map, moves);
  const targets = moves.filter((m) => m.state !== 'switched').flatMap((m) => m.targets);
  const places = [...Object.entries(map.units).map(([unit, u]) => ({ unit, ...u })), ...targets];
  const now = new Set(places.map((p) => `${p.unit}@${p.server}/${p.copy}`));
  for (const p of places) {
    if (p.copy !== null) assert.notEqual(map.servers[p.copy].zone, map.servers[p.server].zone, `${p.unit} and its copy in one zone`);
    if (before.has(`${p.unit}@${p.server}/${p.copy}`)) continue; // customers may grow over a limit, but nobody may be put there
    for (const server of [p.server, p.copy]) if (server !== null) assert.ok(fits(ledger.booked(server), SIZES[map.servers[server].size]), `${server} is booked above its limit for ${p.unit}`);
  }
  return now;
}

/**
 * @param {number} seed
 * @param {{steps?: number, sabotage?: (w: object) => void}} [o] `sabotage` breaks the system on purpose, to see whether this test notices
 * @returns {Promise<object>} what happened, for the reader and to prove that enough did
 */
export async function runHistory(seed, { steps = 60, sabotage = () => {} } = {}) {
  const random = new Random(seed);
  const did = { moves: 0, calledOff: 0, splits: 0, deaths: 0, naps: 0, crashes: 0, stale: 0, refused: 0, arrivals: 0, departures: 0, roundsToEnd: 0 };
  let places = new Set();
  let broken = null; // an assertion inside a callback must not get lost in somebody's catch
  const check = (work) => {
    try {
      work();
    } catch (err) {
      broken ??= err;
    }
  };
  let servers = new Map();
  let deaths = 0;
  let sleepy = true;
  const w = await world({
    net: (p) => new MemoryNet({ servers: p.servers, timers: p.timers, controlKey: p.keys.control, delay: () => 0.2 + random.exponential(1) }),
    database: { onChange: () => check(() => checkOwners(servers)) },
    store: { leaseMs: 200, onCommit: (map, moves) => check(() => (places = checkPlaces(map, moves, places))) },
    gateway: { plans: { starter: { shared: open, own: open } }, timeoutMs: 400 },
    limits: { confirm: 1, coolDownMs: 0, maxMoves: 2 },
    mover: { pageSize: 7, fewLeft: 3, after: async () => {
      if (sleepy && random.chance(0.04)) {
        did.naps++;
        await timers.sleep(300); // longer than the lease: somebody else may take over, and then this one wakes up
      }
      if (deaths > 0 && random.chance(0.1)) {
        deaths--;
        did.deaths++;
        throw new MoverDied('on purpose');
      }
    } },
  });
  const { platform, timers, ask, go, gateway } = w;
  ({ servers } = platform);
  sabotage(w);
  const second = new Planner(platform.planner.limits);
  const judge = new Judge();
  const customers = new Set();
  let writing = true;
  let n = 0;

  const client = async (tenant) => {
    while (writing && customers.has(tenant)) {
      const invoice = { branch: random.pick(BRANCHES), customer: `${tenant} ${++n}`, cents: 1 + random.int(999) };
      const key = `k${n}`;
      judge.sent(tenant, invoice);
      for (let tries = 0; ; tries++) {
        assert.ok(tries < 1000, `${tenant} never gets an answer`);
        const { status } = await ask(tenant, 'POST', '/invoices', { body: invoice, key });
        if (!customers.has(tenant)) return;
        if (status < 300) break;
        assert.ok(status >= 500 || status === 429, `${tenant} got ${status}`);
        await timers.sleep(5 + random.int(20));
      }
      judge.acknowledged(tenant, invoice.customer);
      await timers.sleep(random.int(30));
    }
  };
  const clients = [];
  const signUp = () => {
    const name = `c${customers.size + did.departures + 1}`;
    const homes = Object.entries(platform.store.map.servers).filter(([, s]) => s.kind === 'shared').map(([id]) => id);
    const server = random.pick(homes);
    const copy = random.pick(homes);
    const need = shareOf(0.05 + 0.2 * random.next());
    try {
      platform.signUp(name, { server, copy: copy === server ? null : copy, need, gb: 1 + random.int(30) });
    } catch (err) {
      assert.equal(err.nothingDone, true, err.stack);
      did.refused++;
      return;
    }
    did.arrivals++;
    customers.add(name);
    clients.push(client(name));
  };
  const shares = () => Object.fromEntries(BRANCHES.map((b) => [b, 1 / BRANCHES.length]));
  /** One planner looks and acts. `wait` lets the other one look at the same map in between. */
  const planner = async (which, wait) => {
    const map = platform.store.read();
    const { proposals: [p] } = which.round(map, platform.store.openMoves(), { now: timers.now(), shares });
    if (!p) return false;
    if (wait) await timers.sleep(1);
    try {
      const { outcome } = await platform.carryOut({ ...p, version: map.version });
      await platform.closeEmpty();
      if (outcome === 'done') did[p.targets.length > 1 ? 'splits' : 'moves']++;
      else did.calledOff++;
    } catch (err) {
      did[err.code ?? err.constructor.name] = (did[err.code ?? err.constructor.name] ?? 0) + 1;
    }
    return true;
  };
  const grow = () => {
    const units = Object.entries(platform.store.map.units);
    if (units.length === 0) return;
    const [unit, u] = random.pick(units);
    const factor = random.chance(0.15) ? 8 : 0.6 + 1.8 * random.next();
    platform.store.book({ [unit]: { need: { ...times(u.need, factor), connections: 10 }, gb: u.gb } });
  };
  const kill = async () => {
    const id = random.pick([...servers.keys()]);
    if (!servers.get(id).up) return;
    servers.get(id).crash();
    did.crashes++;
    await timers.sleep(20 + random.int(300));
    if (servers.has(id)) servers.get(id).restart();
  };
  const leave = () => {
    if (customers.size < 4) return;
    const name = random.pick([...customers]);
    try {
      platform.signOut(name);
    } catch (err) {
      assert.equal(err.nothingDone, true, err.stack);
      return;
    }
    customers.delete(name);
    judge.forget(name);
    did.departures++;
  };

  await go(async () => {
    for (let i = 0; i < 10; i++) signUp();
    const errands = [];
    for (let i = 0; i < steps; i++) {
      const dice = random.next();
      if (dice < 0.25) grow();
      else if (dice < 0.5) errands.push(planner(platform.planner, true), planner(second, false));
      else if (dice < 0.6) deaths++;
      else if (dice < 0.68) errands.push(kill());
      else if (dice < 0.76) signUp();
      else if (dice < 0.8) leave();
      else if (dice < 0.9) errands.push(gateway.router.refresh());
      else errands.push(platform.sweep().catch((err) => assert.ok(err instanceof MoverDied, err.stack)));
      await timers.sleep(random.int(120));
      if (broken) throw broken;
    }
    deaths = 0;
    sleepy = false;
    await Promise.all(errands);
    // Quiet: everything is up, nobody grows. Now all moves must end, and the planners must find an end.
    for (const s of servers.values()) s.restart();
    for (let i = 0; platform.store.unfinished().length > 0; i++) {
      assert.ok(i < 100, 'a move does not come to an end');
      await timers.sleep(250);
      await platform.sweep();
    }
    await platform.sweep();
    while (await planner(platform.planner, false)) {
      did.roundsToEnd++;
      assert.ok(did.roundsToEnd < 30, 'the planner does not come to an end');
    }
    writing = false;
    await Promise.all(clients);
    if (broken) throw broken;
    for (const tenant of customers) {
      const { status, body } = await ask(tenant, 'GET', '/totals');
      assert.deepEqual([status, body.invoices], [200, judge.told.get(tenant)?.size ?? 0], `${tenant}: what the customer sees at the end`);
    }
  });
  if (broken) throw broken;
  assert.deepEqual(judge.verdict(platform), CLEAN);
  return { ...did, invoices: judge.count };
}
