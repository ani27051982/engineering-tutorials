/**
 * Remembers the answers of POST /orders by Idempotency-Key, so a client
 * that repeats a request after a lost answer gets the first order back and
 * not a second order with a second charge.
 *
 * Each backend has its own store, in memory and bounded: the newest
 * `maxKeys` keys, for `ttlMs`. A forgotten key, a restart, or a repeat that
 * lands on the other backend (after a cutover or a rollback) creates again.
 * In production the key lives in the order's own row, so the backfill, CDC
 * and reverse sync carry it across (../idempotency-keys has the full
 * version).
 * @module idempotency
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { HttpError, response } from './errors.js';

const digest = (v) => createHash('sha256').update(JSON.stringify(v)).digest('base64');

export class IdempotencyKeys {
  /**
   * @param {object} o
   * @param {{now(): number}} o.timers
   * @param {number} [o.maxKeys=10000]
   * @param {number} [o.ttlMs=86400000] 24 hours
   */
  constructor({ timers, maxKeys = 10_000, ttlMs = 86_400_000 }) {
    Object.assign(this, { timers, maxKeys, ttlMs });
    this.answers = new Map(); // oldest first
  }

  /**
   * Runs `create` once per key and caller. A repeat with the same input gets
   * the stored answer, one with another input is refused (422). Only a
   * success is stored, so a failed request can be tried again with its key.
   * Both answers carry `idempotent-replayed`, so the facade does not shadow
   * them (a dry run has no memory of the key to compare with).
   * `create` is synchronous: no second request can run between the lookup
   * and the store.
   * @param {object} headers lower-case request headers
   * @param {object} input the validated request
   * @param {() => {status: number, headers: object, body: any}} create
   */
  once(headers, input, create) {
    const key = headers['idempotency-key'];
    if (!key) return create();
    // Hashed, so a long key costs no more memory than a short one. The
    // caller is part of it: two users may choose the same key.
    const id = digest([headers['x-tenant-id'] ?? '', headers['x-user-id'] ?? '', key]);
    const fingerprint = digest(input);
    const now = this.timers.now();
    const seen = this.answers.get(id);
    if (seen && now - seen.at < this.ttlMs) {
      if (seen.fingerprint !== fingerprint) throw new HttpError(422, 'this Idempotency-Key was used with another body', { 'idempotent-replayed': 'false' });
      return response(seen.res.status, structuredClone(seen.res.body), { ...seen.res.headers, 'idempotent-replayed': 'true' });
    }
    const res = create();
    if (res.status === 201) {
      this.answers.delete(id);
      this.answers.set(id, { fingerprint, at: now, res: structuredClone(res) });
      if (this.answers.size > this.maxKeys) this.answers.delete(this.answers.keys().next().value);
    }
    return res;
  }
}
