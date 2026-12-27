/**
 * Push wake-ups (the APNs / FCM step). When a message lands for a device
 * that has no live connection, the server asks the platform push service
 * to wake the app. The payload carries NO content and no sender: just
 * "you have something, connect". The app then connects and fetches its
 * inbox over its own encrypted channel. So the push provider (a third
 * party) learns only that this device got something, not what or from
 * whom.
 *
 * Wake-ups are coalesced per device: one pending wake covers any number of
 * messages, which matters at midnight on New Year's Eve when a phone gets
 * 40 messages in a minute. APNs and FCM deliver on a best-effort basis, so a
 * wake-up can get lost: a pending one counts for an hour, then the next
 * message asks again (bug regression: bug_lost_push_is_never_repeated).
 * @module push
 *
 * Author: Animesh Kumar Dubey
 */

/** The only fields a wake-up may carry. */
export const WAKE_FIELDS = ['type', 'collapseKey'];

/** How long a wake-up counts as pending when the device does not show up. */
export const WAKE_RETRY_MS = 3_600_000;

export class PushService {
  /** @param {{onWake?: (deviceId: string, payload: object) => void, clock?: {now(): number}}} [o] */
  constructor({ onWake = null, clock = { now: () => 0 } } = {}) {
    Object.assign(this, { onWake, clock });
    this.pending = new Map(); // deviceId -> when the wake-up was asked for
    this.sent = []; // recent payloads, for tests (bounded)
    this.stats = { sent: 0, coalesced: 0 };
  }

  /** Asks the platform to wake a device (at most one pending per device, and one an hour). */
  wake(deviceId) {
    const now = this.clock.now();
    if (now - (this.pending.get(deviceId) ?? -Infinity) < WAKE_RETRY_MS) {
      this.stats.coalesced++;
      return false;
    }
    this.pending.set(deviceId, now);
    const payload = { type: 'wake', collapseKey: 'inbox' };
    this.stats.sent++;
    if (this.sent.length < 1_000) this.sent.push({ deviceId, payload });
    this.onWake?.(deviceId, payload);
    return true;
  }

  /** The device connected (or is gone): its wake is used up. */
  connected(deviceId) {
    this.pending.delete(deviceId);
  }
}
