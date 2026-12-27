/**
 * Scaling, part 1: message storage partitioned by conversation id.
 *
 * Every message belongs to exactly one conversation and every read is
 * "messages of conversation C after seq N", so the conversation id is the
 * partition key: one conversation lives on one partition and a read never
 * fans out. A consistent hash ring with virtual nodes maps conversation ids
 * to partitions, so adding a partition moves only the conversations the new
 * partition now owns.
 *
 * Each partition is a replica set of three: a leader, one synchronous
 * follower and one asynchronous follower. Only the leader allocates
 * sequence numbers, so `seq` is gap-free and totally ordered inside a
 * conversation without any cross-node coordination. A write is
 * acknowledged once the leader and the synchronous follower have it (two of
 * three), so a failover to that follower never loses an acknowledged
 * message.
 *
 * Fencing: every leader term has an epoch. A failover bumps the epoch and
 * the replicas refuse writes stamped with an older one, so a leader that
 * was only paused (GC, network partition) and wakes up believing it is
 * still in charge cannot hand out a sequence number the new leader also
 * hands out.
 *
 * Hot conversations: ordering inside a conversation needs one sequencer, so
 * a conversation cannot be split. A very busy conversation is instead
 * pinned to a partition of its own (`pin`), so it stops slowing down every
 * other conversation that hashed to the same partition.
 * @module partitioning
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { ChatError } from './errors.js';

/**
 * 32-bit FNV-1a with a murmur3 finaliser, so similar ids ("g1", "g2")
 * land far apart on the ring.
 * @param {string} s
 * @returns {number} unsigned 32-bit hash
 */
export function fnv1a32(s) {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

/** Consistent hash ring with virtual nodes. */
export class HashRing {
  /**
   * @param {string[]} [nodes]
   * @param {{vnodes?: number}} [options] points per node; more points, more even spread
   */
  constructor(nodes = [], { vnodes = 64 } = {}) {
    if (!Number.isInteger(vnodes) || vnodes < 1) throw new RangeError('vnodes must be a positive integer');
    this.vnodes = vnodes;
    /** @type {{hash: number, node: string}[]} sorted by hash */
    this.points = [];
    for (const n of nodes) this.add(n);
  }

  /** @param {string} node */
  add(node) {
    if (this.points.some((p) => p.node === node)) throw new Error(`node ${node} already on the ring`);
    for (let v = 0; v < this.vnodes; v++) this.points.push({ hash: fnv1a32(`${node}#${v}`), node });
    // Ties are broken by node name so the ring is the same whatever order nodes were added in.
    this.points.sort((a, b) => a.hash - b.hash || (a.node < b.node ? -1 : 1));
  }

  /** @param {string} node */
  remove(node) {
    this.points = this.points.filter((p) => p.node !== node);
  }

  /** @returns {string[]} the nodes, sorted */
  nodes() {
    return [...new Set(this.points.map((p) => p.node))].sort();
  }

  /**
   * The node that owns a key: the first point clockwise from the key's hash.
   * @param {string} key
   * @returns {string}
   */
  owner(key) {
    if (this.points.length === 0) throw new Error('empty ring');
    const h = fnv1a32(key);
    let lo = 0;
    let hi = this.points.length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.points[mid].hash < h) lo = mid + 1;
      else hi = mid;
    }
    return this.points[lo === this.points.length ? 0 : lo].node;
  }
}

/** A write stamped with an epoch older than the partition's current one. */
export class StaleEpochError extends Error {
  /** @param {string} partition @param {number} epoch @param {number} current */
  constructor(partition, epoch, current) {
    super(`partition ${partition}: epoch ${epoch} is stale (current ${current})`);
    this.name = 'StaleEpochError';
    this.status = 409;
  }
}

/** Replica roles inside a partition, by index after each failover. */
const SYNC = 1;
const ASYNC = 2;

/**
 * One replica: the conversations it has applied, and how far into the
 * partition log it is.
 */
class Replica {
  constructor(name) {
    this.name = name;
    this.applied = 0;
    this.up = true;
    /** @type {Map<string, {messages: object[], byClientId: Map<string, number>}>} */
    this.conversations = new Map();
  }

  conv(id) {
    let c = this.conversations.get(id);
    if (!c) this.conversations.set(id, (c = { messages: [], byClientId: new Map() }));
    return c;
  }

  apply(entry) {
    // A conversation that moved to another partition leaves a marker behind.
    if (entry.moved) {
      this.conversations.delete(entry.conversationId);
      return;
    }
    const c = this.conv(entry.conversationId);
    // Re-applying the same entry (a replay after a restart) must be harmless.
    if (c.messages.length >= entry.message.seq) return;
    c.messages.push(entry.message);
    c.byClientId.set(`${entry.message.sender}\u0000${entry.message.clientMsgId}`, entry.message.seq);
  }

  lastSeq(id) {
    return this.conversations.get(id)?.messages.length ?? 0;
  }
}

/** A replica set: leader + sync follower + async follower over one log. */
class Partition {
  constructor(id, replicas) {
    this.id = id;
    this.epoch = 1;
    /** @type {{conversationId: string, message?: object, epoch?: number, moved?: boolean}[]} */
    this.log = [];
    /** replicas[0] is the leader, [1] the sync follower, [2] the async follower. */
    this.replicas = Array.from({ length: replicas }, (_, i) => new Replica(`${id}/r${i}`));
    this.appends = 0;
  }

  get leader() {
    return this.replicas[0];
  }

  /** Applies the log to a replica up to `upTo` entries. */
  catchUp(replica, upTo = this.log.length) {
    while (replica.applied < upTo) replica.apply(this.log[replica.applied++]);
  }
}

/**
 * Messages, partitioned by conversation id and replicated three ways.
 */
export class PartitionedMessageStore {
  /** @type {Map<string, Partition>} */
  #partitions = new Map();
  /** @type {Map<string, string>} conversation id -> partition, for pinned (hot) conversations */
  #pins = new Map();
  /** @type {Map<string, string>} where each existing conversation lives now */
  #placement = new Map();

  /**
   * @param {object} [options]
   * @param {number|string[]} [options.partitions=8] a count (p0..pN-1) or explicit ids
   * @param {number} [options.vnodes=64]
   * @param {number} [options.replicas=3] at least 2: leader + sync follower
   * @param {{now(): number}} [options.clock]
   */
  constructor({ partitions = 8, vnodes = 64, replicas = 3, clock = systemClock } = {}) {
    if (!Number.isInteger(replicas) || replicas < 2) throw new RangeError('a partition needs at least 2 replicas (leader + sync follower)');
    const ids = Array.isArray(partitions) ? partitions : Array.from({ length: partitions }, (_, i) => `p${i}`);
    this.clock = clock;
    this.replicaCount = replicas;
    this.ring = new HashRing([], { vnodes });
    for (const id of ids) this.#addPartitionInternal(id);
  }

  #addPartitionInternal(id) {
    // Before anything changes: replacing a live partition would lose its messages.
    if (this.#partitions.has(id)) throw new Error(`partition ${id} already exists`);
    this.#partitions.set(id, new Partition(id, this.replicaCount));
    this.ring.add(id);
  }

  #partition(id) {
    const p = this.#partitions.get(id);
    if (!p) throw new Error(`unknown partition ${id}`);
    return p;
  }

  /** @returns {string[]} partition ids, sorted */
  partitions() {
    return [...this.#partitions.keys()].sort();
  }

  /**
   * Where a conversation lives: its pin, its current placement, or the ring.
   * @param {string} conversationId
   * @returns {string}
   */
  partitionOf(conversationId) {
    return this.#pins.get(conversationId) ?? this.#placement.get(conversationId) ?? this.ring.owner(conversationId);
  }

  /**
   * Appends a message on the conversation's partition leader. The leader
   * dedupes `(sender, clientMsgId)`, allocates the next `seq`, writes the
   * entry to the log and applies it to itself and the sync follower before
   * acknowledging. The async follower catches up later (`replicate`).
   * @param {string} conversationId
   * @param {string} sender
   * @param {{body: string, clientMsgId: string}} input
   * @param {{epoch?: number}} [fence] the writer's epoch; stale ones are refused
   * @returns {{message: object, duplicate: boolean, partition: string, epoch: number}}
   * @throws {StaleEpochError}
   */
  append(conversationId, sender, { body, clientMsgId }, { epoch } = {}) {
    const pid = this.partitionOf(conversationId);
    const p = this.#partition(pid);
    if (epoch !== undefined && epoch !== p.epoch) throw new StaleEpochError(pid, epoch, p.epoch);
    const alive = p.replicas.filter((r) => r.up).length;
    if (alive < 2) throw new ChatError(503, `partition ${pid} has no quorum`);
    const leader = p.leader;
    const c = leader.conv(conversationId);
    const existing = c.byClientId.get(`${sender}\u0000${clientMsgId}`);
    if (existing !== undefined) return { message: { ...c.messages[existing - 1] }, duplicate: true, partition: pid, epoch: p.epoch };
    const seq = c.messages.length + 1;
    const message = {
      id: `${conversationId}:${seq}`, conversationId, seq, sender, body, clientMsgId, sentAt: new Date(this.clock.now()).toISOString(),
    };
    p.log.push({ conversationId, message, epoch: p.epoch });
    p.catchUp(leader);
    p.catchUp(p.replicas[SYNC]);
    p.appends++;
    this.#placement.set(conversationId, pid);
    return { message: { ...message }, duplicate: false, partition: pid, epoch: p.epoch };
  }

  /**
   * Reads a page of a conversation.
   *
   * `replica: 'follower'` reads the async follower (cheap, spreads load, may
   * be stale). `minSeq` is the read-your-writes token: the highest seq the
   * caller has already seen (or written). A follower that has not reached
   * it sends the read to the leader instead of returning a history with the
   * caller's own message missing.
   * @param {string} conversationId
   * @param {{after?: number, limit?: number, replica?: 'leader'|'follower', minSeq?: number}} [options]
   * @returns {{messages: object[], hasMore: boolean, servedBy: string, lastSeq: number}}
   */
  read(conversationId, { after = 0, limit = 200, replica = 'leader', minSeq = 0 } = {}) {
    const p = this.#partition(this.partitionOf(conversationId));
    let r = p.leader;
    if (replica === 'follower') {
      const f = p.replicas[p.replicas.length - 1];
      if (f.up && f.lastSeq(conversationId) >= minSeq) r = f;
    }
    const all = r.conversations.get(conversationId)?.messages ?? [];
    const messages = all.slice(after, after + limit).map((m) => ({ ...m }));
    return { messages, hasMore: after + limit < all.length, servedBy: r.name, lastSeq: all.length };
  }

  /**
   * @param {string} conversationId
   * @returns {number} the newest seq, as the leader knows it
   */
  lastSeq(conversationId) {
    return this.#partition(this.partitionOf(conversationId)).leader.lastSeq(conversationId);
  }

  /**
   * Lets async followers catch up (in production: continuously, here on demand).
   * @param {string} [partitionId] all partitions when omitted
   * @param {number} [entries] at most this many entries per follower
   * @returns {void}
   */
  replicate(partitionId, entries = Infinity) {
    for (const p of partitionId ? [this.#partition(partitionId)] : this.#partitions.values()) {
      for (const r of p.replicas.slice(1)) if (r.up) p.catchUp(r, Math.min(p.log.length, r.applied + entries));
    }
  }

  /**
   * How many entries the async follower of a partition is behind.
   * @param {string} partitionId
   * @returns {number}
   */
  replicationLag(partitionId) {
    const p = this.#partition(partitionId);
    return p.log.length - p.replicas[p.replicas.length - 1].applied;
  }

  /**
   * A handle on the current leader, as a writer process would hold it. Its
   * `append` stamps the epoch it was created with, so a handle taken before
   * a failover is fenced off after it.
   * @param {string} partitionId
   * @returns {{partition: string, epoch: number, append: Function}}
   */
  leaderHandle(partitionId) {
    const p = this.#partition(partitionId);
    const epoch = p.epoch;
    const replica = p.leader;
    return {
      partition: partitionId,
      epoch,
      append: (conversationId, sender, input, { unfenced = false } = {}) => {
        if (!unfenced) return this.append(conversationId, sender, input, { epoch });
        // What a zombie leader does when nothing checks its epoch: it keeps
        // numbering on its own copy. Kept only to demonstrate the anomaly.
        const c = replica.conv(conversationId);
        const message = { id: `${conversationId}:${c.messages.length + 1}`, conversationId, seq: c.messages.length + 1, sender, ...input };
        c.messages.push(message);
        return { message: { ...message }, duplicate: false, partition: partitionId, epoch };
      },
    };
  }

  /**
   * The leader of a partition died: promote the sync follower (it has every
   * acknowledged entry), bump the epoch, let the async follower catch up and
   * become the new sync follower. The old leader is marked down; when it
   * returns (`recover`) it rejoins as the async follower.
   * @param {string} partitionId
   * @returns {{epoch: number, leader: string}}
   * @throws {ChatError} 503 when the sync follower is down too (nothing changes)
   */
  failover(partitionId) {
    const p = this.#partition(partitionId);
    const [old, sync, ...rest] = p.replicas;
    // A follower that is down may miss acknowledged entries, and promoting it
    // would cut them from the log. Unavailable until `recover` is better than lost.
    if (!sync.up) throw new ChatError(503, `partition ${partitionId} has no live follower to promote`);
    old.up = false;
    // Entries the dead leader logged but never got onto the sync follower
    // were never acknowledged; they are cut from the log (the client retries).
    p.log.length = sync.applied;
    p.epoch++;
    for (const r of rest) if (r.up) p.catchUp(r);
    p.replicas = [sync, ...rest, old];
    return { epoch: p.epoch, leader: sync.name };
  }

  /**
   * A replica that was down comes back and catches up from the log.
   * @param {string} partitionId
   * @returns {void}
   */
  recover(partitionId) {
    const p = this.#partition(partitionId);
    for (const r of p.replicas) {
      if (r.up) continue;
      // Its own copy may hold entries the new leader never had (zombie
      // writes): rebuild it from the authoritative log.
      r.conversations = new Map();
      r.applied = 0;
      r.up = true;
      p.catchUp(r);
    }
  }

  /**
   * Isolates a hot conversation on its own partition (created if needed).
   * The data moves with it; nothing else changes owner.
   * @param {string} conversationId
   * @param {string} partitionId
   * @returns {{from: string, to: string, messages: number}}
   */
  pin(conversationId, partitionId) {
    if (!this.#partitions.has(partitionId)) this.#partitions.set(partitionId, new Partition(partitionId, this.replicaCount));
    const from = this.partitionOf(conversationId);
    const moved = this.#move(conversationId, from, partitionId, { pin: true });
    return { from, to: partitionId, messages: moved };
  }

  /**
   * Adds a partition to the ring and moves the conversations it now owns:
   * copy (after the source is fully replicated), flip the placement, then
   * delete from the source. Pinned conversations stay where they are.
   * @param {string} partitionId a new id
   * @returns {{moved: number, total: number, movedPct: number}}
   * @throws {Error} if the partition exists (also one made by `pin`)
   */
  addPartition(partitionId) {
    this.#addPartitionInternal(partitionId);
    let moved = 0;
    const total = this.#placement.size;
    for (const [conv, from] of [...this.#placement]) {
      if (this.#pins.has(conv)) continue;
      const to = this.ring.owner(conv);
      if (to !== from) {
        this.#move(conv, from, to);
        moved++;
      }
    }
    return { moved, total, movedPct: total === 0 ? 0 : Math.round((moved / total) * 1000) / 10 };
  }

  #move(conversationId, fromId, toId, { pin = false } = {}) {
    const flip = (hasMessages) => {
      if (pin) this.#pins.set(conversationId, toId);
      if (hasMessages) this.#placement.set(conversationId, toId);
    };
    if (fromId === toId) {
      flip(false);
      return 0;
    }
    const from = this.#partition(fromId);
    const to = this.#partition(toId);
    this.replicate(fromId);
    const messages = from.leader.conversations.get(conversationId)?.messages ?? [];
    for (const message of messages) to.log.push({ conversationId, message, epoch: to.epoch });
    for (const r of to.replicas) if (r.up) to.catchUp(r);
    // Flip before deleting: the other way round, a read in between would be
    // sent to a source that no longer has the conversation.
    flip(messages.length > 0);
    from.log.push({ conversationId, moved: true });
    for (const r of from.replicas) if (r.up) from.catchUp(r);
    return messages.length;
  }

  /**
   * @returns {Record<string, number>} appends accepted per partition
   */
  appendsByPartition() {
    return Object.fromEntries(this.partitions().map((id) => [id, this.#partition(id).appends]));
  }

  /**
   * @returns {Record<string, number>} conversations per partition
   */
  conversationsByPartition() {
    const out = Object.fromEntries(this.partitions().map((id) => [id, 0]));
    for (const pid of this.#placement.values()) out[pid]++;
    return out;
  }

  /**
   * What each replica of a partition holds, leader first (for tests and operators).
   * @param {string} partitionId
   * @returns {{name: string, up: boolean, conversations: string[]}[]}
   */
  replicas(partitionId) {
    return this.#partition(partitionId).replicas.map((r) => ({ name: r.name, up: r.up, conversations: [...r.conversations.keys()].sort() }));
  }

  /**
   * @param {string} partitionId
   * @returns {number} the partition's current epoch
   */
  epochOf(partitionId) {
    return this.#partition(partitionId).epoch;
  }
}
