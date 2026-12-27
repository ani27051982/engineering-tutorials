/**
 * The store of the placement map: one document with a version, changed by compare-and-set, and the journal of the
 * moves next to it. Both in one place, because one commit has to decide the hardest question of a move: has the
 * customer moved or not?
 *
 * It also keeps the promises that no planner may break, however many planners there are: a server never gets more
 * than it has, a copy never shares a server or a zone with the original, a customer is in one move at a time.
 * @module map-store
 *
 * @author Animesh Kumar Dubey
 */

import { Refused } from './errors.js';
import { Ledger } from './placement-map.js';
import { SIZES } from './resources.js';

const no = (code, message) => new Refused(409, code, message);

/** Which step may follow which. `switch` and `callOff` are the two ways out of the middle. */
const FOLLOWS = Object.freeze({ switching: 'copying', done: 'switched', called_off: 'calling_off' });
const FINISHED = new Set(['done', 'called_off']);

/** Versioned map, journal, and the rules of placement. */
export class MapStore {
  /** @param {{timers: {now: () => number}, leaseMs?: number, onCommit?: (map: object, moves: object[]) => void, map?: object}} o `map`: the one to begin with */
  constructor({ timers, leaseMs = 10_000, onCommit = () => {}, map = { version: 1, servers: {}, tenants: {}, units: {} } }) {
    Object.assign(this, { timers, leaseMs, onCommit });
    this.map = map;
    this.moves = new Map(); // id -> move; finished ones stay as history
    this.lastMove = 0;
    this.down = false;
  }

  /** @returns {object} a copy of the map; changing it changes nothing here */
  read() {
    this.#up();
    return structuredClone(this.map);
  }

  /** @returns {object[]} moves that are not finished */
  openMoves() {
    this.#up();
    return structuredClone(this.unfinished());
  }

  /** The same without a copy and without asking whether the store is up: for the metrics of the store itself. */
  unfinished() {
    return [...this.moves.values()].filter((m) => !FINISHED.has(m.state));
  }

  #up() {
    if (this.down) throw new Refused(503, 'store_down', 'the map store does not answer');
  }

  #fresh(expected) {
    this.#up();
    if (expected !== null && expected !== this.map.version) throw no('stale', `the map is at version ${this.map.version}, this was planned with ${expected}`);
  }

  /** Every change of the map: all of it or nothing, and only on top of the version that the caller has seen. */
  #commit(expected, change) {
    this.#fresh(expected);
    const next = structuredClone(this.map);
    change(next);
    next.version++;
    this.map = next;
    this.onCommit(next, this.unfinished());
    return next.version;
  }

  /** @param {string} id @param {{zone: string, kind: 'shared'|'own', size: string}} server */
  addServer(id, { zone, kind, size }) {
    if (Object.hasOwn(this.map.servers, id)) throw no('exists', `there is a server ${id}`);
    if (!Object.hasOwn(SIZES, size)) throw no('size', `there is no size ${size}`);
    return this.#commit(null, (map) => {
      map.servers[id] = { zone, kind, size };
    });
  }

  /** Only an empty one: no customer, no reserved room, no move on its way to it. @param {string} id */
  removeServer(id) {
    const used = Object.values(this.map.units).some((u) => u.server === id || u.copy === id)
      || this.openMoves().some((m) => m.targets.some((t) => t.server === id || t.copy === id));
    if (used) throw no('in_use', `${id} is not empty`);
    return this.#commit(null, (map) => {
      delete map.servers[id];
    });
  }

  /** A new customer. @param {string} name @param {{plan: string, server: string, copy?: string|null, need: object, gb: number}} o */
  addTenant(name, { plan, server, copy = null, need, gb }, expected = null) {
    if (!/^[a-z][a-z0-9-]{0,30}$/.test(name)) throw no('name', 'a customer needs a short lower case name');
    if (Object.hasOwn(this.map.tenants, name)) throw no('exists', `there is a customer ${name}`);
    this.#mayLive([{ server, copy, need }], name);
    return this.#commit(expected, (map) => {
      map.tenants[name] = { plan, units: [name], branches: null };
      map.units[name] = { tenant: name, server, epoch: 1, copy, need, gb, movedAt: this.timers.now() };
    });
  }

  /** A customer has left. The rows are the caller's business. @param {string} name */
  removeTenant(name) {
    if (!Object.hasOwn(this.map.tenants, name)) throw no('unknown', `there is no customer ${name}`);
    if (this.openMoves().some((m) => m.tenant === name)) throw no('moving', `${name} is being moved`);
    return this.#commit(null, (map) => {
      for (const u of map.tenants[name].units) delete map.units[u];
      delete map.tenants[name];
    });
  }

  /**
   * Writes down how big units are now. That may put a server over its limit: customers do not ask before they grow.
   * It is a fact and not a plan, so it is not refused; the planner has to act on it.
   * @param {Record<string, {need: object, gb: number}>} sizes
   */
  book(sizes) {
    return this.#commit(null, (map) => {
      for (const [unit, { need, gb }] of Object.entries(sizes)) if (Object.hasOwn(map.units, unit)) Object.assign(map.units[unit], { need, gb });
    });
  }

  /** @param {{server: string, copy: string|null, need: object}[]} targets */
  #mayLive(targets, what) {
    const ledger = new Ledger(this.map, this.openMoves());
    const known = (server) => Object.hasOwn(this.map.servers, server);
    for (const t of targets) {
      if (!known(t.server) || (t.copy !== null && !known(t.copy))) throw no('no_server', `there is no server ${t.server} or ${t.copy}`);
      if (!ledger.allows(t.server, t.copy, t.need)) throw no('no_room', `${what} does not fit on ${t.server} with a copy on ${t.copy}`);
      ledger.add(t.server, t.copy, t.need);
    }
  }

  /** Keeps the room for a copy on another server. @param {Record<string, string>} copies unit -> server */
  setCopies(copies, expected) {
    const next = structuredClone(this.map);
    for (const [unit, copy] of Object.entries(copies)) next.units[unit].copy = copy;
    const ledger = new Ledger(next, this.openMoves());
    for (const [unit, copy] of Object.entries(copies)) {
      const u = next.units[unit];
      ledger.add(u.server, copy, u.need, -1);
      if (!ledger.allows(u.server, copy, u.need)) throw no('no_room', `there is no room for a copy of ${unit} on ${copy}`);
      ledger.add(u.server, copy, u.need);
    }
    return this.#commit(expected, (map) => {
      for (const [unit, copy] of Object.entries(copies)) map.units[unit].copy = copy;
    });
  }

  // -- moves ------------------------------------------------------------------------------------------------------

  /**
   * Books the room on the target and writes the move into the journal. Two planners that saw the same map cannot both
   * succeed: the version is part of the question.
   * @param {{unit: string, targets: object[], branches?: object|null, reason?: string}} plan
   * @param {number} expected the version of the map that the plan was made with
   * @returns {{id: number, version: number}} the move, and the version of the map from which the next one can be planned
   */
  openMove({ unit, targets, branches = null, reason = '' }, expected) {
    this.#fresh(expected);
    if (!Object.hasOwn(this.map.units, unit)) throw no('unknown', `there is no unit ${unit}`);
    const from = this.map.units[unit];
    if (this.openMoves().some((m) => m.tenant === from.tenant)) throw no('moving', `${from.tenant} is being moved`);
    if (targets.some((t) => t.server === from.server)) throw no('same_server', `${unit} is on ${from.server} already`);
    this.#mayLive(targets, unit);
    const id = this.lastMove + 1;
    // A new version, although nobody has moved: the room is taken from now on.
    const version = this.#commit(expected, () => {
      this.lastMove = id;
      this.moves.set(id, {
        id, unit, tenant: from.tenant, source: from.server, epoch: from.epoch, branches, reason,
        targets: targets.map((t) => ({ ...structuredClone(t), own: this.map.servers[t.server].kind === 'own' })),
        state: 'copying', term: 0, leaseUntil: 0,
      });
    });
    return { id, version };
  }

  /**
   * A mover takes a move over: a new one, or one whose mover has not been heard of for the length of the lease. The
   * term makes all commands of the one before worthless.
   * @returns {object} the move, with its new term
   */
  claim(id) {
    this.#up();
    const m = this.#move(id);
    const now = this.timers.now();
    if (FINISHED.has(m.state)) throw no('finished', `move ${id} is finished`);
    if (now < m.leaseUntil) throw no('busy', `another mover works on move ${id}`);
    m.term++;
    m.leaseUntil = now + this.leaseMs;
    return structuredClone(m);
  }

  /**
   * The mover is alive and at work: the lease begins again. A copy takes minutes and a lease seconds, so without this
   * the next sweep would take every long copy away from its mover and begin it again.
   */
  renew(id, term) {
    this.#mine(id, term).leaseUntil = this.timers.now() + this.leaseMs;
  }

  /** The next step, in the journal before it is done. Only for the mover in charge. */
  advance(id, term, state) {
    const m = this.#mine(id, term);
    if (FOLLOWS[state] !== m.state) throw no('state', `move ${id} is ${m.state}`);
    m.state = state;
    m.leaseUntil = this.timers.now() + this.leaseMs;
  }

  /**
   * The one commit that moves a customer: map and journal together. After it the move can only go forward.
   * @returns {number} the new epoch
   */
  switch(id, term) {
    const m = this.#mine(id, term);
    if (m.state !== 'switching') throw no('state', `move ${id} is ${m.state}`);
    this.#commit(null, (map) => {
      delete map.units[m.unit];
      const names = m.targets.map((t) => t.unit);
      const entry = map.tenants[m.tenant];
      if (m.branches) Object.assign(entry, { units: names, branches: m.branches });
      for (const t of m.targets) {
        map.units[t.unit] = { tenant: m.tenant, server: t.server, epoch: m.epoch + 1, copy: t.copy, need: t.need, gb: t.gb, movedAt: this.timers.now() };
      }
      m.state = 'switched';
      m.leaseUntil = this.timers.now() + this.leaseMs;
    });
    return m.epoch + 1;
  }

  /** Calls a move off. Impossible after the switch, and after this no switch can succeed: one of the two comes first. */
  callOff(id, term, why) {
    const m = this.#mine(id, term);
    if (m.state === 'calling_off') return;
    if (m.state !== 'copying' && m.state !== 'switching') throw no('too_late', `move ${id} is ${m.state}`);
    m.state = 'calling_off';
    m.why = why;
  }

  #move(id) {
    const m = this.moves.get(id);
    if (!m) throw no('unknown', `there is no move ${id}`);
    return m;
  }

  #mine(id, term) {
    this.#up();
    const m = this.#move(id);
    if (m.term !== term) throw no('taken_over', `move ${id} belongs to another mover`);
    return m;
  }
}
