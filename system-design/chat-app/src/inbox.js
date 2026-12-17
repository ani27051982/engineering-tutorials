/**
 * Example 4: offline inbox sync with a per-device cursor.
 *
 * Each user has an *inbox*: an append-only log of every message in any of
 * their conversations, numbered 1, 2, 3... per user (`inboxSeq`). Sending a
 * message appends one entry to the inbox of every member ("fan-out on
 * write"), so a device that was offline catches up with one query ("my
 * entries after N") instead of asking each conversation separately.
 *
 * A user has several devices, and each catches up on its own: the phone
 * may be current while the laptop has been shut for a week. So the server
 * keeps one cursor per (user, device): the highest `inboxSeq` that device
 * has *acknowledged*. Sync returns entries after the cursor; the device
 * stores them and then acks. If the device crashes before acking, the next
 * sync returns the same entries again: delivery is at least once, and the
 * client drops duplicates by `inboxSeq`.
 *
 * Cursors never move backwards. A delayed ack for an older position (two
 * syncs racing, a retried request) must not rewind the cursor, or the
 * device would download everything after it again.
 * @module inbox
 *
 * @author Animesh Kumar Dubey
 */

import { ChatError } from './errors.js';

/** Largest number of entries returned by one sync. */
export const MAX_SYNC_BATCH = 500;

/** Per-user inbox logs and per-device cursors. */
export class InboxLog {
  /** @type {Map<string, object[]>} user -> entries, entry i has inboxSeq i + 1 */
  #logs = new Map();
  /** @type {Map<string, number>} "user\0device" -> acknowledged inboxSeq */
  #cursors = new Map();

  /**
   * Appends a message to one user's inbox.
   * @param {string} user
   * @param {object} message a stored message (conversationId, seq, sender, ...)
   * @returns {object} the inbox entry: the message plus `inboxSeq`
   */
  append(user, message) {
    let log = this.#logs.get(user);
    if (!log) this.#logs.set(user, (log = []));
    const entry = { inboxSeq: log.length + 1, ...message };
    log.push(entry);
    return { ...entry };
  }

  /**
   * @param {string} user
   * @returns {number} the newest inboxSeq of the user (0 if empty)
   */
  latest(user) {
    return this.#logs.get(user)?.length ?? 0;
  }

  /**
   * Entries after a position.
   * @param {string} user
   * @param {number} after an inboxSeq (exclusive)
   * @param {number} [limit]
   * @returns {{entries: object[], nextCursor: number, hasMore: boolean}}
   */
  read(user, after, limit = MAX_SYNC_BATCH) {
    if (!Number.isInteger(limit) || limit < 1 || limit > MAX_SYNC_BATCH) throw new ChatError(400, `"limit" must be 1-${MAX_SYNC_BATCH}`);
    const log = this.#logs.get(user) ?? [];
    const entries = log.slice(after, after + limit).map((e) => ({ ...e }));
    return { entries, nextCursor: after + entries.length, hasMore: after + entries.length < log.length };
  }

  /**
   * @param {string} user
   * @param {string} device
   * @returns {number} the device's acknowledged position (0 = never synced)
   */
  cursor(user, device) {
    return this.#cursors.get(`${user}\u0000${device}`) ?? 0;
  }

  /**
   * What a device has not acknowledged yet. Does not move the cursor:
   * only `ack` does, after the device has stored the entries.
   * @param {string} user
   * @param {string} device
   * @param {number} [limit]
   * @returns {{entries: object[], nextCursor: number, hasMore: boolean}}
   */
  sync(user, device, limit = MAX_SYNC_BATCH) {
    return this.read(user, this.cursor(user, device), limit);
  }

  /**
   * Acknowledges everything up to `position`. Lower positions are ignored
   * (cursors are monotonic); positions beyond the log are rejected, since
   * acking entries that do not exist yet would silently skip them later.
   * @param {string} user
   * @param {string} device
   * @param {number} position
   * @returns {number} the cursor after the ack
   * @throws {ChatError} 400 for a negative, fractional or future position
   */
  ack(user, device, position) {
    if (!Number.isInteger(position) || position < 0) throw new ChatError(400, '"cursor" must be a non-negative integer');
    if (position > this.latest(user)) throw new ChatError(400, '"cursor" is beyond the newest inbox entry');
    const key = `${user}\u0000${device}`;
    const next = Math.max(this.#cursors.get(key) ?? 0, position);
    this.#cursors.set(key, next);
    return next;
  }
}
