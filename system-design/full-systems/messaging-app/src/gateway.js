/**
 * Connection gateways and the connection registry.
 *
 * A phone keeps one long-lived connection (a socket in production, a long
 * poll in this lesson's HTTP API) to one GATEWAY. A gateway does little per
 * message and holds a lot of idle connections: the limits are memory per
 * connection and the rate of new handshakes (TLS and auth are expensive),
 * not messages per second.
 *
 * The CONNECTION REGISTRY maps device id to (gateway, epoch). To deliver,
 * the router looks the device up and hands the message to that gateway. If
 * there is no entry (offline), or the gateway is gone, the message simply
 * stays in the device's inbox and the push service sends a content-free
 * wake-up; the device fetches it when it connects.
 *
 * Fencing: every (re)connect of a device gets a higher epoch. A gateway
 * that crashed and comes back, or a late disconnect message, carries the
 * old epoch and cannot remove the device's newer registration on another
 * gateway (bug regression: bug_stale_disconnect_unregisters_reconnected_device).
 *
 * Crash: the gateway's connections all drop at once. The registry entries
 * pointing at it are removed when its lease expires (missed heartbeats);
 * until then routing to it fails and falls back to the inbox. The lease is
 * fenced too: a gateway that is back within the lease keeps the devices that
 * connected since (bug_expired_lease_drops_devices_of_a_restarted_gateway).
 * The phones
 * reconnect; WHEN they reconnect is the reconnect storm (see backoff.js).
 * @module gateway
 *
 * Author: Animesh Kumar Dubey
 */

import { hash32 } from './partitioning.js';

export class ConnectionRegistry {
  constructor() {
    this.entries = new Map(); // deviceId -> {gatewayId, epoch, since}
    this.epochs = new Map();
    this.stats = { registered: 0, unregistered: 0, staleIgnored: 0, droppedByLease: 0 };
  }

  /** @returns {number} the new epoch */
  register(deviceId, gatewayId, now = 0) {
    const epoch = (this.epochs.get(deviceId) ?? 0) + 1;
    this.epochs.set(deviceId, epoch);
    this.entries.set(deviceId, { gatewayId, epoch, since: now });
    this.stats.registered++;
    return epoch;
  }

  /** Removes the entry only if it is still the one this gateway made. */
  unregister(deviceId, gatewayId, epoch) {
    const e = this.entries.get(deviceId);
    if (!e || e.gatewayId !== gatewayId || e.epoch !== epoch) {
      this.stats.staleIgnored++;
      return false;
    }
    this.entries.delete(deviceId);
    this.stats.unregistered++;
    return true;
  }

  /** The unfenced version, kept to show the bug. */
  unregisterUnfenced(deviceId) {
    return this.entries.delete(deviceId);
  }

  /** A device was unlinked: its id never comes back, so neither does its epoch. */
  forget(deviceId) {
    this.entries.delete(deviceId);
    this.epochs.delete(deviceId);
  }

  lookup(deviceId) {
    return this.entries.get(deviceId) ?? null;
  }

  /**
   * The gateway's lease expired: forget the devices it held. With `held`
   * (device -> epoch at the crash) this is fenced like `unregister`: a device
   * that connected again, even to the same gateway after a restart, stays.
   */
  dropGateway(gatewayId, held = null) {
    let n = 0;
    for (const [d, e] of this.entries) {
      if (e.gatewayId === gatewayId && (held === null || held.get(d) === e.epoch)) {
        this.entries.delete(d);
        n++;
      }
    }
    this.stats.droppedByLease += n;
    return n;
  }

  get size() {
    return this.entries.size;
  }
}

/** One gateway: connections and a handshake budget (token bucket). */
export class Gateway {
  /**
   * @param {string} id
   * @param {object} o
   * @param {number} [o.acceptPerSec] handshakes per second (burst: one second's worth)
   * @param {number} [o.rejectCost] share of a handshake a refused attempt still costs (the TLS hello,
   *   the auth lookup): refusals under a storm eat the capacity that should accept connections
   * @param {number} [o.refusalDebtSec] how much refused work can pile up, in seconds of the budget
   *   (a backlog of half-open handshakes): at 0.5 a storm halves the accept rate, at 1 or more a
   *   synchronised storm can keep the budget below zero for good (a metastable failure)
   */
  constructor(id, { acceptPerSec = Infinity, rejectCost = 0.3, refusalDebtSec = 0.5, clock }) {
    this.id = id;
    this.alive = true;
    this.clock = clock;
    this.acceptPerSec = acceptPerSec;
    this.rejectCost = rejectCost;
    this.refusalDebtSec = refusalDebtSec;
    this.tokens = acceptPerSec === Infinity ? Infinity : acceptPerSec;
    this.refilledAt = clock.now();
    this.connections = new Map();
    this.stats = { accepted: 0, rejected: 0, pushed: 0, peakConnections: 0 };
  }

  /** Takes a handshake token; false when the gateway is saturated. */
  admit() {
    if (this.acceptPerSec === Infinity) return true;
    const now = this.clock.now();
    this.tokens = Math.min(this.acceptPerSec, this.tokens + ((now - this.refilledAt) / 1000) * this.acceptPerSec);
    this.refilledAt = now;
    if (this.tokens < 1) {
      this.tokens = Math.max(-this.acceptPerSec * this.refusalDebtSec, this.tokens - this.rejectCost);
      return false;
    }
    this.tokens--;
    return true;
  }
}

export class GatewayCluster {
  /**
   * @param {object} o
   * @param {number} [o.count]
   * @param {ConnectionRegistry} [o.registry]
   * @param {{now(): number, after(ms: number, fn: Function): object}} o.clock
   * @param {number} [o.acceptPerSec] handshakes per second per gateway
   * @param {number} [o.rejectCost] see Gateway
   * @param {number} [o.refusalDebtSec] see Gateway
   * @param {number} [o.leaseMs] how long after a crash the registry notices
   * @param {'least-connections'|'hash'} [o.pick] what the load balancer does (least connections of
   *   two random gateways, or rendezvous hashing of the device id)
   */
  constructor({ count = 4, registry = new ConnectionRegistry(), clock, acceptPerSec = Infinity, rejectCost = 0.3, refusalDebtSec = 0.5, leaseMs = 10_000, pick = 'least-connections' }) {
    Object.assign(this, { registry, clock, acceptPerSec, rejectCost, refusalDebtSec, leaseMs, pick });
    this.gateways = new Map();
    this.stats = { routedLive: 0, routedToDead: 0, notConnected: 0, crashes: 0 };
    for (let i = 0; i < count; i++) this.addGateway();
  }

  addGateway() {
    const id = `gw-${this.gateways.size}`;
    this.gateways.set(id, new Gateway(id, { acceptPerSec: this.acceptPerSec, rejectCost: this.rejectCost, refusalDebtSec: this.refusalDebtSec, clock: this.clock }));
    return id;
  }

  get alive() {
    return [...this.gateways.values()].filter((g) => g.alive);
  }

  /** The load balancer's choice for a new connection. */
  choose(deviceId) {
    const alive = this.alive;
    if (alive.length === 0) return null;
    if (this.pick === 'hash') {
      // Rendezvous hashing: the same device lands on the same gateway while it is alive.
      let best = null;
      let bestScore = -1;
      for (const g of alive) {
        const s = hash32(`${g.id}|${deviceId}`);
        if (s > bestScore) [best, bestScore] = [g, s];
      }
      return best;
    }
    // Least connections over two random choices ("power of two choices"): spreads a burst of
    // reconnects instead of sending all of them to the single emptiest gateway.
    this.picks = (this.picks ?? 0) + 1;
    const a = alive[hash32(`${deviceId}|${this.picks}|a`) % alive.length];
    const b = alive[hash32(`${deviceId}|${this.picks}|b`) % alive.length];
    return b.connections.size < a.connections.size ? b : a;
  }

  /**
   * Opens a connection for a device.
   * @param {string} deviceId
   * @param {{userId?: string, notify?: Function, onClose?: Function}} conn
   * @returns {{ok: true, gatewayId: string, epoch: number} | {ok: false, reason: string}}
   */
  connect(deviceId, conn = {}) {
    const g = this.choose(deviceId);
    if (!g) return { ok: false, reason: 'no-gateway' };
    if (!g.admit()) {
      g.stats.rejected++;
      return { ok: false, reason: 'overloaded', gatewayId: g.id };
    }
    const old = this.registry.lookup(deviceId);
    if (old) {
      const og = this.gateways.get(old.gatewayId);
      const oc = og?.connections.get(deviceId);
      if (oc && oc.epoch === old.epoch) og.connections.delete(deviceId); // the device moved: close the old one quietly
    }
    const epoch = this.registry.register(deviceId, g.id, this.clock.now());
    g.connections.set(deviceId, { ...conn, deviceId, epoch, gatewayId: g.id, connectedAt: this.clock.now() });
    g.stats.accepted++;
    g.stats.peakConnections = Math.max(g.stats.peakConnections, g.connections.size);
    return { ok: true, gatewayId: g.id, epoch };
  }

  /** A clean close by the device (or an idle timeout). */
  disconnect(deviceId, gatewayId, epoch) {
    const g = this.gateways.get(gatewayId);
    const c = g?.connections.get(deviceId);
    if (c && c.epoch === epoch) g.connections.delete(deviceId);
    return this.registry.unregister(deviceId, gatewayId, epoch);
  }

  /**
   * The live connection of a device, if the registry and the gateway agree.
   * @returns {object|null}
   */
  route(deviceId) {
    const r = this.registry.lookup(deviceId);
    if (!r) {
      this.stats.notConnected++;
      return null;
    }
    const g = this.gateways.get(r.gatewayId);
    const c = g?.alive ? g.connections.get(deviceId) : null;
    if (!c || c.epoch !== r.epoch) {
      this.stats.routedToDead++;
      return null;
    }
    this.stats.routedLive++;
    g.stats.pushed++;
    return c;
  }

  /**
   * Kills a gateway: every connection drops (each `onClose` is called so
   * the device can schedule its reconnect); the registry forgets the
   * gateway's devices when the lease expires.
   * @returns {object[]} the dropped connections
   */
  crash(gatewayId) {
    const g = this.gateways.get(gatewayId);
    if (!g || !g.alive) return [];
    g.alive = false;
    this.stats.crashes++;
    const dropped = [...g.connections.values()];
    g.connections.clear();
    const held = new Map(dropped.map((x) => [x.deviceId, x.epoch]));
    this.clock.after(this.leaseMs, () => this.registry.dropGateway(gatewayId, held));
    for (const c of dropped) c.onClose?.('gateway-crash');
    return dropped;
  }

  /** Brings a crashed gateway back, empty. */
  restart(gatewayId) {
    const g = this.gateways.get(gatewayId);
    if (g) {
      g.alive = true;
      g.tokens = g.acceptPerSec;
      g.refilledAt = this.clock.now();
    }
  }

  /**
   * Asks a share of a gateway's connections to reconnect elsewhere (used
   * to rebalance after adding gateways, or to drain before a deploy). The
   * devices reconnect with jitter; the least-connections balancer sends
   * them to the emptier gateways.
   * @returns {object[]} the connections told to go
   */
  drain(gatewayId, fraction) {
    const g = this.gateways.get(gatewayId);
    const all = [...g.connections.values()];
    const n = Math.floor(all.length * fraction);
    const out = all.slice(0, n);
    for (const c of out) {
      g.connections.delete(c.deviceId);
      this.registry.unregister(c.deviceId, g.id, c.epoch);
      c.onClose?.('drain');
    }
    return out;
  }

  /** Connections per gateway. */
  load() {
    return Object.fromEntries([...this.gateways.values()].map((g) => [g.id, g.connections.size]));
  }
}
