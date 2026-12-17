/**
 * Correlation ID: one id that ties together everything one request caused.
 *
 * A {@link CorrelationMiddleware} wraps each service's handler. For every
 * incoming request it
 *
 * 1. reads `X-Correlation-ID` (header names are case-insensitive) and keeps
 *    it if valid, or makes a new one with the injected generator;
 * 2. stores it in a {@link RequestContext} handed to the handler;
 * 3. adds it to every log line written through that context;
 * 4. adds it to every downstream request made through that context; and
 * 5. echoes it in the response.
 *
 * An incoming id that is empty, too long or contains characters outside
 * `[A-Za-z0-9._-]` is replaced (a WARN line says so): copying client-controlled
 * text into headers and logs invites header and log injection.
 *
 * Node note: production code often keeps the id in an `AsyncLocalStorage`
 * so library code can read it without a parameter. This lesson passes the
 * context explicitly, which is easier to follow and to test. Behaviour
 * matches `fixtures/regression/correlationid.json`.
 *
 * @module microservices/correlationid/correlation-id
 *
 * @author Animesh Kumar Dubey
 */

/** The header that carries the id between services. */
export const CORRELATION_HEADER = 'X-Correlation-ID';

const VALID_ID = /^[A-Za-z0-9._-]{1,64}$/;
const LEVELS = ['DEBUG', 'INFO', 'WARN', 'ERROR'];

/**
 * 1 to 64 characters, each a letter, digit, `.`, `_` or `-`.
 * @param {unknown} value
 * @returns {boolean}
 */
export function isValidCorrelationId(value) {
  return typeof value === 'string' && VALID_ID.test(value);
}

/**
 * Deterministic generator: `prefix1`, `prefix2`, ... (use UUIDs in production).
 * @param {string} prefix
 * @returns {() => string}
 */
export function sequentialIds(prefix) {
  let n = 0;
  return () => `${prefix}${++n}`;
}

/**
 * @typedef {object} Request
 * @property {string} method
 * @property {string} path
 * @property {Record<string, string>} [headers]
 * @property {string} [body]
 */

/**
 * @typedef {object} Response
 * @property {number} status
 * @property {Record<string, string>} [headers]
 * @property {string} [body]
 */

/**
 * @callback Handler a wrapped service
 * @param {Request} request
 * @returns {Promise<Response>}
 */

/**
 * @param {Record<string, string> | undefined} headers
 * @param {string} name
 * @returns {string | undefined}
 */
function findHeader(headers, name) {
  const wanted = name.toLowerCase();
  for (const [k, v] of Object.entries(headers ?? {})) if (k.toLowerCase() === wanted) return v;
  return undefined;
}

/**
 * A copy with `name` set; differently-cased copies are dropped so the
 * receiver sees exactly one value.
 * @param {Record<string, string> | undefined} headers
 * @param {string} name
 * @param {string} value
 * @returns {Record<string, string>}
 */
function withHeader(headers, name, value) {
  const out = {};
  for (const [k, v] of Object.entries(headers ?? {})) if (k.toLowerCase() !== name.toLowerCase()) out[k] = v;
  out[name] = value;
  return out;
}

/** @param {string} text @returns {string} */
function jsonString(text) {
  let out = '"';
  for (const ch of text) {
    const code = ch.codePointAt(0);
    if (ch === '"') out += '\\"';
    else if (ch === '\\') out += '\\\\';
    else if (ch === '\n') out += '\\n';
    else if (ch === '\r') out += '\\r';
    else if (ch === '\t') out += '\\t';
    else if (code < 0x20) out += `\\u${code.toString(16).padStart(4, '0')}`;
    else out += ch;
  }
  return `${out}"`;
}

/** @param {string} text @returns {string} */
function kvValue(text) {
  if (text !== '' && !/[ "=\\\n]/.test(text)) return text;
  return `"${text.replaceAll('\\', '\\\\').replaceAll('"', '\\"').replaceAll('\n', '\\n')}"`;
}

/**
 * One line in "json" or "kv" format: ts, level, msg, then fields sorted by
 * key (the layout of the log aggregation lesson).
 * @param {'json' | 'kv'} format
 * @param {number} ts
 * @param {string} level
 * @param {string} message
 * @param {Record<string, string>} fields
 * @returns {string}
 */
export function formatLogLine(format, ts, level, message, fields) {
  const entries = Object.entries(fields).sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
  if (format === 'json') {
    const parts = [`"ts":${ts}`, `"level":${jsonString(level)}`, `"msg":${jsonString(message)}`];
    for (const [k, v] of entries) parts.push(`${jsonString(k)}:${jsonString(v)}`);
    return `{${parts.join(',')}}`;
  }
  const parts = [`ts=${ts}`, `level=${level}`, `msg=${kvValue(message)}`];
  for (const [k, v] of entries) parts.push(`${k}=${kvValue(v)}`);
  return parts.join(' ');
}

/** Per-request state: the correlation id plus helpers that carry it along. */
export class RequestContext {
  #write;

  /**
   * Internal: the middleware creates one per request.
   * @param {{correlationId: string, service: string, write: (level: string, message: string, fields: Record<string, string>) => void}} init
   */
  constructor({ correlationId, service, write }) {
    /** @readonly */
    this.correlationId = correlationId;
    /** @readonly */
    this.service = service;
    this.#write = write;
  }

  /**
   * Writes one line that always includes `correlation_id`. A
   * `correlation_id` in `fields` is overwritten: the context is the single
   * source of truth, so a stale id cannot leak into the logs.
   * @param {string} level DEBUG, INFO, WARN or ERROR (any case)
   * @param {string} message
   * @param {Record<string, string>} [fields]
   * @throws {RangeError} for any other level
   */
  log(level, message, fields = {}) {
    const upper = String(level).toUpperCase();
    if (!LEVELS.includes(upper)) throw new RangeError(`unknown log level: ${level}`);
    this.#write(upper, message, { ...fields, correlation_id: this.correlationId });
  }

  /**
   * @param {Request} request a downstream request
   * @returns {Request} a copy that carries this context's id
   */
  outgoing(request) {
    return { ...request, headers: withHeader(request.headers, CORRELATION_HEADER, this.correlationId) };
  }

  /**
   * Calls another (wrapped) service with the id attached.
   * @param {Handler} downstream
   * @param {Request} request
   * @returns {Promise<Response>}
   */
  async call(downstream, request) {
    return downstream(this.outgoing(request));
  }
}

/** Wraps handlers so every request has a correlation id end to end. */
export class CorrelationMiddleware {
  #ids;
  #clock;
  #sink;
  #format;

  /**
   * @param {object} options
   * @param {string} options.service name passed to `sink` with every line
   * @param {() => string} options.idGenerator makes a new id when none (or a bad one) arrives
   * @param {() => number} options.clock milliseconds for each line's `ts`
   * @param {(service: string, line: string) => unknown} options.sink receives every line
   * @param {'kv' | 'json'} [options.logFormat] defaults to "kv"
   */
  constructor({ service, idGenerator, clock, sink, logFormat = 'kv' }) {
    if (logFormat !== 'kv' && logFormat !== 'json') throw new RangeError(`unknown log format: ${logFormat}`);
    /** @readonly */
    this.service = service;
    this.#ids = idGenerator;
    this.#clock = clock;
    this.#sink = sink;
    this.#format = logFormat;
  }

  /**
   * Turns `handler(request, context)` into a plain {@link Handler}.
   * @param {(request: Request, context: RequestContext) => Response | Promise<Response>} handler
   * @returns {Handler}
   */
  wrap(handler) {
    return async (request) => {
      const incoming = findHeader(request.headers, CORRELATION_HEADER);
      const valid = isValidCorrelationId(incoming);
      const correlationId = valid ? incoming : this.#ids();
      const context = new RequestContext({
        correlationId,
        service: this.service,
        write: (level, message, fields) =>
          this.#sink(this.service, formatLogLine(this.#format, this.#clock(), level, message, fields)),
      });
      // The bad value itself is never logged: it may contain CR/LF or forged fields.
      if (incoming !== undefined && !valid) context.log('WARN', 'invalid correlation id replaced');
      const response = await handler(context.outgoing(request), context);
      return { ...response, headers: withHeader(response.headers, CORRELATION_HEADER, correlationId) };
    };
  }
}
