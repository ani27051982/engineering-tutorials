/**
 * Examples 1 and 2: splitting a file into blocks.
 *
 * Sync services store and transfer files as blocks, each named by the
 * SHA-256 of its content. When a file changes, only the blocks whose hash
 * changed are uploaded. How the boundaries are chosen decides how many
 * blocks a small edit changes:
 *
 *   fixed size       block i = bytes [i * size, (i + 1) * size). Simple and
 *                    fast, and fine for in-place edits (a database page,
 *                    a disk image). But *inserting* one byte near the start
 *                    shifts every later byte, so every later block changes.
 *
 *   content-defined  a boundary is placed wherever the last few bytes
 *   (CDC)            (a 48-byte window) hash to a special value. Boundaries
 *                    depend on *local content*, not on offsets, so after an
 *                    insert they reappear at the same content a few bytes
 *                    later; only the block(s) around the edit change.
 *
 * The window hash is a polynomial rolling hash: sliding the window one byte
 * costs O(1) (add the new byte, remove the oldest) instead of rehashing 48
 * bytes. Bytes are first mapped through a table of random 32-bit values so
 * that text (few distinct byte values) still produces well-spread hashes.
 * Min and max sizes bound the blocks: no tiny blocks (metadata overhead per
 * block) and no unbounded ones (data with no boundary, e.g. all zeros).
 * @module chunking
 *
 * @author Animesh Kumar Dubey
 */

/** Default fixed block size. Dropbox has described using 4 MB blocks. */
export const DEFAULT_BLOCK_SIZE = 4 * 1024 * 1024;
/** Bytes in the rolling-hash window. */
export const WINDOW = 48;
/** Multiplier of the polynomial hash (odd, so multiplication mod 2^32 is invertible). */
export const BASE = 0x01000193;

/**
 * 256 random 32-bit values from a fixed seed (mulberry32), one per byte
 * value. Fixed, so every client and the server find the same boundaries.
 */
export const BYTE_TABLE = (() => {
  let a = 0x5eed;
  const table = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    table[i] = (t ^ (t >>> 14)) >>> 0;
  }
  return table;
})();

/** BASE^WINDOW mod 2^32: the weight of the byte leaving the window. */
const BASE_POW_WINDOW = (() => {
  let p = 1;
  for (let i = 0; i < WINDOW; i++) p = Math.imul(p, BASE) >>> 0;
  return p;
})();

/**
 * A polynomial rolling hash over the last `WINDOW` bytes, mod 2^32.
 *   h = sum of T[b_i] * BASE^(WINDOW - 1 - i) over the window
 */
export class RollingHash {
  #window = new Uint8Array(WINDOW);
  #pos = 0;
  /** Bytes pushed so far (the window is full once this reaches WINDOW). */
  count = 0;
  /** The current hash value. */
  value = 0;

  /**
   * Slides the window one byte.
   * @param {number} byte 0-255
   * @returns {number} the new hash
   */
  push(byte) {
    const out = this.#window[this.#pos];
    this.#window[this.#pos] = byte;
    this.#pos = (this.#pos + 1) % WINDOW;
    let h = (Math.imul(this.value, BASE) + BYTE_TABLE[byte]) >>> 0;
    // The leaving byte was multiplied by BASE once per step for WINDOW
    // steps; subtract that contribution (mod 2^32 arithmetic wraps).
    if (this.count >= WINDOW) h = (h - Math.imul(BYTE_TABLE[out], BASE_POW_WINDOW)) >>> 0;
    this.count++;
    this.value = h;
    return h;
  }
}

/**
 * Hash of exactly the given bytes, computed from scratch. Used to check that
 * the rolling update is correct.
 * @param {Uint8Array} bytes at most WINDOW bytes, oldest first
 * @returns {number}
 */
export function windowHash(bytes) {
  let h = 0;
  for (const b of bytes) h = (Math.imul(h, BASE) + BYTE_TABLE[b]) >>> 0;
  return h;
}

/**
 * Fixed-size blocks.
 * @param {Uint8Array} data
 * @param {number} [size]
 * @returns {{offset: number, length: number}[]}
 */
export function fixedChunks(data, size = DEFAULT_BLOCK_SIZE) {
  if (!Number.isInteger(size) || size <= 0) throw new RangeError('block size must be a positive integer');
  const out = [];
  for (let offset = 0; offset < data.length; offset += size) out.push({ offset, length: Math.min(size, data.length - offset) });
  return out;
}

/**
 * Content-defined blocks. A boundary follows byte i when the chunk is at
 * least `minSize` long and the top log2(avgSize) bits of the window hash
 * are all zero (probability 1/avgSize per byte), or when it reaches
 * `maxSize`. Expected block length is about minSize + avgSize.
 * @param {Uint8Array} data
 * @param {{minSize?: number, avgSize?: number, maxSize?: number}} [options]
 * @returns {{offset: number, length: number}[]}
 */
export function cdcChunks(data, { minSize = 2048, avgSize = 8192, maxSize = 65_536 } = {}) {
  if (!Number.isInteger(avgSize) || avgSize < 2 || (avgSize & (avgSize - 1)) !== 0) throw new RangeError('avgSize must be a power of two');
  if (!(Number.isInteger(minSize) && minSize >= 1 && minSize <= maxSize)) throw new RangeError('need 1 <= minSize <= maxSize');
  const shift = 32 - Math.log2(avgSize);
  const out = [];
  const hash = new RollingHash();
  let start = 0;
  for (let i = 0; i < data.length; i++) {
    // The hash rolls over the whole file, not per chunk, so a boundary
    // depends only on the 48 bytes before it.
    const h = hash.push(data[i]);
    const length = i + 1 - start;
    if ((length >= minSize && hash.count >= WINDOW && h >>> shift === 0) || length >= maxSize) {
      out.push({ offset: start, length });
      start = i + 1;
    }
  }
  if (start < data.length) out.push({ offset: start, length: data.length - start });
  return out;
}

/**
 * Splits with the chosen strategy and returns the block bytes.
 * @param {Uint8Array} data
 * @param {{mode?: 'cdc'|'fixed', size?: number, minSize?: number, avgSize?: number, maxSize?: number}} [options]
 * @returns {Buffer[]}
 */
export function split(data, { mode = 'cdc', size, ...cdc } = {}) {
  const spans = mode === 'fixed' ? fixedChunks(data, size) : cdcChunks(data, cdc);
  const buf = Buffer.from(data.buffer, data.byteOffset, data.byteLength);
  return spans.map(({ offset, length }) => buf.subarray(offset, offset + length));
}
