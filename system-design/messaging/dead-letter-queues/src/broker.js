/**
 * An in-memory partitioned log (the shape of Kafka, Pulsar or Kinesis)
 * and consumer groups.
 *
 * - A topic has N partitions; a record goes to `hash(key) mod N`, so every
 *   message of one order is in one partition, in publish order. That order
 *   is what a retry design must not break, and what makes head-of-line
 *   blocking possible: a consumer reads a partition one record at a time.
 * - The lesson's topics: `orders` (the work), `orders.retry.5s`,
 *   `orders.retry.1m`, `orders.retry.10m` (retry tiers), `orders.redrive`
 *   (replays from the DLQ), `orders.rejected` (business outcomes) and
 *   `orders.dlq` (dead letters, partitioned by the same key).
 * - A consumer group shares a topic's partitions among its members (round
 *   robin); every membership change is a rebalance with a new generation.
 *   Positions go back to the committed offsets, so work done but not
 *   committed is done again (at least once), and a commit from an older
 *   generation is refused (a zombie member cannot move offsets).
 * @module broker
 *
 * Author: Animesh Kumar Dubey
 */

/**
 * FNV-1a over the key's UTF-16 code units, then the murmur3 finaliser so
 * keys that differ in one character spread over all partitions.
 * @param {string} key
 * @returns {number} unsigned 32-bit
 */
export function hashKey(key) {
  let h = 0x811c9dc5;
  for (let i = 0; i < key.length; i++) {
    h ^= key.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

/** @param {string} key @param {number} partitions @returns {number} */
export const partitionFor = (key, partitions) => hashKey(key) % partitions;

/** `orders/3` */
export const tp = (topic, partition) => `${topic}/${partition}`;

export class UnknownTopicError extends Error {}

/** The log. */
export class Broker {
  /** @param {{clock: {now(): number, after(ms: number, fn: () => void): object}}} o */
  constructor({ clock }) {
    this.clock = clock;
    this.topics = new Map();
    this.waiters = new Map(); // tp -> [fn]
    this.stats = { published: 0, byTopic: {} };
  }

  /** @param {string} name @param {number} partitions */
  createTopic(name, partitions) {
    if (!Number.isInteger(partitions) || partitions < 1) throw new RangeError('partitions must be a positive integer');
    if (this.topics.has(name)) return this.topics.get(name);
    const topic = { name, partitions: Array.from({ length: partitions }, () => []) };
    this.topics.set(name, topic);
    this.stats.byTopic[name] = { records: 0 };
    return topic;
  }

  #topic(name) {
    const t = this.topics.get(name);
    if (!t) throw new UnknownTopicError(`unknown topic ${name}`);
    return t;
  }

  /** @param {string} name @returns {number} */
  partitionCount(name) {
    return this.#topic(name).partitions.length;
  }

  /**
   * Appends a record. Waiting consumers are woken on the next tick (never
   * inside the producer's call stack).
   * @param {string} topic
   * @param {string} key
   * @param {object} value the message body
   * @param {object} [headers]
   * @returns {{topic: string, partition: number, offset: number, key: string, value: object, headers: object, ts: number}}
   */
  publish(topic, key, value, headers = {}) {
    const t = this.#topic(topic);
    const partition = partitionFor(String(key), t.partitions.length);
    const log = t.partitions[partition];
    const rec = { topic, partition, offset: log.length, key: String(key), value, headers, ts: this.clock.now() };
    log.push(rec);
    this.stats.published++;
    this.stats.byTopic[topic].records++;
    const k = tp(topic, partition);
    const list = this.waiters.get(k);
    if (list && list.length > 0) {
      this.waiters.delete(k);
      this.clock.after(0, () => {
        for (const fn of list) fn();
      });
    }
    return rec;
  }

  /** @returns {object|undefined} the record at `offset` */
  read(topic, partition, offset) {
    return this.#topic(topic).partitions[partition][offset];
  }

  /** @returns {number} the next offset to be written */
  endOffset(topic, partition) {
    return this.#topic(topic).partitions[partition].length;
  }

  /** Calls `fn` once, after the next record is appended to the partition. */
  waitFor(topic, partition, fn) {
    const k = tp(topic, partition);
    let list = this.waiters.get(k);
    if (!list) this.waiters.set(k, (list = []));
    list.push(fn);
  }

  /** @returns {number} records in a topic */
  size(topic) {
    return this.#topic(topic).partitions.reduce((a, p) => a + p.length, 0);
  }
}

/**
 * A consumer group on one topic: assignment, generations, committed offsets.
 */
export class ConsumerGroup {
  /** @param {Broker} broker @param {string} name @param {string} topic */
  constructor(broker, name, topic) {
    Object.assign(this, { broker, name, topic });
    this.members = new Map(); // id -> { onAssign(partitions, generation) }
    this.generation = 0;
    this.assignment = new Map(); // id -> partitions
    this.committed = new Map(); // partition -> offset
    this.stats = { rebalances: 0, fenced: 0, commits: 0 };
  }

  /** @param {string} id @param {(partitions: number[], generation: number) => void} onAssign */
  join(id, onAssign) {
    this.members.set(id, { onAssign });
    this.#rebalance();
  }

  /** @param {string} id (a clean leave or a session timeout) */
  leave(id) {
    if (this.members.delete(id)) this.#rebalance();
  }

  #rebalance() {
    this.generation++;
    this.stats.rebalances++;
    const n = this.broker.partitionCount(this.topic);
    const ids = [...this.members.keys()].sort();
    this.assignment = new Map(ids.map((id) => [id, []]));
    for (let p = 0; p < n && ids.length > 0; p++) this.assignment.get(ids[p % ids.length]).push(p);
    for (const id of ids) this.members.get(id).onAssign(this.assignment.get(id), this.generation);
  }

  /** @param {number} partition @returns {number} */
  position(partition) {
    return this.committed.get(partition) ?? 0;
  }

  /**
   * @param {number} generation the member's generation
   * @param {number} partition
   * @param {number} offset the next offset to read
   * @returns {boolean} false if fenced (an older generation)
   */
  commit(generation, partition, offset) {
    if (generation !== this.generation) {
      this.stats.fenced++;
      return false;
    }
    if (offset > this.position(partition)) this.committed.set(partition, offset);
    this.stats.commits++;
    return true;
  }

  /** @returns {number} records appended but not committed */
  lag() {
    let lag = 0;
    const n = this.broker.partitionCount(this.topic);
    for (let p = 0; p < n; p++) lag += this.broker.endOffset(this.topic, p) - this.position(p);
    return lag;
  }
}
