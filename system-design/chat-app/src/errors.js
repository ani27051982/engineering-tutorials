/**
 * One error type for the whole lesson. Each error carries the HTTP status
 * it maps to, so the domain code can say "this is a 403" without knowing
 * anything about node:http, and the HTTP layer can translate it blindly.
 * @module errors
 *
 * @author Animesh Kumar Dubey
 */

/** An error that maps to an HTTP status. */
export class ChatError extends Error {
  /**
   * @param {number} status HTTP status (400, 403, 404, 409...)
   * @param {string} message safe to show to the client
   */
  constructor(status, message) {
    super(message);
    this.name = 'ChatError';
    this.status = status;
  }
}

/**
 * Builds an ID source that returns `<prefix>1`, `<prefix>2`, ... Injected
 * wherever the lesson needs fresh ids, so tests and golden files see the
 * same ids on every run (production would use UUIDs or Snowflake ids).
 * @param {string} prefix
 * @returns {() => string}
 */
export function counterIds(prefix) {
  let n = 0;
  return () => `${prefix}${++n}`;
}
