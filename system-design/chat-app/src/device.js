/**
 * Scaling, part 3: the client half of the delivery guarantee.
 *
 * End to end, delivery is at least once: the server pushes live, replays
 * from a cursor after every reconnect, and a sender retries until it gets
 * an acknowledgement. At least once means the same message can arrive
 * twice (a replay overlapping a live push, a retried send) and messages
 * can arrive out of order (two paths, different delays). The device turns
 * that into "each message exactly once, in conversation order" for the app:
 *
 *   dedupe    a message id is (conversation, seq); anything at or below the
 *             conversation's cursor, or already held, is dropped.
 *   ordering  a message above cursor + 1 is held back until the gap fills
 *             (from the replay, or from an explicit gap fetch), then the
 *             held run is released in order.
 *
 * Only per-conversation order is promised. Two conversations are
 * independent, which is what lets them live on different partitions.
 *
 * OutgoingQueue is the sender side: every message gets a client id once,
 * stays queued until acknowledged, and is resent with the same id after a
 * reconnect, so the store's dedupe turns retries into one stored message.
 * The id holds a random part per queue: a counter alone starts at 1 again when
 * the app restarts, and the store would take a new message for an old retry.
 * @module device
 *
 * @author Animesh Kumar Dubey
 */

import { randomBytes } from 'node:crypto';

/** One device's receive side. */
export class DeviceClient {
  /** @type {Map<string, number>} conversation -> highest seq delivered to the app with no gap */
  #cursor = new Map();
  /** @type {Map<string, Map<number, object>>} conversation -> seq -> held message */
  #held = new Map();
  /** @type {Set<string>} ids seen, only used when ordering is off */
  #seen = new Set();

  /**
   * @param {string} user
   * @param {string} device
   * @param {object} [options]
   * @param {(message: object) => void} [options.onDeliver] the app
   * @param {boolean} [options.ordering=true] hold back out-of-order messages (off only to show the anomaly)
   * @param {boolean} [options.dedupe=true] drop repeats (off only to show the anomaly)
   */
  constructor(user, device, { onDeliver = () => {}, ordering = true, dedupe = true } = {}) {
    this.user = user;
    this.device = device;
    this.onDeliver = onDeliver;
    this.ordering = ordering;
    this.dedupe = dedupe;
    /** inbox position returned by the last completed resume */
    this.inboxCursor = 0;
    this.stats = { delivered: 0, duplicates: 0, heldBack: 0 };
  }

  /**
   * Starts a conversation the device joined late at `seq` (it will not get
   * anything older).
   * @param {string} conversationId
   * @param {number} seq last seq before the join
   */
  joinAt(conversationId, seq) {
    if (!this.#cursor.has(conversationId)) this.#cursor.set(conversationId, seq);
  }

  /**
   * Takes one message from any path (live push, replay, send ack, gap fetch).
   * @param {{conversationId: string, seq: number}} message
   * @returns {'delivered'|'duplicate'|'held'}
   */
  receive(message) {
    const conv = message.conversationId;
    const cursor = this.#cursor.get(conv) ?? 0;
    if (!this.ordering) {
      const id = `${conv}:${message.seq}`;
      if (this.dedupe && this.#seen.has(id)) return this.#dup();
      this.#seen.add(id);
      this.#cursor.set(conv, Math.max(cursor, message.seq));
      this.#deliver(message);
      return 'delivered';
    }
    if (message.seq <= cursor && this.dedupe) return this.#dup();
    if (message.seq <= cursor) {
      this.#deliver(message);
      return 'delivered';
    }
    if (message.seq > cursor + 1) {
      let held = this.#held.get(conv);
      if (!held) this.#held.set(conv, (held = new Map()));
      if (held.has(message.seq)) return this.#dup();
      held.set(message.seq, message);
      this.stats.heldBack++;
      return 'held';
    }
    this.#cursor.set(conv, message.seq);
    this.#deliver(message);
    // Release the run of held messages that is now contiguous.
    const held = this.#held.get(conv);
    if (held) {
      let next = message.seq + 1;
      while (held.has(next)) {
        const m = held.get(next);
        held.delete(next);
        this.#cursor.set(conv, next);
        this.#deliver(m);
        next++;
      }
      if (held.size === 0) this.#held.delete(conv);
    }
    return 'delivered';
  }

  #deliver(message) {
    this.stats.delivered++;
    this.onDeliver(message);
  }

  #dup() {
    this.stats.duplicates++;
    return 'duplicate';
  }

  /**
   * @param {string} conversationId
   * @returns {number} highest seq delivered with no gap (0 = none)
   */
  cursor(conversationId) {
    return this.#cursor.get(conversationId) ?? 0;
  }

  /** @returns {Record<string, number>} every conversation's cursor, for a resume request */
  cursors() {
    return Object.fromEntries(this.#cursor);
  }

  /**
   * Holes the device is waiting on: fetch (after, upTo] of each conversation.
   * @returns {{conversationId: string, after: number, upTo: number}[]}
   */
  gaps() {
    const out = [];
    for (const [conv, held] of this.#held) {
      const first = Math.min(...held.keys());
      out.push({ conversationId: conv, after: this.cursor(conv), upTo: first - 1 });
    }
    return out.sort((a, b) => (a.conversationId < b.conversationId ? -1 : 1));
  }

  /** @returns {number} messages held back, waiting for a gap */
  get heldCount() {
    let n = 0;
    for (const h of this.#held.values()) n += h.size;
    return n;
  }
}

/** One device's send side: queued until acknowledged, resent with the same id. */
export class OutgoingQueue {
  /** @type {Map<string, {conversationId: string, body: string, clientMsgId: string, attempts: number, firstAt: number}>} */
  #pending = new Map();
  #n = 0;

  /**
   * @param {string} device first part of the client ids, so two devices of a sender never clash
   * @param {{session?: string}} [options] second part, random per app start (fixed in tests and golden files)
   */
  constructor(device, { session = randomBytes(6).toString('hex') } = {}) {
    this.device = device;
    this.session = session;
  }

  /**
   * @param {string} conversationId
   * @param {string} body
   * @param {number} [at] when the user pressed send
   * @returns {{conversationId: string, body: string, clientMsgId: string}}
   */
  enqueue(conversationId, body, at = 0) {
    const clientMsgId = `${this.device}-${this.session}-${++this.#n}`;
    const item = { conversationId, body, clientMsgId, attempts: 0, firstAt: at };
    this.#pending.set(clientMsgId, item);
    return { conversationId, body, clientMsgId };
  }

  /**
   * Marks an attempt (initial send or retry).
   * @param {string} clientMsgId
   * @returns {number} attempts so far
   */
  attempt(clientMsgId) {
    const item = this.#pending.get(clientMsgId);
    if (!item) return 0;
    return ++item.attempts;
  }

  /**
   * The server acknowledged it (possibly as a duplicate of an earlier try).
   * @param {string} clientMsgId
   * @returns {boolean} false if it was not pending (a late second ack)
   */
  ack(clientMsgId) {
    return this.#pending.delete(clientMsgId);
  }

  /** @returns {{conversationId: string, body: string, clientMsgId: string, attempts: number, firstAt: number}[]} oldest first */
  unacked() {
    return [...this.#pending.values()].map((i) => ({ ...i }));
  }

  /** @returns {number} */
  get size() {
    return this.#pending.size;
  }
}
