/**
 * Structured logs: one JSON object per line with a request id, so a search
 * for one id finds the request.
 * @module log
 *
 * @author Animesh Kumar Dubey
 */

import { randomUUID } from 'node:crypto';

/**
 * Keeps a well-formed incoming X-Request-Id and replaces anything else, so
 * a client cannot write its own text into the log.
 * @param {string|undefined} header
 * @returns {string}
 */
export function requestId(header) {
  return /^[A-Za-z0-9._:-]{1,64}$/.test(header ?? '') ? header : randomUUID();
}

/**
 * @param {(line: string) => void} write
 * @param {() => number} [now] wall clock in ms
 * @returns {(msg: string, fields: object) => void}
 */
export function jsonLogger(write, now = Date.now) {
  return (msg, fields) => write(JSON.stringify({ ts: new Date(now()).toISOString(), service: 'query-result-caching', msg, ...fields }));
}
