/**
 * The dead-letter queue: a partitioned topic (`orders.dlq`, keyed like the
 * source, so a redrive keeps per-key order and its workers can share the
 * partitions) plus an index of envelopes for inspection.
 *
 * The envelope keeps everything needed to understand and replay a failure
 * without the original topic, which may have expired by then:
 *
 *   dlqId, messageId, idempotencyKey, key
 *   source        {topic, partition, offset} of the original record
 *   payload       the original body, untouched
 *   headers       the original headers (x-request-id, producer, schema)
 *   error         {kind, class, message, stackHash} of the last failure
 *   attempts      every failed attempt: {at, where, class, message}
 *   firstFailureAt, lastFailureAt, deadLetteredAt
 *   consumer      name and version of the code that gave up
 *   status        open | replaying | replayed | discarded | evicted | expired
 *
 * Limits: `maxEntries` (size) evicts the oldest open entry to the archive,
 * and `maxAgeMs` (retention) expires open entries; both are counted,
 * because a dead letter that silently disappears is a lost message.
 * @module dlq
 *
 * Author: Animesh Kumar Dubey
 */

import { classify, errorClass, stackHash } from './errors.js';

export const DLQ_TOPIC = 'orders.dlq';
const DAY = 86_400_000;

const pad = (n) => String(n).padStart(6, '0');

export class DeadLetterQueue {
  /**
   * @param {object} o
   * @param {import('./broker.js').Broker} o.broker
   * @param {object} o.clock
   * @param {number} [o.partitions]
   * @param {number} [o.maxEntries] open entries kept; the oldest beyond this is evicted
   * @param {number} [o.maxAgeMs] retention of open entries
   * @param {{name: string, version: string}} [o.consumer]
   */
  constructor({ broker, clock, partitions = 8, maxEntries = Infinity, maxAgeMs = 14 * DAY, consumer = { name: 'order-processor', version: 'v1' } }) {
    Object.assign(this, { broker, clock, maxEntries, maxAgeMs, consumer });
    broker.createTopic(DLQ_TOPIC, partitions);
    this.entries = new Map(); // dlqId -> entry
    this.open = new Map(); // dlqId -> entry, oldest first (Map keeps insertion order)
    this.seq = 0;
    this.stats = { added: 0, reopened: 0, replayed: 0, discarded: 0, evicted: 0, expired: 0, byKind: {}, byClass: {} };
  }

  /**
   * Dead-letters a record.
   * @param {object} rec the record that failed (from any topic)
   * @param {Error} err the last error
   * @param {object[]} attempts the attempt history, the last failure included
   * @returns {object} the entry
   */
  add(rec, err, attempts) {
    const now = this.clock.now();
    const kind = classify(err);
    const error = { kind, class: errorClass(err), message: String(err?.message ?? err).slice(0, 300), stackHash: stackHash(err) };
    this.stats.byKind[kind] = (this.stats.byKind[kind] ?? 0) + 1;
    this.stats.byClass[error.class] = (this.stats.byClass[error.class] ?? 0) + 1;
    // A failed redrive reopens the entry it came from instead of making a new one.
    const again = rec.headers['redrive-of'] && this.entries.get(rec.headers['redrive-of']);
    if (again) {
      Object.assign(again, { status: 'open', error, attempts, lastFailureAt: now, deadLetteredAt: now, redrives: again.redrives + 1, payload: rec.value });
      this.open.delete(again.dlqId);
      this.open.set(again.dlqId, again);
      this.stats.reopened++;
      this.#enforceSize();
      return again;
    }
    const src = rec.headers.source ?? { topic: rec.topic, partition: rec.partition, offset: rec.offset };
    const { attempts: _a, source: _s, 'not-before': _n, 'first-failure-at': _f, 'redrive-of': _r, 'redrive-job': _j, ...headers } = rec.headers;
    const entry = {
      dlqId: `dlq-${pad(++this.seq)}`,
      messageId: rec.headers['message-id'],
      idempotencyKey: rec.headers['idempotency-key'],
      key: rec.key,
      source: src,
      payload: rec.value,
      headers,
      error,
      attempts,
      firstFailureAt: attempts[0]?.at ?? now,
      lastFailureAt: now,
      deadLetteredAt: now,
      consumer: { ...this.consumer },
      status: 'open',
      redrives: 0,
    };
    this.entries.set(entry.dlqId, entry);
    this.open.set(entry.dlqId, entry);
    const ref = this.broker.publish(DLQ_TOPIC, rec.key, { dlqId: entry.dlqId }, { 'message-id': entry.messageId });
    entry.dlq = { partition: ref.partition, offset: ref.offset };
    this.stats.added++;
    this.#enforceSize();
    return entry;
  }

  #enforceSize() {
    while (this.open.size > this.maxEntries) {
      const oldest = this.open.values().next().value;
      this.#close(oldest, 'evicted');
      this.stats.evicted++;
    }
  }

  #close(entry, status) {
    entry.status = status;
    entry.closedAt = this.clock.now();
    this.open.delete(entry.dlqId);
  }

  /** Expires open entries older than the retention. @returns {number} expired now */
  expire() {
    const cutoff = this.clock.now() - this.maxAgeMs;
    let n = 0;
    for (const e of this.open.values()) {
      if (e.deadLetteredAt > cutoff) break; // insertion order is age order: a reopened entry moves to the end
      this.#close(e, 'expired');
      n++;
    }
    this.stats.expired += n;
    return n;
  }

  /** @param {string} id @returns {object|undefined} */
  get(id) {
    return this.entries.get(id);
  }

  /** Marks entries a redrive has published (status written with the redrive's commit). */
  markReplaying(id, jobId) {
    const e = this.entries.get(id);
    if (e && e.status === 'open') {
      e.status = 'replaying';
      e.job = jobId;
      this.open.delete(id);
    }
  }

  /** The replay succeeded. */
  markReplayed(id) {
    const e = this.entries.get(id);
    if (!e || e.status === 'replayed') return;
    if (e.status === 'open') this.open.delete(id);
    e.status = 'replayed';
    e.closedAt = this.clock.now();
    this.stats.replayed++;
  }

  /** An operator decided the message is not worth replaying. @returns {object|undefined} */
  discard(id) {
    const e = this.entries.get(id);
    if (!e || (e.status !== 'open' && e.status !== 'evicted' && e.status !== 'expired')) return undefined;
    this.#close(e, 'discarded');
    this.stats.discarded++;
    return e;
  }

  /** Open entries. */
  get depth() {
    return this.open.size;
  }

  /** @returns {number} ms since the oldest open entry was dead-lettered (0 when empty) */
  oldestAgeMs() {
    let oldest = Infinity;
    for (const e of this.open.values()) if (e.deadLetteredAt < oldest) oldest = e.deadLetteredAt;
    return oldest === Infinity ? 0 : this.clock.now() - oldest;
  }

  /**
   * @param {{status?: string, kind?: string, errorClass?: string, stackHash?: string, key?: string}} [filter]
   * @returns {(entry: object) => boolean}
   */
  static matcher({ status = 'open', kind, errorClass: cls, stackHash: sh, key } = {}) {
    return (e) => (status === 'any' || e.status === status) && (!kind || e.error.kind === kind) && (!cls || e.error.class === cls) && (!sh || e.error.stackHash === sh) && (!key || e.key === key);
  }

  /**
   * @param {object} [filter] see matcher
   * @param {{limit?: number}} [o]
   * @returns {{total: number, entries: object[]}}
   */
  list(filter = {}, { limit = 50 } = {}) {
    const match = DeadLetterQueue.matcher(filter);
    const source = (filter.status ?? 'open') === 'open' ? this.open.values() : this.entries.values();
    let total = 0;
    const entries = [];
    for (const e of source) {
      if (!match(e)) continue;
      total++;
      if (entries.length < limit) entries.push(e);
    }
    return { total, entries };
  }

  /**
   * Open entries grouped by fingerprint, biggest group first: the first
   * thing to look at during an incident.
   * @returns {{kind: string, class: string, stackHash: string, count: number, keys: number, oldestAt: number, sample: string}[]}
   */
  summary() {
    const groups = new Map();
    for (const e of this.open.values()) {
      const id = `${e.error.kind}|${e.error.class}|${e.error.stackHash}`;
      let g = groups.get(id);
      if (!g) groups.set(id, (g = { kind: e.error.kind, class: e.error.class, stackHash: e.error.stackHash, count: 0, keySet: new Set(), oldestAt: e.deadLetteredAt, sample: e.error.message }));
      g.count++;
      g.keySet.add(e.key);
      g.oldestAt = Math.min(g.oldestAt, e.deadLetteredAt);
    }
    return [...groups.values()]
      .map(({ keySet, ...g }) => ({ ...g, keys: keySet.size }))
      .sort((a, b) => b.count - a.count || (a.stackHash < b.stackHash ? -1 : 1));
  }

  /** Entries per DLQ partition (open ones). */
  perPartition() {
    const n = this.broker.partitionCount(DLQ_TOPIC);
    const out = new Array(n).fill(0);
    for (const e of this.open.values()) out[e.dlq.partition]++;
    return out;
  }
}
