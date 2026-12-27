/**
 * Example 3: a content-addressed block store with SHA-256 de-duplication.
 *
 * A block's name is the SHA-256 of its bytes. Two identical blocks, in two
 * versions of one file or in files of two users, have the same name and
 * are stored once. That is what makes versioning cheap (version 2 of a
 * 1 GB file that changed one block costs one block, not 1 GB) and what
 * lets a client skip uploading blocks the server already has.
 *
 * The server never trusts a hash the client sends: it recomputes it.
 * Otherwise a client could upload garbage under the hash of somebody
 * else's block and corrupt every file that contains it.
 *
 * Blocks are reference-counted by the file versions that use them; a block
 * whose count drops to zero (a deleted version, an upload never committed)
 * is removed by `collectGarbage`. Production runs that as a background
 * job with a grace period (`graceMs`): a block only goes once it has had no
 * reference for that long, because a client that uploaded blocks and has
 * not committed yet (the two steps of the sync protocol) would otherwise
 * lose them between the upload and the commit.
 * @module blockstore
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { systemClock } from './clock.js';
import { StorageError } from './errors.js';

/** Hex SHA-256 names: 64 lower-case hex digits. */
export const HASH_PATTERN = /^[0-9a-f]{64}$/;

/**
 * @param {Uint8Array} data
 * @returns {string} lower-case hex SHA-256
 */
export function sha256(data) {
  return createHash('sha256').update(data).digest('hex');
}

/**
 * Forgets who sent which block for everything sent at or before `cutoff`.
 * Both services use it with the collector's own cutoff. A block sent later
 * than that is always still stored, so "you sent this, no need to send it
 * again" stays true and depends on nobody else.
 * @param {Map<string, Map<string, number>>} claims user -> hash -> time last sent
 * @param {number} cutoff
 */
export function dropOldClaims(claims, cutoff) {
  for (const [user, mine] of claims) {
    for (const [hash, at] of mine) if (at <= cutoff) mine.delete(hash);
    if (mine.size === 0) claims.delete(user);
  }
}

/** Stores each distinct block once, with a reference count. */
export class BlockStore {
  /** @type {Map<string, {data: Buffer, refs: number, zeroSince: number}>} */
  #blocks = new Map();

  /** @param {{clock?: {now(): number}}} [options] the clock dates "no references since" for the grace period */
  constructor({ clock = systemClock } = {}) {
    this.clock = clock;
    /** Blocks removed by garbage collection so far. */
    this.collected = 0;
    /** Block uploads received, including ones that were already stored. */
    this.puts = 0;
    /** Uploads that were already stored (de-duplicated on arrival). */
    this.duplicatePuts = 0;
    /** Bytes received over the wire. */
    this.bytesReceived = 0;
  }

  /**
   * Stores a block (or notes that it is already there).
   * @param {Uint8Array} data
   * @param {string} [claimedHash] what the client says the hash is
   * @returns {{hash: string, created: boolean}}
   * @throws {StorageError} 400 if the claimed hash does not match the content
   */
  put(data, claimedHash) {
    const hash = sha256(data);
    if (claimedHash !== undefined && claimedHash !== hash) throw new StorageError(400, 'block content does not match its hash');
    this.puts++;
    this.bytesReceived += data.length;
    const existing = this.#blocks.get(hash);
    if (existing) {
      this.duplicatePuts++;
      // An unreferenced block uploaded again is about to be committed:
      // restart its grace period so the collector does not take it now.
      if (existing.refs === 0) existing.zeroSince = this.clock.now();
      return { hash, created: false };
    }
    // Copy: the caller's buffer may be a view into a larger one it reuses.
    this.#blocks.set(hash, { data: Buffer.from(data), refs: 0, zeroSince: this.clock.now() });
    return { hash, created: true };
  }

  /**
   * @param {string} hash
   * @returns {boolean}
   */
  has(hash) {
    return this.#blocks.has(hash);
  }

  /**
   * @param {string} hash
   * @returns {Buffer|null}
   */
  get(hash) {
    return this.#blocks.get(hash)?.data ?? null;
  }

  /**
   * @param {string} hash
   * @returns {number} the block's length in bytes
   * @throws {StorageError} 400 if the block is unknown
   */
  size(hash) {
    const b = this.#blocks.get(hash);
    if (!b) throw new StorageError(400, `unknown block ${hash}`);
    return b.data.length;
  }

  /**
   * Adds one reference (a file version now uses the block).
   * @param {string} hash
   * @returns {number} the new count
   */
  retain(hash) {
    const b = this.#blocks.get(hash);
    if (!b) throw new StorageError(400, `unknown block ${hash}`);
    return ++b.refs;
  }

  /**
   * Drops one reference.
   * @param {string} hash
   * @returns {number} the new count
   */
  release(hash) {
    const b = this.#blocks.get(hash);
    if (!b || b.refs === 0) throw new Error(`release of unreferenced block ${hash}`);
    if (--b.refs === 0) b.zeroSince = this.clock.now();
    return b.refs;
  }

  /**
   * @param {string} hash
   * @returns {number} references (0 for unknown blocks)
   */
  refs(hash) {
    return this.#blocks.get(hash)?.refs ?? 0;
  }

  /**
   * Removes blocks no version references.
   * @param {{graceMs?: number}} [options] only remove blocks that have had no
   *   reference for at least this long (0: every unreferenced block)
   * @returns {number} blocks removed
   */
  collectGarbage({ graceMs = 0 } = {}) {
    const cutoff = this.clock.now() - graceMs;
    let n = 0;
    for (const [hash, b] of this.#blocks) {
      if (b.refs === 0 && b.zeroSince <= cutoff) {
        this.#blocks.delete(hash);
        n++;
      }
    }
    this.collected += n;
    return n;
  }

  /** @returns {{blocks: number, storedBytes: number, puts: number, duplicatePuts: number, bytesReceived: number}} */
  stats() {
    let storedBytes = 0;
    for (const b of this.#blocks.values()) storedBytes += b.data.length;
    return { blocks: this.#blocks.size, storedBytes, puts: this.puts, duplicatePuts: this.duplicatePuts, bytesReceived: this.bytesReceived };
  }
}
