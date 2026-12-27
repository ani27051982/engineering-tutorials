/**
 * Spare room: how much has to stay empty so that the customers of any one server fit somewhere else. The reserve is
 * counted by the same `Ledger` as in the map store.
 * @module sim/spare
 *
 * @author Animesh Kumar Dubey
 */

import { VirtualClock } from '../clock.js';
import { pack } from '../packing.js';
import { LIMITS } from '../planner.js';
import { Ledger } from '../placement-map.js';
import { SIZES, fits, fullest, monthly } from '../resources.js';
import { mapOf } from './fleet.js';
import { QueueServer, Seen, customer } from './queue.js';
import { rps } from './tenants.js';

/** Where the room for the copies is kept. */
const WAYS = Object.freeze({
  'no copies': () => null,
  // The whole server has one partner, in the next zone.
  'one partner per server': ({ ids, home }) => ids[(ids.indexOf(home) + 1) % ids.length],
  // Each customer's copy goes where the reserve grows least, so that a dead server is shared out among all others.
  'spread over all servers': ({ ids, home, ledger, need, share }) => ledger.bestCopy(home, need, ids, share),
});

/** Plans servers that are filled up to `fill` with customers, plus the copies. @returns {object|null} null if the copies do not fit into `share` */
function plan(tenants, way, fill, share) {
  const bins = pack(tenants.map((t) => ({ id: t.id, need: t.need, tenant: t })), SIZES.L, { rule: 'first fit', share: fill });
  const count = way === 'no copies' ? bins.length : Math.max(3, bins.length);
  const map = mapOf(Array.from({ length: count }, (_, i) => ({ id: `s${i + 1}`, kind: 'shared', size: 'L', tenants: (bins[i]?.items ?? []).map((x) => x.tenant) })));
  const ids = Object.keys(map.servers);
  // Every neighbour in the list is in another zone; the last one must be in another zone than the first as well.
  map.servers[ids.at(-1)].zone = ids.length % 3 === 1 ? 'b' : map.servers[ids.at(-1)].zone;
  const ledger = new Ledger(map);
  for (const u of Object.values(map.units).sort((a, b) => b.need.cpu - a.need.cpu)) {
    const copy = WAYS[way]({ ids, home: u.server, ledger, need: u.need, share });
    if (copy === null && way !== 'no copies') return null;
    u.copy = copy;
    ledger.add(u.server, null, u.need, -1);
    ledger.add(u.server, copy, u.need);
  }
  const good = ids.every((id) => fits(ledger.booked(id), ledger.capacity(id), share));
  return good ? { map, ledger, ids } : null;
}

/** What is left when each server dies once: customers without a place, and the fullest survivor. */
function killEach({ map, ledger, ids }) {
  const cpu = Object.values(map.units).reduce((sum, u) => sum + u.need.cpu, 0);
  let homeless = 0;
  let fullestSurvivor = 0;
  for (const dead of ids) {
    homeless = Math.max(homeless, Object.values(map.units).filter((u) => u.server === dead && u.copy === null).length);
    for (const id of ids) {
      if (id === dead) continue;
      const arriving = ledger.arrives.get(id).get(dead);
      fullestSurvivor = Math.max(fullestSurvivor, (ledger.load.get(id).cpu + (arriving?.cpu ?? 0)) / SIZES.L.cpu);
    }
  }
  // The last number: everybody of the dead server is squeezed in somewhere, whether room was kept or not.
  return { homeless, fullestSurvivorPct: Math.round(fullestSurvivor * 100), squeezedPct: Math.round((100 * cpu) / ((ids.length - 1) * SIZES.L.cpu)) };
}

/**
 * The fewest servers for each way, so that after the death of any one no other is booked above `share`.
 * @param {import('./tenants.js').Tenant[]} tenants @param {number} [share]
 */
export function spareRoom(tenants, share = LIMITS.emergency) {
  return Object.keys(WAYS).map((way) => {
    for (let fill = Math.round(100 * share); ; fill -= 2) {
      const p = plan(tenants, way, fill / 100, share);
      if (p === null) continue;
      const booked = p.ids.map((id) => fullest(p.ledger.load.get(id), SIZES.L).share);
      return {
        way, servers: p.ids.length, monthly: p.ids.length * monthly('L'), bookedPct: Math.round((100 * booked.reduce((a, b) => a + b, 0)) / booked.length), ...killEach(p),
      };
    }
  });
}

/** Spare servers for customers with their own: a twin for each, or a few that wait for all of them. */
export function spareForOwn(servers) {
  const own = servers.filter((s) => s.kind === 'own');
  const cost = own.reduce((sum, s) => sum + monthly(s.size), 0);
  const largest = own.map((s) => s.size).sort((a, b) => SIZES[b].cpu - SIZES[a].cpu)[0];
  // Two spare ones in two zones: the zone that has just lost a server may be the zone of the spare one.
  return { own: own.length, monthly: cost, twins: { servers: own.length, monthly: cost }, pool: { servers: 2, size: largest, monthly: 2 * monthly(largest) } };
}

/**
 * What customers feel on the servers that are left, when the work of a dead server lands on them and nothing was
 * kept free: one surviving server at several loads.
 */
export function survivors(loads, seed = 3) {
  return loads.map((load) => {
    const clock = new VirtualClock();
    const server = new QueueServer({ clock, workers: SIZES.L.cpu, queue: { maxRunning: 6, maxQueued: 40, maxWaiting: 400 } });
    const seen = new Seen(2000);
    const customers = 40;
    for (let i = 0; i < customers; i++) {
      const send = (ms) => {
        const at = clock.now();
        if (!server.offer(`t${i}`, ms, (end) => seen.answer(end - at))) seen.refused++;
      };
      customer({ clock, seed: seed * 1000 + i, rate: () => rps((load * SIZES.L.cpu) / customers), send, until: 300_000 });
    }
    clock.runSync();
    const { failedPct, p50, p99 } = seen.row();
    return { loadPct: Math.round(load * 100), failedPct, p50, p99 };
  });
}
