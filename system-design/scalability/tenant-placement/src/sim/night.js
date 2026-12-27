/**
 * The night in which the largest customer grows tenfold, minute by minute. Limit, queue, meter, planner and map store
 * are the real ones; the requests are amounts of work, and copying takes the time that its GB take.
 * @module sim/night
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualClock } from '../clock.js';
import { REQUEST_LIMITS } from '../gateway.js';
import { Limiter, PLANS } from '../limiter.js';
import { SIZES } from '../resources.js';
import { needOf } from '../sizer.js';
import { UsageMeter } from '../usage.js';
import { Fleet } from './fleet.js';
import { asTheyCame, place } from './models.js';
import { QueueServer, Seen, customer } from './queue.js';
import { rps } from './tenants.js';

const MINUTE = 60_000;

/** The scene. Everything that is chosen and not measured is here. */
export const NIGHT = Object.freeze({
  minutes: 40, growsAt: 5, factor: 10, hour: 9, // 09:00 UTC, when the offices in Europe open
  startMinutes: 4, // until a new server is up, with an empty database
  copyMbPerSecond: 200, copyWorkers: 1, // what the copy takes from the old server
  pauseMs: 50, // from the fence to the open target, rounded up from worked example 6
  branches: Object.freeze({ berlin: 0.3, paris: 0.2, madrid: 0.15, rome: 0.12, vienna: 0.1, oslo: 0.08, lisbon: 0.05 }),
});

/** Five ways to spend this night. `line`: who has their own server at the beginning. `ownFrom`: who may get one. */
export const NIGHTS = Object.freeze({
  'all shared, no protection': { line: Infinity, ownFrom: Infinity, protect: false },
  'all shared, limit and fair queue': { line: Infinity, ownFrom: Infinity, protect: true },
  'the same, and may get an own server': { line: Infinity, ownFrom: 0.6, protect: true }, // on an ordinary day this customer needs 58%
  mixed: { line: 0.3, ownFrom: 0.3, protect: true },
  'one server each': { line: 0, ownFrom: 0, protect: true },
});

/** Runs one of NIGHTS. @param {import('./tenants.js').Tenant[]} tenants @param {string} name */
export function runNight(tenants, name, seed = 77) {
  const { line, ownFrom, protect } = NIGHTS[name];
  const clock = new VirtualClock();
  const servers = place(asTheyCame(tenants), line, 'first fit');
  const fleet = new Fleet({ clock, servers, limits: { ownFrom, coolDownMs: 0 } });
  const meter = new UsageMeter();
  const limiter = new Limiter();
  const [big] = tenants;
  const grows = NIGHT.growsAt * MINUTE;
  const until = NIGHT.minutes * MINUTE;
  const giveUp = REQUEST_LIMITS.timeoutMs;

  // Only the servers that matter: the one of the big customer, and if nobody else lives there, some of the small ones.
  const queues = new Map();
  const queueOf = (id) => {
    if (!queues.has(id)) {
      const { kind, size } = fleet.store.map.servers[id];
      const workers = SIZES[size].cpu;
      const queue = protect ? { order: 'fair', maxRunning: kind === 'own' ? workers : Math.ceil(workers * 0.75), maxQueued: 40 } : { order: 'fifo' };
      queues.set(id, new QueueServer({ clock, workers, queue }));
    }
    return queues.get(id);
  };
  const home = servers.find((s) => s.tenants.some((t) => t.id === big.id));
  const watched = home.tenants.length > 1 ? home.tenants.filter((t) => t.id !== big.id)
    : line === 0 ? tenants.slice(100, 120) : servers[0].tenants;

  const seen = Array.from({ length: NIGHT.minutes }, () => ({ small: new Seen(giveUp), big: new Seen(giveUp), wanted: 0 }));
  const phases = {}; // name -> Seen of the small and the big customers
  let phase = 'before';
  let pausedUntil = 0;
  const events = [];
  const note = (event) => events.push({ minute: Math.round((clock.now() / MINUTE) * 100) / 100, event });
  const enter = (next, event) => {
    phase = next;
    note(event);
  };

  const send = (tenant, group, pick) => (ms) => {
    const at = clock.now();
    const minute = seen[Math.floor(at / MINUTE)];
    phases[phase] ??= { small: new Seen(giveUp), big: new Seen(giveUp) };
    const groups = [minute[group], phases[phase][group]];
    const refuse = () => groups.forEach((s) => s.refused++);
    const unit = pick();
    if (group === 'big') {
      const own = fleet.store.map.servers[fleet.store.map.units[unit].server].kind === 'own';
      if (protect && limiter.take(tenant.id, PLANS.enterprise[own ? 'own' : 'shared'], at) > 0) {
        if (phase === 'until the limit acts') enter('limited', 'the burst is used up, the limit acts');
        meter.refused(unit, at);
        refuse();
        return;
      }
    }
    const go = () => {
      const { server } = fleet.store.map.units[unit] ?? fleet.store.map.units[pick()];
      const taken = queueOf(server).offer(tenant.id, ms, (end) => {
        groups.forEach((s) => s.answer(end - at));
        if (group === 'big') meter.request(unit, { cpuMs: ms, branch: branchOf(at) }, end);
      });
      if (!taken) {
        if (group === 'big') meter.refused(unit, at);
        refuse();
      }
    };
    if (group === 'big' && at < pausedUntil) clock.after(pausedUntil - at, go); // the router holds it
    else go();
  };

  // The branch of a request, by a fixed pattern: every 20 requests hold them in the right shares.
  const pattern = Object.entries(NIGHT.branches).flatMap(([b, share]) => Array(Math.round(share * 100)).fill(b));
  let turn = 0;
  const branchOf = () => pattern[(turn * 37) % pattern.length];
  const unitNow = () => {
    turn++;
    const t = fleet.store.map.tenants[big.id];
    return t.branches === null ? t.units[0] : t.units[t.branches[branchOf()]];
  };

  watched.forEach((t, i) => {
    customer({ clock, seed: seed * 1000 + i, rate: () => rps(t.hours[NIGHT.hour]), send: send(t, 'small', () => t.id), until });
  });
  // Before the night it sends its daily mean, so that "tenfold" does not depend on the hour.
  customer({ clock, seed: seed * 1000 + 999, rate: (now) => rps(big.cores) * (now >= grows ? NIGHT.factor : 1), send: send(big, 'big', unitNow), until });
  clock.after(grows, () => enter(home.kind === 'own' || !protect ? 'flooded' : 'until the limit acts', `${big.id} sends ten times as much`));

  let moving = false;
  const round = () => {
    const now = clock.now();
    const units = fleet.store.map.tenants[big.id].units;
    const need = (u) => needOf({ hours: meter.hours(u, now), recentCpu: meter.recentCpu(u, now), booked: big.need });
    if (units.length === 1) fleet.store.book({ [big.id]: { need: { ...big.need, cpu: Math.max(big.need.cpu, need(big.id).cpu) }, gb: big.gb } });
    const { proposals, problems } = fleet.plan(() => NIGHT.branches);
    if (problems.length > 0 && !events.some((e) => e.event.startsWith('planner:'))) note(`planner: ${problems[0]}`);
    if (proposals.length > 0 && !moving) {
      moving = true;
      const [p] = proposals;
      note(`planner: ${p.unit} to ${p.targets.length} own server${p.targets.length > 1 ? 's' : ''} (${p.start.map((s) => s.size).join(', ')})`);
      clock.after(NIGHT.startMinutes * MINUTE, () => copy(fleet.begin(p)));
    }
    if (now + MINUTE < until) clock.after(MINUTE, round);
  };
  clock.after(MINUTE, round);

  const copy = (move) => {
    enter('copying', `copy of ${Math.round(big.gb)} GB begins`);
    const old = queueOf(move.source);
    const work = { tenant: 'the copy', cost: 0, ms: ((big.gb * 1000) / NIGHT.copyMbPerSecond) * 1000, end: () => {
      pausedUntil = clock.now() + NIGHT.pauseMs;
      clock.after(NIGHT.pauseMs, () => {
        fleet.finish(move);
        enter('after', 'switched');
      });
    } };
    old.queue.offer(work);
  };

  clock.runSync();
  const rate = (s, seconds) => Math.round((s.ms.length - s.late) / seconds);
  return {
    name, neighbours: home.tenants.length - 1, watched: watched.length, events,
    phases: Object.entries(phases).map(([phaseName, p]) => ({ phase: phaseName, small: p.small.row(), big: p.big.row() })),
    minutes: seen.map((m, i) => ({ minute: i, small: { p99: m.small.at(0.99), failedPct: m.small.row().failedPct }, big: { p99: m.big.at(0.99), failedPct: m.big.row().failedPct, servedPerSecond: rate(m.big, 60) } })),
    servers: Object.keys(fleet.store.map.servers).length, places: fleet.store.map.tenants[big.id].units.map((u) => `${u} on ${fleet.store.map.servers[fleet.store.map.units[u].server].kind} ${fleet.store.map.servers[fleet.store.map.units[u].server].size}`),
  };
}
