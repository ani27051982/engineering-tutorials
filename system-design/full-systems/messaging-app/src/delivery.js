/**
 * The device-side delivery buffer: exactly once, in order, per
 * conversation, whatever the network does.
 *
 * The server gives every message of a conversation a sequence number
 * (`seq`), and every copy it writes for one device carries `prev`: the seq
 * of the previous message of that conversation it wrote for THAT device
 * (0 for the first). So each device sees a chain, which works for devices
 * that joined late, members who were away from a group, and entries that
 * expired unread (the server re-links the chain past them). The sender's
 * own message enters its chain from the send acknowledgement.
 *
 *   seq <= last           duplicate (an ack was lost, the inbox sent it again): drop
 *   prev <= last          the gap before it is closed: deliver, then try the buffer
 *   otherwise             a message before it is still missing: hold it
 *
 * Decryption happens at delivery time, in order, so a sender-key
 * distribution carried by message 7 is always processed before message 8
 * that needs it, even if 8 arrived first.
 * @module delivery
 *
 * Author: Animesh Kumar Dubey
 */

export class DeliveryBuffer {
  constructor() {
    this.last = 0;
    this.pending = new Map();
    this.stats = { delivered: 0, duplicates: 0, heldMax: 0, reordered: 0 };
  }

  /**
   * Offers one entry; returns the entries now deliverable, in order.
   * @param {{seq: number, prev: number}} entry
   * @returns {object[]}
   */
  offer(entry) {
    if (entry.seq <= this.last || this.pending.has(entry.seq)) {
      this.stats.duplicates++;
      return [];
    }
    if (entry.prev > this.last) this.stats.reordered++;
    this.pending.set(entry.seq, entry);
    this.stats.heldMax = Math.max(this.stats.heldMax, this.pending.size);
    return this.drain();
  }

  /** Delivers every held entry whose gap is closed, lowest seq first. */
  drain() {
    const out = [];
    for (;;) {
      let next = null;
      for (const e of this.pending.values()) if (e.prev <= this.last && (next === null || e.seq < next.seq)) next = e;
      if (next === null) break;
      this.pending.delete(next.seq);
      this.last = next.seq;
      this.stats.delivered++;
      out.push(next);
    }
    return out;
  }

  /**
   * Everything up to `seq` is settled (an imported history has it, or it
   * will never come): go on from there.
   * @returns {object[]} entries that are deliverable now, in order
   */
  skipTo(seq) {
    this.last = Math.max(this.last, seq);
    for (const s of this.pending.keys()) if (s <= this.last) this.pending.delete(s);
    return this.drain();
  }

  /** The held entry with the lowest seq (null when none is held). */
  get lowestHeld() {
    let low = null;
    for (const e of this.pending.values()) if (low === null || e.seq < low.seq) low = e;
    return low;
  }

  /** Entries held behind a gap. */
  get held() {
    return this.pending.size;
  }
}
