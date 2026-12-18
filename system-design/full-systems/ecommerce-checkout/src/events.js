/**
 * Events: an at-least-once event bus and the outbox relay.
 *
 * The order is written together with its `OrderCreated` event in one
 * atomic update of the order's partition (the event goes to that
 * partition's outbox, see store.js). The relay publishes outbox entries
 * to the bus a moment later and only then removes them, so an event is
 * published at least once even if the process crashes right after the
 * order was written. The price is duplicates: a relay that crashes
 * between publishing and removing publishes again, and the bus itself
 * may deliver twice (`dupRate`). So every consumer keeps an **inbox** of
 * the event ids it has handled and skips repeats.
 * @module events
 *
 * Author: Animesh Kumar Dubey
 */

import { copy } from './store.js';

export class EventBus {
  /**
   * @param {object} o
   * @param {{after(ms: number, fn: Function): any}} o.clock
   * @param {number} [o.deliveryMs]
   * @param {number} [o.dupRate] probability that a delivery happens twice
   * @param {() => number} [o.rng]
   */
  constructor({ clock, deliveryMs = 0, dupRate = 0, rng = Math.random }) {
    Object.assign(this, { clock, deliveryMs, dupRate, rng });
    this.subs = new Map(); // type -> [{name, fn}]
    this.published = new Map(); // type -> count
    this.publishedIds = new Set();
    this.stats = { published: 0, delivered: 0, duplicates: 0 };
  }

  /** @param {string} type event type or '*' @param {string} name consumer name @param {(e: object) => void} fn */
  subscribe(type, name, fn) {
    if (!this.subs.has(type)) this.subs.set(type, []);
    this.subs.get(type).push({ name, fn });
  }

  /** @param {{type: string, eventId: string}} event */
  publish(event) {
    this.stats.published++;
    this.published.set(event.type, (this.published.get(event.type) ?? 0) + 1);
    this.publishedIds.add(event.eventId);
    const targets = [...(this.subs.get(event.type) ?? []), ...(this.subs.get('*') ?? [])];
    for (const t of targets) {
      const copies = this.dupRate > 0 && this.rng() < this.dupRate ? 2 : 1;
      if (copies === 2) this.stats.duplicates++;
      for (let i = 0; i < copies; i++) {
        this.clock.after(this.deliveryMs * (i + 1), () => {
          this.stats.delivered++;
          t.fn(copy(event));
        });
      }
    }
  }
}

/** Publishes what update() appended to the partitions' outboxes. */
export class OutboxRelay {
  /**
   * @param {object} o
   * @param {import('./store.js').PartitionedStore} o.store
   * @param {EventBus} o.bus
   * @param {{after(ms: number, fn: Function): any}} o.clock
   * @param {number} [o.delayMs] polling interval of the relay
   * @param {number} [o.batch]
   */
  constructor({ store, bus, clock, delayMs = 20, batch = 200 }) {
    Object.assign(this, { store, bus, clock, delayMs, batch });
    this.scheduled = new Set();
    this.stats = { published: 0, polls: 0 };
    this.paused = false;
    store.onOutbox((p) => this.#schedule(p));
  }

  #schedule(p) {
    if (this.scheduled.has(p.id) || this.paused) return;
    this.scheduled.add(p.id);
    this.clock.after(this.delayMs, () => {
      this.scheduled.delete(p.id);
      this.drain(p);
    });
  }

  /** Publishes up to `batch` events of one partition, then removes them. */
  drain(p) {
    if (this.paused) return;
    this.stats.polls++;
    const take = p.outbox.slice(0, this.batch);
    for (const e of take) this.bus.publish(e);
    p.outbox.splice(0, take.length); // marked as sent only after publishing
    this.stats.published += take.length;
    if (p.outbox.length) this.#schedule(p);
  }

  /** Stops publishing (a relay outage); `resume()` catches up. */
  pause() {
    this.paused = true;
  }

  resume() {
    this.paused = false;
    for (const p of this.store.parts) if (p.outbox.length) this.#schedule(p);
  }
}

/** A consumer's set of handled event ids. */
export class Inbox {
  /** @param {boolean} [enabled] false: handle every delivery (the duplicate bug) */
  constructor(enabled = true) {
    this.enabled = enabled;
    this.seen = new Set();
    this.duplicates = 0;
  }

  /** @returns {boolean} true the first time an id is seen */
  first(eventId) {
    if (!this.enabled) return true;
    if (this.seen.has(eventId)) {
      this.duplicates++;
      return false;
    }
    this.seen.add(eventId);
    return true;
  }
}
