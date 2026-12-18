/**
 * The other shape of queue: no partitions and no offsets, but a
 * visibility timeout and a receive count (Amazon SQS, Azure Service Bus
 * peek-lock, Google Pub/Sub ack deadlines work this way).
 *
 * - `receive()` hands a visible message to one consumer and hides it for
 *   the visibility timeout; its receive count goes up by one.
 * - The consumer deletes it with the receipt handle of that receive when
 *   it is done. If it does not (it crashed, it failed, or it was simply
 *   slower than the timeout), the message becomes visible again and
 *   another receive gets it, with a new receipt handle.
 * - A redrive policy moves a message to the dead-letter queue instead of
 *   delivering it when its receive count would go past `maxReceiveCount`.
 *
 * The receive count counts receives, not failures: a consumer that is
 * slower than the visibility timeout burns receives on a good message and
 * can dead-letter it, and the effect is applied once per receive unless
 * the handler is idempotent. A heartbeat (`changeVisibility`) while the
 * work runs fixes that. In this model, a delete with an old receipt handle
 * is refused (real services differ in the details).
 * @module visibility
 *
 * Author: Animesh Kumar Dubey
 */

export class VisibilityQueue {
  /**
   * @param {object} o
   * @param {object} o.clock
   * @param {number} [o.visibilityTimeoutMs]
   * @param {number} [o.maxReceiveCount]
   */
  constructor({ clock, visibilityTimeoutMs = 30_000, maxReceiveCount = 5 }) {
    if (!Number.isInteger(maxReceiveCount) || maxReceiveCount < 1) throw new RangeError('maxReceiveCount must be at least 1');
    Object.assign(this, { clock, visibilityTimeoutMs, maxReceiveCount });
    this.messages = new Map(); // id -> message, in send order
    this.dlq = [];
    this.receipts = 0;
    this.stats = { sent: 0, receives: 0, deletes: 0, staleDeletes: 0, deadLettered: 0, extended: 0 };
  }

  /** @param {string} id @param {object} body */
  send(id, body) {
    this.messages.set(id, { id, body, receiveCount: 0, invisibleUntil: 0, receipt: null, sentAt: this.clock.now() });
    this.stats.sent++;
  }

  /**
   * @param {number} [max]
   * @returns {{id: string, body: object, receipt: string, receiveCount: number}[]}
   */
  receive(max = 1) {
    const now = this.clock.now();
    const out = [];
    for (const m of this.messages.values()) {
      if (out.length >= max) break;
      if (m.invisibleUntil > now) continue;
      if (m.receiveCount >= this.maxReceiveCount) {
        this.messages.delete(m.id);
        this.dlq.push({ id: m.id, body: m.body, receiveCount: m.receiveCount, movedAt: now, sentAt: m.sentAt });
        this.stats.deadLettered++;
        continue;
      }
      m.receiveCount++;
      m.receipt = `r-${++this.receipts}`;
      m.invisibleUntil = now + this.visibilityTimeoutMs;
      this.stats.receives++;
      out.push({ id: m.id, body: m.body, receipt: m.receipt, receiveCount: m.receiveCount });
    }
    return out;
  }

  /** @param {string} id @param {string} receipt @returns {boolean} */
  delete(id, receipt) {
    const m = this.messages.get(id);
    if (!m || m.receipt !== receipt) {
      this.stats.staleDeletes++;
      return false;
    }
    this.messages.delete(id);
    this.stats.deletes++;
    return true;
  }

  /** Extends (or ends, with 0) the visibility of the current receive. */
  changeVisibility(id, receipt, ms) {
    const m = this.messages.get(id);
    if (!m || m.receipt !== receipt) return false;
    m.invisibleUntil = this.clock.now() + ms;
    this.stats.extended++;
    return true;
  }

  get depth() {
    return this.messages.size;
  }
}

/**
 * Runs consumers against a VisibilityQueue on a virtual clock.
 * @param {object} o
 * @param {import('./clock.js').SimClock} o.clock
 * @param {VisibilityQueue} o.queue
 * @param {number} [o.consumers]
 * @param {(body: object) => number|Error} o.work returns the work time in ms, or an Error to fail at once
 * @param {number|null} [o.heartbeatMs] extend visibility this often while working
 * @param {boolean} [o.releaseOnFailure] set visibility to 0 on failure (retry at once)
 * @param {number} [o.pollMs] wait when the queue had nothing visible
 * @param {number} [o.untilMs]
 * @returns {{effects: Map<string, number>, failures: number}}
 */
export function runConsumers({ clock, queue, consumers = 2, work, heartbeatMs = null, releaseOnFailure = false, pollMs = 1_000, untilMs = 600_000 }) {
  const effects = new Map();
  let failures = 0;
  const loop = () => {
    if (clock.now() >= untilMs) return;
    const [m] = queue.receive(1);
    if (!m) {
      clock.after(pollMs, loop);
      return;
    }
    const t = work(m.body);
    if (t instanceof Error) {
      failures++;
      if (releaseOnFailure) queue.changeVisibility(m.id, m.receipt, 0);
      clock.after(10, loop);
      return;
    }
    let beat = null;
    const tick = () => {
      if (queue.changeVisibility(m.id, m.receipt, queue.visibilityTimeoutMs)) beat = clock.after(heartbeatMs, tick);
    };
    if (heartbeatMs) beat = clock.after(heartbeatMs, tick);
    clock.after(t, () => {
      if (beat) clock.cancel(beat);
      effects.set(m.id, (effects.get(m.id) ?? 0) + 1); // the side effect (not idempotent)
      queue.delete(m.id, m.receipt);
      loop();
    });
  };
  for (let i = 0; i < consumers; i++) clock.after(i, loop);
  return { effects, get failures() { return failures; } };
}
