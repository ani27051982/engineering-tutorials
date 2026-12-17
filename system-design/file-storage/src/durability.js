/**
 * Block storage durability: 3-way replication against Reed-Solomon erasure
 * coding (6 data + 3 parity fragments), placed across failure domains.
 *
 *   replication n=3   every block is stored 3 times, on 3 different racks.
 *                     Overhead 3.0x. Survives the loss of any 2 racks.
 *                     Repairing one lost copy reads 1 copy (the bytes lost).
 *   erasure 6+3       a block is cut into 6 data fragments and 3 parity
 *                     fragments are computed; any 6 of the 9 rebuild it.
 *                     Overhead 9/6 = 1.5x. Survives the loss of any 3 racks.
 *                     Repairing one lost fragment reads 6 fragments (6x the
 *                     bytes lost), and every read of a block touches 6 nodes.
 *
 * Systems that store exabytes (Dropbox's Magic Pocket, Facebook's f4, Azure
 * Storage, Backblaze Vaults) keep fresh, hot data replicated and move cold
 * data to erasure codes: half the disks for better durability, paid for with
 * more repair traffic and slower degraded reads.
 *
 * The code is a real systematic Reed-Solomon code over GF(2^8): fragments
 * 0..k-1 are the data itself, parity row i, column j of the encoding matrix
 * is the Cauchy entry 1 / (x_i + y_j). Any k rows of [identity; Cauchy] form
 * an invertible matrix, so any k surviving fragments decode.
 *
 * Placement: rendezvous (highest random weight) hashing picks n different
 * racks for a block and one node in each, skipping dead nodes. Every node
 * and every rack holds at most one fragment of a block, so losing a rack
 * costs each block at most one fragment.
 * @module durability
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { sha256 } from './blockstore.js';
import { systemClock } from './clock.js';
import { StorageError } from './errors.js';

// -- GF(2^8) arithmetic (polynomial x^8 + x^4 + x^3 + x^2 + 1, 0x11d) ----------

const EXP = new Uint8Array(512);
const LOG = new Uint8Array(256);
(() => {
  let x = 1;
  for (let i = 0; i < 255; i++) {
    EXP[i] = x;
    LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
})();

/** Multiplication in GF(256). @param {number} a @param {number} b @returns {number} */
export function gfMul(a, b) {
  return a === 0 || b === 0 ? 0 : EXP[LOG[a] + LOG[b]];
}

/** Multiplicative inverse in GF(256). @param {number} a @returns {number} */
export function gfInv(a) {
  if (a === 0) throw new RangeError('0 has no inverse');
  return EXP[255 - LOG[a]];
}

/**
 * Inverts a square matrix over GF(256) with Gauss-Jordan elimination
 * (addition and subtraction are both XOR).
 * @param {number[][]} m
 * @returns {number[][]}
 */
export function gfInvert(m) {
  const n = m.length;
  const a = m.map((row, i) => [...row, ...Array.from({ length: n }, (_, j) => (i === j ? 1 : 0))]);
  for (let col = 0; col < n; col++) {
    let pivot = col;
    while (pivot < n && a[pivot][col] === 0) pivot++;
    if (pivot === n) throw new Error('singular matrix');
    [a[col], a[pivot]] = [a[pivot], a[col]];
    const inv = gfInv(a[col][col]);
    for (let j = 0; j < 2 * n; j++) a[col][j] = gfMul(a[col][j], inv);
    for (let r = 0; r < n; r++) {
      if (r === col || a[r][col] === 0) continue;
      const f = a[r][col];
      for (let j = 0; j < 2 * n; j++) a[r][j] ^= gfMul(f, a[col][j]);
    }
  }
  return a.map((row) => row.slice(n));
}

/** A systematic Reed-Solomon code with k data and m parity fragments. */
export class ErasureCode {
  /** @param {{k?: number, m?: number}} [options] */
  constructor({ k = 6, m = 3 } = {}) {
    if (!(Number.isInteger(k) && Number.isInteger(m) && k >= 1 && m >= 0 && k + m <= 255)) throw new RangeError('need 1 <= k and k + m <= 255');
    this.k = k;
    this.m = m;
    this.n = k + m;
    // Rows 0..k-1: identity (the data fragments are the data). Rows k..n-1:
    // Cauchy matrix with x_i = k + i and y_j = j (all distinct, so x ^ y != 0).
    this.matrix = Array.from({ length: this.n }, (_, r) =>
      Array.from({ length: k }, (_, j) => (r < k ? (r === j ? 1 : 0) : gfInv(r ^ j))),
    );
  }

  /** Bytes per fragment for a block of `length` bytes. @param {number} length */
  fragmentSize(length) {
    return Math.max(1, Math.ceil(length / this.k));
  }

  /**
   * @param {Uint8Array} data
   * @returns {Buffer[]} n fragments, each fragmentSize(data.length) bytes
   */
  encode(data) {
    const size = this.fragmentSize(data.length);
    const frags = Array.from({ length: this.n }, () => Buffer.alloc(size));
    const src = Buffer.from(data.buffer, data.byteOffset, data.byteLength);
    // A short block leaves the last data fragments partly or wholly zero.
    for (let j = 0; j < this.k && j * size < src.length; j++) src.copy(frags[j], 0, j * size, Math.min((j + 1) * size, src.length));
    for (let r = this.k; r < this.n; r++) {
      const row = this.matrix[r];
      const out = frags[r];
      for (let j = 0; j < this.k; j++) {
        const coef = row[j];
        const src = frags[j];
        for (let b = 0; b < size; b++) out[b] ^= gfMul(coef, src[b]);
      }
    }
    return frags;
  }

  /**
   * Rebuilds the block from any k fragments.
   * @param {(Uint8Array|null)[]} frags n entries, null where a fragment is lost
   * @param {number} length the block's length
   * @returns {Buffer}
   * @throws {Error} with fewer than k fragments
   */
  decode(frags, length) {
    const have = [];
    for (let i = 0; i < frags.length && have.length < this.k; i++) if (frags[i]) have.push(i);
    if (have.length < this.k) throw new Error(`only ${have.length} of the ${this.k} fragments needed`);
    const size = this.fragmentSize(length);
    const out = Buffer.alloc(this.k * size);
    if (have.every((i, j) => i === j)) {
      for (let j = 0; j < this.k; j++) Buffer.from(frags[j]).copy(out, j * size);
      return out.subarray(0, length);
    }
    const inv = gfInvert(have.map((i) => this.matrix[i]));
    for (let j = 0; j < this.k; j++) {
      const row = inv[j];
      for (let c = 0; c < this.k; c++) {
        const coef = row[c];
        if (coef === 0) continue;
        const src = frags[have[c]];
        for (let b = 0; b < size; b++) out[j * size + b] ^= gfMul(coef, src[b]);
      }
    }
    return out.subarray(0, length);
  }

  /**
   * Fragment `index` recomputed from any k others (repair of one lost fragment).
   * @param {(Uint8Array|null)[]} frags @param {number} length @param {number} index
   * @returns {Buffer}
   */
  rebuild(frags, length, index) {
    return this.encode(this.decode(frags, length))[index];
  }
}

/** n full copies: the "code" behind plain replication. */
export class Replication {
  /** @param {{copies?: number}} [options] */
  constructor({ copies = 3 } = {}) {
    this.k = 1;
    this.m = copies - 1;
    this.n = copies;
  }

  fragmentSize(length) {
    return length;
  }

  encode(data) {
    return Array.from({ length: this.n }, () => Buffer.from(data));
  }

  decode(frags, length) {
    const f = frags.find(Boolean);
    if (!f) throw new Error('every copy is lost');
    return Buffer.from(f).subarray(0, length);
  }

  rebuild(frags, length) {
    return this.decode(frags, length);
  }
}

/** Short checksum stored with each fragment, so a scrubber finds bit rot without decoding. */
function fragmentChecksum(bytes) {
  return createHash('sha256').update(bytes).digest('hex').slice(0, 16);
}

/** 32-bit score for rendezvous hashing. */
function score(key) {
  return createHash('sha256').update(key).digest().readUInt32BE(0);
}

/**
 * Picks n nodes on n different racks for a block (rendezvous hashing),
 * among live nodes only.
 * @param {string} hash the block
 * @param {{id: string, nodes: {id: string, alive: boolean}[]}[]} racks
 * @param {number} n
 * @param {Set<string>} [avoidRacks] racks that already hold a fragment
 * @returns {string[]} node ids
 * @throws {StorageError} 503 if fewer than n racks have a live node
 */
export function placeFragments(hash, racks, n, avoidRacks = new Set()) {
  const candidates = racks
    .filter((r) => !avoidRacks.has(r.id) && r.nodes.some((x) => x.alive))
    .map((r) => ({ rack: r, s: score(`${hash}|${r.id}`) }))
    .sort((a, b) => b.s - a.s || (a.rack.id < b.rack.id ? -1 : 1));
  if (candidates.length < n) throw new StorageError(503, `need ${n} racks with a live node, have ${candidates.length}`);
  return candidates.slice(0, n).map(({ rack }) => {
    const live = rack.nodes.filter((x) => x.alive).map((x) => ({ id: x.id, s: score(`${hash}|${x.id}`) }));
    live.sort((a, b) => b.s - a.s || (a.id < b.id ? -1 : 1));
    return live[0].id;
  });
}

/**
 * A block store whose blocks are spread as fragments over simulated nodes
 * in racks. Same interface as BlockStore (put, get, has, size, retain,
 * release, refs, collectGarbage, stats), so a DriveService can run on it,
 * plus failure injection (failNode, failRack, corrupt) and repair.
 */
export class DurableBlockStore {
  /** @type {Map<string, {length: number, refs: number, zeroSince: number, fragments: {node: string, checksum: string}[]}>} */
  #index = new Map();

  /**
   * @param {object} [options]
   * @param {'ec'|'replication'} [options.scheme='ec']
   * @param {number} [options.k=6] data fragments (erasure coding)
   * @param {number} [options.m=3] parity fragments (erasure coding)
   * @param {number} [options.copies=3] copies (replication)
   * @param {number} [options.racks=12]
   * @param {number} [options.nodesPerRack=2]
   * @param {{now(): number}} [options.clock]
   */
  constructor({ scheme = 'ec', k = 6, m = 3, copies = 3, racks = 12, nodesPerRack = 2, clock = systemClock } = {}) {
    this.scheme = scheme;
    this.code = scheme === 'ec' ? new ErasureCode({ k, m }) : new Replication({ copies });
    this.clock = clock;
    this.racks = Array.from({ length: racks }, (_, r) => ({
      id: `r${r}`,
      nodes: Array.from({ length: nodesPerRack }, (_, i) => ({ id: `r${r}n${i}`, alive: true })),
    }));
    /** @type {Map<string, {rack: string, alive: boolean, data: Map<string, Buffer>}>} node id -> fragments by `${hash}#${index}` */
    this.nodes = new Map();
    for (const r of this.racks) for (const x of r.nodes) this.nodes.set(x.id, { rack: r.id, alive: true, ref: x, data: new Map() });
    Object.assign(this, { puts: 0, duplicatePuts: 0, bytesReceived: 0, collected: 0, degradedReads: 0, corruptFragmentsSeen: 0 });
  }

  /**
   * @param {Uint8Array} data
   * @param {string} [claimedHash]
   * @returns {{hash: string, created: boolean}}
   */
  put(data, claimedHash) {
    const hash = sha256(data);
    if (claimedHash !== undefined && claimedHash !== hash) throw new StorageError(400, 'block content does not match its hash');
    this.puts++;
    this.bytesReceived += data.length;
    const existing = this.#index.get(hash);
    if (existing) {
      this.duplicatePuts++;
      if (existing.refs === 0) existing.zeroSince = this.clock.now();
      return { hash, created: false };
    }
    const frags = this.code.encode(data);
    const placed = placeFragments(hash, this.racks, this.code.n);
    const fragments = placed.map((nodeId, i) => {
      this.nodes.get(nodeId).data.set(`${hash}#${i}`, frags[i]);
      return { node: nodeId, checksum: fragmentChecksum(frags[i]) };
    });
    this.#index.set(hash, { length: data.length, refs: 0, zeroSince: this.clock.now(), fragments });
    return { hash, created: true };
  }

  has(hash) {
    return this.#index.has(hash);
  }

  /** Fragments as they can be read now: null where the node is dead or the bytes fail their checksum. */
  #readFragments(hash, entry) {
    return entry.fragments.map((f, i) => {
      const node = this.nodes.get(f.node);
      const bytes = node.alive ? node.data.get(`${hash}#${i}`) : undefined;
      if (!bytes) return null;
      if (fragmentChecksum(bytes) !== f.checksum) {
        this.corruptFragmentsSeen++;
        return null;
      }
      return bytes;
    });
  }

  /**
   * Reads a block, decoding around dead nodes and corrupt fragments, and
   * verifies the result against its name.
   * @param {string} hash
   * @returns {Buffer|null} null if unknown or unrecoverable
   */
  get(hash) {
    const entry = this.#index.get(hash);
    if (!entry) return null;
    const frags = this.#readFragments(hash, entry);
    if (frags.slice(0, this.code.k).some((f) => !f)) this.degradedReads++;
    let data;
    try {
      data = this.code.decode(frags, entry.length);
    } catch {
      return null;
    }
    return sha256(data) === hash ? data : null;
  }

  size(hash) {
    const e = this.#index.get(hash);
    if (!e) throw new StorageError(400, `unknown block ${hash}`);
    return e.length;
  }

  retain(hash) {
    const e = this.#index.get(hash);
    if (!e) throw new StorageError(400, `unknown block ${hash}`);
    return ++e.refs;
  }

  release(hash) {
    const e = this.#index.get(hash);
    if (!e || e.refs === 0) throw new Error(`release of unreferenced block ${hash}`);
    if (--e.refs === 0) e.zeroSince = this.clock.now();
    return e.refs;
  }

  refs(hash) {
    return this.#index.get(hash)?.refs ?? 0;
  }

  /** @param {{graceMs?: number}} [options] @returns {number} blocks removed */
  collectGarbage({ graceMs = 0 } = {}) {
    const cutoff = this.clock.now() - graceMs;
    let n = 0;
    for (const [hash, e] of this.#index) {
      if (e.refs !== 0 || e.zeroSince > cutoff) continue;
      e.fragments.forEach((f, i) => this.nodes.get(f.node).data.delete(`${hash}#${i}`));
      this.#index.delete(hash);
      n++;
    }
    this.collected += n;
    return n;
  }

  /** @param {string} nodeId */
  failNode(nodeId) {
    const node = this.nodes.get(nodeId);
    node.alive = false;
    node.ref.alive = false;
    node.data.clear(); // a dead disk: its bytes are gone for good
  }

  /** @param {string} rackId every node in the rack (a top-of-rack switch or power failure) */
  failRack(rackId) {
    for (const x of this.racks.find((r) => r.id === rackId).nodes) this.failNode(x.id);
  }

  /**
   * Flips one byte of a stored fragment (bit rot).
   * @param {string} hash @param {number} index
   */
  corrupt(hash, index) {
    const e = this.#index.get(hash);
    const bytes = this.nodes.get(e.fragments[index].node).data.get(`${hash}#${index}`);
    bytes[0] ^= 0xff;
  }

  /**
   * Scrubs every block and rebuilds missing or corrupt fragments on live
   * nodes in racks that hold no other fragment of the block.
   * @returns {{blocksChecked: number, fragmentsRepaired: number, repairBytesRead: number, repairBytesWritten: number, unrecoverable: number, noSpareRack: number}}
   */
  repair() {
    const out = { blocksChecked: 0, fragmentsRepaired: 0, repairBytesRead: 0, repairBytesWritten: 0, unrecoverable: 0, noSpareRack: 0 };
    for (const [hash, e] of this.#index) {
      out.blocksChecked++;
      const frags = this.#readFragments(hash, e);
      const lost = frags.flatMap((f, i) => (f ? [] : [i]));
      if (lost.length === 0) continue;
      const alive = frags.filter(Boolean).length;
      if (alive < this.code.k) {
        out.unrecoverable++;
        continue;
      }
      // Reading k fragments (one, for replication) rebuilds every lost one.
      const fragSize = this.code.fragmentSize(e.length);
      out.repairBytesRead += this.code.k * fragSize;
      const data = this.code.decode(frags, e.length);
      const all = this.code.encode(data);
      const used = new Set(e.fragments.flatMap((f, i) => (frags[i] ? [this.nodes.get(f.node).rack] : [])));
      for (const i of lost) {
        let nodeId;
        try {
          [nodeId] = placeFragments(`${hash}#${i}`, this.racks, 1, used);
        } catch {
          out.noSpareRack++; // every live rack already holds a fragment of this block
          continue;
        }
        this.nodes.get(e.fragments[i].node).data.delete(`${hash}#${i}`);
        used.add(this.nodes.get(nodeId).rack);
        this.nodes.get(nodeId).data.set(`${hash}#${i}`, all[i]);
        e.fragments[i] = { node: nodeId, checksum: fragmentChecksum(all[i]) };
        out.fragmentsRepaired++;
        out.repairBytesWritten += fragSize;
      }
    }
    return out;
  }

  /** @returns {{blocks: number, storedBytes: number, rawBytes: number, overhead: number, puts: number, duplicatePuts: number, bytesReceived: number}} */
  stats() {
    let storedBytes = 0;
    let rawBytes = 0;
    for (const e of this.#index.values()) {
      storedBytes += e.length;
      rawBytes += this.code.fragmentSize(e.length) * this.code.n;
    }
    return {
      blocks: this.#index.size, storedBytes, rawBytes, overhead: storedBytes ? Math.round((rawBytes / storedBytes) * 100) / 100 : 0,
      puts: this.puts, duplicatePuts: this.duplicatePuts, bytesReceived: this.bytesReceived,
    };
  }
}

/**
 * The arithmetic behind the choice, for blocks of `blockMB` on disks of
 * `diskTB`: storage overhead, failures tolerated, and the traffic to repair
 * one failed disk.
 * @param {{k?: number, m?: number, copies?: number, diskTB?: number}} [options]
 * @returns {object}
 */
export function durabilityMath({ k = 6, m = 3, copies = 3, diskTB = 16 } = {}) {
  return {
    replication: {
      scheme: `${copies} copies`, overhead: copies, toleratesFailures: copies - 1, readsPerBlock: 1,
      // Each lost copy is re-read from one surviving copy.
      repairReadTBPerDisk: diskTB, repairWriteTBPerDisk: diskTB,
    },
    erasure: {
      scheme: `${k}+${m}`, overhead: Math.round(((k + m) / k) * 100) / 100, toleratesFailures: m, readsPerBlock: k,
      // Each lost fragment is rebuilt from k surviving fragments.
      repairReadTBPerDisk: diskTB * k, repairWriteTBPerDisk: diskTB,
    },
  };
}
