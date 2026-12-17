/**
 * Singleton pattern: one shared, lazily created application configuration.
 *
 * Why a class and not just a module-level object?
 * An ES module is evaluated once and cached, so `export const config = {...}`
 * is already a singleton in Node.js. The class below makes the pattern's
 * moving parts explicit so they can be compared with the Java, Go and Rust
 * versions: a hidden constructor, lazy creation on first use and a single
 * access point.
 *
 * Thread safety: JavaScript runs your code on one thread per realm, so the
 * check-then-create in `getInstance()` cannot race. (Worker threads each get
 * their own module graph and therefore their own instance, which is usually
 * what you want.)
 *
 * Why singletons hurt testability: every caller reaches the same hidden
 * global, so state set by one test leaks into the next and callers cannot be
 * given a fake. Prefer passing an `AppConfig` instance in as a parameter and
 * use the singleton only at the top of the program. When you cannot avoid it,
 * reset it between tests with {@link AppConfig.resetForTesting}.
 *
 * @module creational/singleton/app-config
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Module-private token. Only code in this file can see it, so only
 * `getInstance()` can call the constructor successfully.
 */
const CONSTRUCTION_TOKEN = Symbol('AppConfig.construction');

/** Default settings every fresh instance starts with. */
const DEFAULTS = Object.freeze({
  appName: 'tutorials',
  logLevel: 'info',
  maxConnections: 10,
});

/** The one shared instance, created on first access (lazy initialisation). */
let instance = null;

/** How many instances have ever been created; lets tests prove laziness. */
let instancesCreated = 0;

/**
 * Process-wide application configuration.
 *
 * Obtain it with {@link AppConfig.getInstance}; `new AppConfig()` throws.
 */
export class AppConfig {
  /** @type {Map<string, unknown>} */
  #settings;

  /**
   * @param {symbol} token internal construction token
   * @throws {TypeError} when called from outside this module
   */
  constructor(token) {
    if (token !== CONSTRUCTION_TOKEN) {
      throw new TypeError('AppConfig is a singleton: use AppConfig.getInstance()');
    }
    this.#settings = new Map(Object.entries(DEFAULTS));
    instancesCreated += 1;
  }

  /**
   * Returns the shared instance, creating it on the first call.
   * @returns {AppConfig}
   */
  static getInstance() {
    if (instance === null) {
      instance = new AppConfig(CONSTRUCTION_TOKEN);
    }
    return instance;
  }

  /**
   * TEST-ONLY: forget the shared instance so the next `getInstance()` builds
   * a fresh one with default settings. Production code must never call this,
   * because callers already holding the old instance would silently diverge.
   */
  static resetForTesting() {
    instance = null;
  }

  /**
   * Number of instances created since the process started.
   * @returns {number}
   */
  static get instancesCreated() {
    return instancesCreated;
  }

  /**
   * Reads a setting.
   * @param {string} key setting name
   * @returns {unknown} the value
   * @throws {RangeError} when the key is unknown (a typo should fail loudly)
   */
  get(key) {
    if (!this.#settings.has(key)) {
      throw new RangeError(`unknown setting: ${key}`);
    }
    return this.#settings.get(key);
  }

  /**
   * Writes a setting. Visible to every holder of the singleton.
   * @param {string} key setting name
   * @param {unknown} value new value
   */
  set(key, value) {
    if (typeof key !== 'string' || key.length === 0) {
      throw new TypeError('setting key must be a non-empty string');
    }
    this.#settings.set(key, value);
  }

  /**
   * Whether a setting exists.
   * @param {string} key setting name
   * @returns {boolean}
   */
  has(key) {
    return this.#settings.has(key);
  }

  /**
   * A plain-object copy of all settings (mutating it does not affect the config).
   * @returns {Record<string, unknown>}
   */
  toJSON() {
    return Object.fromEntries(this.#settings);
  }
}
