/**
 * Service Discovery pattern: find the address of a healthy instance of a
 * service at call time instead of hard-coding it.
 *
 * - Every instance **registers** with a {@link ServiceRegistry} (service
 *   name, instance id, address) and then sends **heartbeats**.
 * - An instance whose last heartbeat is `ttlMs` old *or older* is
 *   **expired**: it is no longer returned and `evictExpired()` removes it.
 *   A crashed instance never deregisters, so the TTL is what removes it.
 * - A client-side {@link DiscoveryClient} spreads calls over the healthy
 *   instances with **round robin**.
 *
 * Behaviour matches `fixtures/regression/servicediscovery.json`. Time comes
 * from an injected `now()` so tests never wait.
 *
 * @module microservices/servicediscovery/service-discovery
 *
 * @author Animesh Kumar Dubey
 */

/** No instance of the service is registered at all. */
export class UnknownServiceError extends Error {
  /** @param {string} service */
  constructor(service) {
    super(`no instance of "${service}" is registered`);
    this.name = 'UnknownServiceError';
    this.service = service;
  }
}

/** The service has instances, but every one of them has expired. */
export class NoHealthyInstanceError extends Error {
  /** @param {string} service */
  constructor(service) {
    super(`every instance of "${service}" has expired`);
    this.name = 'NoHealthyInstanceError';
    this.service = service;
  }
}

/** A heartbeat named an instance that is not (or no longer) registered. */
export class UnknownInstanceError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'UnknownInstanceError';
  }
}

/**
 * @typedef {object} ServiceInstance
 * @property {string} service service name, e.g. "orders"
 * @property {string} instanceId unique id within the service
 * @property {string} address where to reach it, e.g. "10.0.0.1:8080"
 * @property {number} lastHeartbeatMs clock time of the registration or last heartbeat
 */

/**
 * @param {unknown} value
 * @returns {boolean}
 */
function blank(value) {
  return typeof value !== 'string' || value.trim() === '';
}

/** Registrations, heartbeats and health. */
export class ServiceRegistry {
  /** @type {Map<string, ServiceInstance>} keyed by "service\u0000instanceId" */
  #instances = new Map();
  #ttlMs;
  #now;

  /**
   * @param {object} options
   * @param {number} options.ttlMs how long an instance stays healthy after its last heartbeat (>= 1)
   * @param {() => number} [options.now] clock in milliseconds; defaults to Date.now
   */
  constructor({ ttlMs, now = Date.now }) {
    if (!Number.isInteger(ttlMs) || ttlMs < 1) {
      throw new RangeError('ttlMs must be a positive integer');
    }
    this.#ttlMs = ttlMs;
    this.#now = now;
  }

  /**
   * @param {ServiceInstance} instance
   * @param {number} now
   * @returns {boolean}
   */
  #expired(instance, now) {
    // ">=": at exactly ttlMs the instance is already gone, in every language.
    return now - instance.lastHeartbeatMs >= this.#ttlMs;
  }

  /**
   * Registers an instance, or re-registers it with a new address.
   * Re-registering counts as a heartbeat (that is how an expired instance comes back).
   * @param {string} service
   * @param {string} instanceId
   * @param {string} address
   * @throws {TypeError} when any argument is blank
   */
  register(service, instanceId, address) {
    if (blank(service) || blank(instanceId) || blank(address)) {
      throw new TypeError('service, instanceId and address must not be blank');
    }
    this.#instances.set(`${service}\u0000${instanceId}`, Object.freeze({ service, instanceId, address, lastHeartbeatMs: this.#now() }));
  }

  /**
   * Refreshes an instance's lease.
   * @param {string} service
   * @param {string} instanceId
   * @throws {UnknownInstanceError} when it is not registered, or has already
   *   expired (it is then removed and must register again: reviving it would
   *   hide that callers were already told it was gone)
   */
  heartbeat(service, instanceId) {
    const key = `${service}\u0000${instanceId}`;
    const instance = this.#instances.get(key);
    const now = this.#now();
    if (!instance) {
      throw new UnknownInstanceError(`${service}/${instanceId} is not registered`);
    }
    if (this.#expired(instance, now)) {
      this.#instances.delete(key);
      throw new UnknownInstanceError(`${service}/${instanceId} expired; register again`);
    }
    this.#instances.set(key, Object.freeze({ ...instance, lastHeartbeatMs: now }));
  }

  /**
   * Removes an instance (graceful shutdown). Idempotent.
   * @param {string} service
   * @param {string} instanceId
   * @returns {boolean} true if it was registered
   */
  deregister(service, instanceId) {
    return this.#instances.delete(`${service}\u0000${instanceId}`);
  }

  /**
   * Removes every expired instance.
   * @returns {number} how many were removed
   */
  evictExpired() {
    const now = this.#now();
    let removed = 0;
    for (const [key, instance] of this.#instances) {
      if (this.#expired(instance, now)) {
        this.#instances.delete(key); // deleting the current entry while iterating a Map is safe
        removed++;
      }
    }
    return removed;
  }

  /**
   * The healthy instances of a service, sorted by instance id (so round
   * robin is the same in every language, whatever the map order).
   * @param {string} service
   * @returns {ServiceInstance[]}
   * @throws {UnknownServiceError} when nothing is registered for the service
   * @throws {NoHealthyInstanceError} when all of its instances have expired
   */
  healthyInstances(service) {
    const now = this.#now();
    const known = [...this.#instances.values()].filter((i) => i.service === service);
    if (known.length === 0) throw new UnknownServiceError(service);
    const healthy = known.filter((i) => !this.#expired(i, now));
    if (healthy.length === 0) throw new NoHealthyInstanceError(service);
    // Plain code-unit comparison, not localeCompare: identical to Java/Go/Rust/Python ordering.
    return healthy.sort((a, b) => (a.instanceId < b.instanceId ? -1 : a.instanceId > b.instanceId ? 1 : 0));
  }
}

/**
 * Client-side load balancing: round robin over the healthy instances, one
 * counter per service.
 */
export class DiscoveryClient {
  /** @type {Map<string, number>} */
  #counters = new Map();
  #registry;

  /** @param {ServiceRegistry} registry */
  constructor(registry) {
    this.#registry = registry;
  }

  /**
   * Picks the next healthy instance. The index is `counter % healthy.length`
   * against the *current* list, so it stays valid when instances come and
   * go; the counter only moves when an instance is returned.
   * @param {string} service
   * @returns {ServiceInstance}
   * @throws {UnknownServiceError | NoHealthyInstanceError}
   */
  nextInstance(service) {
    const healthy = this.#registry.healthyInstances(service);
    const n = this.#counters.get(service) ?? 0;
    this.#counters.set(service, n + 1);
    return healthy[n % healthy.length];
  }
}

/**
 * Runnable demo: three instances of `orders` register, a client spreads
 * calls over them round robin, one instance stops sending heartbeats and
 * drops out after the TTL, and finally every instance has expired. A fake
 * clock (`now`) moves time forward, so nothing waits. Also shows the errors
 * for an unknown service and a heartbeat from an expired instance.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/servicediscovery/service-discovery.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Service Discovery: registry, heartbeats, round robin ==');
  let now = 0;
  const registry = new ServiceRegistry({ ttlMs: 10_000, now: () => now });
  registry.register('orders', 'o-1', '10.0.0.1:8080');
  registry.register('orders', 'o-2', '10.0.0.2:8080');
  registry.register('orders', 'o-3', '10.0.0.3:8080');
  const client = new DiscoveryClient(registry);
  const picks = [1, 2, 3, 4].map(() => client.nextInstance('orders').instanceId);
  console.log(`t=0 nextInstance x4 -> ${picks.join(', ')}`);
  now = 6_000;
  // o-3 is silent; the other two keep renewing their lease.
  registry.heartbeat('orders', 'o-1');
  registry.heartbeat('orders', 'o-2');
  now = 10_000;
  const healthy = registry.healthyInstances('orders').map((i) => i.instanceId);
  // At exactly ttlMs since its last heartbeat an instance counts as expired.
  console.log(`t=10000 healthyInstances -> [${healthy.join(', ')}] (o-3 expired at exactly the TTL)`);
  console.log(`t=10000 evictExpired() -> removed ${registry.evictExpired()}`);
  try {
    registry.heartbeat('orders', 'o-3');
  } catch (err) {
    console.log(`heartbeat(o-3) -> error: ${err.name}: ${err.message}`);
  }
  console.log(`deregister(o-2) -> ${registry.deregister('orders', 'o-2')}; next -> ${client.nextInstance('orders').address}`);
  now = 16_000;
  try {
    client.nextInstance('orders');
  } catch (err) {
    console.log(`t=16000 nextInstance('orders') -> error: ${err.name}: ${err.message}`);
  }
  try {
    registry.healthyInstances('payments');
  } catch (err) {
    console.log(`healthyInstances('payments') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
