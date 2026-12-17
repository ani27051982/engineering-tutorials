/**
 * Scaling, part 6: presence for millions of connections.
 *
 * Presence is the noisiest data in a chat system: every connection
 * heartbeats, and every online/offline flip is interesting to many people.
 * Three techniques keep it affordable:
 *
 *   Heartbeat coalescing (HeartbeatCoalescer). Clients ping their gateway
 *   (that keeps NAT and load balancer entries alive anyway); the gateway
 *   sends the presence service one batch per interval listing the devices
 *   that pinged, instead of forwarding every ping. 100,000 connections
 *   pinging every 10 s are 10,000 messages a second per gateway, or one.
 *
 *   Lazy presence (LazyPresence). A device subscribes only to the users it
 *   is showing right now (the open chat, the visible part of the contact
 *   list), and replaces the set when the screen changes. A flip is sent to
 *   those subscribers, not to everyone who has the user as a contact.
 *
 *   A grace period. The presence service marks a user offline only after
 *   the timeout without any batch naming them (30 s). A gateway restart
 *   drops its connections, but devices that reconnect elsewhere within the
 *   grace period never flip offline, so the restart does not become a
 *   storm of offline-then-online events to every subscriber.
 *
 * What the grace period cannot absorb is the reconnect itself: every
 * device of a restarted gateway reconnects, resumes and re-subscribes at
 * the same moment. That presence storm is spread out on the client side,
 * with jittered reconnect delays (see backoff.js and the simulation).
 * @module presence-scale
 *
 * @author Animesh Kumar Dubey
 */

/** Subscriptions from watching devices to the users they show. */
export class LazyPresence {
  /** @type {Map<string, Set<string>>} watcher -> users it watches */
  #watching = new Map();
  /** @type {Map<string, Set<string>>} user -> watchers */
  #watchers = new Map();

  /** @param {{maxPerWatcher?: number}} [options] cap on one device's subscriptions */
  constructor({ maxPerWatcher = 50 } = {}) {
    this.maxPerWatcher = maxPerWatcher;
    this.stats = { subscribeCalls: 0, lookups: 0, notifications: 0 };
  }

  /**
   * Replaces what a device watches (the screen changed). The answer is the
   * current status lookup the device needs to draw the screen.
   * @param {string} watcher a device key such as "bob/phone"
   * @param {string[]} users visible users; only the first maxPerWatcher count
   * @returns {string[]} the users now watched (the presence reads to do)
   */
  subscribe(watcher, users) {
    this.unsubscribe(watcher);
    const set = new Set(users.slice(0, this.maxPerWatcher));
    this.#watching.set(watcher, set);
    for (const u of set) {
      let w = this.#watchers.get(u);
      if (!w) this.#watchers.set(u, (w = new Set()));
      w.add(watcher);
    }
    this.stats.subscribeCalls++;
    this.stats.lookups += set.size;
    return [...set];
  }

  /** @param {string} watcher the device went away */
  unsubscribe(watcher) {
    for (const u of this.#watching.get(watcher) ?? []) {
      const w = this.#watchers.get(u);
      w?.delete(watcher);
      if (w?.size === 0) this.#watchers.delete(u);
    }
    this.#watching.delete(watcher);
  }

  /**
   * A user's presence flipped: who to tell.
   * @param {string} user
   * @returns {string[]} watcher keys, sorted
   */
  publish(user) {
    const out = [...(this.#watchers.get(user) ?? [])].sort();
    this.stats.notifications += out.length;
    return out;
  }

  /** @param {string} user @returns {number} */
  watcherCount(user) {
    return this.#watchers.get(user)?.size ?? 0;
  }
}

/** Per-gateway batching of client heartbeats into one message per interval. */
export class HeartbeatCoalescer {
  /** @type {Map<string, {user: string, device: string}>} */
  #pending = new Map();

  /** @param {string} gateway */
  constructor(gateway) {
    this.gateway = gateway;
    this.stats = { beats: 0, batches: 0, entries: 0 };
  }

  /** A client pinged. @param {string} user @param {string} device */
  beat(user, device) {
    this.#pending.set(`${user}\u0000${device}`, { user, device });
    this.stats.beats++;
  }

  /**
   * The batch to send to the presence service; empty batches are not sent.
   * @returns {{gateway: string, entries: {user: string, device: string}[]}|null}
   */
  flush() {
    if (this.#pending.size === 0) return null;
    const entries = [...this.#pending.values()];
    this.#pending.clear();
    this.stats.batches++;
    this.stats.entries += entries.length;
    return { gateway: this.gateway, entries };
  }
}

/**
 * Applies a batch to a PresenceTracker (presence.js): one heartbeat per
 * entry, in one call from the gateway.
 * @param {import('./presence.js').PresenceTracker} tracker
 * @param {{entries: {user: string, device: string}[]}|null} batch
 * @returns {string[]} users that turned online
 */
export function applyBatch(tracker, batch) {
  const online = [];
  for (const { user, device } of batch?.entries ?? []) if (tracker.heartbeat(user, device)) online.push(user);
  return online;
}
