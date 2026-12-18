/**
 * Presence: "online" and "last seen", with privacy settings.
 *
 * - online: the user has at least one device with a live connection (the
 *   connection registry is the source of truth, nothing is broadcast);
 * - last seen: the last time any of the user's devices disconnected or was
 *   active, rounded to the minute;
 * - the setting is one of everyone, contacts, nobody, and RECIPROCAL (as
 *   in some well-known messengers): if you hide your last seen, you cannot
 *   see other people's either.
 *
 * Presence is pulled when a chat is opened (and could be pushed to the few
 * users who have that chat open), never fanned out to every contact: a
 * user with 500 contacts going online and offline 50 times a day would
 * otherwise cost 25,000 events a day.
 * @module presence
 *
 * Author: Animesh Kumar Dubey
 */

export const VISIBILITY = ['everyone', 'contacts', 'nobody'];

export class PresenceService {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {(userId: string) => boolean} o.isOnline
   * @param {(owner: string, other: string) => boolean} o.isContact
   */
  constructor({ clock, isOnline, isContact }) {
    Object.assign(this, { clock, isOnline, isContact });
    this.lastSeen = new Map();
    this.settings = new Map();
  }

  touch(userId) {
    this.lastSeen.set(userId, Math.floor(this.clock.now() / 60_000) * 60_000);
  }

  setVisibility(userId, lastSeen) {
    if (!VISIBILITY.includes(lastSeen)) throw Object.assign(new Error(`lastSeen: one of ${VISIBILITY.join(', ')}`), { status: 400 });
    this.settings.set(userId, lastSeen);
  }

  visibility(userId) {
    return this.settings.get(userId) ?? 'contacts';
  }

  #allowed(viewer, target) {
    if (viewer === target) return true;
    const t = this.visibility(target);
    if (t === 'nobody') return false;
    if (t === 'contacts' && !this.isContact(target, viewer)) return false;
    return this.visibility(viewer) !== 'nobody'; // reciprocity
  }

  /** What `viewer` may see about `target`. */
  view(viewer, target) {
    if (!this.#allowed(viewer, target)) return { userId: target, visible: false };
    return { userId: target, visible: true, online: this.isOnline(target), lastSeenAt: this.lastSeen.get(target) ?? null };
  }
}
