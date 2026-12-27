/**
 * The planner: looks at the map, finds servers that are too full, and says which customer should move where. It only
 * proposes. The map store checks every proposal again, the mover does the work, and no request waits for either.
 *
 * It ends by construction. A server is relieved only when it is above `act`, and no server is filled above `calm` by
 * a move of the planner. As long as nobody grows, a move can therefore never be the reason for another one.
 * @module planner
 *
 * @author Animesh Kumar Dubey
 */

import { Ledger } from './placement-map.js';
import { SIZES, fullest, plus, smallestSize, times } from './resources.js';

/**
 * @typedef {object} Limits all shares are of the fullest resource of a server
 * @property {number} act a server above this is too full
 * @property {number} calm nobody is moved onto a server that would be above this afterwards
 * @property {number} emergency how full a server may be after it has taken in the customers of a dead one
 * @property {number} confirm in how many rounds in a row a server must be too full
 * @property {number} coolDownMs how long a customer stays put after a move
 * @property {number} ownFrom a customer who needs this share of a shared server gets a server of their own
 * @property {number} moveCostGb what a move costs beside its bytes (a short pause, a risk), written as GB
 * @property {number} maxMoves open moves at once
 * @property {string} sharedSize size of a new shared server
 * @property {boolean} copies whether room is kept for the customers of a server that dies
 */

/** What this lesson runs with. `ownFrom` comes from worked example 2. */
export const LIMITS = Object.freeze({ act: 0.85, calm: 0.7, emergency: 0.9, confirm: 2, coolDownMs: 24 * 3_600_000, ownFrom: 0.3, moveCostGb: 5, maxMoves: 1, sharedSize: 'L', copies: true });

/** Sums of floating point numbers: 17 times 0.05 is a little more than 0.85. */
const TINY = 1e-9;

const byName = (a, b) => (a < b ? -1 : 1);

/**
 * Spreads the branches of a split customer over parts, the largest first, each to the part that has least so far.
 * @param {Record<string, number>} shares @param {number} parts
 * @returns {{branches: Record<string, number>, loads: number[]}} branch -> number of the part; share per part
 */
export function spreadBranches(shares, parts) {
  const loads = Array(parts).fill(0);
  const branches = {};
  for (const [branch, share] of Object.entries(shares).sort(([a, x], [b, y]) => y - x || byName(a, b))) {
    const p = loads.indexOf(Math.min(...loads));
    branches[branch] = p;
    loads[p] += share;
  }
  return { branches, loads };
}

/** Finds servers that are too full, and customers who have outgrown a shared server, and proposes moves. */
export class Planner {
  /** @param {Partial<Limits>} [limits] */
  constructor(limits = {}) {
    this.limits = { ...LIMITS, ...limits };
    this.seen = new Map(); // server or unit -> in how many rounds in a row it needed help
  }

  /**
   * One round.
   * @param {object} map the whole map, with the needs as they are booked now
   * @param {object[]} moves open moves
   * @param {{now: number, shares?: (unit: string) => Record<string, number>}} o `shares` tells how a unit's work is spread over branches
   * @returns {{proposals: object[], problems: string[]}} a proposal is `{start, unit, targets, branches, reason}`; `start` lists servers
   *   that have to be started first, and targets may name them
   */
  round(map, moves, { now, shares = () => ({}) }) {
    const { act, confirm, maxMoves } = this.limits;
    map = structuredClone(map); // servers that do not exist yet are added to it below
    const w = { map, now, shares, ledger: new Ledger(map, moves), started: 0, busy: new Set(moves.map((m) => m.tenant)) };
    const proposals = [];
    const problems = [];
    const full = Object.keys(map.servers).map((id) => ({ id, share: this.#share(w, id) })).filter((s) => s.share > act + TINY);
    const outgrown = this.#outgrown(w);
    // Whoever is fine again starts from zero.
    this.seen = new Map([...full.map((s) => s.id), ...outgrown.map((u) => u.unit)].map((id) => [id, (this.seen.get(id) ?? 0) + 1]));
    const propose = (unit, reason) => {
      if (moves.length + proposals.length >= maxMoves || w.busy.has(map.units[unit].tenant)) return;
      const p = this.#place(w, unit, reason);
      if (typeof p === 'string') problems.push(p);
      else proposals.push(p);
      w.busy.add(map.units[unit].tenant);
    };
    for (const { id, share } of full.sort((a, b) => b.share - a.share || byName(a.id, b.id))) {
      if (this.seen.get(id) < confirm) continue;
      if (moves.some((m) => m.source === id && m.state !== 'switched')) continue; // help is on its way
      for (const unit of this.#whoLeaves(w, id)) propose(unit, `${id} is at ${Math.round(share * 100)}%`);
    }
    for (const { unit, share } of outgrown) if (this.seen.get(unit) >= confirm) propose(unit, `${unit} needs ${Math.round(share * 100)}% of a shared server`);
    return { proposals, problems };
  }

  /**
   * Customers above the line who still live with others. Their server may have room, but on it they are held back by
   * the limit for shared places, and they are next to somebody who may double. No day of rest for them: this way
   * leads in one direction only, so it cannot go back and forth.
   */
  #outgrown({ map }) {
    return Object.entries(map.units).filter(([, u]) => map.servers[u.server].kind === 'shared')
      .map(([unit, u]) => ({ unit, share: fullest(u.need, SIZES[this.limits.sharedSize]).share }))
      .filter((u) => u.share >= this.limits.ownFrom).sort((a, b) => b.share - a.share || byName(a.unit, b.unit));
  }

  #share({ map, ledger }, id) {
    return fullest(ledger.load.get(id), SIZES[map.servers[id].size]).share;
  }

  /**
   * Which customers leave a server: one big one or several small ones, whatever brings the server down to `calm` for
   * little copying. The group is put together greedily, so a cheaper one may exist. Every move also counts some GB for itself, so ten tiny moves are not free.
   */
  #whoLeaves({ map, ledger, now, busy }, id) {
    const { calm, coolDownMs, moveCostGb, ownFrom } = this.limits;
    const capacity = SIZES[map.servers[id].size];
    const load = ledger.load.get(id);
    const here = Object.entries(map.units).filter(([, u]) => u.server === id).map(([name, u]) => ({ name, ...u }));
    if (map.servers[id].kind === 'own') return here.filter((u) => !busy.has(u.tenant)).map((u) => u.name);
    const may = here.filter((u) => !busy.has(u.tenant) && (u.epoch === 1 || now - u.movedAt >= coolDownMs));
    const enough = (units) => fullest(units.reduce((l, u) => plus(l, u.need, -1), load), capacity).share <= calm + TINY;
    const cost = (units) => units.reduce((sum, u) => sum + u.gb + moveCostGb, 0);
    // Somebody who should have a server of their own goes first, whatever the bytes: next month they are bigger.
    const big = may.filter((u) => fullest(u.need, capacity).share >= ownFrom).sort((a, b) => b.need.cpu - a.need.cpu || byName(a.name, b.name));
    if (big.length > 0) return [big[0].name];
    const { resource } = fullest(load, capacity);
    const small = [];
    for (const u of [...may].sort((a, b) => b.need[resource] / (b.gb + moveCostGb) - a.need[resource] / (a.gb + moveCostGb) || byName(a.name, b.name))) {
      if (enough(small)) break;
      small.push(u);
    }
    const choices = may.filter((u) => enough([u])).map((u) => [u]);
    if (small.length > 0) choices.push(small);
    choices.sort((a, b) => cost(a) - cost(b) || a.length - b.length);
    return (choices[0] ?? []).map((u) => u.name);
  }

  /** Where a unit goes. @returns {object|string} a proposal, or what a person has to look at */
  #place(w, unit, reason) {
    const { calm, ownFrom, sharedSize } = this.limits;
    const u = w.map.units[unit];
    const start = [];
    const whole = (place) => ({ start, unit, targets: [{ unit, ...place, need: u.need, gb: u.gb }], branches: null, reason });
    const share = fullest(u.need, SIZES[sharedSize]).share;
    if (share < ownFrom && share > calm) return `${unit} is too big for a shared server, and nobody may have their own here`;
    if (share < ownFrom) return whole(this.#sharedPlace(w, u, u.server) ?? this.#newServer(w, u, 'shared', sharedSize, start));
    const size = smallestSize(u.need, calm);
    if (size !== null) return whole(this.#newServer(w, u, 'own', size, start));
    if (w.map.tenants[u.tenant].branches !== null) return `${unit} is one part of ${u.tenant} and has outgrown the largest server: cut the customer again`;
    return this.#split(w, unit, u, start, reason);
  }

  /** The shared server that will be fullest and still calm: the emptier ones stay free for somebody bigger. */
  #sharedPlace(w, u, not) {
    let best = null;
    for (const [server, s] of Object.entries(w.map.servers)) {
      if (s.kind !== 'shared' || server === not) continue;
      const copy = this.#copyPlace(w, server, u, 'shared', not);
      if (copy === undefined) continue;
      const share = fullest(plus(w.ledger.load.get(server), u.need), SIZES[s.size]).share;
      if (share <= this.limits.calm + TINY && (best === null || share > best.share)) best = { server, copy, share };
    }
    if (best === null) return null;
    w.ledger.add(best.server, best.copy, u.need);
    return { server: best.server, copy: best.copy };
  }

  /**
   * Where room is kept for a copy: the old place if it still fits, else the first one that does. Null if there is none
   * and the customer had none before, undefined if they would lose it.
   */
  #copyPlace({ map, ledger }, server, u, kind, not = null) {
    const { copies, emergency } = this.limits;
    if (!ledger.allows(server, null, u.need, emergency)) return undefined;
    if (!copies) return null;
    const may = (id) => id !== not && map.servers[id]?.kind === kind;
    if (u.copy !== null && may(u.copy) && ledger.allows(server, u.copy, u.need, emergency)) return u.copy;
    return ledger.bestCopy(server, u.need, Object.keys(map.servers).filter(may), emergency) ?? (u.copy === null ? null : undefined);
  }

  /** A server that has to be started, in the zone with the fewest servers that leaves room for the copy elsewhere. */
  #newServer(w, u, kind, size, start) {
    const { map, ledger } = w;
    const all = Object.values(map.servers);
    const count = (zone) => all.filter((s) => s.zone === zone).length;
    const zones = [...new Set(all.map((s) => s.zone))].sort((a, b) => count(a) - count(b) || byName(a, b));
    const server = `new-${++w.started}`;
    ledger.load.set(server, times(u.need, 0));
    ledger.arrives.set(server, new Map());
    const at = (zone) => {
      map.servers[server] = { zone, kind, size };
      return this.#copyPlace(w, server, u, kind === 'own' ? 'spare' : 'shared');
    };
    // Without room for a copy the customer still gets the place: too slow today is worse than less safe today.
    const zone = zones.find((z) => at(z) !== undefined) ?? zones[0];
    const copy = at(zone) ?? null;
    ledger.add(server, copy, u.need);
    start.push({ server, zone, kind, size });
    return { server, copy };
  }

  /** Too big for the largest server: parts, each with some of the branches. */
  #split(w, unit, u, start, reason) {
    const { calm } = this.limits;
    const shares = w.shares(unit);
    const [top] = Object.entries(shares).sort(([a, x], [b, y]) => y - x || byName(a, b));
    if (!top) return `${unit} fits on no server, and nobody knows its branches`;
    if (smallestSize(times(u.need, top[1]), calm) === null) return `${unit} fits on no server, and neither does its branch ${top[0]} alone`;
    let parts = 2;
    while (spreadBranches(shares, parts).loads.some((share) => smallestSize(times(u.need, share), calm) === null)) parts++;
    const { branches, loads } = spreadBranches(shares, parts);
    const targets = loads.map((share, i) => {
      const need = times(u.need, share);
      const place = this.#newServer(w, { need, copy: u.copy }, 'own', smallestSize(need, calm), start);
      return { unit: `${u.tenant}/${i + 1}`, ...place, need, gb: u.gb * share };
    });
    return { start, unit, targets, branches, reason };
  }

  /**
   * Holes. Customers leave, and what stays behind is a row of half-empty servers. This looks for one shared server
   * that can be emptied into the others, for few enough GB. Afterwards all of them are still calm, so closing one can
   * never be the reason to open one.
   * @param {object} map @param {object[]} moves @param {{now: number, maxGb: number}} o
   * @returns {{server: string, gb: number, proposals: object[], copies: Record<string, string>}|null}
   */
  closing(map, moves, { now, maxGb }) {
    if (moves.length > 0) return null; // one thing at a time: open moves change what fits
    const shared = Object.keys(map.servers).filter((id) => map.servers[id].kind === 'shared');
    const on = (id) => Object.entries(map.units).filter(([, u]) => u.server === id);
    const gb = (id) => on(id).reduce((sum, [, u]) => sum + u.gb, 0);
    for (const server of shared.sort((a, b) => gb(a) - gb(b) || byName(a, b))) {
      if (gb(server) > maxGb) return null;
      const left = structuredClone(map);
      const w = { map: left, now, ledger: new Ledger(left) };
      const proposals = [];
      const copies = {};
      const leaving = on(server).sort(([, a], [, b]) => fullest(b.need, SIZES.L).share - fullest(a.need, SIZES.L).share);
      for (const [, u] of leaving) w.ledger.add(server, u.copy, u.need, -1);
      const staying = Object.entries(map.units).filter(([, u]) => u.copy === server);
      for (const [name, u] of staying) {
        w.ledger.add(u.server, server, u.need, -1);
        const copy = this.#copyPlace(w, u.server, u, 'shared', server);
        if (copy === undefined) break;
        w.ledger.add(u.server, copy, u.need);
        copies[name] = copy;
      }
      if (Object.keys(copies).length < staying.length) continue;
      for (const [unit, u] of leaving) {
        const place = this.#sharedPlace(w, u, server);
        if (place === null) break;
        proposals.push({ start: [], unit, targets: [{ unit, ...place, need: u.need, gb: u.gb }], branches: null, reason: `${server} is closed` });
      }
      if (proposals.length === leaving.length) return { server, gb: gb(server), proposals, copies };
    }
    return null;
  }
}
