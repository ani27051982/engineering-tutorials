/**
 * The mover: brings one customer from one server to another, or to several, while they work. Copy, catch up, fence,
 * switch. The lesson about such a move in full depth, with a network that loses and delays messages, is
 * scalability/cell-based-architecture; here it is the smallest version that is still correct.
 *
 * Before a step begins, the journal in the map store names it. Every command carries a token that only grows. So any
 * mover can die at any moment, and any other one can finish or call off what it finds.
 * @module mover
 *
 * @author Animesh Kumar Dubey
 */

import { Refused } from './errors.js';
import { unitOf } from './placement-map.js';

/** Thrown on purpose by a test: the mover is dead, and does not tidy up after itself. */
export class MoverDied extends Error {}

const STOP = new Set(['taken_over', 'old_command']);

/** Runs moves from the journal. */
export class Mover {
  /**
   * @param {object} o
   * @param {import('./map-store.js').MapStore} o.store
   * @param {{command: Function}} o.net
   * @param {number} [o.pageSize] rows per command
   * @param {number} [o.fewLeft] with so many changes behind, it is time to fence
   * @param {number} [o.patience] rounds of catching up without coming closer; a customer who writes faster than we copy is not moved now
   * @param {(step: string) => void|Promise<void>} [o.after] called after each step; a test lets the mover die here
   */
  constructor({ store, net, pageSize = 500, fewLeft = 20, patience = 10, after = () => {} }) {
    Object.assign(this, { store, net, pageSize, fewLeft, patience, after });
  }

  /**
   * Finishes a move, whatever its state: goes on, or calls it off.
   * @param {number} id
   * @returns {Promise<'done'|'called_off'>}
   */
  async run(id) {
    const m = this.store.claim(id);
    let step = 0;
    m.token = () => [m.id, m.term, ++step];
    await this.after('claim');
    if (m.state === 'switched') return this.#forward(m);
    // The one before us may have closed the source. Opening it again takes one call; finishing takes many.
    if (m.state !== 'copying') return this.#back(m, 'its mover died');
    try {
      const at = await this.#copy(m);
      this.store.advance(m.id, m.term, 'switching');
      await this.after('journal: switching');
      await this.#source(m, 'fence');
      await this.#rest(m, at);
      this.store.switch(m.id, m.term);
      await this.after('switch');
    } catch (err) {
      if (err instanceof MoverDied || STOP.has(err.code)) throw err; // somebody else is in charge
      return this.#back(m, err.message);
    }
    return this.#forward(m);
  }

  async #source(m, name, args = {}) {
    const result = await this.net.command(m.source, name, { unit: m.unit, tenant: m.tenant, token: m.token(), ...args });
    await this.after(name);
    return result;
  }

  async #target(m, target, name, args = {}) {
    const result = await this.net.command(target.server, name, { unit: target.unit, tenant: m.tenant, token: m.token(), ...args });
    await this.after(name);
    return result;
  }

  /** Which changes belong to a target. A customer who is not split has one target, and it gets everything. */
  #cut(m) {
    return m.branches === null ? null : { units: m.targets.map((t) => t.unit), branches: m.branches };
  }

  async #import(m, changes) {
    const cut = this.#cut(m);
    for (const t of m.targets) {
      const mine = cut === null ? changes : changes.filter((c) => unitOf(cut, c.row?.branch ?? c.branch) === t.unit);
      if (mine.length > 0) await this.#target(m, t, 'import', { changes: mine });
    }
    this.#alive(m);
  }

  /** Keeps the lease while rows are copied. Learns here, too, that somebody else has taken over. */
  #alive(m) {
    try {
      this.store.renew(m.id, m.term);
    } catch (err) {
      if (STOP.has(err.code)) throw err;
      // The store is away. The copy does not need it, and the next step in the journal will ask for it.
    }
  }

  /** Steps 1 and 2: the snapshot, then the log until it is nearly empty. @returns {number} the position in the log */
  async #copy(m) {
    for (const t of m.targets) await this.#target(m, t, 'stage');
    await this.#source(m, 'follow');
    for (let from = 0, left = 1; left > 0; from += this.pageSize) {
      const page = await this.#source(m, 'page', { from, limit: this.pageSize });
      await this.#import(m, page.changes);
      ({ left } = page);
    }
    let at = 0;
    let closest = Infinity;
    for (let tired = 0; tired < this.patience; tired++) {
      const { changes, left } = await this.#source(m, 'changes', { from: at, limit: this.pageSize });
      await this.#import(m, changes);
      at += changes.length;
      if (left <= this.fewLeft) return at;
      if (left < closest * 0.9) [closest, tired] = [left, 0];
    }
    throw new Refused(409, 'too_fast', `${m.unit} writes faster than we copy`);
  }

  /** Step 3, behind the fence: the last changes, and a comparison of both sides. */
  async #rest(m, at) {
    for (let from = at, left = 1; left > 0; from += this.pageSize) {
      const last = await this.#source(m, 'changes', { from, limit: this.pageSize });
      await this.#import(m, last.changes);
      ({ left } = last);
    }
    const cut = this.#cut(m);
    for (const t of m.targets) {
      const [there, here] = [await this.#target(m, t, 'digest'), await this.#source(m, 'digest', { cut, part: t.unit })];
      if (JSON.stringify(there) !== JSON.stringify(here)) throw new Refused(409, 'copies_differ', `the copy of ${t.unit} is not the same`);
    }
  }

  /** After the switch there is only one way. The new place first: the customer is waiting for it. */
  async #forward(m) {
    for (const t of m.targets) await this.#target(m, t, 'open', { epoch: m.epoch + 1 });
    const [to] = m.targets;
    // One address fits into the answer of the old server. For a split customer the router has to look at the map.
    const movedTo = m.branches === null ? { server: to.server, epoch: m.epoch + 1, own: to.own ?? false } : { epoch: m.epoch + 1 };
    await this.#source(m, 'leave', { movedTo }).catch(ifGone);
    this.store.advance(m.id, m.term, 'done');
    await this.after('journal: done');
    return 'done';
  }

  /** Before the switch: the journal first, then the source is opened, then the copies are thrown away. */
  async #back(m, why) {
    this.store.callOff(m.id, m.term, why);
    await this.after('journal: calling off');
    await this.#source(m, 'open', { epoch: m.epoch });
    for (const t of m.targets) await this.#target(m, t, 'leave').catch(ifGone);
    this.store.advance(m.id, m.term, 'called_off');
    await this.after('journal: called off');
    return 'called_off';
  }

  /**
   * Finishes the moves of dead movers, and clears what dead servers could not be told. For a timer, or after a failure.
   * @param {string[]} servers the ones that are up
   * @returns {Promise<string[]>} what was done, one line each
   */
  async sweep(servers) {
    const did = [];
    for (const m of this.store.openMoves()) {
      try {
        did.push(`move ${m.id}: ${await this.run(m.id)}`);
      } catch (err) {
        if (err instanceof MoverDied) throw err;
        did.push(`move ${m.id}: ${err.message}`); // busy, or a server is still away; the next sweep tries again
      }
    }
    for (const server of servers) {
      for (const { unit, tenant, token } of await this.net.command(server, 'leftovers', {}).catch(() => [])) {
        if (this.store.openMoves().some((m) => m.tenant === tenant)) continue;
        // Newer than every command of the old move, older than every command of the next one.
        await this.net.command(server, 'leave', { unit, tenant, token: [token[0], token[1] + 1, 0] }).then(() => did.push(`${server}: cleared ${unit}`), () => {});
      }
    }
    return did;
  }
}

/** A server that is down cannot be tidied up now; `sweep` does it when the server is back. */
function ifGone(err) {
  if (err instanceof MoverDied || STOP.has(err.code)) throw err;
}
