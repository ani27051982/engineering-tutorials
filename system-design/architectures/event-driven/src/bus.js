/**
 * A log-based event bus, the shape of Kafka, Pulsar or Kinesis, in memory.
 *
 * - A topic has N partitions; each partition is an append-only log of
 *   records with consecutive offsets.
 * - A record goes to `hash(key) mod N`, so all events with one key (one
 *   order) are in one partition, in the order they were appended. There is
 *   no order across partitions, and none across topics.
 * - A consumer group reads a set of topics. Its partitions are shared out
 *   among its members (round robin); each partition has exactly one owner
 *   in the group, which is what keeps per-key order on the consumer side.
 *   Every group has its own committed offsets, so groups are independent:
 *   a slow analytics group never slows down payments.
 * - Members join and leave; each change is a rebalance with a new
 *   generation. Positions go back to the committed offsets, so anything
 *   processed but not committed is delivered again (at-least-once). A
 *   commit from an older generation is refused (fencing a zombie member).
 * - Retention by record count; a group whose committed offset fell out of
 *   retention restarts at the oldest record and the gap is counted as lost.
 * - Replay: a group can seek back to the start and read everything again.
 * @module bus
 *
 * @author Animesh Kumar Dubey
 */

/** The key of a topic partition, `orders/3`. */
export const tpKey = (topic, partition) => `${topic}/${partition}`;

/**
 * FNV-1a over the key's UTF-16 code units, then the murmur3 finaliser so
 * that keys differing in one character spread over all partitions.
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

export class UnknownTopicError extends Error {}

/** The in-memory bus. */
export class EventBus {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {number} [o.retentionRecords] per partition
   */
  constructor({ clock, retentionRecords = Infinity }) {
    this.clock = clock;
    this.retentionRecords = retentionRecords;
    this.topics = new Map();
    this.groups = new Map();
    this.subscribers = new Map(); // topic -> Set of groups
    this.listeners = [];
    this.stats = { records: 0, bytes: 0, byTopic: {} };
  }

  /** Creates a topic (no-op if it exists). @param {string} name @param {number} [partitions=8] */
  createTopic(name, partitions = 8) {
    if (this.topics.has(name)) return this.topics.get(name);
    const t = { name, parts: [] };
    for (let i = 0; i < partitions; i++) t.parts.push({ first: 0, records: [], appended: 0 });
    this.topics.set(name, t);
    this.stats.byTopic[name] = { records: 0, bytes: 0 };
    return t;
  }

  /** @param {string} name */
  topic(name) {
    const t = this.topics.get(name);
    if (!t) throw new UnknownTopicError(`unknown topic ${name}`);
    return t;
  }

  /** @param {string} name @returns {number} */
  partitionCount(name) {
    return this.topic(name).parts.length;
  }

  /**
   * Grows a topic to `total` partitions. Keys are re-hashed for new
   * records, so a key may now land in another partition than its older
   * records: per-key order across the change is lost unless producers
   * drain first (see the ordering worked example).
   */
  addPartitions(name, total) {
    const t = this.topic(name);
    while (t.parts.length < total) t.parts.push({ first: 0, records: [], appended: 0 });
    for (const g of this.subscribers.get(name) ?? []) g.rebalance();
  }

  /**
   * Appends one record.
   * @param {string} topic
   * @param {string} key
   * @param {object} event
   * @param {{bytes?: number, partition?: number}} [o] `partition` overrides the hash (tests)
   * @returns {{topic: string, partition: number, offset: number, key: string, event: object, ts: number, bytes: number}}
   */
  publish(topic, key, event, { bytes = 0, partition } = {}) {
    const t = this.topic(topic);
    const p = partition ?? partitionFor(key, t.parts.length);
    const part = t.parts[p];
    const offset = part.first + part.records.length;
    const rec = { topic, partition: p, offset, key, event, ts: this.clock.now(), bytes };
    part.records.push(rec);
    part.appended++;
    if (part.records.length > this.retentionRecords) {
      const drop = part.records.length - this.retentionRecords;
      part.records.splice(0, drop);
      part.first += drop;
    }
    this.stats.records++;
    this.stats.bytes += bytes;
    const s = this.stats.byTopic[topic];
    s.records++;
    s.bytes += bytes;
    const groups = this.subscribers.get(topic);
    if (groups) for (const g of groups) g.notify(rec);
    for (const l of this.listeners) l(rec);
    return rec;
  }

  /** @param {(rec: object) => void} fn called after every append */
  onAppend(fn) {
    this.listeners.push(fn);
  }

  /** Next offset to be written. */
  endOffset(topic, p) {
    const part = this.topic(topic).parts[p];
    return part.first + part.records.length;
  }

  /** Oldest offset still held. */
  startOffset(topic, p) {
    return this.topic(topic).parts[p].first;
  }

  /** Records from `from`, at most `max`. */
  read(topic, p, from, max) {
    const part = this.topic(topic).parts[p];
    const i = Math.max(0, from - part.first);
    return part.records.slice(i, i + max);
  }

  /** Records appended per partition (for skew). */
  partitionSizes(topic) {
    return this.topic(topic).parts.map((p) => p.appended);
  }

  /** @param {string} name @returns {ConsumerGroup} */
  group(name) {
    let g = this.groups.get(name);
    if (!g) this.groups.set(name, (g = new ConsumerGroup(this, name)));
    return g;
  }
}

/** A consumer group: members, assignment, positions, committed offsets. */
export class ConsumerGroup {
  constructor(bus, name) {
    this.bus = bus;
    this.name = name;
    this.topics = [];
    this.members = new Map(); // id -> { id, assigned: [{topic, partition, key}], positions: Map, cursor }
    this.runners = new Map(); // id -> object with wake()
    this.committed = new Map();
    this.began = new Map(); // tpKey -> where the group started to read, until its first commit
    this.owner = new Map(); // tpKey -> member id
    this.generation = 0;
    this.stats = { rebalances: 0, fenced: 0, offsetResets: 0, lostRecords: 0, commits: 0 };
  }

  /** @param {string[]} topics */
  subscribe(topics) {
    for (const t of topics) {
      if (this.topics.includes(t)) continue;
      this.bus.topic(t);
      this.topics.push(t);
      let set = this.bus.subscribers.get(t);
      if (!set) this.bus.subscribers.set(t, (set = new Set()));
      set.add(this);
    }
    this.rebalance();
  }

  /** Every (topic, partition) of the group, in a stable order. */
  partitions() {
    const out = [];
    for (const t of this.topics) {
      const n = this.bus.partitionCount(t);
      for (let p = 0; p < n; p++) out.push({ topic: t, partition: p, key: tpKey(t, p) });
    }
    return out;
  }

  /** @param {string} id @returns {number} the new generation */
  join(id) {
    this.members.set(id, { id, assigned: [], positions: new Map(), cursor: 0 });
    this.rebalance();
    return this.generation;
  }

  /** @param {string} id */
  leave(id) {
    if (!this.members.delete(id)) return;
    this.rebalance();
  }

  /**
   * Round robin over the sorted member ids. Every member's positions go
   * back to the committed offsets: work done since the last commit will
   * be done again by whoever owns the partition now.
   */
  rebalance() {
    this.generation++;
    this.stats.rebalances++;
    const ids = [...this.members.keys()].sort();
    this.owner.clear();
    for (const m of this.members.values()) {
      m.assigned = [];
      m.positions = new Map();
      m.cursor = 0;
    }
    if (ids.length === 0) return;
    this.partitions().forEach((tp, i) => {
      const m = this.members.get(ids[i % ids.length]);
      m.assigned.push(tp);
      m.positions.set(tp.key, this.committedOffset(tp.topic, tp.partition));
      this.owner.set(tp.key, m.id);
    });
    for (const id of ids) this.runners.get(id)?.onRebalance?.(this.generation);
  }

  /**
   * The committed offset, or the oldest record for a new group. If
   * retention removed records the group never read, they are lost: count
   * them once and move on (Kafka's auto.offset.reset=earliest).
   */
  committedOffset(topic, p) {
    const key = tpKey(topic, p);
    const start = this.bus.startOffset(topic, p);
    const c = this.committed.get(key) ?? this.began.get(key);
    if (c === undefined) {
      this.began.set(key, start);
      return start;
    }
    if (c < start) {
      this.#lost(key, c, start);
      return start;
    }
    return c;
  }

  /** Counts the gap and commits its end, so that no rebalance counts it again. */
  #lost(key, from, start) {
    this.stats.offsetResets++;
    this.stats.lostRecords += start - from;
    this.committed.set(key, start);
  }

  /** Called by the bus on every append to a subscribed topic: wakes the owner. */
  notify(rec) {
    const id = this.owner.get(tpKey(rec.topic, rec.partition));
    if (id !== undefined) this.runners.get(id)?.wake();
  }

  /**
   * Up to `max` records from the member's partitions, taking them round
   * robin so one busy partition cannot starve the others.
   * @returns {object[]}
   */
  poll(id, max) {
    const m = this.members.get(id);
    if (!m || m.assigned.length === 0) return [];
    const out = [];
    const n = m.assigned.length;
    for (let k = 0; k < n && out.length < max; k++) {
      const tp = m.assigned[(m.cursor + k) % n];
      let pos = m.positions.get(tp.key);
      const start = this.bus.startOffset(tp.topic, tp.partition);
      if (pos < start) {
        this.#lost(tp.key, pos, start);
        pos = start;
      }
      const got = this.bus.read(tp.topic, tp.partition, pos, max - out.length);
      if (got.length) {
        m.positions.set(tp.key, pos + got.length);
        for (const r of got) out.push(r);
      }
    }
    m.cursor = (m.cursor + 1) % n;
    return out;
  }

  /** True when the member has records it has not fetched yet. */
  hasData(id) {
    const m = this.members.get(id);
    if (!m) return false;
    for (const tp of m.assigned) if (m.positions.get(tp.key) < this.bus.endOffset(tp.topic, tp.partition)) return true;
    return false;
  }

  /** Moves the member's fetch position back (a failed record is read again). */
  rewind(id, key, offset) {
    const m = this.members.get(id);
    if (m && m.positions.has(key) && m.positions.get(key) > offset) m.positions.set(key, offset);
  }

  /**
   * Commits next offsets. Refused (false) if the member is gone or the
   * commit comes from an older generation: a member that was presumed dead
   * and replaced must not move offsets under the new owner.
   * @param {string} id @param {number} generation @param {Map<string, number>} offsets
   */
  commit(id, generation, offsets) {
    if (generation !== this.generation || !this.members.has(id)) {
      this.stats.fenced++;
      return false;
    }
    for (const [key, off] of offsets) {
      if (this.owner.get(key) !== id) continue;
      if ((this.committed.get(key) ?? -1) < off) this.committed.set(key, off);
    }
    this.stats.commits++;
    return true;
  }

  /** Records appended but not committed, per partition. */
  lagByPartition() {
    return this.partitions().map((tp) => ({
      topic: tp.topic, partition: tp.partition,
      lag: this.bus.endOffset(tp.topic, tp.partition) - Math.max(this.committed.get(tp.key) ?? this.bus.startOffset(tp.topic, tp.partition), this.bus.startOffset(tp.topic, tp.partition)),
    }));
  }

  /** Total lag of the group (events). */
  lag() {
    let s = 0;
    for (const x of this.lagByPartition()) s += x.lag;
    return s;
  }

  /** Replay: forget the committed offsets and read every partition from its oldest record. */
  seekToBeginning() {
    for (const tp of this.partitions()) this.committed.set(tp.key, this.bus.startOffset(tp.topic, tp.partition));
    this.rebalance();
  }
}
