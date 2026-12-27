/**
 * Scaling, part 5: read receipts for big groups.
 *
 * In a one-to-one chat every read is pushed to the other person at once
 * (the ticks turn blue). Doing the same in a 1,000-member group is a storm:
 * each member who reads moves a watermark, and announcing every move to
 * every member costs readers x members events (about a million for one
 * message read by everybody). The aggregator changes two things:
 *
 *   1. Counts, not lists. The question a sender asks is "how many have read
 *      my message?". With every member's read watermark in a Fenwick tree
 *      indexed by watermark, "members with read >= seq" is a prefix sum:
 *      O(log n) per update and per query, whatever the group size.
 *   2. Coalescing. Watermark moves only mark the conversation dirty. Once
 *      per flush interval (1 s) one event per dirty conversation (more
 *      only when over 50 seqs changed) carries the new counts, so 999 reads within a
 *      minute become at most 60 events per interested sender, not 999.
 *
 * Small groups keep the per-read push (ReceiptTracker in receipts.js).
 * @module receipt-aggregation
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';

/** Binary indexed tree over counts at positions 1..n, growable. */
export class Fenwick {
  /** @param {number} [n=16] */
  constructor(n = 16) {
    this.tree = new Array(n + 1).fill(0);
  }

  /** @returns {number} capacity */
  get size() {
    return this.tree.length - 1;
  }

  #grow(min) {
    let n = this.size;
    while (n < min) n *= 2;
    // Rebuild from point values: O(n log n), amortised over the doublings.
    const values = [];
    for (let i = 1; i <= this.size; i++) values.push(this.prefix(i) - this.prefix(i - 1));
    this.tree = new Array(n + 1).fill(0);
    values.forEach((v, i) => {
      if (v !== 0) this.add(i + 1, v);
    });
  }

  /** @param {number} i 1-based @param {number} delta */
  add(i, delta) {
    if (i > this.size) this.#grow(i);
    for (; i <= this.size; i += i & -i) this.tree[i] += delta;
  }

  /** @param {number} i @returns {number} sum of positions 1..i */
  prefix(i) {
    let s = 0;
    for (i = Math.min(i, this.size); i > 0; i -= i & -i) s += this.tree[i];
    return s;
  }
}

/** Read counts per message for large groups, flushed in batches. */
export class ReadAggregator {
  /** @type {Map<string, {members: number, marks: Map<string, number>, tree: Fenwick, dirtyFrom: number, dirtyTo: number}>} */
  #convs = new Map();

  /**
   * @param {{clock?: {now(): number}, flushIntervalMs?: number, maxSeqsPerEvent?: number}} [options]
   */
  constructor({ clock = systemClock, flushIntervalMs = 1000, maxSeqsPerEvent = 50 } = {}) {
    this.clock = clock;
    this.flushIntervalMs = flushIntervalMs;
    this.maxSeqsPerEvent = maxSeqsPerEvent;
    this.lastFlush = clock.now();
    this.stats = { updates: 0, flushes: 0, events: 0 };
  }

  /**
   * Starts tracking a group: every member at watermark 0.
   * @param {string} conversationId
   * @param {string[]} members
   */
  track(conversationId, members) {
    const tree = new Fenwick();
    // Watermark w is stored at position w + 1 (positions start at 1).
    tree.add(1, members.length);
    this.#convs.set(conversationId, { members: members.length, marks: new Map(members.map((m) => [m, 0])), tree, dirtyFrom: Infinity, dirtyTo: 0 });
  }

  /**
   * A member read everything up to `seq`. Watermarks only move forward.
   * @param {string} conversationId
   * @param {string} user
   * @param {number} seq
   * @returns {boolean} true if the watermark moved
   */
  markRead(conversationId, user, seq) {
    const c = this.#convs.get(conversationId);
    if (!c || !c.marks.has(user)) return false;
    const old = c.marks.get(user);
    if (seq <= old) return false;
    c.marks.set(user, seq);
    c.tree.add(old + 1, -1);
    c.tree.add(seq + 1, 1);
    // Counts change for seqs old+1 .. seq.
    c.dirtyFrom = Math.min(c.dirtyFrom, old + 1);
    c.dirtyTo = Math.max(c.dirtyTo, seq);
    this.stats.updates++;
    return true;
  }

  /**
   * @param {string} conversationId
   * @param {number} seq
   * @returns {number} members whose read watermark is at least seq
   */
  readCount(conversationId, seq) {
    const c = this.#convs.get(conversationId);
    if (!c) return 0;
    return c.members - c.tree.prefix(seq);
  }

  /**
   * One event per dirty conversation, with the counts of the seqs that
   * changed, newest last. A longer range (somebody came back and read a
   * thousand messages) is split into events of at most `maxSeqsPerEvent`
   * seqs, the newest first; none is left out, or the senders of the older
   * messages would keep a wrong count. Clears the dirty marks.
   * @returns {{conversationId: string, counts: {seq: number, readBy: number}[]}[]}
   */
  flush() {
    const events = [];
    for (const [conversationId, c] of [...this.#convs].sort((a, b) => (a[0] < b[0] ? -1 : 1))) {
      if (c.dirtyTo === 0) continue;
      for (let to = c.dirtyTo; to >= c.dirtyFrom; to -= this.maxSeqsPerEvent) {
        const counts = [];
        for (let seq = Math.max(c.dirtyFrom, to - this.maxSeqsPerEvent + 1); seq <= to; seq++) counts.push({ seq, readBy: this.readCount(conversationId, seq) });
        events.push({ conversationId, counts });
      }
      c.dirtyFrom = Infinity;
      c.dirtyTo = 0;
    }
    this.lastFlush = this.clock.now();
    this.stats.flushes++;
    this.stats.events += events.length;
    return events;
  }

  /**
   * Flushes only if the interval has passed (call it from a timer or on
   * every update).
   * @returns {{conversationId: string, counts: object[]}[]} empty when not due
   */
  maybeFlush() {
    if (this.clock.now() - this.lastFlush < this.flushIntervalMs) return [];
    return this.flush();
  }
}
