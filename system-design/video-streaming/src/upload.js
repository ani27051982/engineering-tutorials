/**
 * Resumable, chunked uploads (the idea of the tus protocol and of YouTube's
 * resumable upload API).
 *
 * A 2 GB file over a phone connection will be interrupted. Instead of one
 * long POST, the client:
 *
 *   1. POST /uploads {metadata, sizeBytes}   -> 201, Location: /uploads/up1, Upload-Offset: 0
 *   2. PATCH /uploads/up1, Upload-Offset: 0, body = first chunk  -> 204, Upload-Offset: 8388608
 *      ... connection drops ...
 *   3. HEAD /uploads/up1                     -> Upload-Offset: 8388608 (what the server really has)
 *   4. PATCH from that offset until Upload-Offset == Upload-Length -> the video is created
 *
 * Rules that make it safe:
 *   - the offset is authoritative on the server: a PATCH at any other
 *     offset gets 409 with the current offset, so a client can never write
 *     a chunk twice or leave a hole (a blind append would);
 *   - re-sending a chunk that is already stored (the response was lost) is
 *     answered as success without appending again (idempotent);
 *   - an optional per-chunk SHA-256 (`Upload-Checksum: sha256 <base64>`)
 *     catches corruption on the way; a mismatch is 460, as in tus;
 *   - the SHA-256 of the whole file is the content fingerprint, used to
 *     block re-uploads of content that was taken down;
 *   - abandoned sessions expire, so their parts can be deleted.
 *
 * Here the bytes live in memory; in production each chunk is written to
 * object storage as one part of a multipart upload, and the session row
 * (offset, length, part list) lives in a database partitioned by upload id.
 * @module upload
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { systemClock } from './clock.js';
import { VideoError, counterIds } from './errors.js';

/** Largest upload this in-memory store accepts. */
export const DEFAULT_MAX_UPLOAD_BYTES = 64 * 2 ** 20;
/** Sessions not completed within this time expire. */
export const DEFAULT_UPLOAD_TTL_MS = 24 * 3600 * 1000;

/**
 * Parses an `Upload-Checksum` header value.
 * @param {string|undefined} header
 * @returns {string|null} the base64 SHA-256, or null when absent
 * @throws {VideoError} 400 for another algorithm or a malformed value
 */
export function parseChecksum(header) {
  if (header === undefined) return null;
  const m = /^sha256 ([A-Za-z0-9+/]{43}=)$/.exec(String(header).trim());
  if (!m) throw new VideoError(400, 'Upload-Checksum must be "sha256 <base64 digest>"');
  return m[1];
}

/** Upload sessions with authoritative offsets. */
export class UploadStore {
  /** @type {Map<string, object>} */
  #sessions = new Map();

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {() => string} [options.ids]
   * @param {number} [options.maxBytes]
   * @param {number} [options.ttlMs]
   */
  constructor({ clock = systemClock, ids = counterIds('up'), maxBytes = DEFAULT_MAX_UPLOAD_BYTES, ttlMs = DEFAULT_UPLOAD_TTL_MS } = {}) {
    Object.assign(this, { clock, ids, maxBytes, ttlMs });
    this.stats = { created: 0, completed: 0, bytes: 0, appended: 0, duplicate: 0, conflict: 0, checksumMismatch: 0, expired: 0 };
  }

  /**
   * Opens a session.
   * @param {{sizeBytes: unknown, metadata?: object}} input
   * @returns {{id: string, offset: number, length: number, expiresAt: number}}
   * @throws {VideoError} 400 or 413
   */
  create({ sizeBytes, metadata = {} }) {
    if (!Number.isInteger(sizeBytes) || sizeBytes <= 0) throw new VideoError(400, 'sizeBytes must be a positive integer');
    if (sizeBytes > this.maxBytes) throw new VideoError(413, `uploads are limited to ${this.maxBytes} bytes here`);
    const id = this.ids();
    const now = this.clock.now();
    this.#sessions.set(id, {
      id, length: sizeBytes, offset: 0, parts: [], hash: createHash('sha256'), metadata,
      createdAt: now, expiresAt: now + this.ttlMs, complete: false, fingerprint: null, videoId: null,
    });
    this.stats.created++;
    return this.head(id);
  }

  #session(id) {
    const s = this.#sessions.get(id);
    if (!s) throw new VideoError(404, 'upload not found');
    if (!s.complete && this.clock.now() >= s.expiresAt) {
      this.#sessions.delete(id);
      this.stats.expired++;
      throw new VideoError(410, 'upload session expired');
    }
    return s;
  }

  /**
   * What the server has: the client resumes from `offset`.
   * @param {string} id
   * @returns {{id: string, offset: number, length: number, expiresAt: number, complete: boolean, videoId: string|null}}
   * @throws {VideoError} 404, 410
   */
  head(id) {
    const s = this.#session(id);
    return { id, offset: s.offset, length: s.length, expiresAt: s.expiresAt, complete: s.complete, videoId: s.videoId };
  }

  /**
   * Appends a chunk at `offset`.
   * @param {string} id
   * @param {number} offset where the client believes the chunk starts
   * @param {Buffer} chunk
   * @param {string|null} [checksum] base64 SHA-256 of the chunk
   * @returns {{offset: number, complete: boolean, duplicate: boolean, fingerprint: string|null, metadata: object, videoId: string|null}}
   * @throws {VideoError} 400, 404, 409 (wrong offset, body carries the current one), 410, 460 (checksum)
   */
  append(id, offset, chunk, checksum = null) {
    const s = this.#session(id);
    if (!Number.isInteger(offset) || offset < 0) throw new VideoError(400, 'Upload-Offset must be a non-negative integer');
    if (checksum !== null && createHash('sha256').update(chunk).digest('base64') !== checksum) {
      this.stats.checksumMismatch++;
      throw new VideoError(460, 'chunk checksum mismatch');
    }
    const result = (duplicate) => ({ offset: s.offset, complete: s.complete, duplicate, fingerprint: s.fingerprint, metadata: s.metadata, videoId: s.videoId });
    if (offset !== s.offset) {
      // A retry of a chunk we already hold (its response was lost): the same
      // bytes as a stored part. Answer success, append nothing.
      const part = s.parts.find((p) => p.offset === offset && p.length === chunk.length);
      if (part && part.sha256 === createHash('sha256').update(chunk).digest('hex')) {
        this.stats.duplicate++;
        return result(true);
      }
      this.stats.conflict++;
      const err = new VideoError(409, `offset mismatch: the server has ${s.offset} bytes`);
      err.offset = s.offset;
      throw err;
    }
    if (s.complete) return result(true);
    if (chunk.length === 0) throw new VideoError(400, 'empty chunk');
    if (s.offset + chunk.length > s.length) throw new VideoError(400, `chunk ends past Upload-Length ${s.length}`);
    // Only the part list is kept; the bytes go to object storage (here: nowhere).
    s.parts.push({ offset: s.offset, length: chunk.length, sha256: createHash('sha256').update(chunk).digest('hex') });
    s.hash.update(chunk);
    s.offset += chunk.length;
    this.stats.appended++;
    this.stats.bytes += chunk.length;
    if (s.offset === s.length) {
      s.complete = true;
      s.fingerprint = s.hash.digest('hex');
      this.stats.completed++;
    }
    return result(false);
  }

  /**
   * Records which video a completed upload became, so a retried last
   * chunk returns the same video instead of creating a second one.
   * @param {string} id
   * @param {string} videoId
   */
  bind(id, videoId) {
    this.#session(id).videoId = videoId;
  }

  /**
   * Deletes incomplete sessions past their expiry (a periodic job).
   * @returns {number} sessions removed
   */
  expire() {
    const now = this.clock.now();
    let n = 0;
    for (const [id, s] of this.#sessions) {
      if (!s.complete && now >= s.expiresAt) {
        this.#sessions.delete(id);
        n++;
      }
    }
    this.stats.expired += n;
    return n;
  }

  /** @returns {number} sessions held */
  get size() {
    return this.#sessions.size;
  }
}
