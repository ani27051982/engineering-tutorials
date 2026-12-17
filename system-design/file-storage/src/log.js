/**
 * Structured logging: one JSON object per line, always with a timestamp, a
 * level, a message and (for anything about a request) the request id, so a
 * log search for one id shows everything that happened to that request on
 * every service it touched.
 * @module log
 *
 * @author Animesh Kumar Dubey
 */

import { AsyncLocalStorage } from 'node:async_hooks';
import { randomUUID } from 'node:crypto';
import { systemClock } from './clock.js';

/**
 * Fields of the request being handled (its request id). The HTTP handler
 * runs each request inside requestContext.run(...), so a line logged deep
 * inside the service (an upload committed, a session expired) carries the
 * id of the request that caused it without passing it down by hand.
 */
export const requestContext = new AsyncLocalStorage();

/** Accepted incoming request ids: short, printable, no spaces or quotes. */
const REQUEST_ID = /^[A-Za-z0-9._:-]{1,64}$/;

/**
 * Uses the caller's X-Request-Id when it is well formed (so a trace started
 * at the load balancer keeps its id), otherwise makes a new one. A client
 * cannot inject newlines or huge values into the logs this way.
 * @param {string|string[]|undefined} header
 * @param {() => string} [make]
 * @returns {string}
 */
export function requestIdFrom(header, make = randomUUID) {
  const value = Array.isArray(header) ? header[0] : header;
  return typeof value === 'string' && REQUEST_ID.test(value) ? value : make();
}

/**
 * @param {object} [options]
 * @param {(line: string) => void} [options.sink] where lines go (default: stdout)
 * @param {{now(): number}} [options.clock]
 * @param {object} [options.base] fields added to every line (service, instance)
 * @returns {{info: Function, warn: Function, error: Function, child: Function}}
 */
export function createLogger({ sink = (line) => process.stdout.write(line + '\n'), clock = systemClock, base = {} } = {}) {
  const write = (level, msg, fields = {}) => {
    sink(JSON.stringify({ ts: new Date(clock.now()).toISOString(), level, msg, ...base, ...requestContext.getStore(), ...fields }));
  };
  return {
    info: (msg, fields) => write('info', msg, fields),
    warn: (msg, fields) => write('warn', msg, fields),
    error: (msg, fields) => write('error', msg, fields),
    /** A logger that adds `fields` (for example the request id) to every line. */
    child: (fields) => createLogger({ sink, clock, base: { ...base, ...fields } }),
  };
}

/** A logger that drops everything (the default in tests). */
export const silentLogger = Object.freeze({ info() {}, warn() {}, error() {}, child: () => silentLogger });
