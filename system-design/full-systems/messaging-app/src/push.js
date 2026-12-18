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
 * 40 messages in a minute.
 * @module push
 *
 * Author: Animesh Kumar Dubey
 */

/** The only fields a wake-up may carry. */
export const WAKE_FIELDS = ['type', 'collapseKey'];

export class PushService {
  /** @param {{onWake?: (deviceId: string, payload: object) => void}} [o] */
  constructor({ onWake = null } = {}) {
    this.onWake = onWake;
    this.pending = new Set();
    this.sent = []; // recent payloads, for tests (bounded)
    this.stats = { sent: 0, coalesced: 0 };
  }

  /** Asks the platform to wake a device (at most one pending per device). */
  wake(deviceId) {
    if (this.pending.has(deviceId)) {
      this.stats.coalesced++;
      return false;
    }
    this.pending.add(deviceId);
    const payload = { type: 'wake', collapseKey: 'inbox' };
    this.stats.sent++;
    if (this.sent.length < 1_000) this.sent.push({ deviceId, payload });
    this.onWake?.(deviceId, payload);
    return true;
  }

  /** The device connected: its wake is used up. */
  connected(deviceId) {
    this.pending.delete(deviceId);
  }
}
