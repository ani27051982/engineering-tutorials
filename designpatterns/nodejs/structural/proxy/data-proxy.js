/**
 * Proxy pattern: objects with the same interface as a real service that
 * control access to it.
 *
 * - {@link CachingProxy} answers repeated reads from memory (with a TTL and
 *   an injected clock) and coalesces concurrent requests for the same key.
 * - {@link AccessControlProxy} refuses callers without the right role before
 *   the real service is ever touched.
 *
 * Both are interchangeable with {@link SlowDataService} because they all
 * implement `fetch(key): Promise<string>`.
 *
 * @module structural/proxy/data-proxy
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown when a key does not exist in the backing service. */
export class NotFoundError extends Error {
  /** @param {string} key */
  constructor(key) {
    super(`not found: ${key}`);
    this.name = 'NotFoundError';
  }
}

/** Thrown by {@link AccessControlProxy} when the caller lacks a role. */
export class AccessDeniedError extends Error {
  /**
   * @param {string} user
   * @param {string} key
   */
  constructor(user, key) {
    super(`access denied: ${user} may not read ${key}`);
    this.name = 'AccessDeniedError';
  }
}

/**
 * The real subject: an "expensive" remote store. It counts every call so
 * tests can prove when a proxy avoided one.
 */
export class SlowDataService {
  /** @type {Map<string, string>} */
  #data;

  /** Number of times `fetch` reached this backend. */
  calls = 0;

  /**
   * @param {Record<string, string>} data key -> value
   * @param {{failKeys?: string[]}} [options] keys whose fetch rejects with an Error
   *   (simulates a backend outage for that key)
   */
  constructor(data, { failKeys = [] } = {}) {
    this.#data = new Map(Object.entries(data));
    this.failKeys = new Set(failKeys);
  }

  /**
   * @param {string} key
   * @returns {Promise<string>}
   * @throws {NotFoundError} (as a rejection) for an unknown key
   */
  async fetch(key) {
    this.calls += 1;
    // Yield to the event loop like real I/O would, so concurrent callers
    // genuinely overlap in tests.
    await Promise.resolve();
    if (this.failKeys.has(key)) {
      throw new Error(`backend unavailable for ${key}`);
    }
    if (!this.#data.has(key)) {
      throw new NotFoundError(key);
    }
    return this.#data.get(key);
  }

  /**
   * Changes a value (used to show stale reads until the TTL expires).
   * @param {string} key
   * @param {string} value
   */
  put(key, value) {
    this.#data.set(key, value);
  }
}

/**
 * Caching proxy.
 *
 * Invariant: the cache stores *promises*, not values. A second request for a
 * key whose first fetch is still in flight gets the same promise, so N
 * concurrent readers cause one backend call ("request coalescing").
 * A rejected promise is evicted, so a transient failure is never cached.
 */
export class CachingProxy {
  /** @type {{fetch(key: string): Promise<string>}} */
  #service;
  /** @type {Map<string, {promise: Promise<string>, expiresAt: number}>} */
  #cache = new Map();
  #ttlMs;
  #now;

  /** Number of reads answered without calling the backend. */
  hits = 0;
  /** Number of reads that went to the backend. */
  misses = 0;

  /**
   * @param {{fetch(key: string): Promise<string>}} service the real subject
   * @param {{ttlMs?: number, now?: () => number}} [options] cache lifetime and clock
   */
  constructor(service, { ttlMs = 60_000, now = Date.now } = {}) {
    if (!Number.isInteger(ttlMs) || ttlMs <= 0) {
      throw new RangeError('ttlMs must be a positive integer');
    }
    this.#service = service;
    this.#ttlMs = ttlMs;
    this.#now = now;
  }

  /**
   * Same interface as the real service.
   * @param {string} key
   * @returns {Promise<string>}
   */
  fetch(key) {
    const entry = this.#cache.get(key);
    if (entry && this.#now() < entry.expiresAt) {
      this.hits += 1;
      return entry.promise;
    }
    this.misses += 1;
    const promise = this.#service.fetch(key);
    this.#cache.set(key, { promise, expiresAt: this.#now() + this.#ttlMs });
    promise.catch(() => {
      // Only evict if the entry is still ours; a newer fetch may have replaced it.
      if (this.#cache.get(key)?.promise === promise) {
        this.#cache.delete(key);
      }
    });
    return promise;
  }

  /**
   * Drops one key (call after a write so the next read is fresh).
   * @param {string} key
   */
  invalidate(key) {
    this.#cache.delete(key);
  }

  /** @returns {number} number of cached keys (including in-flight ones) */
  get size() {
    return this.#cache.size;
  }
}

/**
 * Protection proxy: checks the caller's roles against a per-key-prefix policy.
 */
export class AccessControlProxy {
  #service;
  #user;
  #roles;
  #policy;

  /**
   * @param {{fetch(key: string): Promise<string>}} service the real subject
   * @param {{name: string, roles: string[]}} user the caller
   * @param {Record<string, string>} policy key prefix -> required role,
   *   e.g. `{ "salary:": "hr" }`. Keys matching no prefix are public.
   */
  constructor(service, user, policy) {
    this.#service = service;
    this.#user = user.name;
    this.#roles = new Set(user.roles);
    this.#policy = Object.entries(policy);
  }

  /**
   * @param {string} key
   * @returns {Promise<string>}
   * @throws {AccessDeniedError} (as a rejection) before the backend is called
   */
  async fetch(key) {
    for (const [prefix, role] of this.#policy) {
      if (key.startsWith(prefix) && !this.#roles.has(role)) {
        throw new AccessDeniedError(this.#user, key);
      }
    }
    return this.#service.fetch(key);
  }
}
