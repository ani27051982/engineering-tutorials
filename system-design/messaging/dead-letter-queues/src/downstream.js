/**
 * The fulfilment service the consumer calls for every order event (a fake,
 * in process, on any clock). It can be made to fail in every way the
 * lesson needs:
 *
 * - down (every call answers 503), or one warehouse down (503 for that
 *   warehouse only: a partial outage, which hits some keys and not others);
 * - over capacity: more than `capacityPerSec` calls in a 100 ms slot answer
 *   503 OVERLOADED (what an unthrottled redrive does to it);
 * - slow: a share of calls take `slowMs` (longer than the consumer's
 *   timeout), and still apply their effect when they finish, so the
 *   consumer's retry is a duplicate;
 * - business rules: an item out of stock rejects `OrderCreated`
 *   (OUT_OF_STOCK), and later events of a rejected order are rejected too.
 *
 * It is idempotent by the message's idempotency key (a duplicate answers
 * OK and changes nothing) unless built with `idempotent: false`, which is
 * how the tests show double shipments. It also checks what the consumer
 * side cannot: whether events of one order were applied in order
 * (`outOfOrder`), whether a late event moved an order backwards
 * (`staleOverwrites`), and how many orders end with the wrong status.
 * @module downstream
 *
 * Author: Animesh Kumar Dubey
 */

import { BusinessError, DownstreamUnavailableError } from './errors.js';
import { STATUS_OF } from './messages.js';

export class Downstream {
  /**
   * @param {object} o
   * @param {object} o.clock
   * @param {() => number} o.rand
   * @param {number} [o.baseMs] fixed part of the latency
   * @param {number} [o.meanExtraMs] mean of the exponential part
   * @param {number} [o.capMs] latency cap (normal calls)
   * @param {number} [o.capacityPerSec]
   * @param {number} [o.slowRate] share of calls that take slowMs
   * @param {number} [o.slowMs]
   * @param {(req: object) => boolean} [o.slowWhen] these calls are always slow (scripted examples)
   * @param {(req: object) => boolean} [o.failWhen] these calls answer 503 (scripted examples)
   * @param {boolean} [o.idempotent]
   * @param {(event: object) => boolean} [o.outOfStock]
   */
  constructor({ clock, rand, baseMs = 3, meanExtraMs = 4, capMs = 60, capacityPerSec = Infinity, slowRate = 0, slowMs = 3000, slowWhen = () => false, failWhen = () => false, idempotent = true, outOfStock = (e) => Array.isArray(e.items) && e.items.some((it) => it.sku === 'sku-oos') }) {
    Object.assign(this, { clock, rand, baseMs, meanExtraMs, capMs, capacityPerSec, slowRate, slowMs, slowWhen, failWhen, idempotent, outOfStock });
    this.down = false;
    this.warehousesDown = new Set();
    this.slot = -1;
    this.slotCalls = 0;
    this.applied = new Set(); // idempotency keys
    this.orders = new Map(); // orderId -> { lastSeq, maxSeq, status, rejected, shipments, applied }
    this.stats = { calls: 0, ok: 0, unavailable: 0, overloaded: 0, business: 0, duplicates: 0, slow: 0, outOfOrder: 0, staleOverwrites: 0, doubleShipments: 0, duplicateEffects: 0, effects: 0 };
  }

  /** @param {boolean} down */
  setDown(down) {
    this.down = down;
  }

  /** @param {string} warehouse @param {boolean} down */
  setWarehouseDown(warehouse, down) {
    if (down) this.warehousesDown.add(warehouse);
    else this.warehousesDown.delete(warehouse);
  }

  #latency(req) {
    if (this.slowWhen(req) || (this.slowRate > 0 && this.rand() < this.slowRate)) {
      this.stats.slow++;
      return this.slowMs;
    }
    return Math.min(this.capMs, this.baseMs - this.meanExtraMs * Math.log(1 - this.rand()));
  }

  /**
   * @param {{orderId: string, seq: number, type: string, warehouse: string, items?: object[], idempotencyKey: string}} req
   * @param {(err: Error|null, result?: {duplicate: boolean}) => void} cb
   */
  call(req, cb) {
    this.stats.calls++;
    const now = this.clock.now();
    if (this.capacityPerSec !== Infinity) {
      const slot = Math.floor(now / 100);
      if (slot !== this.slot) {
        this.slot = slot;
        this.slotCalls = 0;
      }
      if (++this.slotCalls > this.capacityPerSec / 10) {
        this.stats.overloaded++;
        this.clock.after(1, () => cb(new DownstreamUnavailableError('downstream answered 503: over capacity', 'OVERLOADED')));
        return;
      }
    }
    if (this.down || this.warehousesDown.has(req.warehouse) || this.failWhen(req)) {
      this.stats.unavailable++;
      this.clock.after(1, () => cb(new DownstreamUnavailableError(this.down ? 'downstream answered 503: unavailable' : `downstream answered 503: warehouse ${req.warehouse} unavailable`)));
      return;
    }
    this.clock.after(this.#latency(req), () => {
      let result;
      try {
        result = this.#apply(req);
      } catch (err) {
        cb(err);
        return;
      }
      cb(null, result);
    });
  }

  #apply(req) {
    if (this.idempotent && this.applied.has(req.idempotencyKey)) {
      this.stats.duplicates++;
      this.stats.ok++;
      return { duplicate: true };
    }
    let o = this.orders.get(req.orderId);
    if (!o) this.orders.set(req.orderId, (o = { lastSeq: 0, maxSeq: 0, status: null, rejected: false, shipments: 0 }));
    if (req.type === 'OrderCreated' && this.outOfStock(req)) {
      o.rejected = true;
      this.stats.business++;
      throw new BusinessError('OUT_OF_STOCK', `order ${req.orderId}: an item is out of stock`);
    }
    if (o.rejected) {
      this.stats.business++;
      throw new BusinessError('ORDER_REJECTED', `order ${req.orderId} was rejected`);
    }
    if (this.applied.has(req.idempotencyKey)) this.stats.duplicateEffects++; // only when not idempotent
    else {
      if (req.seq !== o.lastSeq + 1) this.stats.outOfOrder++;
      if (req.seq < o.maxSeq) this.stats.staleOverwrites++;
    }
    o.status = STATUS_OF[req.type];
    o.lastSeq = req.seq;
    o.maxSeq = Math.max(o.maxSeq, req.seq);
    if (req.type === 'OrderShipped' && ++o.shipments > 1) this.stats.doubleShipments++;
    this.applied.add(req.idempotencyKey);
    this.stats.effects++;
    this.stats.ok++;
    return { duplicate: false };
  }

  /** Orders whose status is not the status of the highest event applied. */
  wrongFinalStatus() {
    const of = ['', 'CREATED', 'PAID', 'SHIPPED'];
    let n = 0;
    for (const o of this.orders.values()) if (!o.rejected && o.maxSeq > 0 && o.status !== of[o.maxSeq]) n++;
    return n;
  }

  /** @param {string} orderId @returns {object|undefined} */
  order(orderId) {
    const o = this.orders.get(orderId);
    return o ? { orderId, status: o.rejected ? 'REJECTED' : o.status, lastSeq: o.lastSeq, shipments: o.shipments } : undefined;
  }
}
