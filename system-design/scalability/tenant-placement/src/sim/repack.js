/**
 * A year later: a third of the customers have left, and the servers have holes. A new plan for everybody against a
 * few moves that empty one server after the other.
 * @module sim/repack
 *
 * @author Animesh Kumar Dubey
 */

import { Random, VirtualClock } from '../clock.js';
import { pack } from '../packing.js';
import { SIZES, fullest, monthly } from '../resources.js';
import { Fleet } from './fleet.js';
import { asTheyCame, place } from './models.js';

const round = (n) => Math.round(n);

/** The servers after departures. @param {import('./tenants.js').Tenant[]} tenants @param {number} leave share of the customers @param {number} [seed] */
export function afterDepartures(tenants, leave, seed = 9) {
  const random = new Random(seed);
  const servers = place(asTheyCame(tenants), Infinity, 'first fit');
  for (const s of servers) s.tenants = s.tenants.filter(() => !random.chance(leave));
  return servers;
}

/**
 * A new plan from nothing, with the servers of the plan given to the old servers so that as many GB as possible can
 * stay where they are.
 */
export function fromScratch(servers) {
  const home = new Map(servers.flatMap((s) => s.tenants.map((t) => [t.id, s.id])));
  const tenants = servers.flatMap((s) => s.tenants);
  const bins = pack(tenants.map((t) => ({ id: t.id, need: t.need, gb: t.gb })), SIZES.L);
  const overlaps = bins.flatMap((bin, b) => servers.map((s) => ({ b, id: s.id, gb: bin.items.filter((i) => home.get(i.id) === s.id).reduce((sum, i) => sum + i.gb, 0) })));
  const [usedBins, usedServers] = [new Set(), new Set()];
  let staying = 0;
  let stayingTenants = 0;
  for (const o of overlaps.sort((x, y) => y.gb - x.gb || x.b - y.b)) {
    if (usedBins.has(o.b) || usedServers.has(o.id)) continue;
    usedBins.add(o.b);
    usedServers.add(o.id);
    staying += o.gb;
    stayingTenants += bins[o.b].items.filter((i) => home.get(i.id) === o.id).length;
  }
  const all = tenants.reduce((sum, t) => sum + t.gb, 0);
  return { servers: bins.length, moves: tenants.length - stayingTenants, gb: round(all - staying), allGb: round(all) };
}

/** Closes one server after the other with the real planner, until it finds none that can be emptied. */
export function fewGoodMoves(servers) {
  const clock = new VirtualClock();
  const fleet = new Fleet({ clock, servers });
  const steps = [];
  for (;;) {
    const plan = fleet.planner.closing(fleet.store.read(), fleet.store.openMoves(), { now: clock.now(), maxGb: Infinity });
    if (plan === null) break;
    for (const p of plan.proposals) fleet.finish(fleet.begin(p)); // the last one closes the server
    if (plan.proposals.length === 0) fleet.store.removeServer(plan.server); // it was empty already
    steps.push({ closed: plan.server, moves: plan.proposals.length, gb: round(plan.gb), servers: Object.keys(fleet.store.map.servers).length, movesInAll: fleet.moves, gbInAll: round(fleet.gb) });
  }
  return steps;
}

/** Holes and both ways out, for one share of departures. */
export function runRepack(tenants, leave) {
  const servers = afterDepartures(tenants, leave);
  const share = (s) => fullest(s.tenants.reduce((sum, t) => ({ cpu: sum.cpu + t.need.cpu, memory: sum.memory + t.need.memory, disk: sum.disk + t.need.disk, connections: sum.connections + t.need.connections }), { cpu: 0, memory: 0, disk: 0, connections: 0 }), SIZES.L).share;
  const shares = servers.map(share);
  const steps = fewGoodMoves(servers);
  return {
    leftPct: round(leave * 100), servers: servers.length, bookedPct: { min: round(100 * Math.min(...shares)), mean: round((100 * shares.reduce((a, b) => a + b, 0)) / shares.length), max: round(100 * Math.max(...shares)) },
    fromScratch: fromScratch(servers), steps, monthlyPerServer: monthly('L'),
  };
}
