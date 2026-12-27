/**
 * Example 5 (core): the connection hub that pushes events to connected
 * devices in real time.
 *
 * The hub maps user -> device -> sink, where a sink is anything with
 * `send(event)` and `close()`: an SSE response in the HTTP service, an
 * array in the unit tests. Keeping the transport behind that interface is
 * what lets WebSockets (or a mobile push service) replace SSE without
 * touching the chat logic.
 *
 * One connection per device: if a device reconnects while the server still
 * holds its old connection (it had not noticed the drop yet), the new one
 * replaces the old one. The old connection's close handler fires *later*,
 * so `disconnect` only removes the sink it was given; removing "whatever is
 * registered for this device" would unregister the brand-new connection.
 *
 * In a multi-server deployment each server has its own hub for the devices
 * connected to it, and a session directory (user -> server) or a pub/sub
 * channel per user (Redis, Kafka) routes an event to the right server.
 * @module hub
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} Sink
 * @property {(event: {id?: number, event: string, data: unknown}) => unknown} send
 *   throws when the connection is gone; returns false when the event was written
 *   but the device still misses older ones (it then does not count as reached)
 * @property {() => void} close
 */

/** Live connections, by user and device. */
export class ConnectionHub {
  /** @type {Map<string, Map<string, Sink>>} */
  #connections = new Map();
  /** @type {Map<string, number>} events written to sinks, by event type (for /metrics) */
  pushedByEvent = new Map();

  /**
   * Registers a device's connection, closing an older one for the same device.
   * @param {string} user
   * @param {string} device
   * @param {Sink} sink
   * @returns {void}
   */
  connect(user, device, sink) {
    let devices = this.#connections.get(user);
    if (!devices) this.#connections.set(user, (devices = new Map()));
    const old = devices.get(device);
    devices.set(device, sink);
    if (old && old !== sink) old.close();
  }

  /**
   * Unregisters a connection, but only if it is still the registered one.
   * @param {string} user
   * @param {string} device
   * @param {Sink} sink the connection that closed
   * @returns {boolean} true if it was registered and is now removed
   */
  disconnect(user, device, sink) {
    const devices = this.#connections.get(user);
    if (!devices || devices.get(device) !== sink) return false;
    devices.delete(device);
    if (devices.size === 0) this.#connections.delete(user);
    return true;
  }

  /**
   * @param {string} user
   * @param {string} [device] any device when omitted
   * @returns {boolean}
   */
  isConnected(user, device) {
    const devices = this.#connections.get(user);
    if (!devices) return false;
    return device === undefined ? devices.size > 0 : devices.has(device);
  }

  /**
   * @param {string} user
   * @returns {string[]} connected device ids, sorted
   */
  devices(user) {
    return [...(this.#connections.get(user)?.keys() ?? [])].sort();
  }

  /**
   * Pushes an event to every connected device of a user. A sink that
   * throws (its socket died mid-write) is dropped instead of breaking the
   * fan-out to the user's other devices.
   * @param {string} user
   * @param {{id?: number, event: string, data: unknown}} event
   * @returns {number} how many devices it reached
   */
  send(user, event) {
    let reached = 0;
    for (const [device, sink] of [...(this.#connections.get(user) ?? [])]) {
      try {
        if (sink.send(event) !== false) reached++;
        this.pushedByEvent.set(event.event, (this.pushedByEvent.get(event.event) ?? 0) + 1);
      } catch {
        this.disconnect(user, device, sink);
      }
    }
    return reached;
  }

  /** @returns {number} open connections across all users */
  get size() {
    let n = 0;
    for (const devices of this.#connections.values()) n += devices.size;
    return n;
  }

  /** Closes every connection (server shutdown). @returns {void} */
  closeAll() {
    for (const devices of [...this.#connections.values()]) for (const sink of [...devices.values()]) sink.close();
    this.#connections.clear();
  }
}
