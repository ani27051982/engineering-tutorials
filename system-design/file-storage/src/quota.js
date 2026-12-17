/**
 * Per-user storage quotas with atomic accounting.
 *
 * Every user has a limit, the bytes they are charged for (`used`: every kept
 * version and the trash, of every namespace they own) and bytes reserved by
 * uploads in progress. An upload reserves its size when it starts, in the
 * same step as the check, so two concurrent uploads cannot both pass a check
 * that only one of them fits ("check then charge later" overshoots the
 * quota: see `naiveCheck` and the test that shows it). The reservation turns
 * into usage when the upload commits, and is released if the upload is
 * aborted or expires. Every call is keyed by an id, so a retried commit or
 * release is applied once.
 *
 * In production this is one row per user in a strongly consistent store,
 * updated with a conditional write ("used + reserved + n <= limit").
 * De-duplication does not lower anybody's quota: users pay for logical
 * bytes, the service keeps the savings.
 * @module quota
 *
 * @author Animesh Kumar Dubey
 */

import { StorageError } from './errors.js';

/** Quota accounts. */
export class QuotaService {
  /** @type {Map<string, {limit: number, used: number, reserved: number}>} */
  #accounts = new Map();
  /** @type {Map<string, {user: string, bytes: number}>} open reservations by id */
  #reservations = new Map();
  /** @type {Set<string>} reservation ids already committed or released */
  #closed = new Set();

  /** @param {{defaultLimit?: number}} [options] */
  constructor({ defaultLimit = 15 * 1024 ** 3 } = {}) {
    this.defaultLimit = defaultLimit;
    this.rejections = 0;
  }

  #account(user) {
    let a = this.#accounts.get(user);
    if (!a) this.#accounts.set(user, (a = { limit: this.defaultLimit, used: 0, reserved: 0 }));
    return a;
  }

  /** @param {string} user @param {number} bytes */
  setLimit(user, bytes) {
    this.#account(user).limit = bytes;
  }

  /** @param {string} user @returns {{limit: number, used: number, reserved: number, free: number}} */
  get(user) {
    const a = this.#account(user);
    return { ...a, free: Math.max(0, a.limit - a.used - a.reserved) };
  }

  /**
   * Checks and reserves in one step.
   * @param {string} user @param {number} bytes @param {string} id reservation id (the upload id)
   * @throws {StorageError} 507 if it does not fit
   */
  reserve(user, bytes, id) {
    if (this.#reservations.has(id) || this.#closed.has(id)) return;
    const a = this.#account(user);
    if (a.used + a.reserved + bytes > a.limit) {
      this.rejections++;
      throw new StorageError(507, `quota exceeded: ${a.limit - a.used - a.reserved} bytes free, ${bytes} needed`);
    }
    a.reserved += bytes;
    this.#reservations.set(id, { user, bytes });
  }

  /** The reservation becomes usage (idempotent). @param {string} id */
  commit(id) {
    const r = this.#reservations.get(id);
    if (!r) return;
    const a = this.#account(r.user);
    a.reserved -= r.bytes;
    a.used += r.bytes;
    this.#reservations.delete(id);
    this.#closed.add(id);
  }

  /** The reservation is dropped (idempotent). @param {string} id */
  release(id) {
    const r = this.#reservations.get(id);
    if (!r) return;
    this.#account(r.user).reserved -= r.bytes;
    this.#reservations.delete(id);
    this.#closed.add(id);
  }

  /**
   * Usage that did not go through a reservation: negative when versions or
   * trash are deleted for good, positive for small metadata-only writes.
   * @param {string} user @param {number} delta
   */
  adjust(user, delta) {
    this.#account(user).used += delta;
  }

  /**
   * The racy alternative, for the test that shows the anomaly: check now,
   * charge later. Two uploads that each fit alone both pass.
   * @param {string} user @param {number} bytes
   * @returns {boolean}
   */
  naiveCheck(user, bytes) {
    const a = this.#account(user);
    return a.used + bytes <= a.limit;
  }

  /** @returns {Map<string, {limit: number, used: number, reserved: number}>} a copy of every account */
  accounts() {
    return new Map([...this.#accounts].map(([u, a]) => [u, { ...a }]));
  }
}
