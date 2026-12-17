/**
 * Fallback pattern: degrade gracefully instead of failing the request.
 *
 *   primary(key) ok ------------------> value                (source 'primary', cache refreshed)
 *   primary fails -> cache has key ---> last known good value (source 'cache')
 *                 -> cache miss -----> defaultSupplier()     (source 'default')
 *                 -> nothing left ---> NoFallbackLeftError
 *
 * The cache holds only values the primary really produced; failures never
 * write to it and the default is never cached (it would hide the real value
 * the next time the primary fails). A failing default is one more failed
 * step. Behaviour matches `fixtures/regression/fallback.json`.
 *
 * @module microservices/fallback/fallback
 *
 * @author Animesh Kumar Dubey
 */

/** Where a value came from (the fixture spelling). */
export const FallbackSource = Object.freeze({
  PRIMARY: 'primary',
  CACHE: 'cache',
  DEFAULT: 'default',
});

/** Every step failed. `failures` maps each step tried to its reason. `statusCode = 503`. */
export class NoFallbackLeftError extends Error {
  /**
   * @param {string} key the key that could not be served
   * @param {Record<string, string>} failures step -> reason
   */
  constructor(key, failures) {
    super(`no fallback left for '${key}' (${Object.entries(failures).map(([s, r]) => `${s}: ${r}`).join('; ')})`);
    this.name = 'NoFallbackLeftError';
    this.key = key;
    this.failures = failures;
    this.statusCode = 503;
  }
}

function describe(err) {
  return err instanceof Error ? err.message || err.name : String(err);
}

/** primary -> last known good (per key) -> static default. */
export class FallbackChain {
  #primary;
  #defaultSupplier;
  #cache = new Map();

  /**
   * @param {(key: string) => unknown | Promise<unknown>} primary the real call; a throw/rejection is a failure
   * @param {(() => unknown | Promise<unknown>) | null} [defaultSupplier] the static default; may fail too
   */
  constructor(primary, defaultSupplier = null) {
    this.#primary = primary;
    this.#defaultSupplier = defaultSupplier;
  }

  /**
   * @param {string} key
   * @returns {unknown} the last known good value, or undefined
   */
  cached(key) {
    return this.#cache.get(key);
  }

  /**
   * The best value available for `key`.
   * @param {string} key
   * @returns {Promise<{value: unknown, source: string}>}
   * @throws {NoFallbackLeftError} when primary, cache and default all failed
   */
  async get(key) {
    const failures = {};
    try {
      const value = await this.#primary(key);
      this.#cache.set(key, value);
      return { value, source: FallbackSource.PRIMARY };
    } catch (err) {
      failures[FallbackSource.PRIMARY] = describe(err);
    }
    if (this.#cache.has(key)) return { value: this.#cache.get(key), source: FallbackSource.CACHE };
    failures[FallbackSource.CACHE] = 'no cached value';
    if (this.#defaultSupplier === null) {
      failures[FallbackSource.DEFAULT] = 'no default configured';
    } else {
      try {
        return { value: await this.#defaultSupplier(), source: FallbackSource.DEFAULT };
      } catch (err) {
        failures[FallbackSource.DEFAULT] = describe(err);
      }
    }
    throw new NoFallbackLeftError(key, failures);
  }
}
