/**
 * Builder pattern: assemble an immutable HTTP request step by step.
 *
 * A constructor with seven optional arguments is hard to read and easy to
 * call wrongly. The builder gives each part a named, chainable method and
 * checks the whole request once, in {@link HttpRequestBuilder#build}.
 *
 * @module creational/builder/http-request-builder
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown by `build()` when the request is incomplete or contradictory. */
export class RequestValidationError extends Error {
  /** @param {string} message what is wrong */
  constructor(message) {
    super(message);
    this.name = 'RequestValidationError';
  }
}

/** HTTP methods the builder accepts. */
export const HTTP_METHODS = Object.freeze(['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD']);

/** Methods that must not carry a body in this tutorial. */
const BODYLESS_METHODS = new Set(['GET', 'HEAD']);

/** Default timeout when none is given. */
export const DEFAULT_TIMEOUT_MS = 30_000;

/**
 * The product: an immutable request. Create it with {@link HttpRequestBuilder}.
 */
export class HttpRequest {
  /**
   * @param {object} parts validated parts from the builder
   * @param {string} parts.method
   * @param {string} parts.url
   * @param {Record<string, string>} parts.headers
   * @param {Array<[string, string]>} parts.query
   * @param {string | null} parts.body
   * @param {number} parts.timeoutMs
   */
  constructor({ method, url, headers, query, body, timeoutMs }) {
    this.method = method;
    this.url = url;
    // Freeze the nested containers too: a shallow freeze would still let a
    // caller add headers after validation ran.
    this.headers = Object.freeze({ ...headers });
    this.query = Object.freeze(query.map((pair) => Object.freeze([...pair])));
    this.body = body;
    this.timeoutMs = timeoutMs;
    Object.freeze(this);
  }

  /**
   * The full URL with the percent-encoded query string, before any `#fragment`.
   * @returns {string}
   */
  fullUrl() {
    if (this.query.length === 0) {
      return this.url;
    }
    const qs = new URLSearchParams(this.query.map(([k, v]) => [k, v])).toString();
    // A client never sends what follows '#', so the query goes in front of it.
    const [base, ...fragment] = this.url.split(/(?=#)/);
    const separator = base.includes('?') ? '&' : '?';
    return `${base}${separator}${qs}${fragment.join('')}`;
  }
}

/**
 * Fluent builder for {@link HttpRequest}. Every setter returns `this`.
 *
 * @example
 * const req = new HttpRequestBuilder()
 *   .method('POST')
 *   .url('https://api.example.com/orders')
 *   .header('Content-Type', 'application/json')
 *   .body('{"sku":"A1"}')
 *   .timeout(5000)
 *   .build();
 */
export class HttpRequestBuilder {
  #method = 'GET';
  #url = null;
  /** @type {Record<string, string>} */
  #headers = {};
  /** @type {Array<[string, string]>} */
  #query = [];
  #body = null;
  #timeoutMs = DEFAULT_TIMEOUT_MS;

  /**
   * Sets the HTTP method (case-insensitive). Default GET.
   * @param {string} name
   * @returns {this}
   */
  method(name) {
    this.#method = String(name).toUpperCase();
    return this;
  }

  /**
   * Sets the target URL. Required.
   * @param {string} value absolute http(s) URL
   * @returns {this}
   */
  url(value) {
    this.#url = value;
    return this;
  }

  /**
   * Sets a header. Names are stored lower-case because HTTP header names are
   * case-insensitive; setting the same name twice keeps the last value.
   * @param {string} name
   * @param {string} value
   * @returns {this}
   */
  header(name, value) {
    this.#headers[String(name).toLowerCase()] = String(value);
    return this;
  }

  /**
   * Adds a query parameter. Repeated names are kept (`?tag=a&tag=b`) and
   * order is preserved.
   * @param {string} name
   * @param {string | number} value
   * @returns {this}
   */
  query(name, value) {
    this.#query.push([String(name), String(value)]);
    return this;
  }

  /**
   * Sets the request body.
   * @param {string} value
   * @returns {this}
   */
  body(value) {
    this.#body = value;
    return this;
  }

  /**
   * Sets the timeout.
   * @param {number} ms positive integer milliseconds
   * @returns {this}
   */
  timeout(ms) {
    this.#timeoutMs = ms;
    return this;
  }

  /**
   * Validates the parts and returns an immutable request. The builder can be
   * reused afterwards; changes to it never leak into requests already built.
   * @returns {HttpRequest}
   * @throws {RequestValidationError} on a missing/invalid url, unknown method,
   *   a body on GET/HEAD, or a non-positive timeout
   */
  build() {
    if (this.#url === null || this.#url === undefined || this.#url === '') {
      throw new RequestValidationError('url is required');
    }
    let parsed;
    try {
      parsed = new URL(this.#url);
    } catch {
      throw new RequestValidationError(`url is not absolute: ${this.#url}`);
    }
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
      throw new RequestValidationError(`unsupported protocol: ${parsed.protocol}`);
    }
    if (!HTTP_METHODS.includes(this.#method)) {
      throw new RequestValidationError(`unsupported method: ${this.#method}`);
    }
    if (this.#body !== null && BODYLESS_METHODS.has(this.#method)) {
      throw new RequestValidationError(`${this.#method} requests must not have a body`);
    }
    if (!Number.isInteger(this.#timeoutMs) || this.#timeoutMs <= 0) {
      throw new RequestValidationError(`timeout must be a positive integer, got ${this.#timeoutMs}`);
    }
    return new HttpRequest({
      method: this.#method,
      url: this.#url,
      headers: this.#headers, // copied by HttpRequest
      query: this.#query, // copied by HttpRequest
      body: this.#body,
      timeoutMs: this.#timeoutMs,
    });
  }
}

/**
 * Runnable demo: builds a GET and a POST request step by step, shows that
 * the built `HttpRequest` is frozen, and shows `build()` rejecting invalid
 * combinations (a GET with a body, a missing URL, a bad timeout). No request
 * is ever sent: the lesson is about constructing the object.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node creational/builder/http-request-builder.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Builder: HttpRequestBuilder ==');
  const get = new HttpRequestBuilder()
    .url('https://api.example.com/search')
    .query('q', 'blue shoes')
    .query('tag', 'sale')
    .query('tag', 'new')
    .build();
  console.log(`GET with defaults -> ${get.method} ${get.fullUrl()} (timeout ${get.timeoutMs} ms)`);
  const post = new HttpRequestBuilder()
    .method('post')
    .url('https://api.example.com/orders')
    .header('Content-Type', 'application/json')
    .header('content-type', 'application/json; charset=utf-8')
    .body('{"sku":"A1"}')
    .timeout(5000)
    .build();
  // Header names are stored lower-case, so the second call overwrote the first.
  console.log(`POST -> ${post.method} ${post.fullUrl()} headers=${JSON.stringify(post.headers)} body=${post.body} timeout=${post.timeoutMs}`);
  // The product is immutable once built: validation cannot be bypassed later.
  console.log(`Object.isFrozen(request) -> ${Object.isFrozen(post)}, headers frozen -> ${Object.isFrozen(post.headers)}`);
  const attempts = [
    ['GET with a body', () => new HttpRequestBuilder().url('https://x.test').body('oops').build()],
    ['no url', () => new HttpRequestBuilder().build()],
    ['relative url', () => new HttpRequestBuilder().url('/orders').build()],
    ['timeout(0)', () => new HttpRequestBuilder().url('https://x.test').timeout(0).build()],
    ['method(TRACE)', () => new HttpRequestBuilder().url('https://x.test').method('TRACE').build()],
  ];
  for (const [label, attempt] of attempts) {
    try {
      attempt();
    } catch (err) {
      console.log(`build() ${label} -> error: ${err.name}: ${err.message}`);
    }
  }
}

if (process.argv[1] === import.meta.filename) main();
