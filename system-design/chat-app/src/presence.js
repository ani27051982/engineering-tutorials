/**
 * Example 3: presence ("online", "last seen") with heartbeats.
 *
 * A TCP connection can die without either side noticing (a phone goes into
 * a tunnel, a NAT forgets the mapping), so "the socket is open" is not a
 * reliable signal. Instead every device sends a heartbeat every few
 * seconds, and a user is online while *any* of their devices has sent one
 * within `timeoutMs`. The timeout is a few heartbeat intervals, so one
 * lost heartbeat does not make the user flicker offline.
 *
 * Time comes from an injected clock: tests move it forward instead of
 * sleeping, and the boundary (exactly `timeoutMs` after the last beat) is
 * defined: at that instant the device is already offline.
 *
 * Presence changes are fanned out to contacts, which is expensive at scale
 * (one user going online notifies every contact). So this tracker reports
 * only *transitions* (offline -> online, online -> offline); repeating
 * "still online" every heartbeat would multiply the traffic for nothing.
 * @module presence
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';

/** Default heartbeat timeout: three missed 10-second heartbeats. */
export const DEFAULT_TIMEOUT_MS = 30_000;

/** Tracks the devices of every user and when each last sent a heartbeat. */
export class PresenceTracker {
  /** @type {Map<string, Map<string, number>>} user -> device -> last heartbeat ms */
  #devices = new Map();
  /** @type {Map<string, number>} user -> last heartbeat ms, kept after going offline */
  #lastSeen = new Map();
  /** @type {Set<string>} users reported online at the last transition */
  #reportedOnline = new Set();

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {number} [options.timeoutMs] silence after which a device counts as gone
   */
  constructor({ clock = systemClock, timeoutMs = DEFAULT_TIMEOUT_MS } = {}) {
    if (!Number.isInteger(timeoutMs) || timeoutMs <= 0) throw new RangeError('timeoutMs must be a positive integer');
    this.clock = clock;
    this.timeoutMs = timeoutMs;
  }

  #alive(lastMs) {
    return this.clock.now() - lastMs < this.timeoutMs;
  }

  /**
   * Records a heartbeat from one device.
   * @param {string} user
   * @param {string} device
   * @returns {boolean} true if this turned the user from offline to online
   */
  heartbeat(user, device) {
    const now = this.clock.now();
    let devices = this.#devices.get(user);
    if (!devices) this.#devices.set(user, (devices = new Map()));
    devices.set(device, now);
    this.#lastSeen.set(user, now);
    return this.#transition(user);
  }

  /**
   * A device closed its connection cleanly (logout, app closed): no need
   * to wait for the timeout.
   * @param {string} user
   * @param {string} device
   * @returns {boolean} true if this turned the user from online to offline
   */
  disconnect(user, device) {
    this.#devices.get(user)?.delete(device);
    return this.#transition(user);
  }

  /**
   * @param {string} user
   * @returns {boolean} whether any device of the user is within the timeout
   */
  isOnline(user) {
    const devices = this.#devices.get(user);
    if (!devices) return false;
    for (const last of devices.values()) if (this.#alive(last)) return true;
    return false;
  }

  /**
   * @param {string} user
   * @returns {{user: string, online: boolean, devices: number, lastSeen: string|null}}
   */
  status(user) {
    const devices = [...(this.#devices.get(user)?.values() ?? [])].filter((t) => this.#alive(t)).length;
    const last = this.#lastSeen.get(user);
    return { user, online: devices > 0, devices, lastSeen: last === undefined ? null : new Date(last).toISOString() };
  }

  /**
   * Drops devices whose heartbeats stopped and reports who went offline.
   * Run it periodically (every heartbeat interval); between sweeps
   * `isOnline` is still exact because it checks timestamps itself.
   * @returns {string[]} users that went offline since the last report, sorted
   */
  sweep() {
    const gone = [];
    for (const [user, devices] of this.#devices) {
      for (const [device, last] of devices) if (!this.#alive(last)) devices.delete(device);
      if (devices.size === 0) this.#devices.delete(user);
      if (this.#transition(user) && !this.#reportedOnline.has(user)) gone.push(user);
    }
    return gone.sort();
  }

  /** @returns {number} users currently reported online (for /metrics) */
  get onlineCount() {
    return this.#reportedOnline.size;
  }

  /** Updates the reported state; returns true when it changed. */
  #transition(user) {
    const online = this.isOnline(user);
    if (online === this.#reportedOnline.has(user)) return false;
    if (online) this.#reportedOnline.add(user);
    else this.#reportedOnline.delete(user);
    return true;
  }
}
