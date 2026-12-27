/**
 * A placement as a real map store with the real planner, for simulations. The moves change the map through the same
 * store as in the service. Left out are the copying of rows, and the spare room for copies (example 9 is about that).
 * @module sim/fleet
 *
 * @author Animesh Kumar Dubey
 */

import { MapStore } from '../map-store.js';
import { Planner } from '../planner.js';

const ZONES = ['a', 'b', 'c'];

/**
 * Turns servers from `place` into a map.
 * @param {{id: string, kind: string, size: string, tenants: object[]}[]} servers
 */
export function mapOf(servers) {
  const map = { version: 1, servers: {}, tenants: {}, units: {} };
  servers.forEach((s, i) => {
    map.servers[s.id] = { zone: ZONES[i % 3], kind: s.kind, size: s.size };
    for (const t of s.tenants) {
      map.tenants[t.id] = { plan: 'enterprise', units: [t.id], branches: null };
      map.units[t.id] = { tenant: t.id, server: s.id, epoch: 1, copy: null, need: { ...t.need }, gb: t.gb, movedAt: 0 };
    }
  });
  return map;
}

/** Store and planner on a virtual clock. */
export class Fleet {
  /** @param {{clock: object, servers: object[], limits?: object}} o */
  constructor({ clock, servers, limits = {} }) {
    this.clock = clock;
    this.store = new MapStore({ timers: clock, map: mapOf(servers) });
    this.planner = new Planner({ copies: false, ...limits });
    this.started = servers.length;
    this.moves = 0;
    this.gb = 0;
  }

  /** One round of the planner. @param {(unit: string) => Record<string, number>} [shares] */
  plan(shares) {
    return this.planner.round(this.store.read(), this.store.openMoves(), { now: this.clock.now(), shares });
  }

  /**
   * Writes a proposal into the journal, as the platform does.
   * @param {object} proposal @param {Record<string, string>} [names] of servers that were started in this round
   * @returns {object} the open move, claimed
   */
  begin(proposal, names = {}) {
    for (const s of proposal.start) {
      names[s.server] = `s${++this.started}`;
      this.store.addServer(names[s.server], s);
    }
    const targets = proposal.targets.map((t) => ({ ...t, server: names[t.server] ?? t.server }));
    const { id } = this.store.openMove({ ...proposal, targets }, this.store.map.version);
    return this.store.claim(id);
  }

  /** The switch, and the end of the old server if nobody is left on it. */
  finish(move) {
    this.store.advance(move.id, move.term, 'switching');
    this.store.switch(move.id, move.term);
    this.store.advance(move.id, move.term, 'done');
    this.moves++;
    this.gb += move.targets.reduce((sum, t) => sum + t.gb, 0);
    const empty = !Object.values(this.store.map.units).some((u) => u.server === move.source);
    if (empty) this.store.removeServer(move.source);
  }
}
