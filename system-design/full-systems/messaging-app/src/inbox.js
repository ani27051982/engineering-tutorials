/**
 * Store-and-forward: one inbox per DEVICE, sharded by USER id.
 *
 * The server keeps a message only until every recipient device has it.
 * Each copy is an inbox entry (who it is for, conversation, seq, prev, who
 * sent it, a ciphertext); the device fetches entries oldest first, and when
 * it acknowledges them they are DELETED. An entry nobody fetches expires
 * after a TTL (30 days here, shorter for disappearing messages). So the
 * inbox is small: it holds only what is in flight to offline devices, not
 * the history, which lives on the devices.
 *
 * Bodies: a pairwise ciphertext belongs to one entry; a sender-key group
 * ciphertext is shared by every member device's entry, so it is stored
 * once with a reference count (table `message_bodies`) and freed when the
 * last device acknowledges.
 *
 * The store never sees plaintext: entries hold base64 ciphertext and
 * routing metadata only. A test scans every byte it holds for the
 * plaintexts the clients sent.
 * @module inbox
 *
 * Author: Animesh Kumar Dubey
 */

import { HashRing } from './partitioning.js';

export const DEFAULT_TTL_MS = 30 * 24 * 3600 * 1000;

export class InboxStore {
  /**
   * @param {object} [o]
   * @param {number} [o.shards]
   * @param {number} [o.ttlMs]
   */
  constructor({ shards = 4, ttlMs = DEFAULT_TTL_MS } = {}) {
    this.ttlMs = ttlMs;
    this.ring = new HashRing(Array.from({ length: shards }, (_, i) => `inbox-${i}`));
    this.shardData = new Map(this.ring.shards.map((s) => [s, new Map()])); // shard -> deviceId -> Map(id -> entry)
    this.bodies = new Map(); // bodyId -> {data, refs}
    this.nextId = 1;
    this.nextBody = 1;
    this.stats = { written: 0, acked: 0, expired: 0, bytesWritten: 0, maxDepth: 0, depth: 0, bodyBytes: 0 };
    this.writesByShard = Object.fromEntries(this.ring.shards.map((s) => [s, 0]));
  }

  /** The shard that holds a user's inboxes. */
  shardOf(userId) {
    return this.ring.owner(userId);
  }

  #deviceMap(userId, deviceId, create) {
    const shard = this.shardData.get(this.shardOf(userId));
    let m = shard.get(deviceId);
    if (!m && create) {
      m = new Map();
      shard.set(deviceId, m);
    }
    return m;
  }

  /** Stores a body shared by several entries; returns its id. */
  putBody(data) {
    const id = `b${this.nextBody++}`;
    this.bodies.set(id, { data, refs: 0 });
    this.stats.bodyBytes += data.length;
    this.stats.bytesWritten += data.length;
    return id;
  }

  #unref(bodyId) {
    const b = this.bodies.get(bodyId);
    if (!b) return;
    if (--b.refs <= 0) {
      this.bodies.delete(bodyId);
      this.stats.bodyBytes -= b.data.length;
    }
  }

  /**
   * Appends one entry for one device.
   * @param {object} entry {userId, deviceId, type, conversationId?, seq?, prev?, from, sharedBody?, own?, meta?, serverTs, ttlMs?}
   * @returns {object} the stored entry (with id and expiresAt)
   */
  append(entry) {
    const e = { ...entry, id: `e${this.nextId++}`, expiresAt: entry.serverTs + (entry.ttlMs ?? this.ttlMs) };
    delete e.ttlMs;
    if (e.sharedBody) this.bodies.get(e.sharedBody).refs++;
    this.#deviceMap(e.userId, e.deviceId, true).set(e.id, e);
    this.stats.written++;
    this.stats.depth++;
    this.stats.maxDepth = Math.max(this.stats.maxDepth, this.stats.depth);
    if (e.own) {
      this.stats.bytesWritten += e.own.length;
      this.stats.bodyBytes += e.own.length;
    }
    this.writesByShard[this.shardOf(e.userId)]++;
    return e;
  }

  /**
   * Oldest entries of one device, not removed (a device that crashes before
   * its ack gets them again).
   * @returns {object[]} entries with `shared` resolved
   */
  fetch(userId, deviceId, max = 100) {
    const m = this.#deviceMap(userId, deviceId, false);
    if (!m) return [];
    const out = [];
    for (const e of m.values()) {
      if (out.length >= max) break;
      out.push(e.sharedBody ? { ...e, shared: this.bodies.get(e.sharedBody)?.data ?? null } : e);
    }
    return out;
  }

  /** @returns {object|undefined} one entry */
  get(userId, deviceId, id) {
    return this.#deviceMap(userId, deviceId, false)?.get(id);
  }

  /** Deletes acknowledged entries; returns those that existed. */
  ack(userId, deviceId, ids) {
    const m = this.#deviceMap(userId, deviceId, false);
    const out = [];
    if (!m) return out;
    for (const id of ids) {
      const e = m.get(id);
      if (!e) continue;
      m.delete(id);
      this.#drop(e);
      this.stats.acked++;
      out.push(e);
    }
    if (m.size === 0) this.shardData.get(this.shardOf(userId)).delete(deviceId);
    return out;
  }

  #drop(e) {
    this.stats.depth--;
    if (e.sharedBody) this.#unref(e.sharedBody);
    if (e.own) this.stats.bodyBytes -= e.own.length;
  }

  /** Removes every entry of a device (device unlinked). */
  dropDevice(userId, deviceId) {
    const m = this.#deviceMap(userId, deviceId, false);
    if (!m) return 0;
    for (const e of m.values()) this.#drop(e);
    this.shardData.get(this.shardOf(userId)).delete(deviceId);
    return m.size;
  }

  /**
   * Deletes entries past their TTL; returns them (oldest first per device).
   * A group entry with a body of its own carries the sender's key for this
   * device, and every later message of that sender needs it: when only the
   * disappearing timer ran out, the message goes and the key stays, for the
   * normal TTL.
   */
  expire(now) {
    const out = [];
    for (const shard of this.shardData.values()) {
      for (const [deviceId, m] of shard) {
        for (const e of m.values()) {
          if (e.expiresAt > now) continue;
          if (e.sharedBody && e.own && e.serverTs + this.ttlMs > now) {
            this.#unref(e.sharedBody);
            Object.assign(e, { sharedBody: null, keyOnly: true, expiresAt: e.serverTs + this.ttlMs });
            continue;
          }
          m.delete(e.id);
          this.#drop(e);
          this.stats.expired++;
          out.push(e);
        }
        if (m.size === 0) shard.delete(deviceId);
      }
    }
    return out;
  }

  /** The next entry of the same device and conversation after `seq` (for re-linking). */
  nextInChain(userId, deviceId, conversationId, seq) {
    const m = this.#deviceMap(userId, deviceId, false);
    if (!m) return null;
    let best = null;
    for (const e of m.values()) if (e.conversationId === conversationId && e.seq > seq && (best === null || e.seq < best.seq)) best = e;
    return best;
  }

  /** Entries waiting for one device. */
  depthOf(userId, deviceId) {
    return this.#deviceMap(userId, deviceId, false)?.size ?? 0;
  }

  /** Entries per shard right now. */
  depthByShard() {
    const out = {};
    for (const [s, shard] of this.shardData) {
      let n = 0;
      for (const m of shard.values()) n += m.size;
      out[s] = n;
    }
    return out;
  }

  /** Every stored byte (for the "no plaintext on the server" test). */
  *allBytes() {
    for (const b of this.bodies.values()) yield b.data;
    for (const shard of this.shardData.values()) for (const m of shard.values()) for (const e of m.values()) yield Buffer.from(JSON.stringify({ ...e, sharedBody: undefined }));
  }

  /**
   * Adds a shard and moves the inboxes of the users it now owns (a real
   * move copies, double-reads during the copy, then deletes; here it is one
   * step). Returns how many devices and entries moved.
   */
  addShard() {
    const name = `inbox-${this.ring.shards.length}`;
    const next = this.ring.with(name);
    this.shardData.set(name, new Map());
    this.writesByShard[name] = 0;
    let devices = 0;
    let entries = 0;
    let total = 0;
    for (const shard of this.shardData.values()) for (const m of shard.values()) total += m.size;
    for (const [s, shard] of this.shardData) {
      for (const [deviceId, m] of [...shard]) {
        const userId = m.values().next().value?.userId;
        if (!userId || next.owner(userId) === s) continue;
        shard.delete(deviceId);
        this.shardData.get(next.owner(userId)).set(deviceId, m);
        devices++;
        entries += m.size;
      }
    }
    this.ring = next;
    return { shard: name, devicesMoved: devices, entriesMoved: entries, entriesTotal: total };
  }
}
