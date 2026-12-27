/**
 * The placement map: which customer lives where. The routers hold a small copy in memory, with only what a request
 * needs. The store holds the whole of it, with what the planner needs: how big every customer is booked, and in which
 * other server room is kept for them.
 *
 *   tenants  { acme: { plan, units: ['acme'], branches: null } }          one place
 *            { acme: { plan, units: ['acme/1', 'acme/2'], branches: { berlin: 0, paris: 1 } } }   split
 *   units    { acme: { tenant, server, epoch, copy, need, gb, movedAt } }
 *   servers  { s1: { zone, kind, size, state } }
 * @module placement-map
 *
 * @author Animesh Kumar Dubey
 */

import { RESOURCES, SIZES, fits, fullest, larger, none, plus } from './resources.js';

/**
 * Which unit a request goes to. A branch that has opened since the split has no entry; its name decides, so that all
 * routers agree without asking anybody.
 * @param {{units: string[], branches: object|null}} tenant @param {string} branch
 */
export function unitOf(tenant, branch) {
  if (tenant.branches === null) return tenant.units[0];
  if (Object.hasOwn(tenant.branches, branch)) return tenant.units[tenant.branches[branch]];
  let h = 0;
  for (const c of branch) h = (Math.imul(h, 31) + c.charCodeAt(0)) >>> 0;
  return tenant.units[h % tenant.units.length];
}

/** The part of the map that a router gets. */
export function routerCopy(map) {
  const tenants = {};
  const units = {};
  for (const [name, t] of Object.entries(map.tenants)) tenants[name] = { plan: t.plan, units: t.units, branches: t.branches };
  for (const [name, u] of Object.entries(map.units)) units[name] = { server: u.server, epoch: u.epoch, own: map.servers[u.server].kind === 'own' };
  return { version: map.version, tenants, units, servers: Object.keys(map.servers) };
}

/**
 * Why a router must not use a map, or null. A wrong map that reaches every router at once is an outage of everything,
 * so the last good one stays.
 * @param {object} next @param {object|null} now
 */
export function whyNot(next, now) {
  if (!next || typeof next !== 'object' || !next.tenants || !next.units || !Array.isArray(next.servers)) return 'not a map';
  if (now && next.version <= now.version) return 'not newer';
  const [was, is] = [Object.keys(now?.tenants ?? {}).length, Object.keys(next.tenants).length];
  if (is * 2 < was) return 'more than half of the customers are gone';
  for (const [name, t] of Object.entries(next.tenants)) {
    if (!t.units.length || t.units.some((u) => !Object.hasOwn(next.units, u))) return `${name} has no place`;
  }
  for (const [name, u] of Object.entries(next.units)) if (!next.servers.includes(u.server)) return `${name} is on an unknown server`;
  return null;
}

/** What is booked on every server, counted from the map and from the moves that are under way. */
export class Ledger {
  /** @param {object} map @param {object[]} [moves] open moves: until the switch only they know of the promised room */
  constructor(map, moves = []) {
    this.servers = map.servers;
    this.load = new Map(Object.keys(map.servers).map((id) => [id, none()]));
    // server -> dead server -> what would arrive here if that one died
    this.arrives = new Map(Object.keys(map.servers).map((id) => [id, new Map()]));
    for (const u of Object.values(map.units)) this.add(u.server, u.copy, u.need);
    for (const m of moves) if (m.state !== 'switched') for (const t of m.targets) this.add(t.server, t.copy, t.need);
  }

  /** Books a unit on a server, and the room for its copy on another. `times` -1 takes it back. */
  add(server, copy, need, times = 1) {
    this.load.set(server, plus(this.load.get(server), need, times));
    if (copy === null) return;
    const from = this.arrives.get(copy);
    from.set(server, plus(from.get(server) ?? none(), need, times));
  }

  /**
   * The room that must stay free on a server for customers of others. Only one server dies at a time, so the same
   * room serves for all of them, and the largest one counts.
   */
  reserve(server) {
    let most = none();
    for (const need of this.arrives.get(server).values()) most = larger(most, need);
    return most;
  }

  /** Load and reserve together. @param {string} server */
  booked(server) {
    return plus(this.load.get(server), this.reserve(server));
  }

  /** @param {string} server @returns {object} what the machine has */
  capacity(server) {
    return SIZES[this.servers[server].size];
  }

  /** Whether a unit may live on `server` with the room for its copy on `copy`, and all limits still hold. */
  allows(server, copy, need, share = 1) {
    if (!fits(plus(this.booked(server), need), this.capacity(server), share)) return false;
    return copy === null || this.#growth(server, copy, need, share) !== null;
  }

  /** By how much the reserve on `copy` would grow, as a share, or null if the copy may not be there. */
  #growth(server, copy, need, share) {
    if (copy === server || this.servers[copy].zone === this.servers[server].zone) return null;
    const capacity = this.capacity(copy);
    const before = this.reserve(copy);
    const after = larger(before, plus(this.arrives.get(copy).get(server) ?? none(), need));
    if (!fits(plus(this.load.get(copy), after), capacity, share)) return null;
    return RESOURCES.reduce((sum, r) => sum + (after[r] - before[r]) / capacity[r], 0);
  }

  /**
   * The server on which room for a copy costs least. Often it costs nothing: the room is kept already, for customers
   * of a third server, and those two servers will not die at the same time.
   * @param {string} server where the customer lives @param {object} need @param {string[]} candidates @param {number} [share]
   * @returns {string|null}
   */
  bestCopy(server, need, candidates, share = 1) {
    let best = null;
    for (const id of candidates) {
      const growth = this.#growth(server, id, need, share);
      if (growth === null) continue;
      const load = fullest(this.load.get(id), this.capacity(id)).share;
      if (best === null || growth < best.growth - 1e-12 || (growth < best.growth + 1e-12 && load < best.load)) best = { id, growth, load };
    }
    return best && best.id;
  }
}
