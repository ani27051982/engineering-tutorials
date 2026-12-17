/**
 * Scaling, part 2: connection gateways, the session registry and routing.
 *
 * One process cannot hold 30 million open connections, so a dedicated tier
 * of gateway nodes holds them (about 100,000 each). The rest of the system
 * is stateless about connections: to push a message it asks the session
 * registry where each recipient device is connected and sends the event to
 * that gateway, which writes it to the socket.
 *
 *   SessionRegistry  (user, device) -> {gateway, session}. A session number
 *                    grows on every register, so a late "unregister" from
 *                    an old connection cannot remove the new one.
 *   Gateway          the connections of one node; crash() drops them all.
 *   Router           groups recipients by gateway: one RPC per gateway that
 *                    has at least one recipient, not one per device. A
 *                    1,000-member group spread over 40 gateways costs 40
 *                    RPCs per message, and each gateway fans out locally.
 *
 * When a gateway dies its connections are gone, but its registry entries
 * are still there until the health check removes them (`dropGateway`).
 * Pushes routed to it in the meantime fail; that is fine, because every
 * message is already stored before it is pushed: the device reconnects to
 * another gateway, registers, then resumes from its cursor (register first,
 * replay second), so a message lands either in the replay or in a live push
 * (sometimes both, and the device drops the duplicate by message id).
 * @module gateway
 *
 * @author Animesh Kumar Dubey
 */

/** Where every device is connected. */
export class SessionRegistry {
  /** @type {Map<string, Map<string, {gateway: string, session: number}>>} */
  #sessions = new Map();
  #next = 0;

  /**
   * Records that a device is now connected to a gateway (replacing any older
   * entry, which may still point at a dead gateway).
   * @param {string} user
   * @param {string} device
   * @param {string} gateway
   * @returns {number} the session number, unique and increasing
   */
  register(user, device, gateway) {
    let devices = this.#sessions.get(user);
    if (!devices) this.#sessions.set(user, (devices = new Map()));
    const session = ++this.#next;
    devices.set(device, { gateway, session });
    return session;
  }

  /**
   * Removes a device's entry, but only if it is still the given session.
   * @param {string} user
   * @param {string} device
   * @param {number} session
   * @returns {boolean} true if removed
   */
  unregister(user, device, session) {
    const devices = this.#sessions.get(user);
    if (devices?.get(device)?.session !== session) return false;
    devices.delete(device);
    if (devices.size === 0) this.#sessions.delete(user);
    return true;
  }

  /**
   * @param {string} user
   * @returns {{device: string, gateway: string, session: number}[]} sorted by device
   */
  lookup(user) {
    const devices = this.#sessions.get(user);
    if (!devices) return [];
    return [...devices].map(([device, s]) => ({ device, ...s })).sort((a, b) => (a.device < b.device ? -1 : 1));
  }

  /**
   * The health check found a gateway dead: forget every session on it.
   * @param {string} gateway
   * @returns {number} sessions removed
   */
  dropGateway(gateway) {
    let removed = 0;
    for (const [user, devices] of [...this.#sessions]) {
      for (const [device, s] of [...devices]) {
        if (s.gateway === gateway) {
          devices.delete(device);
          removed++;
        }
      }
      if (devices.size === 0) this.#sessions.delete(user);
    }
    return removed;
  }

  /** @returns {number} registered devices */
  get size() {
    let n = 0;
    for (const d of this.#sessions.values()) n += d.size;
    return n;
  }

  /**
   * @param {string} gateway
   * @returns {number} devices registered on that gateway
   */
  countOn(gateway) {
    let n = 0;
    for (const d of this.#sessions.values()) for (const s of d.values()) if (s.gateway === gateway) n++;
    return n;
  }
}

/**
 * One gateway node: the connections it holds. A sink is anything with
 * `send(event)` and `close()` (an SSE response, a WebSocket, a test array).
 */
export class Gateway {
  /** @type {Map<string, {user: string, device: string, sink: object, session: number}>} */
  #connections = new Map();

  /**
   * @param {string} id
   * @param {{registry: SessionRegistry, onBeat?: (user: string, device: string) => void}} deps
   */
  constructor(id, { registry, onBeat = () => {} }) {
    this.id = id;
    this.registry = registry;
    this.onBeat = onBeat;
    this.alive = true;
  }

  /**
   * Accepts a device connection and registers it.
   * @param {string} user
   * @param {string} device
   * @param {{send: Function, close: Function}} sink
   * @returns {number} the session number
   * @throws {Error} when the gateway is down
   */
  connect(user, device, sink) {
    if (!this.alive) throw new Error(`gateway ${this.id} is down`);
    const key = `${user}\u0000${device}`;
    const old = this.#connections.get(key);
    const session = this.registry.register(user, device, this.id);
    this.#connections.set(key, { user, device, sink, session });
    if (old) old.sink.close();
    this.onBeat(user, device);
    return session;
  }

  /**
   * A connection closed. Only the current session may unregister.
   * @param {string} user
   * @param {string} device
   * @param {number} session
   * @returns {boolean}
   */
  disconnect(user, device, session) {
    const key = `${user}\u0000${device}`;
    if (this.#connections.get(key)?.session !== session) return false;
    this.#connections.delete(key);
    return this.registry.unregister(user, device, session);
  }

  /**
   * Pushes one event to the listed devices that are connected here.
   * @param {{user: string, device: string}[]} targets
   * @param {object} event
   * @returns {{delivered: number, missing: number}} missing: not connected here any more
   * @throws {Error} when the gateway is down (the RPC fails)
   */
  deliver(targets, event) {
    if (!this.alive) throw new Error(`gateway ${this.id} is down`);
    let delivered = 0;
    let missing = 0;
    for (const { user, device } of targets) {
      const c = this.#connections.get(`${user}\u0000${device}`);
      if (!c) {
        missing++;
        continue;
      }
      try {
        c.sink.send(event);
        delivered++;
      } catch {
        this.disconnect(user, device, c.session);
        missing++;
      }
    }
    return { delivered, missing };
  }

  /** Records a client heartbeat on this gateway (see HeartbeatCoalescer). */
  heartbeat(user, device) {
    if (this.#connections.has(`${user}\u0000${device}`)) this.onBeat(user, device);
  }

  /**
   * The process dies: every socket is gone. It cannot clean up the registry
   * (it is dead), so its entries stay until the health check drops them.
   * @returns {{user: string, device: string}[]} the devices that lost their connection
   */
  crash() {
    this.alive = false;
    const lost = [...this.#connections.values()].map(({ user, device, sink }) => {
      sink.close();
      return { user, device };
    });
    this.#connections.clear();
    return lost;
  }

  /** The process starts again, empty. */
  restart() {
    this.alive = true;
  }

  /** @returns {number} open connections */
  get size() {
    return this.#connections.size;
  }
}

/** Finds recipients' gateways and sends one RPC per gateway. */
export class Router {
  /**
   * @param {{registry: SessionRegistry, gateways?: Map<string, Gateway>}} deps
   */
  constructor({ registry, gateways = new Map() }) {
    this.registry = registry;
    this.gateways = gateways;
  }

  /**
   * Which devices to push to, grouped by gateway.
   * @param {string[]} users recipients
   * @param {{exclude?: {user: string, device: string}}} [options] the sending device
   * @returns {{byGateway: Map<string, {user: string, device: string}[]>, devices: number, offlineUsers: string[]}}
   *   offlineUsers have no registered device (a push notification goes to them)
   */
  plan(users, { exclude } = {}) {
    const byGateway = new Map();
    const offlineUsers = [];
    let devices = 0;
    for (const user of users) {
      const sessions = this.registry.lookup(user);
      let any = false;
      for (const s of sessions) {
        if (exclude && exclude.user === user && exclude.device === s.device) continue;
        let list = byGateway.get(s.gateway);
        if (!list) byGateway.set(s.gateway, (list = []));
        list.push({ user, device: s.device });
        devices++;
        any = true;
      }
      if (!any && !(exclude && exclude.user === user)) offlineUsers.push(user);
    }
    return { byGateway, devices, offlineUsers };
  }

  /**
   * Plans and delivers through the in-process gateways.
   * @param {string[]} users
   * @param {object} event
   * @param {{exclude?: {user: string, device: string}}} [options]
   * @returns {{rpcs: number, delivered: number, failed: number, offlineUsers: string[]}}
   *   failed: devices whose gateway RPC failed (dead gateway) or that moved away
   */
  route(users, event, options) {
    const { byGateway, offlineUsers } = this.plan(users, options);
    let rpcs = 0;
    let delivered = 0;
    let failed = 0;
    for (const [id, targets] of byGateway) {
      rpcs++;
      const gw = this.gateways.get(id);
      try {
        if (!gw) throw new Error(`unknown gateway ${id}`);
        const r = gw.deliver(targets, event);
        delivered += r.delivered;
        failed += r.missing;
      } catch {
        failed += targets.length;
      }
    }
    return { rpcs, delivered, failed, offlineUsers };
  }
}
