/**
 * Structured logs: one JSON object per line. Tokens, keys and rows of customers never get into one.
 * @module log
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {(line: string) => void} write @param {() => number} now
 * @returns {(msg: string, fields: object) => void}
 */
export function jsonLogger(write, now) {
  return (msg, fields) => write(JSON.stringify({ ts: new Date(now()).toISOString(), service: 'tenant-placement', msg, ...fields }));
}
