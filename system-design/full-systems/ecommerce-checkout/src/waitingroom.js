/**
 * A waiting room (reservation queue) for a flash sale.
 *
 * 200,000 shoppers for 10,000 units: letting everyone at the stock
 * counter at once only measures who has the fastest connection (and
 * bots win). The waiting room:
 *
 * - takes **one entry per device** (a bot running five accounts from one
 *   machine gets one place; real systems use device fingerprints, phone
 *   numbers or verified accounts);
 * - gives everyone who joins before the doors open (`lotteryMs`) a
 *   **random place**, then serves later arrivals first come, first served;
 * - **admits** shoppers at a fixed rate, and only while the units sold
 *   plus the shoppers currently checking out are fewer than the units for
 *   sale: nobody is admitted to fight over stock that is already spoken
 *   for, so the checkout behind it stays fast;
 * - gives units back to the next in line when a checkout fails or its
 *   reservation expires, and says "sold out" to everyone still waiting
 *   only when every unit is sold.
 * @module waitingroom
 *
 * Author: Animesh Kumar Dubey
 */

export class WaitingRoom {
  /**
   * @param {object} o
   * @param {{now(): number, after(ms: number, fn: Function): any}} o.clock
   * @param {() => number} o.rng
   * @param {number} o.units
   * @param {number} [o.admitPerSec]
   * @param {number} [o.lotteryMs] arrivals before this get a random place
   * @param {number} [o.tickMs]
   */
  constructor({ clock, rng, units, admitPerSec = 2000, lotteryMs = 10_000, tickMs = 100 }) {
    Object.assign(this, { clock, rng, units, admitPerSec, lotteryMs, tickMs });
    this.early = [];
    this.queue = [];
    this.head = 0;
    this.devices = new Set();
    this.sold = 0;
    this.active = 0;
    this.soldOut = false;
    this.shuffled = false;
    this.stats = { joined: 0, duplicates: 0, admitted: 0, soldOutReplies: 0, returned: 0, maxWaiting: 0 };
    this.timer = clock.after(tickMs, () => this.#tick());
  }

  /**
   * @param {string} user
   * @param {string} device
   * @param {(outcome: 'admitted'|'sold_out', waitedMs: number) => void} onTurn
   * @returns {{ok: boolean, reason?: string}}
   */
  join(user, device, onTurn) {
    if (this.soldOut) {
      this.stats.soldOutReplies++;
      onTurn('sold_out', 0);
      return { ok: true };
    }
    if (this.devices.has(device)) {
      this.stats.duplicates++;
      return { ok: false, reason: 'duplicate' };
    }
    this.devices.add(device);
    this.stats.joined++;
    const t = { user, at: this.clock.now(), onTurn };
    if (this.clock.now() < this.lotteryMs) this.early.push(t);
    else this.queue.push(t);
    return { ok: true };
  }

  get waiting() {
    return this.early.length + this.queue.length - this.head;
  }

  #tick() {
    const now = this.clock.now();
    if (now >= this.lotteryMs && !this.shuffled) {
      // Fisher-Yates over the early cohort, then they go first.
      const a = this.early;
      for (let i = a.length - 1; i > 0; i--) {
        const j = Math.floor(this.rng() * (i + 1));
        [a[i], a[j]] = [a[j], a[i]];
      }
      this.queue = [...a, ...this.queue.slice(this.head)];
      this.head = 0;
      this.early = [];
      this.shuffled = true;
    }
    if (this.waiting > this.stats.maxWaiting) this.stats.maxWaiting = this.waiting;
    if (this.shuffled) {
      let budget = Math.max(1, Math.round((this.admitPerSec * this.tickMs) / 1000));
      while (budget > 0 && this.head < this.queue.length && this.sold + this.active < this.units) {
        const t = this.queue[this.head++];
        this.active++;
        this.stats.admitted++;
        budget--;
        t.onTurn('admitted', now - t.at);
      }
      if (this.head > 50_000) {
        this.queue = this.queue.slice(this.head);
        this.head = 0;
      }
    }
    if (this.sold >= this.units) {
      this.soldOut = true;
      for (let i = this.head; i < this.queue.length; i++) {
        this.stats.soldOutReplies++;
        this.queue[i].onTurn('sold_out', now - this.queue[i].at);
      }
      this.queue = [];
      this.head = 0;
      return; // no more ticks
    }
    this.timer = this.clock.after(this.tickMs, () => this.#tick());
  }

  /** An admitted shopper bought a unit. */
  bought() {
    this.sold++;
    this.active = Math.max(0, this.active - 1);
  }

  /** An admitted shopper failed or gave up before holding stock (or their hold was released). */
  failed() {
    this.active = Math.max(0, this.active - 1);
    this.stats.returned++;
  }

  /** Stops the admission loop (end of a run). */
  stop() {
    this.clock.cancel(this.timer);
  }
}
