/**
 * The change feed: every commit of the table, delivered in LSN order after a
 * delay. In production this is a change data capture stream or an outbox; the
 * lesson "change-log invalidation" builds that part. Here it is a queue with
 * a delay and two injected faults: a lost message and a stalled feed.
 * @module feed
 *
 * @author Animesh Kumar Dubey
 */

/** An ordered, delayed stream of changes to one consumer. */
export class ChangeFeed {
  /**
   * @param {object} o
   * @param {import('./table.js').ProductTable} o.table
   * @param {object} o.timers
   * @param {(change: import('./table.js').Change) => void} o.deliver
   * @param {number} [o.delayMs=5]
   */
  constructor({ table, timers, deliver, delayMs = 5 }) {
    Object.assign(this, { timers, deliver, delayMs });
    /** Fault injection: LSNs that are never delivered. */
    this.lose = new Set();
    this.stalled = false;
    this.held = [];
    table.onCommit((change) => timers.setTimeout(() => this.#arrive(change), delayMs));
  }

  #arrive(change) {
    if (this.lose.has(change.lsn)) return;
    if (this.stalled) this.held.push(change);
    else this.deliver(change);
  }

  /** Fault injection: hold every message until `resume`. */
  stall() {
    this.stalled = true;
  }

  /** Delivers what was held, in order. */
  resume() {
    this.stalled = false;
    for (const change of this.held.splice(0)) this.deliver(change);
  }
}
