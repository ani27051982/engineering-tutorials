/**
 * Media: the sender encrypts the photo with a fresh random key
 * (AES-256-GCM), uploads only the ciphertext, and puts the blob id, the
 * key and the ciphertext's SHA-256 INSIDE the end-to-end encrypted message.
 * The blob store holds bytes it cannot read; a recipient downloads, checks
 * the hash, decrypts. A group photo is uploaded once, whatever the group
 * size: only the small message carrying the key fans out.
 *
 * Blob ids are random, not content hashes: content-addressed ids would let
 * the server see that two people sent the same file (and dedupe would need
 * the same key, i.e. a key derived from the content, which leaks equality
 * to anyone holding the file).
 * @module media
 *
 * Author: Animesh Kumar Dubey
 */

import { sha256 } from './crypto.js';

export const MAX_BLOB_BYTES = 16 * 1024 * 1024;

export class MediaStore {
  /**
   * @param {object} [o]
   * @param {(n: number) => Buffer} o.rand
   * @param {{now(): number}} o.clock
   * @param {number} [o.ttlMs] blobs are kept this long (30 days)
   */
  constructor({ rand, clock, ttlMs = 30 * 24 * 3600 * 1000 }) {
    Object.assign(this, { rand, clock, ttlMs });
    this.blobs = new Map();
    this.stats = { uploaded: 0, bytes: 0, downloads: 0, expired: 0 };
  }

  /** @returns {{blobId: string, size: number, sha256: string}} */
  put(bytes) {
    if (bytes.length === 0 || bytes.length > MAX_BLOB_BYTES) throw Object.assign(new Error(`blob must be 1 to ${MAX_BLOB_BYTES} bytes`), { status: bytes.length ? 413 : 400 });
    const blobId = `m-${this.rand(12).toString('hex')}`;
    this.blobs.set(blobId, { bytes: Buffer.from(bytes), at: this.clock.now() });
    this.stats.uploaded++;
    this.stats.bytes += bytes.length;
    return { blobId, size: bytes.length, sha256: sha256(bytes).toString('hex') };
  }

  /** @returns {Buffer|null} */
  get(blobId) {
    const b = this.blobs.get(blobId);
    if (!b) return null;
    this.stats.downloads++;
    return b.bytes;
  }

  expire(now) {
    for (const [id, b] of this.blobs) {
      if (now - b.at >= this.ttlMs) {
        this.blobs.delete(id);
        this.stats.bytes -= b.bytes.length;
        this.stats.expired++;
      }
    }
  }

  *allBytes() {
    for (const b of this.blobs.values()) yield b.bytes;
  }
}
