/**
 * Three answers to "who lives where" for the same customers: all of them on shared servers, one server for each, and
 * the mix, in which only the large ones get their own. With servers, money, and what one dead server does.
 * @module sim/models
 *
 * @author Animesh Kumar Dubey
 */

import { Random } from '../clock.js';
import { PLANNED_SHARE, pack } from '../packing.js';
import { SIZES, fullest, monthly, smallestSize } from '../resources.js';

const SHARED = 'L';
const round = (n, digits = 0) => Math.round(n * 10 ** digits) / 10 ** digits;

/** The share of a shared server that a customer needs. This is what the line between shared and own is about. */
export const shareOf = (tenant) => fullest(tenant.need, SIZES[SHARED]).share;

/** In the order in which they once signed up, which has nothing to do with their size. The same order on every run. */
export function asTheyCame(tenants) {
  const random = new Random(tenants.length);
  return tenants.map((t) => [random.next(), t]).sort(([a], [b]) => a - b).map(([, t]) => t);
}

/**
 * @param {import('./tenants.js').Tenant[]} tenants
 * @param {number} line customers who need this share of a shared server, or more, get their own; 0: all, Infinity: none
 * @param {string} [rule] of packing. "first fit" with `asTheyCame` is how a real installation looks that nobody has ever tidied up
 * @returns {{id: string, kind: 'shared'|'own', size: string, tenants: object[]}[]}
 */
export function place(tenants, line, rule = 'match the free room') {
  const own = tenants.filter((t) => shareOf(t) >= line);
  const small = tenants.filter((t) => shareOf(t) < line);
  // By the size alone, as the planner of this lesson does. Example 4 shows what the hours of the day would add.
  const bins = pack(small.map((t) => ({ id: t.id, need: t.need, tenant: t })), SIZES[SHARED], { rule });
  const servers = bins.map((bin) => ({ kind: 'shared', size: SHARED, tenants: bin.items.map((i) => i.tenant) }));
  for (const t of own) servers.push({ kind: 'own', size: smallestSize(t.need, PLANNED_SHARE), tenants: [t] });
  return servers.map((s, i) => ({ id: `s${i + 1}`, ...s }));
}

/** Every customer's part of the price of their server: by the room that is kept for them. */
export function costs(servers) {
  const out = new Map();
  for (const s of servers) {
    const booked = s.tenants.map((t) => fullest(t.need, SIZES[s.size]).share);
    const sum = booked.reduce((a, b) => a + b, 0);
    s.tenants.forEach((t, i) => out.set(t.id, (monthly(s.size) * booked[i]) / sum));
  }
  return out;
}

/** The numbers of one placement, for the tables. */
export function describe(servers) {
  const cores = servers.reduce((sum, s) => sum + SIZES[s.size].cpu, 0);
  const used = servers.reduce((sum, s) => sum + s.tenants.reduce((a, t) => a + t.cores, 0), 0);
  const on = servers.map((s) => s.tenants.length);
  const cost = costs(servers);
  const all = on.reduce((a, b) => a + b, 0);
  const ids = [...cost.keys()].map((id) => Number(id.slice(1)));
  return {
    servers: servers.length, shared: servers.filter((s) => s.kind === 'shared').length, own: servers.filter((s) => s.kind === 'own').length,
    monthly: servers.reduce((sum, s) => sum + monthly(s.size), 0), perTenant: round(servers.reduce((sum, s) => sum + monthly(s.size), 0) / all, 2),
    usePct: round((100 * used) / cores, 1), hitWorst: Math.max(...on), hitMean: round(all / servers.length, 1),
    largest: round(cost.get(`t${Math.min(...ids)}`), 2), smallest: round(cost.get(`t${Math.max(...ids)}`), 2),
  };
}

/**
 * How many customers live next to somebody who only has to double to push their server over 100%.
 * @param {ReturnType<typeof place>} servers
 */
export function oneDoublingAway(servers) {
  let customers = 0;
  for (const s of servers) {
    if (s.kind === 'own') continue;
    const capacity = SIZES[s.size];
    const cpu = s.tenants.reduce((sum, t) => sum + t.need.cpu, 0);
    const top = Math.max(...s.tenants.map((t) => t.need.cpu));
    if (cpu + top > capacity.cpu) customers += s.tenants.length - 1;
  }
  return customers;
}
