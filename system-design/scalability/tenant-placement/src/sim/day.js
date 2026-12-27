/**
 * One ordinary day for a thousand customers, with their busy hours and some of them growing. Of every hour one minute
 * is played request by request; at the end of the hour the real planner looks at what was used and moves customers.
 * @module sim/day
 *
 * @author Animesh Kumar Dubey
 */

import { Random, VirtualClock } from '../clock.js';
import { REQUEST_LIMITS } from '../gateway.js';
import { SIZES, monthly } from '../resources.js';
import { RULES } from '../sizer.js';
import { Fleet } from './fleet.js';
import { asTheyCame, place } from './models.js';
import { QueueServer, Seen, customer } from './queue.js';
import { rps } from './tenants.js';

/** What is chosen. `growing`: which customers, by size, have four times as much to do from nine o'clock on. */
export const DAY = Object.freeze({ seconds: 60, growsAt: 9, factor: 4, growing: Object.freeze([5, 8, 11, 14, 21, 33]), large: 10, medium: 100 });

/** The three models. */
export const MODELS = Object.freeze({ 'all shared': { line: Infinity }, 'one server each': { line: 0 }, mixed: { line: 0.3 } });

const groupOf = (id) => {
  const n = Number(id.slice(1));
  return n <= DAY.large ? 'large' : n <= DAY.medium ? 'medium' : 'small';
};

/** @param {import('./tenants.js').Tenant[]} tenants @param {string} name a key of MODELS @param {{planner?: boolean, seed?: number}} [o] */
export function runDay(tenants, name, { planner = true, seed = 11 } = {}) {
  const { line } = MODELS[name];
  const day = new VirtualClock();
  const fleet = new Fleet({ clock: day, servers: place(asTheyCame(tenants), line, 'first fit'), limits: { ownFrom: line, maxMoves: 3, confirm: 1 } });
  const byId = new Map(tenants.map((t) => [t.id, t]));
  const seen = Object.fromEntries(['small', 'medium', 'large'].map((g) => [g, new Seen(REQUEST_LIMITS.timeoutMs)]));
  const random = new Random(seed);
  const atStart = Object.keys(fleet.store.map.servers).length;
  const growing = new Set(DAY.growing.map((n) => `t${n}`));
  let busiest = 0;
  let fullHours = 0;
  let requests = 0;
  for (let hour = 0; hour < 24; hour++) {
    const cores = {};
    for (const t of tenants) cores[t.id] = t.hours[hour] * (growing.has(t.id) && hour >= DAY.growsAt ? DAY.factor : 1) * Math.exp(0.1 * random.normal());
    const { units, servers } = fleet.store.map;
    const on = Object.fromEntries(Object.keys(servers).map((id) => [id, []]));
    for (const [unit, u] of Object.entries(units)) on[u.server].push(unit);
    for (const [id, live] of Object.entries(on)) {
      // Servers have nothing to do with each other, so each gets a clock of its own.
      const clock = new VirtualClock();
      const workers = SIZES[servers[id].size].cpu;
      const server = new QueueServer({ clock, workers, queue: { maxRunning: servers[id].kind === 'own' ? workers : Math.ceil(workers * 0.75), maxQueued: 40, maxWaiting: 400 } });
      const use = live.reduce((sum, unit) => sum + cores[unit], 0) / workers;
      busiest = Math.max(busiest, use);
      if (use > 1) fullHours++;
      live.forEach((unit) => {
        const group = seen[groupOf(unit)];
        const send = (ms) => {
          const at = clock.now();
          requests++;
          if (!server.offer(unit, ms, (end) => group.answer(end - at))) group.refused++;
        };
        customer({ clock, seed: seed * 1e6 + hour * 1e4 + Number(unit.slice(1)), rate: () => rps(cores[unit]), send, until: DAY.seconds * 1000 });
      });
      clock.runSync();
    }
    day.runSync((hour + 1) * 3_600_000);
    if (!planner) continue;
    fleet.store.book(Object.fromEntries(Object.entries(units).map(([unit, u]) => [unit, { need: { ...u.need, cpu: Math.max(u.need.cpu, cores[unit] * RULES.headroom) }, gb: byId.get(unit).gb }])));
    const names = {};
    for (const p of fleet.plan().proposals) fleet.finish(fleet.begin(p, names));
  }
  const servers = Object.values(fleet.store.map.servers);
  return {
    name, planner, serversAtStart: atStart, serversAtEnd: servers.length, monthly: servers.reduce((sum, s) => sum + monthly(s.size), 0),
    requests, small: seen.small.row(), medium: seen.medium.row(), large: seen.large.row(), busiestPct: Math.round(busiest * 100), overloadedServerHours: fullHours, moves: fleet.moves, gbMoved: Math.round(fleet.gb),
  };
}
