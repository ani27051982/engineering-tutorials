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

// Characters that end a line, or steer a terminal (ESC), for some reader of the log.
const CONTROL = /[\x00-\x1f\x7f-\x9f\u2028\u2029]/g;
const NEEDS_QUOTES = /[ "=\\\x00-\x1f\x7f-\x9f\u2028\u2029]/;

/** @param {string} ch @returns {string} */
const unicodeEscape = (ch) => `\\u${ch.charCodeAt(0).toString(16).padStart(4, '0')}`;

/** @param {string} text @returns {string} */
function jsonString(text) {
  let out = '"';
  for (const ch of text) {
    if (ch === '"') out += '\\"';
    else if (ch === '\\') out += '\\\\';
    else if (ch === '\n') out += '\\n';
    else if (ch === '\r') out += '\\r';
    else if (ch === '\t') out += '\\t';
    else if (ch.search(CONTROL) === 0) out += unicodeEscape(ch);
    else out += ch;
  }
  return `${out}"`;
}

/** @param {string} text @returns {string} */
function kvValue(text) {
  if (text !== '' && !NEEDS_QUOTES.test(text)) return text;
  const escaped = text.replaceAll('\\', '\\\\').replaceAll('"', '\\"').replaceAll('\n', '\\n').replaceAll('\r', '\\r');
  return `"${escaped.replace(CONTROL, (c) => (c === '\t' ? c : unicodeEscape(c)))}"`;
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

/**
 * Runnable demo: a checkout goes gateway -> orders -> payments, each
 * service wrapped in `CorrelationMiddleware`. The gateway creates the id,
 * `ctx.call` forwards it in the `X-Correlation-ID` header, and every log line
 * of every service carries it, so one search finds the whole request. A
 * client-supplied id is kept, an invalid one is replaced (with a warning
 * that does not echo the bad value), and an unknown log level is an error.
 * Ids and the clock are deterministic.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/correlationid/correlation-id.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
async function main() {
  console.log('== Correlation ID: one id across gateway, orders, payments ==');
  const lines = [];
  const sink = (service, line) => lines.push(`${service} | ${line}`);
  const clock = () => 1000;
  const middleware = (service, prefix, logFormat = 'kv') =>
    new CorrelationMiddleware({ service, idGenerator: sequentialIds(prefix), clock, sink, logFormat });
  const payments = middleware('payments', 'pay-', 'json').wrap((request, ctx) => {
    ctx.log('INFO', 'payment captured', { amount_cents: '2500' });
    return { status: 200, headers: {}, body: 'paid' };
  });
  const orders = middleware('orders', 'ord-').wrap(async (request, ctx) => {
    ctx.log('INFO', 'order created', { order_id: '42' });
    // ctx.call copies the correlation header onto the outgoing request.
    const paid = await ctx.call(payments, { method: 'POST', path: '/payments', headers: {} });
    return { status: 201, headers: {}, body: `order 42 ${paid.body}` };
  });
  const gateway = middleware('gateway', 'gw-').wrap((request, ctx) => {
    ctx.log('INFO', 'request received', { path: request.path });
    return ctx.call(orders, { method: 'POST', path: '/orders', headers: {} });
  });
  const run = async (label, headers) => {
    lines.length = 0;
    const res = await gateway({ method: 'GET', path: '/checkout', headers });
    console.log(`${label} -> ${res.status} ${res.body}, ${CORRELATION_HEADER}: ${res.headers[CORRELATION_HEADER]}`);
    for (const line of lines) console.log(`  ${line}`);
  };
  await run('no id from the client', {});
  await run('client sends x-correlation-id: mobile-77', { 'x-correlation-id': 'mobile-77' });
  // A value with CR/LF could forge log lines, so it is replaced, not logged.
  await run('client sends an invalid id', { 'X-Correlation-ID': 'bad\nid level=ERROR' });
  console.log(`isValidCorrelationId('a'.repeat(65)) -> ${isValidCorrelationId('a'.repeat(65))}`);
  const strict = middleware('audit', 'aud-').wrap((request, ctx) => {
    ctx.log('TRACE', 'too chatty');
    return { status: 200, headers: {}, body: '' };
  });
  try {
    await strict({ method: 'GET', path: '/', headers: {} });
  } catch (err) {
    console.log(`ctx.log('TRACE', ...) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
